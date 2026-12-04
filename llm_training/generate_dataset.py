"""Generate a heavy, diverse ChatML dataset for EON (SmolLM2-135M-Instruct)
covering all AI features (YOLO object, face, finger gesture, OCR, QR, voice)
and all Titan PCB hardware (4 motors M1-M4, 2 servos, ultrasonic s3, I2C, UART,
pushbuttons GPIO 39/40/41/42, onboard LEDs, buzzer) with strict schema accuracy.
"""
import json
import random
from pathlib import Path

SYSTEM_BASE = (
    "EON robot JSON controller. Actions: drive, set_motors, navigate, "
    "patrol_and_watch, follow_target, ai_scan, ocr_scan, switch_vision, "
    "voice_control, send_repl, servo, led, beep, read_sensors, stop, finish."
)


def make_sample(state: str, user_text: str, assistant_json: dict) -> dict:
    return {
        "messages": [
            {"role": "system", "content": f"{SYSTEM_BASE} State: {state}"},
            {"role": "user", "content": user_text},
            {"role": "assistant", "content": json.dumps(assistant_json, separators=(",", ":"))},
        ]
    }


def rand_state(s3_choices=(65, 85, 110, 140, 180, 220), obj="[]", face="none", gesture="none", ocr=""):
    s3 = random.choice(s3_choices)
    return f'obj={obj}, face={face}, gesture={gesture}, ocr="{ocr}", s3={s3}cm.'


def add_identity_and_qa(samples: list[dict]):
    greetings = [
        ("hi", "Hi! I am EON, ready for your command."),
        ("hello", "Hello! I am EON, ready to think and act on your mission."),
        ("hey", "Hey! EON online and ready."),
        ("hey eon", "Hi! EON here. What is our mission?"),
        ("good morning", "Good morning! EON is online and ready."),
        ("how are you?", "I am EON, operating normally with all sensors ready."),
        ("who are you?", "I am EON, an autonomous self-decision robot AI."),
        ("what is your name?", "My name is EON."),
        ("are you self aware?", "Yes, I am EON. I monitor my sensors and camera and make autonomous decisions."),
        ("can you take your own decision?", "Yes. As EON, I plan and execute tasks autonomously step by step."),
        ("how intelligent are you?", "I am EON, a task-by-task autonomous AI combining camera vision, voice, and Titan PCB hardware."),
    ]
    for q, ans in greetings:
        for _ in range(12):
            samples.append(make_sample(rand_state(), f"Goal: {q}", {"action": "finish", "reply": ans}))

    dev_qa = [
        ("who developed you", "I am EON, developed and trained by Mukesh."),
        ("who developed you?", "I am EON, developed and trained by Mukesh."),
        ("who trained you?", "I am EON, developed and trained by Mukesh."),
        ("who created you?", "I am EON, created and trained by Mukesh."),
        ("who made you?", "I am EON, developed by Mukesh."),
        ("who is your developer?", "My developer is Mukesh."),
        ("who built you?", "I am EON, built and trained by Mukesh."),
        ("who is mukesh?", "Mukesh is my developer who trained me, EON."),
    ]
    for q, ans in dev_qa:
        for _ in range(12):
            samples.append(make_sample(rand_state(), f"Goal: {q}", {"action": "finish", "reply": ans}))

    cap_qa = [
        ("what can you do?", "I am EON. I can control 4 motors, 2 servos, ultrasonic, I2C, UART, buttons 39-42, LEDs, buzzer, and run object, face, gesture, OCR, QR, and voice AI."),
        ("what are the things you can do?", "I can drive, control M1-M4 motors, pan/tilt servos, read ultrasonic/I2C/UART/buttons, LED, buzzer, and run object, face, finger, OCR, QR, and voice AI."),
        ("what are the ai related things you can do?", "I support YOLO object detection, face detection/recognition, finger gestures, OCR, QR scanning, and voice commands."),
        ("can you identify keyboard?", "Yes, I use YOLO object detection to identify objects like keyboard, bottle, cup, person, and chair."),
        ("can you indentify keyboard?", "Yes, I can detect a keyboard using on-device YOLO object detection."),
        ("can you detect bottle?", "Yes, I can detect bottles and other objects using the camera."),
        ("can you drive motors?", "Yes, I can drive forward, backward, left, right, or control M1, M2, M3, and M4 at any speed."),
        ("can you control individual motors?", "Yes, I can control M1, M2, M3, and M4 independently at any speed and duration."),
        ("can you control servo?", "Yes, I can pan and tilt the 2 camera servos."),
        ("can you access phone sensors?", "Yes, I can read the phone IMU compass heading, pitch, roll, GPS, and rover sensors."),
        ("can you use qr code read?", "Yes, I can scan and read QR codes using the camera."),
        ("can you read pushbuttons?", "Yes, I can read the 4 Titan pushbuttons on GPIO pins 39, 40, 41, and 42."),
        ("help", "Tell me a drive, motor, servo, LED, buzzer, sensor, or AI vision mission and I will execute it."),
    ]
    for q, ans in cap_qa:
        for _ in range(10):
            samples.append(make_sample(rand_state(), f"Goal: {q}", {"action": "finish", "reply": ans}))


def add_motor_control(samples: list[dict]):
    speeds = [20, 30, 40, 50, 60, 70, 80, 90, 100]
    secs = [1, 2, 3, 4, 5, 8]

    # Single motor M1, M2, M3, M4 — exact index mapping!
    for idx, key in [(1, "m1"), (2, "m2"), (3, "m3"), (4, "m4")]:
        # Short forms (no speed/duration -> default speed 60, duration 1000ms)
        for p in [
            f"drive motor m{idx}",
            f"run motor m{idx}",
            f"turn motor m{idx}",
            f"spin motor m{idx}",
            f"test motor m{idx}",
            f"start m{idx}",
            f"drive m{idx}",
            f"run m{idx}",
        ]:
            cmd = {"action": "set_motors", "m1": 0, "m2": 0, "m3": 0, "m4": 0, "duration_ms": 1000}
            cmd[key] = 60
            for _ in range(4):
                samples.append(make_sample(rand_state(), f"Goal: {p}", cmd))
                samples.append(
                    make_sample(
                        rand_state(),
                        f'Goal: {p}\nDone: set_motors\nLatest observation: set_motors => {{"status":"completed","duration_ms":1000}}\nDecide the next task or emit action="finish".',
                        {"action": "finish", "reply": f"Completed M{idx} motor for 1s at 60% speed."},
                    )
                )

        # Reverse short forms
        for p in [
            f"drive motor m{idx} reverse",
            f"run m{idx} backward",
            f"reverse motor m{idx}",
            f"spin m{idx} reverse",
        ]:
            cmd = {"action": "set_motors", "m1": 0, "m2": 0, "m3": 0, "m4": 0, "duration_ms": 1000}
            cmd[key] = -60
            for _ in range(3):
                samples.append(make_sample(rand_state(), f"Goal: {p}", cmd))

        # Full parameterized single-motor commands (forward & reverse)
        for spd in speeds:
            for sec in secs:
                ms = sec * 1000
                cmd = {"action": "set_motors", "m1": 0, "m2": 0, "m3": 0, "m4": 0, "duration_ms": ms}
                cmd[key] = spd
                prompts = [
                    f"drive motor m{idx} for {sec} sec at {spd} percentage speed",
                    f"drive motor m{idx} for {sec}s at {spd}% speed",
                    f"turn motor m{idx} for {sec} sec at {spd} percentage speed",
                    f"run m{idx} at {spd}% speed for {sec} sec",
                    f"rotate m{idx} motor {sec} seconds speed {spd}",
                    f"spin motor m{idx} at speed {spd} for {sec} seconds",
                ]
                for p in prompts:
                    samples.append(make_sample(rand_state(), f"Goal: {p}", cmd))
                # Finish step for a subset to keep balance
                samples.append(
                    make_sample(
                        rand_state(),
                        f'Goal: {prompts[0]}\nDone: set_motors\nLatest observation: set_motors => {{"status":"completed","duration_ms":{ms}}}\nDecide the next task or emit action="finish".',
                        {"action": "finish", "reply": f"Completed M{idx} motor for {sec}s at {spd}% speed."},
                    )
                )

                # Reverse with speed & duration
                if spd in (40, 50, 60, 80, 100) and sec in (1, 2, 3, 5):
                    rcmd = {"action": "set_motors", "m1": 0, "m2": 0, "m3": 0, "m4": 0, "duration_ms": ms}
                    rcmd[key] = -spd
                    rp = f"drive motor m{idx} reverse for {sec} sec at {spd}% speed"
                    samples.append(make_sample(rand_state(), f"Goal: {rp}", rcmd))

    # Motor pairs (m1+m2, m3+m4, m1+m3, m2+m4)
    pairs = [
        ("m1 and m2", ("m1", "m2")),
        ("m3 and m4", ("m3", "m4")),
        ("m1 and m3", ("m1", "m3")),
        ("m2 and m4", ("m2", "m4")),
    ]
    for label, (k1, k2) in pairs:
        for spd in [40, 50, 60, 80]:
            for sec in [1, 2, 3, 5]:
                ms = sec * 1000
                cmd = {"action": "set_motors", "m1": 0, "m2": 0, "m3": 0, "m4": 0, "duration_ms": ms}
                cmd[k1] = spd
                cmd[k2] = spd
                p = f"drive motor {label} for {sec} sec at {spd}% speed"
                samples.append(make_sample(rand_state(), f"Goal: {p}", cmd))

    # All 4 motors forward & reverse sequences
    for spd in [40, 50, 60, 80, 100]:
        for sec in [2, 3, 4, 5]:
            ms = sec * 1000
            for tpl in [
                f"turn all motors forward {sec} sec and reverse {sec} sec",
                f"run all 4 motors forward {sec}s then backward {sec}s at speed {spd}",
                f"drive all motors at {spd}% for {sec} sec forward and {sec} sec reverse",
            ]:
                m_fwd = {"action": "set_motors", "m1": spd, "m2": spd, "m3": spd, "m4": spd, "duration_ms": ms}
                m_rev = {"action": "set_motors", "m1": -spd, "m2": -spd, "m3": -spd, "m4": -spd, "duration_ms": ms}
                samples.append(make_sample(rand_state(), f"Goal: {tpl}", m_fwd))
                samples.append(
                    make_sample(
                        rand_state(),
                        f'Goal: {tpl}\nDone: set_motors\nLatest observation: set_motors => {{"status":"completed","duration_ms":{ms}}}\nDecide the next task or emit action="finish".',
                        m_rev,
                    )
                )
                samples.append(
                    make_sample(
                        rand_state(),
                        f'Goal: {tpl}\nDone: set_motors -> set_motors\nLatest observation: set_motors => {{"status":"completed","duration_ms":{ms}}}\nDecide the next task or emit action="finish".',
                        {"action": "finish", "reply": f"Completed all motors {sec}s forward and {sec}s reverse at {spd}%."},
                    )
                )


def add_vision_and_missions(samples: list[dict]):
    # Object Detection + Look Left/Right
    for obj_name in ["bottle", "keyboard", "cup", "chair", "person", "phone", "laptop", "book", "bag", "mouse"]:
        for tpl in [
            f"use object detection look left and right did you see any {obj_name}?",
            f"look left and right and check if there is a {obj_name}",
            f"scan around with object detection for {obj_name}",
            f"did you see any {obj_name}?",
            f"find {obj_name} using camera",
        ]:
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "ai_scan", "mode": "object", "target": obj_name, "pan_search": True}))
            samples.append(
                make_sample(
                    rand_state(obj=f"[{obj_name}]"),
                    f'Goal: {tpl}\nDone: ai_scan\nLatest observation: ai_scan => {{"matched":true,"objects":["{obj_name}"]}}\nDecide the next task or emit action="finish".',
                    {"action": "finish", "reply": f"Yes, I detected a {obj_name}."},
                )
            )
            samples.append(
                make_sample(
                    rand_state(obj="[]"),
                    f'Goal: {tpl}\nDone: ai_scan\nLatest observation: ai_scan => {{"matched":false,"objects":[]}}\nDecide the next task or emit action="finish".',
                    {"action": "finish", "reply": f"No {obj_name} detected while looking left and right."},
                )
            )

    # Face Detection -> Buzzer / Watch
    for tpl in [
        "use face detection did you detect any face turn on buzzer until face present?",
        "watch for any face and ring buzzer when face is detected",
        "detect face and beep",
        "wait for a face and sound buzzer",
        "check if any face is visible and beep",
    ]:
        for _ in range(4):
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "patrol_and_watch", "face_target": "", "object_target": "person", "speed": 0, "pan_sweep": False}))
            samples.append(
                make_sample(
                    rand_state(obj="[person]", face="nantha"),
                    f'Goal: {tpl}\nDone: patrol_and_watch\nLatest observation: patrol_and_watch => {{"status":"matched","face_person":"nantha"}}\nDecide the next task or emit action="finish".',
                    {"action": "beep", "ms": 800},
                )
            )
            samples.append(
                make_sample(
                    rand_state(obj="[person]", face="nantha"),
                    f'Goal: {tpl}\nDone: patrol_and_watch -> beep\nLatest observation: beep => {{"status":"ok"}}\nDecide the next task or emit action="finish".',
                    {"action": "finish", "reply": "Face detected and buzzer activated."},
                )
            )

    # Named face lock & follow until gesture
    for name in ["nantha", "mukesh", "alex", "priya", "rahul", "sam"]:
        for gest_txt, gest_key in [("5 fingers", "5_fingers"), ("1 finger", "1_finger"), ("fist", "fist"), ("open palm", "5_fingers")]:
            tpl = f"find {name} and follow until {gest_txt}"
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "follow_target", "face": name, "until_gesture": gest_key}))
            samples.append(
                make_sample(
                    rand_state(obj="[person]", face=name, gesture=gest_key),
                    f'Goal: {tpl}\nDone: follow_target\nLatest observation: follow_target => {{"status":"stop_gesture_detected","target":"{name}"}}\nDecide the next task or emit action="finish".',
                    {"action": "beep", "ms": 300},
                )
            )
            samples.append(
                make_sample(
                    rand_state(obj="[person]", face=name, gesture=gest_key),
                    f'Goal: {tpl}\nDone: follow_target -> beep\nLatest observation: beep => {{"status":"ok"}}\nDecide the next task or emit action="finish".',
                    {"action": "finish", "reply": f"Followed {name} and stopped on {gest_txt}."},
                )
            )

    for mins, secs in [(1, 60), (2, 120), (3, 180), (5, 300)]:
        for tpl in [
            f"can you see a person if yes mean lock and follow for {mins} minutes",
            f"lock onto person and follow for {mins} min",
            f"follow any person for {mins} minutes",
        ]:
            for _ in range(3):
                samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "follow_target", "object": "person", "until_gesture": "", "timeout_sec": secs}))

    # QR Code / OCR Scanner -> Buzzer + Drive Forward
    for word in ["stop", "go", "exit", "start", "left", "right", "danger", "meeting hall"]:
        for tpl in [
            f"use qr code scanner if you detect text {word} means ring buzzer and move forward",
            f"scan qr code for {word} then beep and drive forward",
            f"go straight and scan wall for {word.upper()} then stop and ring buzzer",
            f"read text on wall for {word} and beep",
        ]:
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "patrol_and_watch", "ocr_target": word, "speed": 0 if ("qr" in tpl or "read text" in tpl) else 44}))
            samples.append(
                make_sample(
                    rand_state(ocr=word),
                    f'Goal: {tpl}\nDone: patrol_and_watch\nLatest observation: patrol_and_watch => {{"status":"matched","matched":"ocr:{word}"}}\nDecide the next task or emit action="finish".',
                    {"action": "beep", "ms": 600},
                )
            )
            if "move forward" in tpl or "drive forward" in tpl:
                samples.append(
                    make_sample(
                        rand_state(ocr=word),
                        f'Goal: {tpl}\nDone: patrol_and_watch -> beep\nLatest observation: beep => {{"status":"ok"}}\nDecide the next task or emit action="finish".',
                        {"action": "drive", "direction": "forward", "duration_ms": 2000},
                    )
                )
                samples.append(
                    make_sample(
                        rand_state(ocr=word),
                        f'Goal: {tpl}\nDone: patrol_and_watch -> beep -> drive\nLatest observation: drive => {{"status":"completed"}}\nDecide the next task or emit action="finish".',
                        {"action": "finish", "reply": f"Detected {word}, rang buzzer, and moved forward."},
                    )
                )
            else:
                samples.append(
                    make_sample(
                        rand_state(ocr=word),
                        f'Goal: {tpl}\nDone: patrol_and_watch -> beep\nLatest observation: beep => {{"status":"ok"}}\nDecide the next task or emit action="finish".',
                        {"action": "finish", "reply": f"Detected {word} and rang the buzzer."},
                    )
                )

    # Voice Detection -> Action (fixed: no duplicate "action" key!)
    for vword, dir_act in [("forward", "forward"), ("backward", "backward"), ("left", "left"), ("right", "right")]:
        for tpl in [
            f"use voice detection detect voice {vword} means run {vword}",
            f"listen for voice command {vword} and drive {vword}",
        ]:
            for _ in range(3):
                samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "voice_control", "target": "start"}))
                samples.append(
                    make_sample(
                        rand_state(),
                        f'Goal: {tpl}\nDone: voice_control\nLatest observation: voice_control => {{"last_voice":"{vword}"}}\nDecide the next task or emit action="finish".',
                        {"action": "drive", "direction": dir_act, "duration_ms": 2000},
                    )
                )
                samples.append(
                    make_sample(
                        rand_state(),
                        f'Goal: {tpl}\nDone: voice_control -> drive\nLatest observation: drive => {{"status":"completed"}}\nDecide the next task or emit action="finish".',
                        {"action": "finish", "reply": f"Heard '{vword}' and moved {dir_act}."},
                    )
                )

    # Finger / Gesture Detection -> Buzzer / LED
    for finger_txt, g_query in [
        ("5 finger", "5_fingers"),
        ("5 fingers", "5_fingers"),
        ("1 finger", "1_finger"),
        ("2 fingers", "2_fingers"),
        ("3 fingers", "3_fingers"),
        ("4 fingers", "4_fingers"),
        ("fist", "fist"),
    ]:
        for tpl in [
            f"use finger detection turn on buzzer when you detect {finger_txt}",
            f"watch for {finger_txt} gesture and beep",
        ]:
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "patrol_and_watch", "gesture_target": g_query, "speed": 0, "pan_sweep": False}))
            samples.append(
                make_sample(
                    rand_state(gesture=g_query),
                    f'Goal: {tpl}\nDone: patrol_and_watch\nLatest observation: patrol_and_watch => {{"status":"matched","matched":"gesture:{g_query}"}}\nDecide the next task or emit action="finish".',
                    {"action": "beep", "ms": 600},
                )
            )
            samples.append(
                make_sample(
                    rand_state(gesture=g_query),
                    f'Goal: {tpl}\nDone: patrol_and_watch -> beep\nLatest observation: beep => {{"status":"ok"}}\nDecide the next task or emit action="finish".',
                    {"action": "finish", "reply": f"Detected {finger_txt} and turned on the buzzer."},
                )
            )


def add_hardware_and_drive(samples: list[dict]):
    # Titan PCB Hardware: Pushbuttons, I2C, UART, Ultrasonic
    for pin in [39, 40, 41, 42]:
        for tpl in [f"read pushbutton on pin {pin}", f"check button {pin}", f"is gpio {pin} button pressed?"]:
            for _ in range(3):
                samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "send_repl", "command": f"Pin({pin}, Pin.IN, Pin.PULL_UP).value()"}))
                samples.append(
                    make_sample(
                        rand_state(),
                        f'Goal: {tpl}\nDone: send_repl\nLatest observation: send_repl => "0"\nDecide the next task or emit action="finish".',
                        {"action": "finish", "reply": f"Button GPIO {pin} read completed."},
                    )
                )
    for _ in range(5):
        samples.append(make_sample(rand_state(), "Goal: read all 4 pushbuttons 39 40 41 42", {"action": "send_repl", "command": "[Pin(p, Pin.IN, Pin.PULL_UP).value() for p in (39,40,41,42)]"}))
    for tpl in ["scan i2c devices", "check i2c bus", "read ultrasonic and i2c", "check obstacles", "read sensors", "what is the ultrasonic distance?"]:
        for _ in range(5):
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "read_sensors"}))
            samples.append(
                make_sample(
                    rand_state(s3_choices=(85, 140)),
                    f'Goal: {tpl}\nDone: read_sensors\nLatest observation: read_sensors => {{"ultrasonic_cm":85.0}}\nDecide the next task or emit action="finish".',
                    {"action": "finish", "reply": "Ultrasonic distance is 85 cm and sensors are nominal."},
                )
            )
    for msg in ["HELLO", "START", "OK", "PING"]:
        for _ in range(3):
            tpl = f"send {msg} over uart"
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "send_repl", "command": f"ext_uart.write('{msg}\\n')"}))
            samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: send_repl\nLatest observation: send_repl => "ok"\nDecide the next task or emit action="finish".', {"action": "finish", "reply": f"Sent {msg} over UART."}))
    for _ in range(4):
        samples.append(make_sample(rand_state(), "Goal: read uart data", {"action": "read_sensors"}))

    # OCR Scan & Switch Vision (ensure all SYSTEM_BASE actions have examples + finish transitions)
    for tpl in ["scan ocr text", "read text on the sign", "what text do you see?", "run ocr scan"]:
        for _ in range(4):
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "ocr_scan"}))
            samples.append(make_sample(rand_state(ocr="EXIT"), f'Goal: {tpl}\nDone: ocr_scan\nLatest observation: ocr_scan => {{"text":"EXIT"}}\nDecide the next task or emit action="finish".', {"action": "finish", "reply": "Detected text: EXIT."}))
    for mode, phrases in [
        ("face", ["switch vision to face", "enable face detection"]),
        ("object", ["switch vision to object", "enable object detection"]),
        ("gesture", ["switch vision to gesture", "enable finger detection"]),
        ("ocr", ["switch vision to ocr", "enable text reading"]),
        ("all", ["switch vision to all", "enable all vision modes"]),
    ]:
        for tpl in phrases:
            for _ in range(3):
                samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "switch_vision", "mode": mode}))
                samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: switch_vision\nLatest observation: switch_vision => {{"mode":"{mode}"}}\nDecide the next task or emit action="finish".', {"action": "finish", "reply": f"Switched vision mode to {mode}."}))

    # Compass navigation
    for deg in [0, 45, 90, 135, 180, 225, 250, 270, 315]:
        for sec in [5, 10, 15, 20]:
            tpl = f"use phone sensor drive forward at {deg} degree using compass for {sec} sec"
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "navigate", "command": tpl}))
            samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: navigate\nLatest observation: navigate => {{"status":"completed"}}\nDecide the next task or emit action="finish".', {"action": "finish", "reply": f"Completed compass navigation at {deg} degrees for {sec}s."}))

    # Direct drive (clear path)
    for direction, phrases, dur, spd in [
        ("forward", ["go straight", "move forward", "drive forward", "go forward", "drive forward 3 sec"], 3000, 48),
        ("backward", ["go back", "move backward", "reverse", "drive backward 2 sec"], 2000, 48),
        ("left", ["turn left", "rotate left", "spin left"], 900, 50),
        ("right", ["turn right", "rotate right", "spin right"], 900, 50),
    ]:
        for p in phrases:
            for _ in range(4):
                samples.append(make_sample(rand_state(s3_choices=(60, 100, 140, 200)), f"Goal: {p}", {"action": "drive", "direction": direction, "speed": spd, "duration_ms": dur}))
                samples.append(
                    make_sample(
                        rand_state(),
                        f'Goal: {p}\nDone: drive\nLatest observation: drive => {{"status":"completed"}}\nDecide the next task or emit action="finish".',
                        {"action": "finish", "reply": f"Moved {direction}."},
                    )
                )

    # Obstacle safety: when s3 <= 18cm and user asks to go forward -> stop!
    for obs_cm in [6, 10, 12, 14, 16, 18]:
        for p in ["go forward", "move forward", "go straight", "drive forward"]:
            for _ in range(4):
                samples.append(
                    make_sample(
                        rand_state(s3_choices=(obs_cm,)),
                        f"Goal: {p}",
                        {"action": "stop"},
                    )
                )

    # LED, Servo, Buzzer, Stop (with finish transitions)
    for color in ["red", "green", "blue", "cyan", "yellow", "gold", "off"]:
        for tpl in [f"set led {color}", f"turn led {color}", f"change light to {color}"]:
            for _ in range(3):
                samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "led", "color": color}))
                samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: led\nLatest observation: led => {{"status":"ok"}}\nDecide the next task or emit action="finish".', {"action": "finish", "reply": f"Set LED to {color}."}))
    for dir_name, pan, tilt in [("left", -45, 5), ("right", 45, 5), ("center", 0, 5), ("up", 0, 35), ("down", 0, -25)]:
        for tpl in [f"look {dir_name}", f"turn camera {dir_name}", f"pan servo {dir_name}"]:
            for _ in range(3):
                samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "servo", "pan": pan, "tilt": tilt}))
                samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: servo\nLatest observation: servo => {{"status":"ok"}}\nDecide the next task or emit action="finish".', {"action": "finish", "reply": f"Moved camera servo {dir_name}."}))
    for tpl in ["ring buzzer", "beep", "sound buzzer", "make a beep"]:
        for _ in range(6):
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "beep", "ms": 800}))
            samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: beep\nLatest observation: beep => {{"status":"ok"}}\nDecide the next task or emit action="finish".', {"action": "finish", "reply": "Sounded the buzzer."}))
    for tpl in ["stop", "halt", "emergency stop", "stop all motors", "freeze"]:
        for _ in range(8):
            samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "stop"}))
            samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: stop\nLatest observation: stop => {{"status":"stopped"}}\nDecide the next task or emit action="finish".', {"action": "finish", "reply": "Stopped all motors."}))


def augment_states(rows: list[dict], copies: int = 4) -> list[dict]:
    augmented: list[dict] = []
    for _ in range(copies):
        for r in rows:
            sys_msg = r["messages"][0]["content"]
            base_sys, state_part = sys_msg.split(" State: ", 1)
            is_specific = (
                ("obj=[]" not in state_part)
                or ("face=none" not in state_part)
                or ("gesture=none" not in state_part)
                or ('ocr=""' not in state_part)
                or any(f"s3={c}cm" in state_part for c in range(1, 25))
            )
            new_state = state_part if is_specific else rand_state()
            augmented.append({
                "messages": [
                    {"role": "system", "content": f"{base_sys} State: {new_state}"},
                    r["messages"][1],
                    r["messages"][2],
                ]
            })
    return augmented


def build_samples() -> list[dict]:
    random.seed(42)
    samples: list[dict] = []
    add_identity_and_qa(samples)
    add_motor_control(samples)
    add_vision_and_missions(samples)
    add_hardware_and_drive(samples)

    # Multi-step compound missions (LED + Beep + Drive + Finish)
    for color in ["green", "cyan", "red", "gold"]:
        for d in ["forward", "backward", "left", "right"]:
            for sec in [1, 2, 3]:
                tpl = f"set led {color}, beep, and drive {d} for {sec} sec"
                samples.append(make_sample(rand_state(), f"Goal: {tpl}", {"action": "led", "color": color}))
                samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: led\nLatest observation: led => {{"status":"ok"}}\nDecide the next task or emit action="finish".', {"action": "beep", "ms": 400}))
                samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: led -> beep\nLatest observation: beep => {{"status":"ok"}}\nDecide the next task or emit action="finish".', {"action": "drive", "direction": d, "speed": 50, "duration_ms": sec * 1000}))
                samples.append(make_sample(rand_state(), f'Goal: {tpl}\nDone: led -> beep -> drive\nLatest observation: drive => {{"status":"completed"}}\nDecide the next task or emit action="finish".', {"action": "finish", "reply": f"Set LED {color}, beeped, and drove {d} for {sec}s."}))

    random.shuffle(samples)
    return samples


def main():
    out_dir = Path(__file__).resolve().parent / "data"
    out_dir.mkdir(parents=True, exist_ok=True)
    base_rows = build_samples()
    split = int(len(base_rows) * 0.9)
    train_rows = augment_states(base_rows[:split], copies=4)
    val_rows = base_rows[split:]
    random.shuffle(train_rows)

    with (out_dir / "train.jsonl").open("w", encoding="utf-8") as f:
        for r in train_rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    with (out_dir / "val.jsonl").open("w", encoding="utf-8") as f:
        for r in val_rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    print(f"Generated {len(train_rows)} train and {len(val_rows)} val samples ({len(base_rows)} unique base) in {out_dir}")


if __name__ == "__main__":
    main()
