#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${ROOT_DIR}"
[[ "$(uname -s)" == Linux ]] || { printf '%s\n' 'Run this script on Linux.' >&2; exit 1; }
[[ ! -e dist/JARVIS ]] || { printf '%s\n' 'dist/JARVIS already exists. Move it before packaging.' >&2; exit 1; }
command -v jpackage >/dev/null
mvn package -DskipTests -B
STAGING="$(mktemp -d "${ROOT_DIR}/target/pkg-staging.XXXXXX")"
trap 'rm -rf "$STAGING"' EXIT
cp target/jarvis-assistant-1.0.0.jar "$STAGING/"
mkdir -p "$STAGING/voice-engine"
# Ship source resources only, never local environments, caches, models or credentials.
for resource in jarvis_voice_daemon.py requirements.txt wakeword/detector.py speech/whisper_stt.py tts/piper_tts.py; do
  mkdir -p "$STAGING/voice-engine/$(dirname "$resource")"
  cp "voice-engine/$resource" "$STAGING/voice-engine/$resource"
done
mkdir -p dist
jpackage \
  --type app-image \
  --name JARVIS \
  --input "$STAGING" \
  --main-jar jarvis-assistant-1.0.0.jar \
  --main-class com.jarvis.app.JarvisLauncher \
  --app-version 1.0.0 \
  --vendor "J.A.R.V.I.S Engineering" \
  --description "Personal AI Desktop Assistant" \
  --dest dist
printf '%s\n' 'Linux app-image created at dist/JARVIS/bin/JARVIS. Python and voice models must be installed separately.'
