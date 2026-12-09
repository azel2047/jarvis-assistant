-- ============================================================================
-- J.A.R.V.I.S PostgreSQL Schema Migration V003 — Direct Ollama Cloud Support
-- Adds OLLAMA_CLOUD provider type and seeds https://ollama.com/v1 config
-- (No plaintext API keys stored; secret_key_ref points to SecretManager)
-- ============================================================================

ALTER TABLE ai_provider_configs
    DROP CONSTRAINT IF EXISTS ai_provider_configs_provider_type_check;

ALTER TABLE ai_provider_configs
    ADD CONSTRAINT ai_provider_configs_provider_type_check
    CHECK (provider_type IN ('OLLAMA', 'OLLAMA_CLOUD', 'OPENAI_COMPATIBLE'));

INSERT INTO ai_provider_configs (
    provider_id,
    display_name,
    provider_type,
    base_url,
    default_model,
    vision_model,
    embedding_model,
    secret_key_ref,
    is_enabled,
    timeout_seconds
)
VALUES (
    'ollama-cloud',
    'Ollama Cloud (ollama.com)',
    'OLLAMA_CLOUD',
    'https://ollama.com/v1',
    'gpt-oss:120b',
    'llama3.2-vision:90b',
    'nomic-embed-text',
    'JARVIS_OLLAMA_CLOUD_API_KEY',
    TRUE,
    60
)
ON CONFLICT (provider_id) DO NOTHING;
