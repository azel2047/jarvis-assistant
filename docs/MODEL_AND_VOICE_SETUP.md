# Model & Voice Engine Setup Guide

J.A.R.V.I.S intentionally does not bundle multi-gigabyte LLM or speech weights inside the application installer. Follow the steps below to enable each local or cloud runtime.

---

## 1. Local AI — Ollama

1. Install Ollama from https://ollama.com (`brew install ollama` on macOS, `curl -fsSL https://ollama.com/install.sh | sh` on Linux, or `OllamaSetup.exe` on Windows).
2. Start the local server and pull models:
   ```bash
   ollama serve
   ollama pull llama3.2:latest
   ollama pull llava:latest            # Optional: local multimodal screen analysis
   ollama pull nomic-embed-text        # Optional: neural vector embeddings
   ```
3. In J.A.R.V.I.S -> **08 AI Configuration**, click **Discover Installed Models** and **Test Ollama Connection**.

---

## 2. Cloud AI — OpenAI-Compatible Providers

J.A.R.V.I.S supports OpenAI, OpenRouter, Groq, Together AI, vLLM, or any OpenAI-compatible `/v1` gateway:
1. Open **08 AI Configuration**.
2. Set **API Base URL** (e.g., `https://api.openai.com/v1` or `https://openrouter.ai/api/v1`) and **Model Name** (e.g., `gpt-4o-mini`).
3. Enter your API key into the password field and click **Save Cloud Config & Encrypt Key** (encrypted via AES-256-GCM `SecretManager`), or export `JARVIS_CLOUD_API_KEY` in your environment.

---

## 3. Local Wake-Word — openWakeWord Sidecar

Run the setup script once to create `voice-engine/.venv` and install `openwakeword`, `onnxruntime`, and `sounddevice`:
- **macOS / Linux**: `./scripts/setup/setup_voice.sh`
- **Windows**: `.\scripts\setup\setup_voice.ps1`

---

## 4. Speech-to-Text — whisper.cpp

1. Install `whisper.cpp` (`brew install whisper-cpp` on macOS, or build `whisper-cli` from https://github.com/ggerganov/whisper.cpp and place `whisper-cli` on `PATH`).
2. Download a multilingual GGML model (supports both English and Bahasa Indonesia):
   ```bash
   mkdir -p ~/.jarvis/models
   curl -L https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin \
     -o ~/.jarvis/models/ggml-base.bin
   ```

---

## 5. Text-to-Speech — Piper Neural TTS & Native Adapters

- **Native OS TTS works out of the box**:
  - **macOS**: Native `say` (`Daniel`, `Samantha`, `Damayanti` for Indonesian).
  - **Windows**: Native SAPI `System.Speech.Synthesis.SpeechSynthesizer`.
  - **Linux**: `espeak-ng` (`sudo apt-get install espeak-ng`, supports `en-gb`, `en-us`, and `id`).
- **Optional Piper Neural TTS**:
  1. Install `piper` binary onto `PATH` from https://github.com/rhasspy/piper/releases.
  2. Download a voice model to `~/.jarvis/models/en_US-lessac-medium.onnx` (+ `.onnx.json`).
  3. Select `piper` (or leave `auto`, which automatically prefers Piper when installed) in **09 Voice Lab**.
