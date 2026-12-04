"""Interactive PC test CLI for your fine-tuned Titan model (out_merged)."""
import re
import torch
from transformers import AutoModelForCausalLM, AutoTokenizer

print("Loading out_merged on GPU...")
tok = AutoTokenizer.from_pretrained("out_eon_smollm2")
model = AutoModelForCausalLM.from_pretrained(
    "out_eon_smollm2", dtype=torch.bfloat16, device_map="auto", use_kernels=False
)
print("Ready! Type a robot command (optional: prefix 's3=14 ' to test obstacle, or 'quit').\n")

while True:
    try:
        raw = input("You> ").strip()
    except (EOFError, KeyboardInterrupt):
        break
    if not raw or raw.lower() in {"quit", "exit", "q"}:
        break
    s3 = "140"
    m = re.match(r"^s3=(\d+)\s+(.*)$", raw, re.IGNORECASE)
    if m:
        s3, goal = m.group(1), m.group(2).strip()
    else:
        goal = raw
    prompt = (
        f"<|im_start|>system\nEON robot JSON controller. Actions: drive, set_motors, navigate, patrol_and_watch, follow_target, "
        f"ai_scan, ocr_scan, switch_vision, voice_control, send_repl, servo, led, beep, read_sensors, stop, finish. "
        f'State: obj=[], face=none, gesture=none, ocr="", s3={s3}cm.<|im_end|>\n'
        f"<|im_start|>user\nGoal: {goal}<|im_end|>\n"
        f'<|im_start|>assistant\n{{"action":"'
    )
    ids = tok(prompt, return_tensors="pt").to(model.device)
    out = model.generate(**ids, max_new_tokens=96, do_sample=False)
    decoded = tok.decode(out[0][ids["input_ids"].shape[1]:], skip_special_tokens=True)
    print("Model>", '{"action":"' + decoded, "\n")
