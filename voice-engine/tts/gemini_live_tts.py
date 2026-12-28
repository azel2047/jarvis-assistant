"""
Gemini Live / Native Audio TTS bridge for J.A.R.V.I.S voice sidecar.

Runs a dedicated background asyncio event loop so the synchronous stdin JSON-RPC
daemon stays non-blocking and can process instant barge-in / stop commands.
Includes a local PCM disk cache for short acknowledgements (e.g. "Ya?") so two-step
wake responses play in <50ms without waiting for a WebSocket round-trip.
"""

from __future__ import annotations

import asyncio
import hashlib
import os
from pathlib import Path
import queue
import re
import sys
import threading
from typing import Callable, Optional

try:
    from dotenv import load_dotenv
    load_dotenv()
except Exception:
    pass

try:
    import numpy as np
except Exception:
    np = None

try:
    import sounddevice as sd
except Exception:
    sd = None

try:
    from google import genai
    from google.genai import types
except Exception:
    genai = None
    types = None

DEFAULT_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025"
DEFAULT_VOICE = "Fenrir"
DEFAULT_SYSTEM_INSTRUCTION = (
    "Kamu adalah mesin text-to-speech J.A.R.V.I.S. Tugasmu HANYA membacakan persis teks yang diminta "
    "dalam Bahasa Indonesia secara natural, jelas, dan ringkas. JANGAN pernah menjawab pertanyaan, "
    "JANGAN mengobrol, dan JANGAN menambah kata apa pun di luar teks tersebut."
)
DEFAULT_SAMPLE_RATE = 24000
MAX_CACHEABLE_CHARS = 32
CACHE_DIR = Path.home() / ".jarvis" / "cache" / "tts"
RATE_PATTERN = re.compile(r"rate=(\d+)", re.IGNORECASE)


def _parse_sample_rate(mime_type: Optional[str]) -> int:
    if not mime_type:
        return DEFAULT_SAMPLE_RATE
    m = RATE_PATTERN.search(mime_type)
    if not m:
        return DEFAULT_SAMPLE_RATE
    try:
        rate = int(m.group(1))
        return rate if 8000 <= rate <= 48000 else DEFAULT_SAMPLE_RATE
    except ValueError:
        return DEFAULT_SAMPLE_RATE


def _scale_pcm16(chunk: bytes, volume: float) -> bytes:
    vol = max(0.0, min(1.0, float(volume)))
    if vol >= 0.99 or np is None or not chunk:
        return chunk
    usable = len(chunk) - (len(chunk) % 2)
    if usable <= 0:
        return b""
    samples = np.frombuffer(chunk[:usable], dtype=np.int16).astype(np.float32)
    np.multiply(samples, vol, out=samples)
    np.clip(samples, -32768.0, 32767.0, out=samples)
    return samples.astype(np.int16).tobytes()


def _cache_paths(model: str, voice: str, text: str) -> tuple[Path, Path]:
    normalized = re.sub(r"\s+", " ", text.strip().lower())
    digest = hashlib.sha256(f"{model}|{voice.lower()}|{normalized}".encode("utf-8")).hexdigest()[:24]
    return CACHE_DIR / f"{digest}.pcm", CACHE_DIR / f"{digest}.rate"


class GeminiLiveTTSBridge:
    """Thread-safe bridge from synchronous JSON-RPC calls to google-genai Live API."""

    def __init__(self, prewarm_ack: bool = True) -> None:
        self._loop = asyncio.new_event_loop()
        self._loop_thread = threading.Thread(
            target=self._run_loop, name="jarvis-gemini-live-loop", daemon=True
        )
        self._loop_thread.start()

        self._lock = threading.Lock()
        self._cancel_event = threading.Event()
        self._speaking = False
        self._active_future: Optional[asyncio.Future] = None
        self._audio_queue: Optional[queue.Queue[Optional[bytes]]] = None
        self._output_stream = None

        if prewarm_ack and self.is_available()[0]:
            asyncio.run_coroutine_threadsafe(
                self._prewarm_short_phrase("Ya?", DEFAULT_MODEL, DEFAULT_VOICE, DEFAULT_SYSTEM_INSTRUCTION),
                self._loop,
            )

    def _run_loop(self) -> None:
        asyncio.set_event_loop(self._loop)
        self._loop.run_forever()

    def is_available(self, api_key: Optional[str] = None) -> tuple[bool, str]:
        if genai is None or types is None:
            return False, "google-genai package is not installed"
        if sd is None:
            return False, "sounddevice package is not installed"
        key = (api_key or os.getenv("GEMINI_API_KEY", "")).strip()
        if not key:
            return False, "GEMINI_API_KEY is not configured"
        return True, "ready"

    def is_speaking(self) -> bool:
        with self._lock:
            return self._speaking

    def stop(self) -> None:
        """Immediately aborts active Gemini Live turn and flushes audio playback queue."""
        with self._lock:
            self._cancel_event.set()
            q = self._audio_queue
            stream = self._output_stream
            fut = self._active_future

        if q is not None:
            self._drain_queue(q)
            try:
                q.put_nowait(None)
            except queue.Full:
                pass

        if stream is not None:
            try:
                stream.abort()
            except Exception:
                pass

        if fut is not None and not fut.done():
            self._loop.call_soon_threadsafe(fut.cancel)

    async def _prewarm_short_phrase(
        self, text: str, model: str, voice: str, system_instruction: str
    ) -> None:
        pcm_path, rate_path = _cache_paths(model, voice, text)
        if pcm_path.exists() and pcm_path.stat().st_size > 0:
            return
        key = os.getenv("GEMINI_API_KEY", "").strip()
        if not key:
            return
        try:
            config = types.LiveConnectConfig(
                response_modalities=["AUDIO"],
                speech_config=types.SpeechConfig(
                    voice_config=types.VoiceConfig(
                        prebuilt_voice_config=types.PrebuiltVoiceConfig(voice_name=voice)
                    )
                ),
                system_instruction=system_instruction,
            )
            client = genai.Client(api_key=key, http_options={"api_version": "v1beta"})
            chunks: list[bytes] = []
            sample_rate = DEFAULT_SAMPLE_RATE
            async with asyncio.timeout(15.0):
                async with client.aio.live.connect(model=model, config=config) as session:
                    read_prompt = (
                        "Bacakan persis teks berikut tanpa menambah kata, tanpa menjawab, "
                        f"dan tanpa komentar:\n{text}"
                    )
                    await session.send_client_content(
                        turns=types.Content(role="user", parts=[types.Part(text=read_prompt)]),
                        turn_complete=True,
                    )
                    async for response in session.receive():
                        sc = getattr(response, "server_content", None)
                        if sc is None:
                            continue
                        mt = getattr(sc, "model_turn", None)
                        if mt and getattr(mt, "parts", None):
                            for part in mt.parts:
                                inline = getattr(part, "inline_data", None)
                                if inline and getattr(inline, "data", None):
                                    if not chunks:
                                        sample_rate = _parse_sample_rate(getattr(inline, "mime_type", None))
                                    chunks.append(bytes(inline.data))
                        if getattr(sc, "turn_complete", False):
                            break
            if chunks:
                CACHE_DIR.mkdir(parents=True, exist_ok=True)
                pcm_path.write_bytes(b"".join(chunks))
                rate_path.write_text(str(sample_rate), encoding="utf-8")
        except Exception:
            pass

    def speak_async(
        self,
        text: str,
        model: str = DEFAULT_MODEL,
        voice: str = DEFAULT_VOICE,
        system_instruction: str = DEFAULT_SYSTEM_INSTRUCTION,
        volume: float = 0.85,
        timeout_seconds: float = 20.0,
        api_key: Optional[str] = None,
        on_done: Optional[Callable[[dict], None]] = None,
    ) -> None:
        """Dispatches a Gemini Live TTS turn without blocking the caller thread."""
        self.stop()

        ok, reason = self.is_available(api_key)
        if not ok:
            if on_done:
                on_done({"success": False, "interrupted": False, "error": reason})
            return

        clean_text = (text or "").strip()
        if not clean_text:
            if on_done:
                on_done({"success": False, "interrupted": False, "error": "Empty text"})
            return

        resolved_key = (api_key or os.getenv("GEMINI_API_KEY", "")).strip()
        resolved_model = (model or DEFAULT_MODEL).strip()
        resolved_voice = (voice or DEFAULT_VOICE).strip()
        if resolved_voice.lower() == "default":
            resolved_voice = DEFAULT_VOICE
        resolved_instr = (system_instruction or DEFAULT_SYSTEM_INSTRUCTION).strip()

        cancel_event = threading.Event()
        audio_queue: queue.Queue[Optional[bytes]] = queue.Queue(maxsize=128)

        with self._lock:
            self._cancel_event = cancel_event
            self._audio_queue = audio_queue
            self._speaking = True

        coro = self._run_speak_turn(
            text=clean_text,
            api_key=resolved_key,
            model=resolved_model,
            voice=resolved_voice,
            system_instruction=resolved_instr,
            volume=volume,
            timeout_seconds=max(5.0, float(timeout_seconds)),
            cancel_event=cancel_event,
            audio_queue=audio_queue,
        )
        fut = asyncio.run_coroutine_threadsafe(coro, self._loop)
        with self._lock:
            self._active_future = fut

        def _handle_done(done_fut) -> None:
            with self._lock:
                if self._active_future is done_fut:
                    self._speaking = False
                    self._active_future = None
            try:
                result = done_fut.result()
            except asyncio.CancelledError:
                result = {"success": False, "interrupted": True, "error": "Interrupted"}
            except Exception as exc:
                result = {"success": False, "interrupted": False, "error": str(exc)}
            if on_done:
                on_done(result)

        fut.add_done_callback(_handle_done)

    def _play_cached_pcm(
        self, pcm_bytes: bytes, sample_rate: int, volume: float, cancel_event: threading.Event
    ) -> dict:
        stream = None
        try:
            stream = sd.RawOutputStream(
                samplerate=sample_rate, channels=1, dtype="int16", blocksize=1024
            )
            with self._lock:
                self._output_stream = stream
            stream.start()
            step = 4096
            for offset in range(0, len(pcm_bytes), step):
                if cancel_event.is_set():
                    return {"success": False, "interrupted": True, "error": "Interrupted"}
                scaled = _scale_pcm16(pcm_bytes[offset : offset + step], volume)
                if scaled:
                    stream.write(scaled)
            return {"success": True, "interrupted": False, "sample_rate": sample_rate, "cached": True}
        except Exception as exc:
            return {"success": False, "interrupted": False, "error": str(exc)}
        finally:
            if stream is not None:
                try:
                    if cancel_event.is_set():
                        stream.abort()
                    else:
                        stream.stop()
                    stream.close()
                except Exception:
                    pass
            with self._lock:
                if self._output_stream is stream:
                    self._output_stream = None

    async def _run_speak_turn(
        self,
        text: str,
        api_key: str,
        model: str,
        voice: str,
        system_instruction: str,
        volume: float,
        timeout_seconds: float,
        cancel_event: threading.Event,
        audio_queue: queue.Queue[Optional[bytes]],
    ) -> dict:
        is_cacheable = len(text) <= MAX_CACHEABLE_CHARS
        pcm_cache_path, rate_cache_path = _cache_paths(model, voice, text)
        if is_cacheable and pcm_cache_path.exists() and pcm_cache_path.stat().st_size > 0:
            try:
                cached_bytes = pcm_cache_path.read_bytes()
                cached_rate = (
                    int(rate_cache_path.read_text(encoding="utf-8").strip())
                    if rate_cache_path.exists()
                    else DEFAULT_SAMPLE_RATE
                )
                return await asyncio.to_thread(
                    self._play_cached_pcm, cached_bytes, cached_rate, volume, cancel_event
                )
            except Exception:
                pass

        playback_thread: Optional[threading.Thread] = None
        playback_started = threading.Event()
        playback_error: list[str] = []
        sample_rate_holder = [DEFAULT_SAMPLE_RATE]
        received_audio = False
        interrupted = False
        collected_for_cache: list[bytes] = []

        def _playback_worker() -> None:
            stream = None
            try:
                stream = sd.RawOutputStream(
                    samplerate=sample_rate_holder[0],
                    channels=1,
                    dtype="int16",
                    blocksize=1024,
                )
                with self._lock:
                    self._output_stream = stream
                stream.start()
                playback_started.set()

                while not cancel_event.is_set():
                    try:
                        chunk = audio_queue.get(timeout=0.1)
                    except queue.Empty:
                        continue
                    if chunk is None:
                        break
                    if cancel_event.is_set():
                        break
                    scaled = _scale_pcm16(chunk, volume)
                    if scaled:
                        stream.write(scaled)
            except Exception as exc:
                playback_error.append(str(exc))
            finally:
                playback_started.set()
                if stream is not None:
                    try:
                        if cancel_event.is_set():
                            stream.abort()
                        else:
                            stream.stop()
                        stream.close()
                    except Exception:
                        pass
                with self._lock:
                    if self._output_stream is stream:
                        self._output_stream = None

        config = types.LiveConnectConfig(
            response_modalities=["AUDIO"],
            speech_config=types.SpeechConfig(
                voice_config=types.VoiceConfig(
                    prebuilt_voice_config=types.PrebuiltVoiceConfig(voice_name=voice)
                )
            ),
            system_instruction=system_instruction,
        )

        client = genai.Client(api_key=api_key, http_options={"api_version": "v1beta"})

        async def _stream_session() -> None:
            nonlocal playback_thread, received_audio, interrupted
            connect_budget = min(12.0, max(5.0, timeout_seconds))
            async with asyncio.timeout(connect_budget):
                session_cm = client.aio.live.connect(model=model, config=config)
                session = await session_cm.__aenter__()
            try:
                if cancel_event.is_set():
                    interrupted = True
                    return

                read_prompt = (
                    "Bacakan persis teks berikut tanpa menambah kata, tanpa menjawab, "
                    f"dan tanpa komentar:\n{text}"
                )
                await session.send_client_content(
                    turns=types.Content(role="user", parts=[types.Part(text=read_prompt)]),
                    turn_complete=True,
                )

                aiter = session.receive().__aiter__()
                while True:
                    if cancel_event.is_set():
                        interrupted = True
                        break
                    chunk_timeout = connect_budget if not received_audio else 15.0
                    try:
                        response = await asyncio.wait_for(aiter.__anext__(), timeout=chunk_timeout)
                    except StopAsyncIteration:
                        break
                    except asyncio.TimeoutError as te:
                        if not received_audio:
                            raise TimeoutError(f"No initial audio from Gemini Live within {connect_budget}s") from te
                        break

                    if cancel_event.is_set():
                        interrupted = True
                        break

                    server_content = getattr(response, "server_content", None)
                    if server_content is None:
                        continue

                    if getattr(server_content, "interrupted", False):
                        interrupted = True
                        cancel_event.set()
                        self._drain_queue(audio_queue)
                        break

                    model_turn = getattr(server_content, "model_turn", None)
                    if model_turn and getattr(model_turn, "parts", None):
                        for part in model_turn.parts:
                            inline = getattr(part, "inline_data", None)
                            if inline and getattr(inline, "data", None):
                                data = inline.data
                                if isinstance(data, (bytes, bytearray)) and len(data) > 0:
                                    raw_chunk = bytes(data)
                                    if not received_audio:
                                        sample_rate_holder[0] = _parse_sample_rate(
                                            getattr(inline, "mime_type", None)
                                        )
                                        playback_thread = threading.Thread(
                                            target=_playback_worker,
                                            name="jarvis-gemini-audio-out",
                                            daemon=True,
                                        )
                                        playback_thread.start()
                                        playback_started.wait(timeout=2.0)
                                    received_audio = True
                                    if is_cacheable:
                                        collected_for_cache.append(raw_chunk)
                                    while not cancel_event.is_set():
                                        try:
                                            audio_queue.put(raw_chunk, timeout=0.1)
                                            break
                                        except queue.Full:
                                            continue

                    if getattr(server_content, "turn_complete", False):
                        break
            finally:
                await session_cm.__aexit__(None, None, None)

        try:
            async with asyncio.timeout(max(120.0, timeout_seconds * 6.0)):
                await _stream_session()
        except TimeoutError:
            cancel_event.set()
            return {
                "success": False,
                "interrupted": False,
                "received_audio": received_audio,
                "error": "Gemini Live TTS stream exceeded maximum duration",
            }
        except asyncio.CancelledError:
            cancel_event.set()
            interrupted = True
        except Exception as exc:
            cancel_event.set()
            return {
                "success": False,
                "interrupted": False,
                "received_audio": received_audio,
                "error": str(exc),
            }
        finally:
            if cancel_event.is_set():
                self._drain_queue(audio_queue)
            try:
                audio_queue.put_nowait(None)
            except queue.Full:
                pass
            if playback_thread is not None:
                await asyncio.to_thread(playback_thread.join, 30.0)

        if playback_error:
            return {"success": False, "interrupted": interrupted, "received_audio": received_audio, "error": playback_error[0]}
        if interrupted or cancel_event.is_set():
            return {"success": False, "interrupted": True, "received_audio": received_audio, "error": "Interrupted"}
        if not received_audio:
            return {"success": False, "interrupted": False, "received_audio": False, "error": "No audio returned by Gemini Live"}

        if is_cacheable and collected_for_cache:
            try:
                CACHE_DIR.mkdir(parents=True, exist_ok=True)
                pcm_cache_path.write_bytes(b"".join(collected_for_cache))
                rate_cache_path.write_text(str(sample_rate_holder[0]), encoding="utf-8")
            except Exception:
                pass

        return {"success": True, "interrupted": False, "sample_rate": sample_rate_holder[0]}

    def shutdown(self) -> None:
        self.stop()
        if self._loop.is_running():
            self._loop.call_soon_threadsafe(self._loop.stop)

    @staticmethod
    def _drain_queue(q: queue.Queue) -> None:
        while True:
            try:
                q.get_nowait()
            except queue.Empty:
                break


if __name__ == "__main__":
    phrase = " ".join(sys.argv[1:]).strip() or "Halo, semua sistem Jarvis aktif."
    bridge = GeminiLiveTTSBridge(prewarm_ack=False)
    done = threading.Event()
    outcome: dict = {}

    def _cb(res: dict) -> None:
        outcome.update(res)
        done.set()

    bridge.speak_async(text=phrase, on_done=_cb)
    done.wait(timeout=30.0)
    bridge.shutdown()
    print(outcome)
    sys.exit(0 if outcome.get("success") else 1)
