@echo off
REM ============================================================================
REM J.A.R.V.I.S Desktop Launcher (Windows 10/11)
REM ============================================================================
set ROOT_DIR=%~dp0..\..
if exist "%ROOT_DIR%\dist\JARVIS\JARVIS.exe" (
    "%ROOT_DIR%\dist\JARVIS\JARVIS.exe" %*
) else if exist "%ROOT_DIR%\target\jarvis-assistant-1.0.0.jar" (
    java -jar "%ROOT_DIR%\target\jarvis-assistant-1.0.0.jar" %*
) else (
    echo Pre-built JAR not found. Run "mvn package -DskipTests" to generate the executable bundle.
    exit /b 1
)
