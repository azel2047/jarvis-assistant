@echo off
setlocal
for %%I in ("%~dp0..\..") do set "ROOT_DIR=%%~fI"
if exist "%ROOT_DIR%\dist\JARVIS\JARVIS.exe" (
    "%ROOT_DIR%\dist\JARVIS\JARVIS.exe" %*
) else if exist "%ROOT_DIR%\target\jarvis-assistant-1.0.0.jar" (
    java "-Djarvis.home=%ROOT_DIR%" -jar "%ROOT_DIR%\target\jarvis-assistant-1.0.0.jar" %*
) else (
    echo Pre-built JAR not found. Run "mvn package -DskipTests" to build it.
    exit /b 1
)
exit /b %errorlevel%
