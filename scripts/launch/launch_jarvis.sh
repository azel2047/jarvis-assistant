#!/usr/bin/env bash
# ============================================================================
# J.A.R.V.I.S Desktop Launcher (Linux & macOS)
# Launches the pre-built native bundle or shaded runnable JAR directly.
# ============================================================================
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
NATIVE_BIN="${ROOT_DIR}/dist/JARVIS/bin/JARVIS"
SHADED_JAR="${ROOT_DIR}/target/jarvis-assistant-1.0.0.jar"

if [ -x "${NATIVE_BIN}" ]; then
  exec "${NATIVE_BIN}" "$@"
elif [ -f "${SHADED_JAR}" ]; then
  exec java -jar "${SHADED_JAR}" "$@"
else
  echo "ERROR: Pre-built artifact not found at ${SHADED_JAR}. Run 'mvn package -DskipTests' once to produce the executable JAR."
  exit 1
fi
