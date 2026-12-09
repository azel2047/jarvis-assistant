"""
Local Piper neural TTS wrapper synthesizing WAV output from text.
"""

from __future__ import annotations
import os
import shutil
import subprocess


def synthesize_piper(
    text: str,
    output_wav: str,
    piper_binary: str = "piper",
    model_path: str = "",
    length_scale: float = 1.0,
) -> dict:
    resolved = shutil.which(piper_binary)
    if not resolved:
        return {"success": False, "error": f"Piper binary ('{piper_binary}') not installed on PATH"}
    if not model_path or not os.path.exists(model_path):
        return {"success": False, "error": f"Piper ONNX voice model not found at '{model_path}'"}

    cmd = [
        resolved,
        "--model",
        model_path,
        "--output_file",
        output_wav,
        "--length_scale",
        f"{max(0.4, min(2.0, length_scale)):.2f}",
    ]
    proc = subprocess.run(cmd, input=text, capture_output=True, text=True, timeout=30, check=False)
    if proc.returncode != 0 or not os.path.exists(output_wav):
        return {"success": False, "error": proc.stderr.strip() or "Piper synthesis failed"}
    return {"success": True, "wav_path": output_wav}
