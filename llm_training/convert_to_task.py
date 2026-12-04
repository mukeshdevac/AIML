"""Convert merged Hugging Face model into MediaPipe .task bundle (INT8 q8)."""
import argparse
from pathlib import Path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model_dir", default="out_merged")
    parser.add_argument("--task_out", default="titan_qwen05b_q8.task")
    parser.add_argument("--quant", default="dynamic_int8", choices=["dynamic_int8", "weight_only_int4"])
    args = parser.parse_args()

    from ai_edge_torch.generative.examples.qwen import qwen25
    from ai_edge_torch.generative.utilities import converter
    from mediapipe.tasks.python.genai import converter as mp_converter

    here = Path(__file__).resolve().parent
    model_dir = here / args.model_dir
    tflite_path = here / "titan_model.tflite"

    pytorch_model = qwen25.build_0_5b_model(str(model_dir))
    converter.convert_to_tflite(
        pytorch_model,
        output_path=str(tflite_path.parent),
        output_name_prefix=tflite_path.stem,
        prefill_seq_len=384,
        kv_cache_max_len=512,
        quantize=args.quant,
    )

    cfg = mp_converter.ConversionConfig(
        input_ckpt=str(model_dir),
        ckpt_format="safetensors",
        model_type="QWEN_2_5",
        backend="cpu",
        output_dir=str(here),
        combine_file_only=False,
        vocab_model_file=str(model_dir / "tokenizer.json"),
        output_tflite_file=str(tflite_path),
        output_task_file=str(here / args.task_out),
    )
    mp_converter.convert_checkpoint(cfg)
    print(f"Created MediaPipe task bundle: {here / args.task_out}")


if __name__ == "__main__":
    main()
