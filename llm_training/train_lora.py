"""Intensive LoRA fine-tuning for EON (SmolLM2-135M-Instruct on RTX 4060 8GB)."""
import argparse
from pathlib import Path
import torch
from datasets import load_dataset
from peft import LoraConfig
from transformers import AutoModelForCausalLM, AutoTokenizer
from trl import SFTConfig, SFTTrainer


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", default="HuggingFaceTB/SmolLM2-135M-Instruct", help="Base ChatML HF model")
    parser.add_argument("--epochs", type=int, default=8)
    parser.add_argument("--batch_size", type=int, default=32)
    parser.add_argument("--grad_accum", type=int, default=1)
    parser.add_argument("--lora_r", type=int, default=64)
    parser.add_argument("--lora_alpha", type=int, default=128)
    parser.add_argument("--out_dir", default="out_eon_smollm2")
    parser.add_argument("--resume", default="", help="Optional checkpoint path to resume from")
    args = parser.parse_args()

    here = Path(__file__).resolve().parent
    ds = load_dataset(
        "json",
        data_files={
            "train": str(here / "data" / "train.jsonl"),
            "validation": str(here / "data" / "val.jsonl"),
        },
    )

    tokenizer = AutoTokenizer.from_pretrained(args.model, use_fast=True)
    if tokenizer.pad_token is None:
        tokenizer.pad_token = tokenizer.eos_token

    model = AutoModelForCausalLM.from_pretrained(
        args.model,
        dtype=torch.bfloat16 if torch.cuda.is_available() else torch.float32,
        device_map="auto",
        use_kernels=False,
    )

    lora_cfg = LoraConfig(
        r=args.lora_r,
        lora_alpha=args.lora_alpha,
        lora_dropout=0.05,
        bias="none",
        task_type="CAUSAL_LM",
        target_modules=["q_proj", "k_proj", "v_proj", "o_proj", "gate_proj", "up_proj", "down_proj"],
    )

    sft_cfg = SFTConfig(
        output_dir=str(here / "checkpoints_eon"),
        num_train_epochs=args.epochs,
        per_device_train_batch_size=args.batch_size,
        gradient_accumulation_steps=args.grad_accum,
        learning_rate=2e-4,
        warmup_steps=50,
        lr_scheduler_type="cosine",
        logging_steps=25,
        eval_strategy="epoch",
        save_strategy="epoch",
        load_best_model_at_end=True,
        metric_for_best_model="eval_loss",
        save_total_limit=2,
        bf16=torch.cuda.is_available(),
        max_length=320,
        dataloader_num_workers=4,
        report_to="none",
    )

    trainer = SFTTrainer(
        model=model,
        args=sft_cfg,
        train_dataset=ds["train"],
        eval_dataset=ds["validation"],
        processing_class=tokenizer,
        peft_config=lora_cfg,
    )
    trainer.train(resume_from_checkpoint=args.resume or None)

    merged = trainer.model.merge_and_unload()
    out_path = here / args.out_dir
    out_path.mkdir(parents=True, exist_ok=True)
    merged.save_pretrained(out_path, safe_serialization=True)
    tokenizer.save_pretrained(out_path)
    print(f"Saved merged EON model to {out_path}")


if __name__ == "__main__":
    main()
