# J.A.R.V.I.S Troubleshooting Guide

## 1. PostgreSQL Unavailable (`DB: OFFLINE`)
- **Symptom**: Top telemetry badge reads `DB: OFFLINE` and **11 Settings** displays recovery instructions.
- **Cause**: PostgreSQL service is stopped, database `jarvis_assistant` has not been created yet, or credentials mismatch.
- **Resolution**:
  1. Start PostgreSQL (`brew services start postgresql@16`, `sudo systemctl start postgresql`, or Windows Services -> `postgresql-x64-16`).
  2. Run `./scripts/database/setup_postgres.sh` (or `setup_postgres.ps1` on Windows).
  3. Open **11 Settings -> PostgreSQL Database Connection** and click **Reconnect & Run Migrations**.

## 2. Local Inference Unavailable (Ollama Offline)
- **Symptom**: J.A.R.V.I.S reports `Local inference via Ollama is currently unavailable at http://127.0.0.1:11434`.
- **Resolution**:
  - Start Ollama with `ollama serve` and pull at least one model (`ollama pull llama3.2:latest`), **or**
  - Configure Cloud AI credentials in **08 AI Configuration** and switch to `CLOUD` or `HYBRID` (with Cloud permitted).
  - Even while Ollama is offline, direct desktop controls, OSHI telemetry, memory search, OCR screen diagnostics, reminders, and workflows remain usable.

## 3. Microphone Disconnected or Silent
- **Symptom**: **09 Voice Lab** shows `Hardware Microphone Line Available: false` or `Peak RMS=0.0000`.
- **Resolution**:
  - macOS/Windows: Grant Microphone permission to Terminal / `JARVIS.app` in OS Privacy Settings.
  - Linux: Ensure PulseAudio/PipeWire/ALSA input capture is unmuted (`alsamixer` or `pactl list sources short`).
  - Re-open **09 Voice Lab** and select the active input device or `DEFAULT` (J.A.R.V.I.S automatically falls back to the OS default line if a named USB headset disconnects).

## 4. OCR or Screen Capture on Wayland / Headless Linux
- **Symptom**: `OCRService` reports `tesseract` missing or `ScreenCaptureService` reports display session unavailable.
- **Resolution**:
  - Install Tesseract with English and Indonesian packs: `sudo apt-get install tesseract-ocr tesseract-ocr-ind` (or `brew install tesseract tesseract-lang`).
  - On Linux X11, ensure `DISPLAY` is set and `scrot` is installed (`sudo apt-get install scrot`). On macOS, grant **Screen Recording** permission in System Settings -> Privacy & Security.

## 5. Cross-Platform `jpackage` Native Builds
- `jpackage` builds native platform installers on the target OS itself (it does not cross-compile `.dmg` on Linux or `.exe` on macOS):
  - Build Linux x64 bundle on Linux: `./scripts/packaging/package_linux.sh`
  - Build macOS arm64/x64 `.dmg` on macOS: `./scripts/packaging/package_macos.sh`
  - Build Windows x64 bundle on Windows: `.\scripts\packaging\package_windows.ps1`
