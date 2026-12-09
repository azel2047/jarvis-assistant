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
    lang_arg = language if language in ("en", "id", "auto") else "auto"

    if resolved_bin and model_path and os.path.exists(model_path):
        cmd = [resolved_bin, "-m", model_path, "-f", wav_path, "-l", lang_arg, "-nt", "-np"]
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=45, check=False)
        if proc.returncode == 0:
            return {"success": True, "text": proc.stdout.strip(), "language": lang_arg, "rms": rms, "note": "whisper.cpp"}
        return {"success": False, "text": "", "error": proc.stderr.strip() or f"Exit {proc.returncode}"}

    # Fallback 1: local faster-whisper (offline, no Xcode/C++ build needed)
    try:
        from faster_whisper import WhisperModel  # type: ignore
        model = WhisperModel("base", device="cpu", compute_type="int8")
        segments, info = model.transcribe(wav_path, language=None if lang_arg == "auto" else lang_arg)
        text = " ".join(seg.text.strip() for seg in segments).strip()
        return {"success": True, "text": text, "language": getattr(info, "language", lang_arg), "rms": rms, "note": "faster-whisper"}
    except ImportError:
        pass
    except Exception as exc:
        return {"success": False, "text": "", "error": f"faster-whisper error: {exc}"}

    # Fallback 2: Python SpeechRecognition (pure Python, fast install via `pip3 install SpeechRecognition`)
    try:
        import speech_recognition as sr  # type: ignore
        rec = sr.Recognizer()
        with sr.AudioFile(wav_path) as source:
            audio = rec.record(source)
        sr_lang = "id-ID" if lang_arg == "id" else ("en-US" if lang_arg == "en" else "id-ID")
        text = rec.recognize_google(audio, language=sr_lang)
        return {"success": True, "text": text.strip(), "language": sr_lang, "rms": rms, "note": "SpeechRecognition"}
    except ImportError:
        pass
    except Exception as exc:
        return {"success": False, "text": "", "error": f"SpeechRecognition error: {exc}"}

    return {
        "success": False,
        "text": "",
        "error": (
            f"No STT engine installed (whisper.cpp '{whisper_binary}' not on PATH). "
            "Quick fix: run 'pip3 install SpeechRecognition' (or 'pip3 install faster-whisper' for offline STT)."
        ),
    }
