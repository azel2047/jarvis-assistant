# VOICE SETUP

Architecture: Java app orchestrates; Python sidecar (`voice-engine/`) hosts openWakeWord; whisper.cpp does STT; Piper or OS TTS speaks.

## External downloads (none are bundled)
- `scripts/setup/setup_voice.sh` creates the venv and installs openWakeWord (+ its models).
- whisper.cpp binary + multilingual ggml model (e.g. `ggml-base.bin`; do NOT use `.en` models for Indonesian).
- Piper binary + ONNX voice (English; Indonesian voice if available). Without Piper, fallback: macOS `say`, Windows SAPI, Linux `espeak-ng`.
- Configure paths in `jarvis-defaults.properties` / user config.

## Permissions
macOS: System Settings → Privacy → Microphone for JARVIS/terminal. Windows: Settings → Privacy → Microphone. Linux: PipeWire/ALSA access. **08/Voice Lab** has a microphone health check that reports state and remediation.

## Behaviour
Wake word is local; audio is captured only after activation and not retained. Barge-in (toggle) stops TTS when speech is detected between chunks. A device watchdog detects disconnection and re-arms the wake word on recovery.

## Verification status
On the audit machine (headless Linux, no microphone, no whisper.cpp/openWakeWord/Piper) wake word, STT and Piper were NOT verified live. Only unit/integration tests with the sidecar absent/mocked ran.
