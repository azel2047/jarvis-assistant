# J.A.R.V.I.S — Just A Rather Very Intelligent System

**Cross-Platform Personal AI Desktop Assistant** built with **Java 21 LTS**, **JavaFX 21**, **PostgreSQL 16 (HikariCP + JDBC)**, **Hybrid Local/Cloud AI (Ollama + OpenAI-Compatible Adapters)**, **Local Voice Intelligence (openWakeWord + whisper.cpp + Piper/Native TTS)**, **Computer Vision (Screen Capture + Bilingual Tesseract OCR)**, **Workflow Automation**, and **Zero-Trust Action Governance**.

---

## Key Capabilities

1. **Hybrid AI Core (`LOCAL` / `CLOUD` / `HYBRID`)**
   - **Local Mode**: 100% offline inference via Ollama REST API (`/api/chat` NDJSON streaming, `/api/tags`, `/api/embeddings`).
   - **Cloud Mode**: Any OpenAI-compatible endpoint (`/v1/chat/completions` SSE streaming, `/v1/models`, `/v1/embeddings`) with AES-256-GCM encrypted API keys via `SecretManager`.
   - **Hybrid Mode**: Privacy-aware routing that keeps confidential/sensitive prompts strictly local, routes permitted complex reasoning tasks to cloud AI, and automatically falls back to local AI if cloud access fails.
2. **Voice-First Intelligence (English & Bahasa Indonesia)**
   - Local wake-word detection (`"Hey JARVIS"`) via isolated Python `openWakeWord` sidecar — zero continuous cloud audio streaming.
   - Local speech-to-text via `whisper.cpp` (`en`, `id`, and `auto`).
   - Sentence-chunked TTS across **Piper Neural TTS**, **Linux `espeak-ng`**, **macOS `say`**, and **Windows SAPI**, with instant **barge-in interruption**.
3. **Aerospace JavaFX 21 Desktop Experience (11 Integrated Screens)**
   - Reactive `AICoreVisualizer` orbital & circular waveform driven by real voice RMS amplitude and assistant execution states (`Idle`, `Listening`, `Processing`, `Speaking`, `Executing`, `Error`, `Offline`).
   - Full screens for **Main AI Core**, **Conversation Center**, **Memory Center**, **System Control**, **Automation Center**, **Computer Vision**, **Intelligence Center**, **AI Configuration**, **Voice Lab**, **Security Center**, and **Settings**.
4. **PostgreSQL Persistent Memory & 19-Entity Schema**
   - Versioned transactional SQL migrations (`V001__initial_schema.sql`, `V002__seed_defaults.sql`), explicit `PreparedStatement` DAOs, and semantic vector cosine-similarity memory retrieval.
5. **Cross-Platform Desktop Control, Vision & Workflows**
   - Dedicated `MacOSAdapter` (AppleScript/Shortcuts), `WindowsAdapter` (PowerShell/Win32), and `LinuxAdapter` (PulseAudio/ALSA, D-Bus MPRIS, X11, `xdg-open`), live OSHI hardware/process telemetry, Tesseract OCR error diagnosis, and multi-step conditional workflows.
6. **Mandatory Security & Permission Enforcement**
   - `LOW`, `MEDIUM`, and `HIGH` risk action classification, mandatory operator confirmation for destructive/high-risk operations, `PromptInjectionGuard` untrusted data isolation, and automatic secret redaction across logs and audit trails.

---

## Quick Start (Pre-Built Launch — No Manual Java Compilation Required)

### 1. Provision PostgreSQL (`jarvis_assistant`)
- **macOS / Linux**:
  ```bash
  ./scripts/database/setup_postgres.sh
  ```
- **Windows (PowerShell)**:
  ```powershell
  .\scripts\database\setup_postgres.ps1
  ```

### 2. Optional Local Voice & AI Runtimes
- Install local Python `openWakeWord` sidecar dependencies:
  ```bash
  ./scripts/setup/setup_voice.sh   # or .\scripts\setup\setup_voice.ps1 on Windows
  ```
- (Optional) Start Ollama for local LLM inference:
  ```bash
  ollama serve
  ollama pull llama3.2:latest
  ```
- See [`docs/MODEL_AND_VOICE_SETUP.md`](docs/MODEL_AND_VOICE_SETUP.md) for `whisper.cpp` GGML and Piper ONNX voice downloads.

### 3. Launch J.A.R.V.I.S
- **Linux / macOS**:
  ```bash
  ./scripts/launch/launch_jarvis.sh
  ```
- **Windows**:
  ```bat
  scripts\launch\launch_jarvis.bat
  ```

---

## Documentation Index

- [`ARCHITECTURE.md`](ARCHITECTURE.md) — Modular architecture, subsystems, and execution pipelines.
- [`ERD.md`](ERD.md) — Complete 19-entity PostgreSQL Entity-Relationship Diagram and constraints.
- [`SECURITY.md`](SECURITY.md) — Security governance, AES-256-GCM vault, risk levels, and prompt-injection defense.
- [`USER_GUIDE.md`](USER_GUIDE.md) — Walkthrough of all 11 screens, bilingual voice/chat commands, and shortcuts.
- [`docs/MODEL_AND_VOICE_SETUP.md`](docs/MODEL_AND_VOICE_SETUP.md) — Setting up Ollama, Cloud AI, `whisper.cpp`, `openWakeWord`, and `Piper TTS`.
- [`docs/TROUBLESHOOTING.md`](docs/TROUBLESHOOTING.md) — Recovery guide for PostgreSQL, audio devices, OCR, and native packaging.

## Docs
INSTALLATION.md · API_CONFIGURATION.md · VOICE_SETUP.md · SECURITY.md · PRODUCTION_READINESS_REPORT.md. Supported OS status is stated honestly in the readiness report (only Linux x64 was actually tested).
