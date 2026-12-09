# ============================================================================
# J.A.R.V.I.S PostgreSQL Database Setup Script (Windows 10/11 PowerShell)
# ============================================================================
$ErrorActionPreference = "Stop"

$DbName = if ($env:JARVIS_DB_NAME) { $env:JARVIS_DB_NAME } else { "jarvis_assistant" }
$DbUser = if ($env:JARVIS_DB_USER) { $env:JARVIS_DB_USER } else { "jarvis" }
$DbPass = if ($env:JARVIS_DB_PASSWORD) { $env:JARVIS_DB_PASSWORD } else { "jarvis_local_dev" }
$PgSuper = if ($env:PGUSER) { $env:PGUSER } else { "postgres" }

Write-Host "[J.A.R.V.I.S] Provisioning PostgreSQL database '$DbName'..."

if (-not (Get-Command psql -ErrorAction SilentlyContinue)) {
    Write-Error "psql.exe not found on PATH. Install PostgreSQL 16 (winget install PostgreSQL.PostgreSQL.16) and add its bin folder to PATH."
    exit 1
}

psql -U $PgSuper -d postgres -c "DO `$`$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = '$DbUser') THEN CREATE ROLE $DbUser LOGIN PASSWORD '$DbPass'; END IF; END `$`$;"
$exists = psql -U $PgSuper -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname = '$DbName'"
if ($exists -ne "1") {
    psql -U $PgSuper -d postgres -c "CREATE DATABASE $DbName OWNER $DbUser ENCODING 'UTF8';"
}
Write-Host "[J.A.R.V.I.S] Database '$DbName' ready. Migrations execute automatically on application launch."
