#!/usr/bin/env python3
"""
J.A.R.V.I.S Local Voice Sidecar Daemon (JSON-RPC over stdin/stdout).
Bridges openWakeWord, whisper.cpp, and Piper TTS cleanly with the Java 21 desktop application.
"""

from __future__ import annotations
import base64
import json
import os
import sys
import threading

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, SCRIPT_DIR)

from wakeword.detector import OpenWakeWordRunner  # noqa: E402
from speech.whisper_stt import transcribe_with_whisper_cpp  # noqa: E402
from tts.piper_tts import synthesize_piper  # noqa: E402
from tts.gemini_live_tts import GeminiLiveTTSBridge  # noqa: E402
from speech.gemini_stt import transcribe_with_gemini  # noqa: E402
from concurrent.futures import ThreadPoolExecutor  # noqa: E402

_stt_pool = ThreadPoolExecutor(max_workers=2, thread_name_prefix="jarvis-gemini-stt")


_emit_lock = threading.Lock()


def emit(payload: dict) -> None:
    line = json.dumps(payload) + "\n"
    with _emit_lock:
        sys.stdout.write(line)
        sys.stdout.flush()


def main() -> None:
    detector = OpenWakeWordRunner()
    gemini_tts = GeminiLiveTTSBridge()
    wake_thread: threading.Thread | None = None

    for raw_line in sys.stdin:
        line = raw_line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
        except json.JSONDecodeError as exc:
            emit({"id": None, "ok": False, "error": f"Invalid JSON: {exc}"})
            continue

        req_id = req.get("id")
        action = req.get("action", "")

        if action == "health":
            oww_ok, oww_msg = detector.is_available()
            gem_ok, gem_msg = gemini_tts.is_available()
            emit({
                "id": req_id,
                "ok": True,
                "openWakeWord": oww_ok,
                "message": oww_msg,
                "geminiLive": gem_ok,
                "geminiLiveMessage": gem_msg,
            })

        elif action == "score_frame":
            try:
                pcm = base64.b64decode(req.get("pcm_base64", ""))
                detector.threshold = float(req.get("threshold", 0.65))
                score = detector.score_pcm16_frame(pcm)
                emit({"id": req_id, "ok": True, "score": score, "detected": score >= detector.threshold})
            except Exception as exc:
                emit({"id": req_id, "ok": False, "error": str(exc)})

        elif action == "start_wakeword_stream":
            detector.threshold = float(req.get("threshold", 0.65))
            detector.device_name = req.get("device")
            oww_ok, oww_msg = detector.is_available()
            if not oww_ok:
                emit({"id": req_id, "ok": False, "error": oww_msg})
                continue
            if wake_thread is None or not wake_thread.is_alive():
                wake_thread = threading.Thread(
                    target=detector.listen_loop,
                    args=(lambda score: emit({"event": "WAKE_WORD_DETECTED", "score": score}),),
                    daemon=True,
                )
                wake_thread.start()
            emit({"id": req_id, "ok": True, "status": "listening"})

        elif action == "stop_wakeword_stream":
            detector.stop()
            emit({"id": req_id, "ok": True, "status": "stopped"})

        elif action == "transcribe":
            result = transcribe_with_whisper_cpp(
                wav_path=req.get("wav_path", ""),
                whisper_binary=req.get("whisper_binary", "whisper-cli"),
                model_path=req.get("model_path", ""),
                language=req.get("language", "auto"),
            )
            emit({"id": req_id, "ok": result.get("success", False), **result})

        elif action == "piper_tts":
            speed = float(req.get("speed", 1.0))
            length_scale = 1.0 / max(0.5, speed)
            result = synthesize_piper(
                text=req.get("text", ""),
                output_wav=req.get("output_wav", ""),
                piper_binary=req.get("piper_binary", "piper"),
                model_path=req.get("model_path", ""),
                length_scale=length_scale,
            )
            emit({"id": req_id, "ok": result.get("success", False), **result})

        elif action == "gemini_transcribe":
            def _run_gemini_stt(rid=req_id, r=req) -> None:
                result = transcribe_with_gemini(
                    wav_path=r.get("wav_path", ""),
                    model=r.get("model", ""),
                    language=r.get("language", "id"),
                    timeout_seconds=float(r.get("timeout_seconds", 12.0)),
                    hint_terms=str(r.get("hint_terms", "")),
                )
                emit({"id": rid, "ok": result.get("success", False), **result})

            _stt_pool.submit(_run_gemini_stt)

        elif action == "gemini_tts_speak":
            def _on_gemini_done(res: dict, rid=req_id) -> None:
                emit({"id": rid, "ok": res.get("success", False), **res})

            gemini_tts.speak_async(
                text=req.get("text", ""),
                model=req.get("model", ""),
                voice=req.get("voice", ""),
                system_instruction=req.get("system_instruction", ""),
                volume=float(req.get("volume", 0.85)),
                timeout_seconds=float(req.get("timeout_seconds", 20.0)),
                api_key=req.get("api_key"),
                on_done=_on_gemini_done,
            )

        elif action == "gemini_tts_stop":
            gemini_tts.stop()
            emit({"id": req_id, "ok": True, "status": "stopped"})

        elif action == "shutdown":
            detector.stop()
            gemini_tts.shutdown()
            emit({"id": req_id, "ok": True, "status": "bye"})
            break

        else:
            emit({"id": req_id, "ok": False, "error": f"Unknown action: {action}"})


if __name__ == "__main__":
    main()
