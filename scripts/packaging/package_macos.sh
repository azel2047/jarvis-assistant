#!/usr/bin/env bash
# ============================================================================
# J.A.R.V.I.S Native macOS Packaging Script (Apple Silicon arm64 & Intel x64)
# Must be run on a macOS host with JDK 21 installed.
# ============================================================================
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${ROOT_DIR}"

ARCH="$(uname -m)"
echo "[J.A.R.V.I.S] Packaging macOS (${ARCH}) desktop application..."

mvn package -DskipTests -B
mkdir -p target/pkg-staging dist
rm -rf target/pkg-staging/*
cp target/jarvis-assistant-1.0.0.jar target/pkg-staging/

jpackage \
  --type dmg \
  --name "JARVIS" \
  --input target/pkg-staging \
  --main-jar jarvis-assistant-1.0.0.jar \
  --main-class com.jarvis.app.JarvisLauncher \
  --app-version 1.0.0 \
  --vendor "J.A.R.V.I.S Engineering" \
  --mac-package-name "JARVIS" \
  --dest dist

echo "[J.A.R.V.I.S] macOS (${ARCH}) DMG installer written to dist/"
