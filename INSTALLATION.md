# INSTALLATION

## Requirements
- JDK 21, Maven 3.9+, PostgreSQL 14+ (tested with 16), Python 3.10+ (voice sidecar, optional).
- Create DB: `createdb jarvis_assistant` (and `jarvis_assistant_test` for tests).
- Set DB credentials via environment (never committed): `JARVIS_DB_URL`, `JARVIS_DB_USER`, `JARVIS_DB_PASSWORD` (see `.env.example`).
- Migrations (V001–V003) are applied automatically on startup.

## Build / run
```
mvn clean test          # use xvfb-run -a on headless Linux
mvn package
scripts/packaging/package_linux.sh   # per-OS packaging scripts live in scripts/packaging/
dist/JARVIS/bin/JARVIS --smoke-test
```
jpackage builds only for the host OS; macOS/Windows bundles must be built on those OSes (not verified here).

## Optional components
Linux: `sudo apt install tesseract-ocr espeak-ng scrot wmctrl xdotool xclip alsa-utils libsecret-tools`.
Voice and model downloads: see VOICE_SETUP.md. Provider keys: see API_CONFIGURATION.md.
