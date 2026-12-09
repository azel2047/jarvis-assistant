"""
Local Wake-Word Detector using openWakeWord ("hey_jarvis" model).
Processes 16kHz 16-bit mono PCM audio strictly locally — zero cloud audio transmission.
"""

from __future__ import annotations
import sys
from typing import Callable, Optional


class OpenWakeWordRunner:
    def __init__(self, model_name: str = "hey_jarvis", threshold: float = 0.65, device_name: Optional[str] = None):
        self.model_name = model_name
        self.threshold = max(0.1, min(0.99, threshold))
        self.device_name = device_name
        self._running = False
        self._oww_model = None

    def is_available(self) -> tuple[bool, str]:
        try:
            import openwakeword  # noqa: F401
            import sounddevice  # noqa: F401
            return True, "openWakeWord and sounddevice ready"
        except ImportError as exc:
            return False, f"openWakeWord Python dependencies not installed: {exc}"

    def load_model(self) -> None:
        from openwakeword.model import Model
        self._oww_model = Model(wakeword_models=[self.model_name])

    def score_pcm16_frame(self, pcm_bytes: bytes) -> float:
        import numpy as np
        if self._oww_model is None:
            self.load_model()
        audio = np.frombuffer(pcm_bytes, dtype=np.int16)
        prediction = self._oww_model.predict(audio)
        if not prediction:
            return 0.0
        return float(max(prediction.values()))

    def listen_loop(self, on_detected: Callable[[float], None]) -> None:
        import numpy as np
        import sounddevice as sd

        if self._oww_model is None:
            self.load_model()

        self._running = True
        device_arg = None if (not self.device_name or self.device_name == "DEFAULT") else self.device_name

        with sd.InputStream(samplerate=16000, channels=1, dtype="int16", blocksize=1280, device=device_arg) as stream:
            while self._running:
                frame, _ = stream.read(1280)
                pcm = np.squeeze(frame)
                scores = self._oww_model.predict(pcm)
                best = float(max(scores.values())) if scores else 0.0
                if best >= self.threshold:
                    self._oww_model.reset()
                    on_detected(best)

    def stop(self) -> None:
        self._running = False
