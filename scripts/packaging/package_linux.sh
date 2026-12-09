#!/usr/bin/env bash
# ============================================================================
# J.A.R.V.I.S Native Linux x64 Packaging Script (Maven + jpackage)
# Produces self-contained runnable app-image (and optional .deb installer)
# ============================================================================
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${ROOT_DIR}"

echo "[1/3] Building shaded runnable JAR..."
mvn package -DskipTests -B

mkdir -p target/pkg-staging dist
rm -rf target/pkg-staging/* dist/JARVIS
cp target/jarvis-assistant-1.0.0.jar target/pkg-staging/

echo "[2/3] Building self-contained Linux x64 native desktop bundle via jpackage..."
jpackage \
  --type app-image \
  --name JARVIS \
  --input target/pkg-staging \
  --main-jar jarvis-assistant-1.0.0.jar \
  --main-class com.jarvis.app.JarvisLauncher \
  --app-version 1.0.0 \
  --vendor "J.A.R.V.I.S Engineering" \
  --description "Just A Rather Very Intelligent System — Personal AI Desktop Assistant" \
  --dest dist

cp -r voice-engine dist/JARVIS/

echo "[3/3] Linux x64 standalone desktop bundle created at: ${ROOT_DIR}/dist/JARVIS/bin/JARVIS"
