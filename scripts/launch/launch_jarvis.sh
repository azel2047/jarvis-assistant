#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
NATIVE_BIN="${ROOT_DIR}/dist/JARVIS/bin/JARVIS"
MAC_BIN="${ROOT_DIR}/dist/JARVIS.app/Contents/MacOS/JARVIS"
SHADED_JAR="${ROOT_DIR}/target/jarvis-assistant-1.0.0.jar"

if [[ -x "${NATIVE_BIN}" ]]; then
  exec "${NATIVE_BIN}" "$@"
elif [[ -x "${MAC_BIN}" ]]; then
  exec "${MAC_BIN}" "$@"
elif [[ -f "${SHADED_JAR}" ]]; then
  exec java "-Djarvis.home=${ROOT_DIR}" -jar "${SHADED_JAR}" "$@"
else
  printf '%s\n' "Artifact not found at ${SHADED_JAR}. Run 'mvn package -DskipTests', or open the installed JARVIS application." >&2
  exit 1
fi
