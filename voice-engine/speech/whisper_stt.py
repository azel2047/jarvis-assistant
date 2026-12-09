"""
Local whisper.cpp speech-to-text adapter supporting Indonesian ('id'), English ('en'), and 'auto' language detection.
"""

from __future__ import annotations
import os
import shutil
import subprocess
import wave
import math
import struct


def compute_wav_rms(wav_path: str) -> float:
    try:
        with wave.open(wav_path, "rb") as wf:
            frames = wf.readframes(wf.getnframes())
            if not frames or wf.getsampwidth() != 2:
                return 0.05
            count = len(frames) // 2
            shorts = struct.unpack(f"<{count}h", frames[: count * 2])
            sum_sq = sum(s * s for s in shorts)
            return math.sqrt(sum_sq / max(1, count)) / 32768.0
    except Exception:
        return 0.05


def transcribe_with_whisper_cpp(
    wav_path: str,
    whisper_binary: str = "whisper-cli",
    model_path: str = "",
    language: str = "auto",
    noise_floor_rms: float = 0.004,
) -> dict:
    if not os.path.exists(wav_path):
        return {"success": False, "text": "", "error": f"Audio file missing: {wav_path}"}

    rms = compute_wav_rms(wav_path)
    if rms < noise_floor_rms:
        return {"success": True, "text": "", "rms": rms, "note": "Below noise threshold (silence)"}

    resolved_bin = shutil.which(whisper_binary) or shutil.which("whisper-cpp") or shutil.which("main")
    if not resolved_bin:
        return {
            "success": False,
            "text": "",
            "error": f"whisper.cpp binary ('{whisper_binary}') not found on PATH",
        }

    if not model_path or not os.path.exists(model_path):
        return {
            "success": False,
            "text": "",
            "error": f"whisper.cpp GGML model not found at '{model_path}'",
        }

    lang_arg = language if language in ("en", "id", "auto") else "auto"
    cmd = [resolved_bin, "-m", model_path, "-f", wav_path, "-l", lang_arg, "-nt", "-np"]
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=45, check=False)
    if proc.returncode != 0:
        return {"success": False, "text": "", "error": proc.stderr.strip() or f"Exit {proc.returncode}"}

    return {"success": True, "text": proc.stdout.strip(), "language": lang_arg, "rms": rms}
