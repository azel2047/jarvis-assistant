# J.A.R.V.I.S Security & Privacy Architecture

## 1. Risk Classification & Mandatory Confirmation

Every registered tool and system capability is governed by `ToolPermissionRegistry` and enforced synchronously by `PermissionManager` prior to execution:

- **LOW RISK** (Auto-approved when enabled):
  - `open_application`, `system_info`, `set_volume`, `search_files`, `read_file`, `capture_screen`, `memory_store`, `web_intelligence`, `manage_reminder`.
- **MEDIUM RISK** (Audited; confirmation configurable and enabled by default for state-altering operations):
  - `create_folder`, `copy_file`, `move_or_rename_file`, `execute_workflow`, `close_application`, `lock_workstation`.
- **HIGH RISK** (**Mandatory explicit user confirmation — cannot be downgraded or bypassed by an LLM**):
  - `delete_file`, `run_shell_command`, `change_security_settings`, `external_publish`, and any unknown/unregistered dynamic tool name.

If an approval prompt is rejected or times out, `ActionApprovalService` denies execution and records a `DENIED` audit entry in `system_activity_logs`.

## 2. Encrypted Credential Management (`SecretManager`)

- API keys and database passwords entered through the UI are encrypted using **AES-256-GCM** with random 96-bit IVs and a 256-bit key derived via **PBKDF2-HMAC-SHA256** (120,000 iterations), stored with `0600` owner-only POSIX file permissions under `~/.jarvis/security/`.
- `ai_provider_configs` in PostgreSQL stores only `secret_key_ref` (e.g., `JARVIS_CLOUD_API_KEY`), **never** raw secrets.
- `SecureConfigurationService` throws a `SecurityException` if any caller attempts to store an API key in plaintext properties.
- `SecretManager.redact(...)` automatically scrubs active secret values and generic credential tokens (`sk-...`, `Bearer ...`, `api_key=...`) from conversation transcripts, UI outputs, and `system_activity_logs`.

## 3. Prompt Injection & Untrusted Data Defense (`PromptInjectionGuard`)

- External inputs (OCR text extracted from screenshots, read files, RSS/web search snippets) are inspected by `PromptInjectionGuard` before entering `ContextBuilder`.
- Embedded `tool_call` fences inside external data are neutralized and isolated within `<UNTRUSTED_EXTERNAL_DATA>` boundaries.
- Tool arguments containing privilege-escalation or security-bypass directives are rejected by `PermissionManager`.
- `RssNewsAdapter` disables XML `DOCTYPE` declarations (`disallow-doctype-decl`) to prevent XXE attacks.

## 4. Voice & Screen Privacy Guarantees

- **Local Wake-Word Only**: Always-listening mode runs `openWakeWord` locally on 16kHz PCM frames; continuous microphone audio is never transmitted to cloud services.
- **Zero Audio Retention**: `MicrophoneService` deletes temporary WAV buffers in a `finally` block immediately after `whisper.cpp` transcription (`retain_audio = FALSE` by default).
- **Memory Secret Filtering**: `MemoryExtractor` refuses to persist utterances containing passwords, API keys, bearer tokens, or payment card numbers.
- **On-Demand Screen Capture**: `ScreenCaptureService` never captures the screen continuously in the background, displays an active capture state badge, and deletes ephemeral captures immediately unless the operator explicitly checks *Save Screenshot to History*.

## Credential storage (updated)
Order: env var → native keyring (Keychain / Credential Manager / Secret Service) → AES-256-GCM vault fallback.
**Fallback limitations:** the vault key lives in `~/.jarvis/security/.vault.key` next to the vault, so it protects against casual disclosure and accidental commits, not against an attacker with the user's file access; no hardware binding. Set `JARVIS_MASTER_KEY` to avoid on-disk key. Secrets are redacted from logs/diagnostics and never written to the DB (only a key reference) or user config.
