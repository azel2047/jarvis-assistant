#!/usr/bin/env bash
# ============================================================================
# J.A.R.V.I.S PostgreSQL Database Setup Script (Linux & macOS)
# Creates role 'jarvis' and database 'jarvis_assistant'.
# Schema migrations run automatically on J.A.R.V.I.S startup via MigrationRunner.
# ============================================================================
set -euo pipefail

DB_NAME="${JARVIS_DB_NAME:-jarvis_assistant}"
DB_USER="${JARVIS_DB_USER:-jarvis}"
DB_PASS="${JARVIS_DB_PASSWORD:-jarvis_local_dev}"
DB_HOST="${JARVIS_DB_HOST:-127.0.0.1}"
DB_PORT="${JARVIS_DB_PORT:-5432}"

echo "[J.A.R.V.I.S] Provisioning PostgreSQL database '${DB_NAME}' on ${DB_HOST}:${DB_PORT}..."

if ! command -v psql >/dev/null 2>&1; then
  echo "ERROR: 'psql' client not found. Install PostgreSQL 15+ first:"
  echo "  macOS:  brew install postgresql@16 && brew services start postgresql@16"
  echo "  Ubuntu: sudo apt-get install -y postgresql postgresql-contrib"
  exit 1
fi

run_psql() {
  if [ "$(uname -s)" = "Darwin" ]; then
    psql -h "${DB_HOST}" -p "${DB_PORT}" -d postgres "$@"
  else
    sudo -u postgres psql -p "${DB_PORT}" -d postgres "$@" 2>/dev/null || psql -h "${DB_HOST}" -p "${DB_PORT}" -U "${DB_USER}" -d postgres "$@"
  fi
}

run_psql -tc "SELECT 1 FROM pg_roles WHERE rolname = '${DB_USER}'" | grep -q 1 || \
  run_psql -c "CREATE ROLE ${DB_USER} WITH LOGIN PASSWORD '${DB_PASS}';"

run_psql -tc "SELECT 1 FROM pg_database WHERE datname = '${DB_NAME}'" | grep -q 1 || \
  run_psql -c "CREATE DATABASE ${DB_NAME} OWNER ${DB_USER} ENCODING 'UTF8';"

run_psql -c "GRANT ALL PRIVILEGES ON DATABASE ${DB_NAME} TO ${DB_USER};"

echo "[J.A.R.V.I.S] PostgreSQL database '${DB_NAME}' is ready. Versioned SQL migrations will apply on launch."
