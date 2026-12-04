import torch
from transformers import AutoModelForCausalLM, AutoTokenizer

tok = AutoTokenizer.from_pretrained("out_merged")
m = AutoModelForCausalLM.from_pretrained(
    "out_merged", dtype=torch.bfloat16, device_map="auto", use_kernels=False
)

cases = [
    ("Goal: go straight and scan wall for STOP then ring buzzer", 'obj=[], face=none, gesture=none, ocr="", s3=140cm.'),
    ("Goal: find nantha and follow until 5 fingers", 'obj=[], face=none, gesture=none, ocr="", s3=140cm.'),
    ("Goal: go forward", 'obj=[], face=none, gesture=none, ocr="", s3=14cm.'),
    ("Goal: go straight and scan wall for STOP then ring buzzer\nDone: patrol_and_watch\nLatest observation: patrol_and_watch => {\"status\":\"matched\",\"matched\":\"ocr:STOP\"}\nDecide the next task or emit action=\"finish\".", 'obj=[], face=none, gesture=none, ocr="STOP", s3=95cm.'),
]

for q, st in cases:
    prompt = (
        f"<|im_start|>system\nRobot JSON controller. Actions: drive, patrol_and_watch, follow_target, "
        f"ai_scan, ocr_scan, servo, led, beep, read_sensors, stop, finish. State: {st}<|im_end|>\n"
        f"<|im_start|>user\n{q}<|im_end|>\n"
        f'<|im_start|>assistant\n{{"action":"'
    )
    ids = tok(prompt, return_tensors="pt").to(m.device)
    out = m.generate(**ids, max_new_tokens=64, do_sample=False)
    decoded = tok.decode(out[0][ids["input_ids"].shape[1]:], skip_special_tokens=True)
    print("IN :", q.splitlines()[0], "|", st)
    print("OUT:", '{"action":"' + decoded)
    print()
