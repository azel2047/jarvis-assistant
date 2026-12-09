#!/usr/bin/env bash
# ============================================================================
# J.A.R.V.I.S Local Voice Runtime Setup (macOS & Linux)
# Creates Python virtualenv for openWakeWord sidecar and prepares model directory.
# ============================================================================
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
VOICE_DIR="${ROOT_DIR}/voice-engine"
MODEL_DIR="${HOME}/.jarvis/models"

mkdir -p "${MODEL_DIR}"

echo "[J.A.R.V.I.S] Creating isolated Python virtual environment in ${VOICE_DIR}/.venv ..."
python3 -m venv "${VOICE_DIR}/.venv"
"${VOICE_DIR}/.venv/bin/pip" install --upgrade pip
"${VOICE_DIR}/.venv/bin/pip" install -r "${VOICE_DIR}/requirements.txt"

echo ""
echo "[J.A.R.V.I.S] Python openWakeWord sidecar environment installed."
echo "Next optional local model downloads (kept out of repository bundle to avoid huge binaries):"
echo "  1. whisper.cpp GGML model (English + Indonesian):"
echo "     curl -L https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin -o ${MODEL_DIR}/ggml-base.bin"
echo "  2. Piper Neural TTS ONNX voice:"
echo "     curl -L https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx -o ${MODEL_DIR}/en_US-lessac-medium.onnx"
echo "     curl -L https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx.json -o ${MODEL_DIR}/en_US-lessac-medium.onnx.json"
