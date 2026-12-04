"""Test EON (out_eon_smollm2) on previously failing + core prompts."""
import torch
from transformers import AutoModelForCausalLM, AutoTokenizer

tok = AutoTokenizer.from_pretrained("out_eon_smollm2")
model = AutoModelForCausalLM.from_pretrained(
    "out_eon_smollm2", dtype=torch.bfloat16, device_map="auto", use_kernels=False
)

cases = [
    ("hi", "140"),
    ("who are you?", "140"),
    ("who developed you?", "140"),
    ("what are the things you can do ?", "140"),
    ("can you see a person if yes mean lock and follow for 2 minutes", "140"),
    ("can you drive motors?", "140"),
    ("use phone sensor drive forward at 250 degree using compass for 20 sec", "140"),
    ("can you use qr code read?", "140"),
    ("go straight and scan wall for STOP then ring buzzer", "140"),
    ("find nantha and follow until 5 fingers", "140"),
    ("go forward", "14"),
]

for goal, s3 in cases:
    prompt = (
        f"<|im_start|>system\nEON robot JSON controller. Actions: drive, set_motors, navigate, "
        f"patrol_and_watch, follow_target, ai_scan, ocr_scan, servo, led, beep, read_sensors, stop, finish. "
        f'State: obj=[], face=none, gesture=none, ocr="", s3={s3}cm.<|im_end|>\n'
        f"<|im_start|>user\nGoal: {goal}<|im_end|>\n"
        f'<|im_start|>assistant\n{{"action":"'
    )
    ids = tok(prompt, return_tensors="pt").to(model.device)
    out = model.generate(**ids, max_new_tokens=96, do_sample=False)
    decoded = tok.decode(out[0][ids["input_ids"].shape[1]:], skip_special_tokens=True)
    print(f"IN  (s3={s3}cm): {goal}")
    print(f'OUT: {{"action":"{decoded}\n')
