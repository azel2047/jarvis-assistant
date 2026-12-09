# ============================================================================
# J.A.R.V.I.S Native Windows 10/11 x64 Packaging Script (PowerShell + jpackage)
# Must be run on Windows x64 with JDK 21 (and WiX Toolset 3.x if building .msi).
# ============================================================================
$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $RootDir

Write-Host "[1/2] Building Maven JAR..."
mvn package -DskipTests -B

New-Item -ItemType Directory -Force -Path "target\pkg-staging", "dist" | Out-Null
Remove-Item -Recurse -Force "target\pkg-staging\*" -ErrorAction SilentlyContinue
Copy-Item "target\jarvis-assistant-1.0.0.jar" "target\pkg-staging\"

Write-Host "[2/2] Running jpackage for Windows x64..."
jpackage `
  --type app-image `
  --name "JARVIS" `
  --input "target\pkg-staging" `
  --main-jar "jarvis-assistant-1.0.0.jar" `
  --main-class "com.jarvis.app.JarvisLauncher" `
  --app-version "1.0.0" `
  --vendor "J.A.R.V.I.S Engineering" `
  --win-console `
  --dest "dist"

Copy-Item -Recurse -Force "voice-engine" "dist\JARVIS\"
Write-Host "[J.A.R.V.I.S] Windows x64 bundle created at dist\JARVIS\JARVIS.exe"
