"""Bundle quantized TFLite + HF tokenizer into a validated MediaPipe .task file."""
import argparse
import json
import shutil
from pathlib import Path
from mediapipe.tasks.python.genai import bundler
from mediapipe.tasks.python.genai.converter import llm_converter


def prepare_tokenizer_dir(model_dir: Path, tmp_tok_dir: Path) -> Path:
    tmp_tok_dir.mkdir(parents=True, exist_ok=True)
    tok_json_path = tmp_tok_dir / "tokenizer.json"
    tok_cfg_path = tmp_tok_dir / "tokenizer_config.json"

    tok_data = json.loads((model_dir / "tokenizer.json").read_text(encoding="utf-8"))
    added = tok_data.get("added_tokens", [])
    if not any(t.get("content") == "<unk>" for t in added):
        next_id = max(
            [len(tok_data.get("model", {}).get("vocab", {}))]
            + [t.get("id", -1) + 1 for t in added]
        )
        added.append({
            "id": next_id,
            "content": "<unk>",
            "single_word": False,
            "lstrip": False,
            "rstrip": False,
            "normalized": False,
            "special": True,
        })
        tok_data["added_tokens"] = added
    tok_json_path.write_text(json.dumps(tok_data, ensure_ascii=False), encoding="utf-8")

    cfg_data = json.loads((model_dir / "tokenizer_config.json").read_text(encoding="utf-8"))
    cfg_data["bos_token"] = cfg_data.get("bos_token") or "<|endoftext|>"
    cfg_data["unk_token"] = "<unk>"
    tok_cfg_path.write_text(json.dumps(cfg_data, indent=2, ensure_ascii=False), encoding="utf-8")

    for extra in ("vocab.json", "merges.txt"):
        src = model_dir / extra
        if src.exists():
            shutil.copy2(src, tmp_tok_dir / extra)
    return tmp_tok_dir


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model_dir", default="out_eon_smollm2")
    parser.add_argument("--tflite_dir", default="tflite_eon")
    parser.add_argument("--tflite_name", default="eon_smollm2_135m_q8_ekv1024.tflite")
    parser.add_argument("--task_out", default="eon_smollm2_135m_q8.task")
    parser.add_argument("--skip_vocab_convert", action="store_true")
    args = parser.parse_args()

    here = Path(__file__).resolve().parent
    model_dir = here / args.model_dir
    tflite_dir = here / args.tflite_dir
    tflite_file = tflite_dir / args.tflite_name
    task_file = here / args.task_out

    spm_model = tflite_dir / "spm.model"
    if not args.skip_vocab_convert or not spm_model.exists():
        tok_dir = prepare_tokenizer_dir(model_dir, tflite_dir / "tok_tmp")
        spm_model = Path(llm_converter.convert_bpe_vocab(str(tok_dir), str(tflite_dir)))
        print(f"Converted HF tokenizer to SentencePiece: {spm_model}")

    cfg = bundler.BundleConfig(
        tflite_model=str(tflite_file),
        tokenizer_model=str(spm_model),
        start_token="<|im_start|>",
        stop_tokens=["<|im_end|>", "<|endoftext|>"],
        output_filename=str(task_file),
        enable_bytes_to_unicode_mapping=True,
    )
    bundler.create_bundle(cfg)
    print(f"Created validated MediaPipe .task bundle: {task_file} ({task_file.stat().st_size / (1024*1024):.1f} MB)")


if __name__ == "__main__":
    main()
