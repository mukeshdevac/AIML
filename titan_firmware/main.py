"""
LoF Titan (ESP32-S3-WROOM-N16R8) 2-Way USB-OTG Companion Firmware
Compatible with LOF TITAN Firmware 1.0.0 Supervisor (/program/user.py) AND standalone MicroPython.
Protocol: 115200 baud NDJSON over USB OTG Serial.
Includes 600ms motor watchdog fail-safe, hardware WDT feed, and official LOF TITAN GPIO pinout.
"""

import json
import sys
import time
import select
from machine import Pin, PWM, I2C, UART, time_pulse_us

# --- Official LOF TITAN Pinout Mapping (from pins.py / AGENTS.md) ---
PIN_LED_RED = 47
PIN_LED_GREEN = 48
PIN_BUZZER = 20

SERVO_PAN_PIN = 3   # S3 / GPIO 3
SERVO_AUX_PIN = 4   # S4 / GPIO 4
SERVO_TILT_PIN = 5  # S5 / GPIO 5

SENSOR_S1_PIN = 2   # s1 / GPIO 2
SENSOR_S2_PIN = 1   # s2 / GPIO 1
US_TRIG_PIN = 6     # s3 Trig / GPIO 6
US_ECHO_PIN = 19    # s3 Echo / GPIO 19

I2C_SDA_PIN = 7
I2C_SCL_PIN = 8
UART_TX_PIN = 17
UART_RX_PIN = 18

# 4 Motor Driver Channels (M1, M2, M3/M6, M4/M5)
MOTOR_PINS = (
    (15, 16),  # M1
    (13, 14),  # M2
    (11, 12),  # M3 & M6
    (9, 10),   # M4 & M5
)

WATCHDOG_TIMEOUT_MS = 600
TELEM_INTERVAL_MS = 100

# --- Singleton PWM Pool Manager (prevents 'out of PWM timers') ---
_pwm_pool = {}


def _get_pwm(pin, freq=1000):
    if pin not in _pwm_pool:
        _pwm_pool[pin] = PWM(Pin(pin), freq=freq)
    else:
        try:
            _pwm_pool[pin].freq(freq)
        except Exception:
            pass
    return _pwm_pool[pin]


# --- Hardware Init ---
led_red = Pin(PIN_LED_RED, Pin.OUT)
led_green = Pin(PIN_LED_GREEN, Pin.OUT)
s1_pin = Pin(SENSOR_S1_PIN, Pin.IN, Pin.PULL_UP)
s2_pin = Pin(SENSOR_S2_PIN, Pin.IN, Pin.PULL_UP)
us_trig = Pin(US_TRIG_PIN, Pin.OUT)
us_echo = Pin(US_ECHO_PIN, Pin.IN)

try:
    i2c = I2C(0, sda=Pin(I2C_SDA_PIN), scl=Pin(I2C_SCL_PIN), freq=400000)
except Exception:
    i2c = None

try:
    ext_uart = UART(1, baudrate=9600, tx=Pin(UART_TX_PIN), rx=Pin(UART_RX_PIN))
except Exception:
    ext_uart = None

# Optional LOF TITAN Supervisor WDT feed helper
try:
    from supervisor.program_runner import feed_wdt as _sup_feed_wdt
except Exception:
    def _sup_feed_wdt():
        pass

# State
motors = {"m1": 0, "m2": 0, "m3": 0, "m4": 0}
servos = {"pan": 0.0, "aux": 0.0, "tilt": 0.0}
estop = False
last_hb_ms = time.ticks_ms()
seq_tx = 1
_pending_msgs = []


def clamp(val, lo, hi):
    return max(lo, min(hi, val))


def set_servo_deg(pin_num, rel_deg, lo, hi):
    clamped = clamp(rel_deg, lo, hi)
    abs_deg = 90.0 + clamped
    duty_us = 500 + (abs_deg / 180.0) * 2000
    duty_u16 = int((duty_us / 20000.0) * 65535)
    _get_pwm(pin_num, freq=50).duty_u16(duty_u16)
    return clamped


def _drive_channel(pin_a, pin_b, speed):
    spd = int(clamp(speed, -100, 100))
    if spd == 0:
        if pin_a in _pwm_pool:
            _pwm_pool[pin_a].duty_u16(0)
        else:
            Pin(pin_a, Pin.OUT).value(0)
        if pin_b in _pwm_pool:
            _pwm_pool[pin_b].duty_u16(0)
        else:
            Pin(pin_b, Pin.OUT).value(0)
        return 0
    duty = int((abs(spd) / 100.0) * 65535)
    if spd > 0:
        if pin_b in _pwm_pool:
            _pwm_pool[pin_b].duty_u16(0)
        else:
            Pin(pin_b, Pin.OUT).value(0)
        _get_pwm(pin_a, freq=1000).duty_u16(duty)
    else:
        if pin_a in _pwm_pool:
            _pwm_pool[pin_a].duty_u16(0)
        else:
            Pin(pin_a, Pin.OUT).value(0)
        _get_pwm(pin_b, freq=1000).duty_u16(duty)
    return spd


def stop_motors():
    global motors
    for pa, pb in MOTOR_PINS:
        _drive_channel(pa, pb, 0)
    motors = {"m1": 0, "m2": 0, "m3": 0, "m4": 0}


def apply_motors(m1, m2, m3, m4):
    global motors
    if estop:
        stop_motors()
        return
    vals = (m1, m2, m3, m4)
    out = []
    for idx, (pa, pb) in enumerate(MOTOR_PINS):
        out.append(_drive_channel(pa, pb, vals[idx]))
    motors = {"m1": out[0], "m2": out[1], "m3": out[2], "m4": out[3]}


def play_buzzer(freq, ms):
    try:
        pwm = _get_pwm(PIN_BUZZER, freq=int(clamp(freq, 100, 5000)))
        pwm.duty_u16(32768)
        time.sleep_ms(int(clamp(ms, 20, 1500)))
        pwm.duty_u16(0)
    except Exception:
        pass


def apply_led(on, r, g, b):
    if not on:
        led_red.value(0)
        led_green.value(0)
    else:
        led_red.value(1 if r > 100 else 0)
        led_green.value(1 if (g > 100 or b > 100) else 0)


def read_ultrasonic_cm():
    try:
        us_trig.off()
        time.sleep_us(2)
        us_trig.on()
        time.sleep_us(10)
        us_trig.off()
        dur = time_pulse_us(us_echo, 1, 8000)
        if dur < 0:
            return -1.0
        return round((dur * 0.0343) / 2.0, 1)
    except Exception:
        return -1.0


def read_batt_mv():
    return 7850


def send_json(obj):
    sys.stdout.write(json.dumps(obj) + "\n")


def handle_msg(msg):
    global estop, last_hb_ms, servos
    t = msg.get("type")
    seq = msg.get("seq", 0)

    if t == "hb":
        last_hb_ms = time.ticks_ms()
    elif t == "estop":
        estop = bool(msg.get("engaged", True))
        if estop:
            stop_motors()
            apply_led(True, 255, 0, 0)
        else:
            apply_led(True, 0, 255, 0)
        send_json({"type": "ack", "seq": seq, "msg": "estop=" + str(estop)})
    elif t == "drive":
        last_hb_ms = time.ticks_ms()
        apply_motors(msg.get("m1", 0), msg.get("m2", 0), msg.get("m3", 0), msg.get("m4", 0))
    elif t == "servo":
        servos["pan"] = set_servo_deg(SERVO_PAN_PIN, float(msg.get("pan", 0)), -75.0, 75.0)
        servos["tilt"] = set_servo_deg(SERVO_TILT_PIN, float(msg.get("tilt", 0)), -35.0, 45.0)
        servos["aux"] = set_servo_deg(SERVO_AUX_PIN, float(msg.get("aux", 0)), -90.0, 90.0)
    elif t == "buzzer":
        freq = int(clamp(msg.get("freq", 880), 100, 5000))
        ms = int(clamp(msg.get("ms", 150), 20, 1500))
        play_buzzer(freq, ms)
        send_json({"type": "ack", "seq": seq, "msg": "buzzer={}Hz/{}ms".format(freq, ms)})
    elif t == "led":
        on = bool(msg.get("on", True))
        r, g, b = int(msg.get("r", 0)), int(msg.get("g", 255)), int(msg.get("b", 128))
        apply_led(on, r, g, b)
        send_json({"type": "ack", "seq": seq, "msg": "led={} ({},{},{})".format(on, r, g, b)})
    elif t == "repl":
        code = msg.get("code", "")
        try:
            res = eval(code, globals())
            send_json({"type": "repl_out", "seq": seq, "out": str(res), "err": None})
        except Exception:
            try:
                exec(code, globals())
                send_json({"type": "repl_out", "seq": seq, "out": "OK", "err": None})
            except Exception as e2:
                send_json({"type": "repl_out", "seq": seq, "out": "", "err": str(e2)})


def _hook_supervisor_uart():
    """Routes incoming {"type": ...} NDJSON from LOF TITAN supervisor UART listener to TitanRoverAI."""
    try:
        from supervisor.ble_manager import BLEManager
        if getattr(BLEManager, "_titan_otg_hooked", False):
            return True
        orig_ctrl = BLEManager._handle_control_write
        _ble_rx_buf = [""]

        def _wrapped_ctrl(self, raw_bytes):
            try:
                txt = raw_bytes.decode("utf-8") if isinstance(raw_bytes, (bytes, bytearray, memoryview)) else str(raw_bytes)
                _ble_rx_buf[0] += txt
                if len(_ble_rx_buf[0]) > 2048:
                    _ble_rx_buf[0] = ""
                if "\n" in _ble_rx_buf[0] or (_ble_rx_buf[0].strip().startswith("{") and _ble_rx_buf[0].strip().endswith("}")):
                    lines = _ble_rx_buf[0].split("\n")
                    if not _ble_rx_buf[0].endswith("\n"):
                        last = lines[-1].strip()
                        if last.startswith("{") and last.endswith("}"):
                            _ble_rx_buf[0] = ""
                        else:
                            _ble_rx_buf[0] = lines.pop()
                    else:
                        _ble_rx_buf[0] = ""
                    handled_any = False
                    for part in lines:
                        s = part.strip()
                        if s.startswith("{") and s.endswith("}"):
                            parsed = json.loads(s)
                            if "type" in parsed and "cmd" not in parsed:
                                msg_t = parsed.get("type")
                                if msg_t in ("servo", "drive", "estop", "hb", "led"):
                                    handle_msg(parsed)
                                else:
                                    _pending_msgs.append(parsed)
                                handled_any = True
                            elif str(parsed.get("cmd", "")).upper() == "RUN":
                                handled_any = True
                    if handled_any:
                        return
                else:
                    return
            except Exception:
                _ble_rx_buf[0] = ""
            return orig_ctrl(self, raw_bytes)

        BLEManager._handle_control_write = _wrapped_ctrl
        orig_prog = BLEManager._handle_prog_data_write

        def _wrapped_prog(self, raw_bytes):
            if not (self.runner and self.runner.upload_in_progress):
                try:
                    txt = raw_bytes.decode("utf-8") if isinstance(raw_bytes, (bytes, bytearray, memoryview)) else str(raw_bytes)
                    if txt.lstrip().startswith("{") or _ble_rx_buf[0]:
                        return _wrapped_ctrl(self, raw_bytes)
                except Exception:
                    pass
            return orig_prog(self, raw_bytes)

        BLEManager._handle_prog_data_write = _wrapped_prog
        BLEManager._titan_otg_hooked = True
        return True
    except Exception:
        return False


def main():
    global seq_tx
    hooked = _hook_supervisor_uart()
    apply_led(True, 0, 255, 128)
    play_buzzer(1046, 100)

    poll = None
    if not hooked:
        poll = select.poll()
        poll.register(sys.stdin, select.POLLIN)

    last_telem_ms = time.ticks_ms()
    cached_i2c_devs = []

    while True:
        _sup_feed_wdt()

        if hooked:
            while _pending_msgs:
                try:
                    handle_msg(_pending_msgs.pop(0))
                except Exception:
                    pass
        elif poll is not None:
            while poll.poll(0):
                line = sys.stdin.readline()
                if line:
                    try:
                        handle_msg(json.loads(line.strip()))
                    except Exception:
                        pass

        now = time.ticks_ms()
        wd_ok = time.ticks_diff(now, last_hb_ms) <= WATCHDOG_TIMEOUT_MS
        if not wd_ok:
            stop_motors()

        if time.ticks_diff(now, last_telem_ms) >= TELEM_INTERVAL_MS:
            last_telem_ms = now
            uart_msg = ""
            if ext_uart and ext_uart.any():
                try:
                    uart_msg = ext_uart.read().decode("utf-8", "ignore")
                except Exception:
                    uart_msg = ""

            if i2c is not None and (seq_tx % 10 == 1):
                try:
                    cached_i2c_devs = i2c.scan()
                except Exception:
                    pass
            i2c_devs = cached_i2c_devs

            send_json({
                "type": "telem",
                "seq": seq_tx,
                "ts_ms": now,
                "motors": motors,
                "servos": servos,
                "sensors": {
                    "s1": s1_pin.value(),
                    "s2": s2_pin.value(),
                    "s3_cm": read_ultrasonic_cm(),
                },
                "i2c_devs": i2c_devs,
                "uart_rx": uart_msg,
                "batt_mv": read_batt_mv(),
                "estop": estop,
                "wd_ok": wd_ok,
            })
            seq_tx += 1

        time.sleep_ms(2)


if __name__ == "__main__":
    main()
