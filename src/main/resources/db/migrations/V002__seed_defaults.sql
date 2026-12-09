-- ============================================================================
-- J.A.R.V.I.S PostgreSQL Schema Migration V002 — Default Seed Data
-- ============================================================================

INSERT INTO users (username, display_name, preferred_language, timezone, personality_profile)
VALUES ('operator', 'Primary Operator', 'en', 'UTC', 'JARVIS_DEFAULT')
ON CONFLICT (username) DO NOTHING;

-- Default AI provider configurations (no plaintext keys; secret_key_ref references SecretManager)
INSERT INTO ai_provider_configs (provider_id, display_name, provider_type, base_url, default_model, vision_model, embedding_model, secret_key_ref, is_enabled)
VALUES
    ('ollama-local', 'Ollama Local Runtime', 'OLLAMA', 'http://127.0.0.1:11434', 'llama3.2:latest', 'llava:latest', 'nomic-embed-text', NULL, TRUE),
    ('cloud-openai', 'OpenAI-Compatible Cloud', 'OPENAI_COMPATIBLE', 'https://api.openai.com/v1', 'gpt-4o-mini', 'gpt-4o-mini', 'text-embedding-3-small', 'JARVIS_CLOUD_API_KEY', TRUE)
ON CONFLICT (provider_id) DO NOTHING;

-- Default Voice & Device settings for primary operator
INSERT INTO voice_settings (user_id, wake_phrase, wake_sensitivity, always_listening, stt_language, max_record_seconds, tts_engine, tts_voice, tts_speed, tts_volume, retain_audio)
SELECT id, 'Hey JARVIS', 0.65, FALSE, 'auto', 10, 'auto', 'default', 1.0, 0.85, FALSE
FROM users WHERE username = 'operator'
ON CONFLICT (user_id) DO NOTHING;

INSERT INTO device_settings (user_id, microphone_device_name, speaker_device_name, screen_capture_indicator, minimize_to_tray, launch_on_startup, quick_command_shortcut)
SELECT id, 'DEFAULT', 'DEFAULT', TRUE, TRUE, FALSE, 'Ctrl+Shift+Space'
FROM users WHERE username = 'operator'
ON CONFLICT (user_id) DO NOTHING;

-- Default Tool Permissions classified by LOW / MEDIUM / HIGH risk
INSERT INTO tool_permissions (tool_name, description, risk_level, is_enabled, require_confirmation)
VALUES
    ('open_application', 'Launch an authorized or registered desktop application', 'LOW', TRUE, FALSE),
    ('system_info', 'Query CPU, memory, disk, OS, and active process metrics', 'LOW', TRUE, FALSE),
    ('set_volume', 'Adjust system speaker volume or mute state', 'LOW', TRUE, FALSE),
    ('search_files', 'Search files and read metadata in user directories', 'LOW', TRUE, FALSE),
    ('read_file', 'Read text content from a user-selected document', 'LOW', TRUE, FALSE),
    ('capture_screen', 'Capture active screen or region for OCR/visual analysis', 'LOW', TRUE, FALSE),
    ('memory_store', 'Save or retrieve user memories and notes', 'LOW', TRUE, FALSE),
    ('web_intelligence', 'Query weather, news, timezone, or web search adapters', 'LOW', TRUE, FALSE),
    ('manage_reminder', 'Create, list, or dismiss personal reminders', 'LOW', TRUE, FALSE),
    ('create_folder', 'Create a new directory on the local filesystem', 'MEDIUM', TRUE, FALSE),
    ('copy_file', 'Copy files between local directories', 'MEDIUM', TRUE, FALSE),
    ('move_or_rename_file', 'Move or rename existing files (requests confirmation on overwrite)', 'MEDIUM', TRUE, TRUE),
    ('execute_workflow', 'Run an approved multi-step automation workflow', 'MEDIUM', TRUE, FALSE),
    ('close_application', 'Close or terminate a running desktop application', 'MEDIUM', TRUE, TRUE),
    ('lock_workstation', 'Lock the operating system session', 'MEDIUM', TRUE, TRUE),
    ('delete_file', 'Permanently delete a file or folder from disk', 'HIGH', TRUE, TRUE),
    ('run_shell_command', 'Execute a shell command on the host OS', 'HIGH', TRUE, TRUE),
    ('change_security_settings', 'Modify tool permissions or security policies', 'HIGH', TRUE, TRUE),
    ('external_publish', 'Send external messages or transfer sensitive content', 'HIGH', TRUE, TRUE)
ON CONFLICT (tool_name) DO NOTHING;

-- Seed default "Prepare Development Environment" workflow
INSERT INTO automation_workflows (user_id, name, description, trigger_phrase, is_enabled, requires_approval)
SELECT id,
       'Prepare Development Environment',
       'Verifies workspace directories, checks PostgreSQL port readiness, opens project workspace, and reports system readiness.',
       'prepare my development environment',
       TRUE,
       FALSE
FROM users WHERE username = 'operator'
ON CONFLICT (user_id, name) DO NOTHING;

INSERT INTO workflow_steps (workflow_id, step_order, step_name, action_type, parameters_json, condition_expr, max_retries, retry_delay_ms, requires_approval, risk_level)
SELECT w.id, 1, 'Verify Workspace Directory', 'CREATE_FOLDER', '{"path": "${user.home}/Projects"}', 'ALWAYS', 1, 500, FALSE, 'MEDIUM'
FROM automation_workflows w WHERE w.name = 'Prepare Development Environment'
ON CONFLICT (workflow_id, step_order) DO NOTHING;

INSERT INTO workflow_steps (workflow_id, step_order, step_name, action_type, parameters_json, condition_expr, max_retries, retry_delay_ms, requires_approval, risk_level)
SELECT w.id, 2, 'Check PostgreSQL Service Port', 'CHECK_PORT', '{"host": "127.0.0.1", "port": 5432}', 'PREVIOUS_SUCCESS', 2, 500, FALSE, 'LOW'
FROM automation_workflows w WHERE w.name = 'Prepare Development Environment'
ON CONFLICT (workflow_id, step_order) DO NOTHING;

INSERT INTO workflow_steps (workflow_id, step_order, step_name, action_type, parameters_json, condition_expr, max_retries, retry_delay_ms, requires_approval, risk_level)
SELECT w.id, 3, 'Capture System Telemetry Snapshot', 'SYSTEM_SNAPSHOT', '{}', 'ALWAYS', 0, 0, FALSE, 'LOW'
FROM automation_workflows w WHERE w.name = 'Prepare Development Environment'
ON CONFLICT (workflow_id, step_order) DO NOTHING;

INSERT INTO workflow_steps (workflow_id, step_order, step_name, action_type, parameters_json, condition_expr, max_retries, retry_delay_ms, requires_approval, risk_level)
SELECT w.id, 4, 'Dispatch Readiness Notification', 'NOTIFY', '{"title": "Development Environment Ready", "message": "Workspace directory verified and database port checked."}', 'PREVIOUS_SUCCESS', 0, 0, FALSE, 'LOW'
FROM automation_workflows w WHERE w.name = 'Prepare Development Environment'
ON CONFLICT (workflow_id, step_order) DO NOTHING;
