# J.A.R.V.I.S Operator User Guide

## 1. Launching J.A.R.V.I.S

1. Ensure PostgreSQL is running and provisioned (`./scripts/database/setup_postgres.sh` on macOS/Linux or `.\scripts\database\setup_postgres.ps1` on Windows).
2. Run `./scripts/launch/launch_jarvis.sh` (macOS/Linux) or `scripts\launch\launch_jarvis.bat` (Windows).
3. Press **`Ctrl+K`** or **`Ctrl+Shift+Space`** from anywhere inside the application to summon the **Quick Command Overlay**.

---

## 2. Example Natural Commands (English & Bahasa Indonesia)

- **System Telemetry**:
  - `"What's my CPU usage?"` / `"JARVIS, berapa penggunaan CPU saya?"`
  - `"Show me the current system information."`
- **Desktop & Application Control**:
  - `"Hey JARVIS, open Google Chrome."`
  - `"Open IntelliJ IDEA."`
  - `"Open my ORBIT project."`
  - `"Open my downloads folder."` / `"Buka folder downloads."`
  - `"Set volume to 40 percent."` / `"Atur volume ke 40 persen."`
  - `"Search for a file named report.pdf."`
  - `"Lock my computer."`
  - `"Close the active application."`
- **Computer Vision & Error Debugging**:
  - `"Take a screenshot."`
  - `"Hey JARVIS, analyze my screen."`
  - `"JARVIS, kenapa error ini?"`
- **Personal Memory**:
  - `"Hey JARVIS, remember that I prefer using PostgreSQL."`
  - `"JARVIS, ingat bahwa saya lebih memilih tema gelap."`
  - `"Hey JARVIS, summarize my current projects."`
- **Automation & Intelligence**:
  - `"Hey JARVIS, prepare my development environment."`
  - `"Hey JARVIS, create a reminder for tomorrow."`
  - `"Hey JARVIS, search the web for the latest Java 21 updates."`
  - `"Weather in Jakarta."`
  - `"Hey JARVIS, switch to local AI mode."`

---

## 3. All 11 Application Screens

1. **01 Main AI Core**: Central reactive orbital & circular waveform visualizer, AI mode switcher (`LOCAL` / `CLOUD` / `HYBRID`), streaming conversation feed, Push-to-Talk, Speech Interruption button, and Quick Actions.
2. **02 Conversation Center**: Multi-turn PostgreSQL session archive, keyword search, create/delete sessions, tool execution indicators, and one-click session summarization into Personal Memory.
3. **03 Memory Center**: Browse, semantically search, add, edit, and delete memories across all 8 categories, toggle memory persistence on/off, and set retention expiration days.
4. **04 System Control**: Real-time OSHI CPU, RAM, and Storage bars, live OS Process Manager with process termination, Favorite Application Registry & Launcher, Volume slider, and Lock Workstation.
5. **05 Automation Center**: Multi-step workflow builder (`OPEN_APP`, `OPEN_PROJECT`, `CREATE_FOLDER`, `CHECK_PORT`, `SYSTEM_SNAPSHOT`, `NOTIFY`, `APPROVED_SHELL`), conditional guards, daily/interval schedules, cancellation, and verified step logs.
6. **06 Computer Vision**: Full-screen or region `(X, Y, W, H)` capture, bilingual Tesseract OCR (`eng+ind`), grounded visual Q&A, and opt-in saved screenshot history.
7. **07 Intelligence Center**: Live Open-Meteo weather, RSS/Atom headlines, DuckDuckGo/Wikipedia search with sources & timestamps, world clocks, authorized `.ics` calendar reader, and reminders.
8. **08 AI Configuration**: Ollama local endpoint & model discovery, OpenAI-compatible cloud endpoint, AES-256-GCM encrypted API key entry, Hybrid privacy routing toggle, and live health tests.
9. **09 Voice Lab**: Microphone selector, `openWakeWord` phrase & sensitivity, always-listening toggle, `whisper.cpp` language (`auto`/`en`/`id`), Piper/native TTS voice/speed/volume, 3s RMS mic test, and voice preview.
10. **10 Security Center**: Tool Permission Registry (`LOW`/`MEDIUM`/`HIGH`), Pending Approvals queue (Approve/Reject), and redacted System Activity Audit Logs.
11. **11 Settings**: Operator profile & personality (`JARVIS_DEFAULT`, `CONCISE_TECHNICAL`, `WARM_COMPANION`), minimize-to-tray behavior, PostgreSQL connection & migration runner, and sanitized JSON Backup & Restore.
