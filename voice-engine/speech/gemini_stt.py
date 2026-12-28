"""
Gemini audio transcription (cloud STT) for the J.A.R.V.I.S voice sidecar.

Used only for near-field speech segments that already passed the local VAD / RMS gate.
Local whisper.cpp remains the always-on first-stage filter and offline fallback.
"""

from __future__ import annotations

import math
import os
import struct
import wave
from pathlib import Path

try:
    from google import genai
    from google.genai import types
except Exception:
    genai = None
    types = None

DEFAULT_STT_MODEL = "gemini-3.5-flash-lite"
EMPTY_MARKER = "<EMPTY>"
SPEECH_FRAME_RMS = 0.02
MIN_SPEECH_FRAMES = 4

# No example commands here on purpose: a command-shaped example in the prompt gets
# "transcribed" out of silence/noise (observed: silent WAV -> "Putar lagu Indonesia").
STT_PROMPT = (
    "Transkripsikan ucapan manusia pada audio ini PERSIS apa adanya, dalam Bahasa Indonesia "
    "(boleh bercampur Inggris).\n"
    "Aturan ketat:\n"
    "- Keluarkan HANYA kata-kata yang benar-benar terdengar. Jangan menjawab, menerjemahkan, merapikan, "
    "melengkapi, atau menambah kata. Tanpa markdown dan tanpa tanda kutip pembungkus.\n"
    "- Nama orang/kontak: tulis sesuai bunyi yang terdengar.\n"
    "- Istilah teknis yang mungkin disebut (hanya sebagai ejaan, bukan isi): Jarvis, WhatsApp, Google Chrome, "
    "Spotify, Safari, VS Code, Terminal, HTML, CSS, JavaScript, API, REST, SQL, MySQL, PostgreSQL, HTTP, HTTPS, "
    "JSON, Docker, Laravel, Git, GitHub, Python, Java.\n"
    f"- Jika audio berisi noise, musik, hening, atau tidak ada ucapan manusia yang jelas, atau Anda ragu, "
    f"balas persis {EMPTY_MARKER}. Jangan pernah mengarang kalimat."
)


def is_available(api_key: str | None = None) -> tuple[bool, str]:
    if genai is None or types is None:
        return False, "google-genai package is not installed"
    if not (api_key or os.getenv("GEMINI_API_KEY", "")).strip():
        return False, "GEMINI_API_KEY is not configured"
    return True, "ready"


def has_speech_energy(wav_path: str) -> bool:
    """Cheap local gate: require several 50 ms frames of real voice energy before spending a cloud call."""
    try:
        with wave.open(wav_path, "rb") as wf:
            if wf.getsampwidth() != 2 or wf.getnchannels() != 1:
                return True
            frame_len = max(1, int(wf.getframerate() * 0.05))
            voiced = 0
            while True:
                raw = wf.readframes(frame_len)
                if not raw:
                    break
                count = len(raw) // 2
                if count == 0:
                    continue
                shorts = struct.unpack(f"<{count}h", raw[: count * 2])
                rms = math.sqrt(sum(s * s for s in shorts) / count) / 32768.0
                if rms >= SPEECH_FRAME_RMS:
                    voiced += 1
                    if voiced >= MIN_SPEECH_FRAMES:
                        return True
            return False
    except Exception:
        return True


def transcribe_with_gemini(
    wav_path: str,
    api_key: str | None = None,
    model: str = DEFAULT_STT_MODEL,
    language: str = "id",
    timeout_seconds: float = 12.0,
    hint_terms: str = "",
) -> dict:
    ok, reason = is_available(api_key)
    if not ok:
        return {"success": False, "text": "", "error": reason}
    path = Path(wav_path)
    if not path.exists():
        return {"success": False, "text": "", "error": f"Audio file missing: {wav_path}"}
    if not has_speech_energy(wav_path):
        return {"success": True, "text": "", "note": "below speech energy gate (no cloud call)"}

    key = (api_key or os.getenv("GEMINI_API_KEY", "")).strip()
    lang_hint = {"id": "Bahasa Indonesia", "en": "English"}.get(language, "Bahasa Indonesia atau English")
    extra = f"\nNama kontak yang mungkin disebut (hanya untuk ejaan): {hint_terms.strip()}." if hint_terms.strip() else ""
    try:
        client = genai.Client(
            api_key=key,
            http_options=types.HttpOptions(timeout=int(max(3.0, timeout_seconds) * 1000)),
        )
        response = client.models.generate_content(
            model=(model or DEFAULT_STT_MODEL).strip(),
            contents=[
                types.Part.from_bytes(data=path.read_bytes(), mime_type="audio/wav"),
                f"{STT_PROMPT}{extra}\nBahasa dominan: {lang_hint}.",
            ],
            config=types.GenerateContentConfig(temperature=0.0),
        )
        text = (response.text or "").strip().strip('"').strip()
        if EMPTY_MARKER in text.upper():
            text = ""
        return {"success": True, "text": text, "note": "gemini-stt", "model": model}
    except Exception as exc:
        return {"success": False, "text": "", "error": f"gemini-stt error: {str(exc)[:200]}"}


if __name__ == "__main__":
    import json
    import sys

    from dotenv import load_dotenv

    load_dotenv(".env")
    print(json.dumps(transcribe_with_gemini(sys.argv[1], hint_terms=" ".join(sys.argv[2:])), ensure_ascii=False))
