$ErrorActionPreference = "Stop"
$RootDir = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Push-Location $RootDir
$Staging = Join-Path $RootDir ("target\pkg-staging." + [guid]::NewGuid().ToString())
try {
    if ($env:OS -ne "Windows_NT") { throw "Run this script on Windows." }
    if (Test-Path "dist\JARVIS") { throw "dist\JARVIS already exists. Move it before packaging." }
    Get-Command jpackage -ErrorAction Stop | Out-Null
    mvn package -DskipTests -B
    if ($LASTEXITCODE -ne 0) { throw "Maven build failed ($LASTEXITCODE)." }
    New-Item -ItemType Directory -Force -Path $Staging, "dist" | Out-Null
    Copy-Item "target\jarvis-assistant-1.0.0.jar" $Staging
    # Ship source resources only, never local environments, caches, models or credentials.
    foreach ($Resource in @("jarvis_voice_daemon.py", "requirements.txt", "wakeword\detector.py", "speech\whisper_stt.py", "tts\piper_tts.py")) {
        $Destination = Join-Path $Staging ("voice-engine\" + $Resource)
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Destination) | Out-Null
        Copy-Item (Join-Path "voice-engine" $Resource) $Destination
    }
    jpackage `
      --type app-image `
      --name "JARVIS" `
      --input $Staging `
      --main-jar "jarvis-assistant-1.0.0.jar" `
      --main-class "com.jarvis.app.JarvisLauncher" `
      --app-version "1.0.0" `
      --vendor "J.A.R.V.I.S Engineering" `
      --dest "dist"
    if ($LASTEXITCODE -ne 0) { throw "jpackage failed ($LASTEXITCODE)." }
    Write-Host "Windows app-image created at dist\JARVIS\JARVIS.exe. Python and voice models must be installed separately."
} finally {
    if (Test-Path $Staging) { Remove-Item -Recurse -Force $Staging }
    Pop-Location
}
