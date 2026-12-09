# API CONFIGURATION

## Ollama Cloud (direct)
- Endpoint `https://ollama.com/v1`, `Authorization: Bearer <key>`, OpenAI-compatible `/chat/completions` (SSE streaming), `/models` discovery (falls back to `/api/tags`).
- Create a key in your ollama.com account. Enter it in **08 AI Configuration → Ollama Cloud** (password field, never displayed), or set `JARVIS_OLLAMA_CLOUD_API_KEY` / `OLLAMA_API_KEY`.
- "Test Connection & Discover Models" performs the real call. This was **not** executed during the audit (no key supplied); only mock-server tests ran.
- Default model `gpt-oss:120b`; timeout configurable (5–300 s). Errors 401/403/404/429/timeouts produce explanatory, key-redacted messages.

## Generic OpenAI-compatible
Same screen, "Cloud AI Provider": base URL, model, key (`JARVIS_CLOUD_API_KEY` / `OPENAI_API_KEY`). Choose which cloud provider is active with the "Active cloud provider" selector.

## Ollama Local
Base URL default `http://localhost:11434`; `ollama pull <model>` first. If unreachable JARVIS reports local inference is unavailable.

## Credential storage order
1. Environment variable. 2. Native keyring (macOS Keychain, Windows Credential Manager, Linux Secret Service via `secret-tool`). 3. AES-256-GCM vault fallback (see SECURITY.md). Plaintext keys in config/.env are migrated into storage; the config service refuses to write sensitive keys.

## Routing
LOCAL / CLOUD / HYBRID. Hybrid sends to cloud only when allowed in settings and the prompt passes the privacy filter; cloud failure falls back to local; no fabricated answers when providers are offline.
