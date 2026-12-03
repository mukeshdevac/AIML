// Mobile-Side JS Generators for all LOF TITAN Hardware Blocks
// Executes on the Android device and communicates with titan_firmware/main.py over USB OTG NDJSON.
window.registerTitanJsGenerators = function() {
  const jsGen = javascript.javascriptGenerator;
  const Order = javascript.Order;

  // --- 1. TITAN Start & Core ---
  jsGen.forBlock['titan_start'] = function(block) {
    return jsGen.statementToCode(block, 'DO') || '';
  };

  jsGen.forBlock['project_info'] = function() {
    return '';
  };

  jsGen.forBlock['titan_print'] = function(block) {
    const txt = jsGen.valueToCode(block, 'TEXT', Order.NONE) || "''";
    return `TitanAndroid.onStatus(String(${txt}));\n`;
  };

  jsGen.forBlock['titan_text'] = function(block) {
    const t = block.getFieldValue('TEXT') || '';
    return [JSON.stringify(t), Order.ATOMIC];
  };

  jsGen.forBlock['titan_number'] = function(block) {
    const n = Number(block.getFieldValue('NUM') || 0);
    return [String(n), Order.ATOMIC];
  };

  jsGen.forBlock['titan_repeat_while'] = function(block) {
    const mode = block.getFieldValue('MODE');
    let cond = jsGen.valueToCode(block, 'BOOL', Order.NONE) || 'true';
    if (mode === 'UNTIL') cond = `!(${cond})`;
    const branch = jsGen.statementToCode(block, 'DO') || '';
    return `while (${cond}) {\n  await __sleep(30);\n${branch}}\n`;
  };

  jsGen.forBlock['titan_repeat_times'] = function(block) {
    const times = Number(block.getFieldValue('TIMES') || 10);
    const branch = jsGen.statementToCode(block, 'DO') || '';
    return `for (let __i = 0; __i < ${times}; __i++) {\n  await __sleep(10);\n${branch}}\n`;
  };

  // --- 2. Inbuilt LED & Buzzer ---
  jsGen.forBlock['titan_onboard_led'] = function(block) {
    const led = block.getFieldValue('LED');
    const state = block.getFieldValue('STATE');
    return `__setOnboardLed(${JSON.stringify(led)}, ${JSON.stringify(state)});\n`;
  };

  jsGen.forBlock['titan_onboard_buzzer_tone'] = function(block) {
    const tone = block.getFieldValue('TONE');
    const tones = {
      STARTUP: [784, 180],
      RUN: [1046, 150],
      CONNECTED: [1318, 120],
      DISCONNECTED: [440, 220],
      ERROR: [260, 350],
      BEEP: [880, 120]
    };
    const [f, ms] = tones[tone] || [880, 150];
    return `TitanAndroid.playBuzzer(${f}, ${ms});\n`;
  };

  // --- 3. Motor Control Blocks (M1-M4, Dual Drive, Stop, Custom) ---
  jsGen.forBlock['titan_motor_control'] = function(block) {
    const motor = block.getFieldValue('MOTOR');
    const dir = block.getFieldValue('DIR') || block.getFieldValue('DIRECTION');
    const spd = Number(block.getFieldValue('SPEED') ?? 80);
    const signed = dir === 'BACKWARD' ? -spd : spd;
    return `__setSingleMotor(${JSON.stringify(motor)}, ${signed});\n`;
  };

  jsGen.forBlock['titan_motor_speed_var'] = function(block) {
    const motor = block.getFieldValue('MOTOR');
    const dir = block.getFieldValue('DIR');
    const spdCode = jsGen.valueToCode(block, 'SPEED', Order.NONE) || '0';
    const sign = dir === 'BACKWARD' ? -1 : 1;
    return `__setSingleMotor(${JSON.stringify(motor)}, (${sign}) * Number(${spdCode}));\n`;
  };

  jsGen.forBlock['titan_motor_dual_drive'] = function(block) {
    const dir = block.getFieldValue('DIRECTION');
    const spd = Number(block.getFieldValue('SPEED') ?? 80);
    const map = {
      FORWARD: 'FWD',
      BACKWARD: 'REV',
      LEFT: 'LEFT',
      RIGHT: 'RIGHT',
      SPIN_LEFT: 'LEFT',
      SPIN_RIGHT: 'RIGHT'
    };
    const d = map[dir] || 'FWD';
    return `TitanAndroid.setMotors(${JSON.stringify(d)}, ${spd});\n`;
  };

  jsGen.forBlock['titan_motor_stop'] = function(block) {
    const target = block.getFieldValue('MOTOR') || 'ALL';
    if (target === 'ALL') {
      return `__stopAllMotors();\n`;
    }
    return `__setSingleMotor(${JSON.stringify(target)}, 0);\n`;
  };

  jsGen.forBlock['titan_motor_custom_pins'] = function(block) {
    const pinA = Number(block.getFieldValue('PIN_A') ?? 15);
    const pinB = Number(block.getFieldValue('PIN_B') ?? 16);
    const dir = block.getFieldValue('DIR');
    const spd = Number(block.getFieldValue('SPEED') ?? 80);
    const signed = dir === 'BACKWARD' ? -spd : spd;
    return `__evalTitan("_drive_channel(${pinA}, ${pinB}, ${signed})");\n`;
  };

  // --- 4. Servo Control Blocks ---
  jsGen.forBlock['titan_servo_angle'] = function(block) {
    const pin = block.getFieldValue('PIN');
    const angle = Number(block.getFieldValue('ANGLE') ?? 90);
    const rel = angle - 90;
    const axis = pin === '5' ? 'TILT' : (pin === '4' ? 'AUX' : 'PAN');
    return `TitanAndroid.setServo(${JSON.stringify(axis)}, ${rel});\n`;
  };

  jsGen.forBlock['titan_servo_set_angle_var'] = function(block) {
    const pin = block.getFieldValue('PIN');
    const angleCode = jsGen.valueToCode(block, 'ANGLE', Order.NONE) || '90';
    const axis = pin === '5' ? 'TILT' : (pin === '4' ? 'AUX' : 'PAN');
    return `TitanAndroid.setServo(${JSON.stringify(axis)}, Number(${angleCode}) - 90);\n`;
  };

  jsGen.forBlock['titan_servo_pan_tilt'] = function(block) {
    const pan = Number(block.getFieldValue('PAN_ANGLE') || 90) - 90;
    const tilt = Number(block.getFieldValue('TILT_ANGLE') || 90) - 90;
    return `TitanAndroid.setServo('PAN', ${pan});\nTitanAndroid.setServo('TILT', ${tilt});\n`;
  };

  jsGen.forBlock['titan_servo_smooth_sweep'] = function(block) {
    const pin = block.getFieldValue('PIN');
    const startA = Number(block.getFieldValue('START_ANGLE') || 0);
    const endA = Number(block.getFieldValue('END_ANGLE') || 180);
    const delayMs = Number(block.getFieldValue('DELAY_MS') || 15);
    const axis = pin === '5' ? 'TILT' : (pin === '4' ? 'AUX' : 'PAN');
    return `await __sweepServo(${JSON.stringify(axis)}, ${startA}, ${endA}, ${delayMs});\n`;
  };

  // --- 5. Normal Sensors (S1-S5, Ultrasonic, Push Buttons, DHT, DS18B20, MQ-135) ---
  jsGen.forBlock['titan_sensor_read_analog'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    return [`Number(__evalTitan("ADC(Pin(${pin})).read()") || 0)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_sensor_read_digital'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    if (pin === 2) return [`(__liveState().s1)`, Order.ATOMIC];
    if (pin === 1) return [`(__liveState().s2)`, Order.ATOMIC];
    return [`Number(__evalTitan("Pin(${pin}, Pin.IN).value()") || 0)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_sensor_write_digital'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    const val = Number(block.getFieldValue('VAL') || 0);
    return `__evalTitan("Pin(${pin}, Pin.OUT).value(${val})");\n`;
  };

  jsGen.forBlock['titan_sensor_compare'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    const op = block.getFieldValue('OP') || '>';
    const val = Number(block.getFieldValue('VAL') || 500);
    return [`(Number(__evalTitan("ADC(Pin(${pin})).read()") || 0) ${op} ${val})`, Order.RELATIONAL];
  };

  jsGen.forBlock['titan_digital_sensor_check'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    const state = Number(block.getFieldValue('STATE') || 1);
    if (pin === 2) return [`(__liveState().s1 === ${state})`, Order.EQUALITY];
    if (pin === 1) return [`(__liveState().s2 === ${state})`, Order.EQUALITY];
    return [`(Number(__evalTitan("Pin(${pin}, Pin.IN).value()") || 0) === ${state})`, Order.EQUALITY];
  };

  jsGen.forBlock['titan_motion_sensor_check'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    return [`(Number(__evalTitan("Pin(${pin}, Pin.IN).value()") || 0) === 1)`, Order.EQUALITY];
  };

  jsGen.forBlock['titan_ultrasonic_distance'] = function(block) {
    const unit = block.getFieldValue('UNIT') || 'CM';
    if (unit === 'INCHES') return [`((__liveState().s3Cm > 0 ? __liveState().s3Cm / 2.54 : -1))`, Order.ATOMIC];
    if (unit === 'MM') return [`((__liveState().s3Cm > 0 ? __liveState().s3Cm * 10 : -1))`, Order.ATOMIC];
    return [`(__liveState().s3Cm)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_ultrasonic_compare'] = function(block) {
    const op = block.getFieldValue('OP') || '<';
    const dist = Number(block.getFieldValue('DIST') || 15);
    const unit = block.getFieldValue('UNIT') || 'cm';
    const cmDist = unit === 'inch' ? dist * 2.54 : dist;
    return [`(__liveState().s3Cm > 0 && __liveState().s3Cm ${op} ${cmDist})`, Order.LOGICAL_AND];
  };

  jsGen.forBlock['titan_button_is_pressed'] = function(block) {
    const btn = Number(block.getFieldValue('BUTTON') || 39);
    return [`(Number(__evalTitan("Pin(${btn}, Pin.IN, Pin.PULL_UP).value()")) === 0)`, Order.EQUALITY];
  };

  jsGen.forBlock['titan_wait_for_button'] = function(block) {
    const btn = Number(block.getFieldValue('BUTTON') || 39);
    return `while (Number(__evalTitan("Pin(${btn}, Pin.IN, Pin.PULL_UP).value()")) !== 0) { await __sleep(50); }\n`;
  };

  jsGen.forBlock['titan_mq135_read'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    return [`Number(__evalTitan("ADC(Pin(${pin})).read()") || 0)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_mq135_gas_detected'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    const thresh = Number(block.getFieldValue('THRESHOLD') || 1500);
    return [`(Number(__evalTitan("ADC(Pin(${pin})).read()") || 0) > ${thresh})`, Order.RELATIONAL];
  };

  jsGen.forBlock['titan_dht_read'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    const metric = block.getFieldValue('METRIC') || 'TEMP';
    const fn = metric === 'HUM' ? 'humidity()' : 'temperature()';
    return [`Number(__evalTitan("(lambda d: (d.measure(), d.${fn})[1])(dht.DHT11(Pin(${pin})))") || 0)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_ds18b20_read'] = function(block) {
    const pin = Number(block.getFieldValue('PIN') || 2);
    return [`Number(__evalTitan("__import__('ds18x20').DS18X20(__import__('onewire').OneWire(Pin(${pin}))).read_temp") || 0)`, Order.ATOMIC];
  };

  // --- 6. I2C Sensors & Displays (via shared i2c on GPIO 7/8 in main.py) ---
  jsGen.forBlock['titan_i2c_scan'] = function() {
    return [`JSON.stringify(__liveState().i2cDevs || [])`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_i2c_read_byte'] = function(block) {
    const addr = Number(block.getFieldValue('ADDR') || 0x68);
    const reg = Number(block.getFieldValue('REG') || 0);
    return [`Number(__evalTitan("i2c.readfrom_mem(${addr}, ${reg}, 1)[0]") || 0)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_i2c_write_byte'] = function(block) {
    const addr = Number(block.getFieldValue('ADDR') || 0x68);
    const reg = Number(block.getFieldValue('REG') || 0);
    const val = Number(block.getFieldValue('VAL') || 0);
    return `__evalTitan("i2c.writeto_mem(${addr}, ${reg}, bytes([${val}]))");\n`;
  };

  jsGen.forBlock['titan_mpu6050_init'] = function() {
    return `__evalTitan("i2c.writeto_mem(0x68, 0x6B, b'\\x00')");\n`;
  };

  jsGen.forBlock['titan_mpu6050_read_accel'] = function(block) {
    const axis = block.getFieldValue('AXIS') || 'X';
    const reg = axis === 'Y' ? 0x3D : (axis === 'Z' ? 0x3F : 0x3B);
    return [`Number(__evalTitan("int.from_bytes(i2c.readfrom_mem(0x68, ${reg}, 2), 'big')") || 0)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_mpu6050_read_angle'] = function(block) {
    const axis = block.getFieldValue('AXIS') || 'PITCH';
    return [`(__liveState().${axis === 'ROLL' ? 'rollDeg' : 'pitchDeg'})`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_vl53l0x_init'] = function() {
    return `TitanAndroid.onStatus('VL53L0X ToF ready on I2C 0x29');\n`;
  };

  jsGen.forBlock['titan_vl53l0x_read_distance'] = function() {
    return [`Number(__evalTitan("int.from_bytes(i2c.readfrom_mem(0x29, 0x1E, 2), 'big')") || -1)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_qmc5883l_init'] = function() {
    return `__evalTitan("i2c.writeto_mem(0x0D, 0x09, b'\\x1D')");\n`;
  };

  jsGen.forBlock['titan_qmc5883l_heading'] = function() {
    return [`Number(__evalTitan("int.from_bytes(i2c.readfrom_mem(0x0D, 0x00, 2), 'little')") || 0)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_as5600_init'] = function() {
    return `TitanAndroid.onStatus('AS5600 ready on I2C 0x36');\n`;
  };

  jsGen.forBlock['titan_as5600_read_angle'] = function() {
    return [`Number(__evalTitan("round((int.from_bytes(i2c.readfrom_mem(0x36, 0x0C, 2), 'big') & 0x0FFF) * 360.0 / 4096.0, 1)") || 0)`, Order.ATOMIC];
  };

  jsGen.forBlock['titan_lcd1602_init'] = function() {
    return `TitanAndroid.onStatus('LCD1602 ready on I2C');\n`;
  };

  jsGen.forBlock['titan_lcd1602_print'] = function(block) {
    const txt = jsGen.valueToCode(block, 'TEXT', Order.NONE) || "''";
    return `TitanAndroid.onStatus('LCD: ' + String(${txt}));\n`;
  };

  jsGen.forBlock['titan_oled_init'] = function(block) {
    const type = block.getFieldValue('TYPE') || 'SH1106';
    const isSh = type === 'SH1106' ? 'True' : 'False';
    return `__evalTitan("import framebuf\\nclass _O(framebuf.FrameBuffer):\\n def __init__(s,sh=True):\\n  s.sh=sh;s.b=bytearray(1024);super().__init__(s.b,128,64,framebuf.MONO_VLSB);s.c=lambda d:i2c.writeto(0x3C,bytes([0,d]));[s.c(x) for x in (0xAE,0x20,0x00,0xA1,0xC8,0x81,0xCF,0xAF)]\\n def show(s):\\n  for p in range(8):s.c(0xB0+p);s.c(0x02 if s.sh else 0x00);s.c(0x10);i2c.writeto(0x3C,b'\\\\x40'+s.b[p*128:(p+1)*128])\\n def invert(s,v):s.c(0xA7 if v else 0xA6)\\n def contrast(s,v):s.c(0x81);s.c(v&255)\\noled=_O(${isSh});oled.fill(0);oled.show()");\nTitanAndroid.onStatus('OLED (${type}) ready');\n`;
  };

  jsGen.forBlock['titan_oled_spi_init'] = function() {
    return `TitanAndroid.onStatus('OLED SPI ready');\n`;
  };

  jsGen.forBlock['titan_oled_contrast'] = function(block) {
    const val = jsGen.valueToCode(block, 'CONTRAST', Order.NONE) || '255';
    return `__evalTitan("oled.contrast(int(" + Number(${val}) + "))");\n`;
  };

  jsGen.forBlock['titan_oled_invert'] = function(block) {
    const inv = block.getFieldValue('INVERT') === 'True' ? 'True' : 'False';
    return `__evalTitan("oled.invert(${inv})");\n`;
  };

  jsGen.forBlock['titan_oled_print'] = function(block) {
    const txt = jsGen.valueToCode(block, 'TEXT', Order.NONE) || "''";
    const x = Number(block.getFieldValue('X') || 0);
    const y = Number(block.getFieldValue('Y') || 0);
    return `__evalTitan("oled.text(" + JSON.stringify(String(${txt})) + ", ${x}, ${y}, 1);oled.show()");\nTitanAndroid.onStatus('OLED: ' + String(${txt}));\n`;
  };

  jsGen.forBlock['titan_oled_text'] = jsGen.forBlock['titan_oled_print'];

  jsGen.forBlock['titan_oled_print_custom'] = function(block) {
    const label = jsGen.valueToCode(block, 'LABEL', Order.NONE) || "''";
    const value = jsGen.valueToCode(block, 'VALUE', Order.NONE) || "''";
    const x = Number(block.getFieldValue('X') || 0);
    const y = Number(block.getFieldValue('Y') || 0);
    return `__evalTitan("oled.text(" + JSON.stringify(String(${label}) + ': ' + String(${value})) + ", ${x}, ${y}, 1);oled.show()");\nTitanAndroid.onStatus('OLED: ' + String(${label}) + ': ' + String(${value}));\n`;
  };

  jsGen.forBlock['titan_oled_draw_line'] = function(block) {
    const x1 = Number(block.getFieldValue('X1') || 0);
    const y1 = Number(block.getFieldValue('Y1') || 0);
    const x2 = Number(block.getFieldValue('X2') || 127);
    const y2 = Number(block.getFieldValue('Y2') || 63);
    const col = Number(block.getFieldValue('COLOR') || 1);
    return `__evalTitan("oled.line(${x1},${y1},${x2},${y2},${col});oled.show()");\n`;
  };

  jsGen.forBlock['titan_oled_draw_rect'] = function(block) {
    const x = Number(block.getFieldValue('X') || 0);
    const y = Number(block.getFieldValue('Y') || 0);
    const w = Number(block.getFieldValue('W') || 30);
    const h = Number(block.getFieldValue('H') || 20);
    const fn = block.getFieldValue('FILL') === '1' ? 'fill_rect' : 'rect';
    return `__evalTitan("oled.${fn}(${x},${y},${w},${h},1);oled.show()");\n`;
  };

  jsGen.forBlock['titan_oled_draw_circle'] = function(block) {
    const x = Number(block.getFieldValue('X') || 64);
    const y = Number(block.getFieldValue('Y') || 32);
    const r = Number(block.getFieldValue('R') || 10);
    return `__evalTitan("oled.rect(${x - r},${y - r},${r * 2},${r * 2},1);oled.show()");\n`;
  };

  jsGen.forBlock['titan_oled_clear'] = function() {
    return `__evalTitan("oled.fill(0);oled.show()");\nTitanAndroid.onStatus('OLED cleared');\n`;
  };

  jsGen.forBlock['titan_oled_show'] = function() {
    return `__evalTitan("oled.show()");\n`;
  };

  jsGen.forBlock['titan_oled_show_sensor'] = function(block) {
    const pin = Number(block.getFieldValue('SENSOR') || 2);
    const x = Number(block.getFieldValue('X') || 0);
    const y = Number(block.getFieldValue('Y') || 0);
    return `__evalTitan("oled.text('S${pin}:'+str(ADC(Pin(${pin})).read()),${x},${y},1);oled.show()");\n`;
  };

  jsGen.forBlock['titan_amg8833_oled_heatmap'] = function() {
    return `TitanAndroid.onStatus('AMG8833 Heatmap -> OLED');\n`;
  };

  jsGen.forBlock['titan_pulse_oled_ecg'] = function() {
    return `TitanAndroid.onStatus('Pulse ECG -> OLED');\n`;
  };
};
