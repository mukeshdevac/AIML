#!/usr/bin/env bash
set -euo pipefail

VENV_DIR="$HOME/titan_llm_env"
python3 -m venv "$VENV_DIR"
source "$VENV_DIR/bin/activate"

pip install --upgrade pip
pip install torch --index-url https://download.pytorch.org/whl/cu124
pip install transformers datasets accelerate peft trl bitsandbytes

echo "Environment ready at $VENV_DIR"
echo "Next:"
echo "  1) python3 generate_dataset.py"
echo "  2) python3 train_lora.py --model Qwen/Qwen2.5-0.5B-Instruct --epochs 3"
