# Desktop setup

## Build and package

Use JDK 21 and Maven. Build on the target operating system and CPU architecture; JavaFX native libraries are platform-specific.

- macOS: `bash scripts/packaging/package_macos.sh` produces an unsigned DMG in `dist/`. Install the app from the DMG. Signing/notarization and microphone/accessibility/screen-recording permissions are not automated.
- Linux: `bash scripts/packaging/package_linux.sh` produces `dist/JARVIS/bin/JARVIS`. A graphical session and JavaFX system libraries are required. Wayland may restrict screen capture and desktop input.
- Windows: `powershell -File scripts/packaging/package_windows.ps1` produces `dist\JARVIS\JARVIS.exe`. This is an app-image, not an installer. Signing is not configured.

Move an existing app-image before rebuilding. Scripts do not delete installed bundles. Packaging skips tests: run the test suite separately before distribution. These scripts have not been verified as signed release installers; Windows/Linux interactive behavior still needs host testing.

The package includes the Python voice source directory beside the application JAR, inside jpackage input. It does **not** include Python, virtual environments, voice models, PostgreSQL, Ollama, whisper.cpp or Piper binaries. No model downloads occur during packaging. Follow `MODEL_AND_VOICE_SETUP.md` for those dependencies. Set `JARVIS_PYTHON` to the absolute interpreter path; set model/binary configuration to absolute paths. User-writable dependencies belong outside the installed app.

Source launchers under `scripts/launch/` locate the checkout from their own path. Voice resources resolve relative to the JAR (or Maven checkout), not the shell working directory. `JARVIS_HOME` or `-Djarvis.home=/absolute/path` overrides the resource root; an explicit absolute sidecar path is preserved. This path handling covers the sidecar, not arbitrary relative paths in custom model configuration.

## Backup behavior

Settings exports version 1 JSON from a live PostgreSQL transaction: conversations/messages, memories, projects/tasks, reminders, workflows/steps, `ui.theme`, non-security voice/device settings. No RAM fallback is described as a database backup. Offline export fails and leaves an existing backup untouched.

Export uses a table/column allowlist. API provider configuration, vaults, approvals/permissions, audio, screen captures, embeddings, execution logs, tool input payloads and local property files are excluded. Recognizable credentials, sensitive JSON field values and secrets known to the current SecretManager are redacted. Arbitrary secrets written in free text cannot be guaranteed absent. **The archive is plaintext; protect it as private data.** POSIX exports are owner-only; Windows permissions inherit the destination directory ACL.

Export asks before replacing a file, then atomically renames a temporary file. Filesystems without atomic replacement fail instead of silently performing a partial overwrite. Import validates the entire bounded JSON file before a database transaction; any SQL error rolls back all inserted records. Unknown schema versions/fields and legacy memory-only JSON are rejected without changing data.

Import creates new copies owned by the active user and remaps foreign keys. Memory keys, project names and workflow names receive restore suffixes, including when their original keys already exist. Existing settings win; missing allowlisted settings are inserted. Workflows remain disabled, steps require approval, reminders remain dismissed until reviewed. Importing twice creates two sets of copies. Restart JARVIS after import to refresh cached services. Only import trusted archives: stored text and workflow actions are not independently verified as safe.

Unsynchronized offline journal entries are not part of the database archive. The conversation journal is owner-only plaintext, not encrypted. It retains the latest 200 acknowledged operations plus all pending operations; synchronization runs during service operations, not on a background timer.

## Desktop actions and verification

The desktop panel uses a local snapshot of the default monitor. Current input supports ASCII text up to 256 characters, no shell commands, key chords or clipboard access. Each request is limited to three steps; every input action requires approval. Windows/Linux interactive behavior has not been verified.

CI runs Java 21 headless tests on Linux, macOS and Windows, excluding native JavaFX UI and voice/OCR integration suites. PostgreSQL integration runs separately on Linux against PostgreSQL 16; the workflow fails if its database tests skip. Those jobs do not prove microphone, OCR, accessibility, tray, global hotkey or packaging functionality. Verify those on each release host. Backup tests use mocked JDBC; real archive round-trip coverage still needs a dedicated database fixture.
