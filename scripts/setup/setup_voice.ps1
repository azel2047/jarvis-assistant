# ============================================================================
# J.A.R.V.I.S Local Voice Runtime Setup (Windows 10/11 PowerShell)
# ============================================================================
$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$VoiceDir = Join-Path $RootDir "voice-engine"
$ModelDir = Join-Path $HOME ".jarvis\models"

New-Item -ItemType Directory -Force -Path $ModelDir | Out-Null

Write-Host "[J.A.R.V.I.S] Creating Python virtual environment in $VoiceDir\.venv ..."
python -m venv "$VoiceDir\.venv"
& "$VoiceDir\.venv\Scripts\pip.exe" install --upgrade pip
& "$VoiceDir\.venv\Scripts\pip.exe" install -r "$VoiceDir\requirements.txt"

Write-Host "[J.A.R.V.I.S] Voice sidecar ready. Place ggml-base.bin and Piper .onnx models in $ModelDir (see docs/MODEL_AND_VOICE_SETUP.md)."
