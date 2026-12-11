#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK="$ROOT/build/ultron-pockettts-export"
OUT="$WORK/onnx"
PACK_DIR="$ROOT/build/model-packs"
VENV="$WORK/.venv"
PIN="a018128eac468b0387f4f2fb39bad89b84ba5af3"
UPSTREAM="https://raw.githubusercontent.com/The-unknown-Shadowman/PocketTTS-Android-Engine/${PIN}"
HF="https://huggingface.co/wite-tech/pocket-tts-turkish/resolve/main"
command -v uv >/dev/null || { echo "uv is required"; exit 1; }
command -v ffmpeg >/dev/null || { echo "ffmpeg is required"; exit 1; }
mkdir -p "$WORK" "$OUT" "$PACK_DIR"
if [ ! -x "$VENV/bin/python" ]; then uv venv "$VENV" --python 3.12; fi
uv pip install --python "$VENV/bin/python" --index-url https://download.pytorch.org/whl/cpu torch
uv pip install --python "$VENV/bin/python" pocket-tts==3.3.0 beartype onnx==1.17.0 onnxruntime==1.20.0 sentencepiece huggingface-hub pyyaml
curl --fail --location --retry 4 --retry-all-errors "$UPSTREAM/vendor/PocketTTS.cpp/export_onnx.py" -o "$WORK/export_onnx.py"
# Adapt the pinned Android exporter to Pocket TTS 3.3's public module layout/API.
# v3.1 moved text conditioning out of conditioners.base and changed prepare() to return tokens directly.
sed -i \
  -e '/from pocket_tts\\.conditioners\\.base import TokenizedText/d' \
  -e 's/DEFAULT_LSD_DECODE_STEPS/DEFAULT_SAMPLER_DECODE_STEPS/g' \
  -e 's/prepared\\.tokens/prepared/g' \
  -e 's/TokenizedText(tokens)/tokens/g' \
  "$WORK/export_onnx.py"
curl --fail --location --retry 4 --retry-all-errors "$UPSTREAM/scripts/build_model_pack.py" -o "$WORK/build_model_pack.py"
curl --fail --location --retry 4 --retry-all-errors "$HF/config.yaml" -o "$WORK/config.yaml"
curl --fail --location --retry 4 --retry-all-errors "$HF/voices/male_1.wav" -o "$WORK/male_1.wav"
sed -i 's|tokenizer_path: hf://wite-tech/pocket-tts-turkish/tokenizer.model$|tokenizer_path: hf://wite-tech/pocket-tts-turkish/tokenizer.model@main|' "$WORK/config.yaml"
"$VENV/bin/python" "$WORK/export_onnx.py" --config "$WORK/config.yaml" --output-dir "$OUT" --no-quantize
"$VENV/bin/python" "$WORK/build_model_pack.py" \
  --models-dir "$OUT" \
  --output "$PACK_DIR/ultron-pockettts-tr-fp32.zip" \
  --id ultron-turkish-fp32 \
  --name "ULTRON Turkish male_1 FP32" \
  --language tr-TR \
  --precision fp32 \
  --temperature 0.3 \
  --lsd-steps 1 \
  --threads 4 \
  --license-file "$ROOT/licenses/pocket-tts-turkish-CC-BY-4.0.txt" \
  --voice-attribution-file "$ROOT/licenses/pocket-tts-turkish-voice-attribution.md" \
  --source-url "https://huggingface.co/wite-tech/pocket-tts-turkish" \
  --voice "male_1=ULTRON male_1=$WORK/male_1.wav"
echo "Created $PACK_DIR/ultron-pockettts-tr-fp32.zip"
echo "Pocket TTS Turkish male_1 export completed."
