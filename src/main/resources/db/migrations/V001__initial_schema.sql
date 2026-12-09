-- ============================================================================
-- J.A.R.V.I.S PostgreSQL Schema Migration V001
-- Database: jarvis_assistant
-- Contains all 19 core entities with PKs, FKs, constraints, indexes, triggers
-- ============================================================================

CREATE OR REPLACE FUNCTION update_updated_at_column()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- 1. users
CREATE TABLE IF NOT EXISTS users (
    id BIGSERIAL PRIMARY KEY,
    username VARCHAR(100) NOT NULL UNIQUE,
    display_name VARCHAR(150) NOT NULL,
    preferred_language VARCHAR(16) NOT NULL DEFAULT 'en' CHECK (preferred_language IN ('en', 'id', 'auto')),
    timezone VARCHAR(64) NOT NULL DEFAULT 'UTC',
    personality_profile VARCHAR(64) NOT NULL DEFAULT 'JARVIS_DEFAULT',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 2. user_preferences
CREATE TABLE IF NOT EXISTS user_preferences (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    pref_key VARCHAR(128) NOT NULL,
    pref_value TEXT NOT NULL,
    category VARCHAR(64) NOT NULL DEFAULT 'GENERAL',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_user_pref_key UNIQUE (user_id, pref_key)
);

-- 3. conversations
CREATE TABLE IF NOT EXISTS conversations (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    title VARCHAR(255) NOT NULL,
    ai_mode VARCHAR(32) NOT NULL DEFAULT 'HYBRID' CHECK (ai_mode IN ('LOCAL', 'CLOUD', 'HYBRID')),
    provider_name VARCHAR(100),
    model_name VARCHAR(128),
    summary TEXT,
    is_pinned BOOLEAN NOT NULL DEFAULT FALSE,
    is_archived BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 4. messages
CREATE TABLE IF NOT EXISTS messages (
    id BIGSERIAL PRIMARY KEY,
    conversation_id BIGINT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    role VARCHAR(32) NOT NULL CHECK (role IN ('SYSTEM', 'USER', 'ASSISTANT', 'TOOL')),
    content TEXT NOT NULL,
    provider_used VARCHAR(100),
    model_used VARCHAR(128),
    tool_name VARCHAR(128),
    tool_Input_json TEXT,
    tool_status VARCHAR(32) CHECK (tool_status IS NULL OR tool_status IN ('PENDING', 'SUCCESS', 'FAILED', 'REJECTED')),
    latency_ms BIGINT NOT NULL DEFAULT 0 CHECK (latency_ms >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 5. memories
CREATE TABLE IF NOT EXISTS memories (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    category VARCHAR(64) NOT NULL CHECK (category IN (
        'USER_PREFERENCE',
        'PERSONAL_PROFILE',
        'PROJECT',
        'IMPORTANT_FACT',
        'CONVERSATION_SUMMARY',
        'USER_NOTE',
        'FREQUENT_COMMAND',
        'TASK_HISTORY'
    )),
    memory_key VARCHAR(192) NOT NULL,
    content TEXT NOT NULL,
    importance INT NOT NULL DEFAULT 5 CHECK (importance BETWEEN 1 AND 10),
    source VARCHAR(100) NOT NULL DEFAULT 'CONVERSATION',
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_user_memory_cat_key UNIQUE (user_id, category, memory_key)
);

-- 6. memory_embeddings
CREATE TABLE IF NOT EXISTS memory_embeddings (
    id BIGSERIAL PRIMARY KEY,
    memory_id BIGINT NOT NULL UNIQUE REFERENCES memories(id) ON DELETE CASCADE,
    embedding_model VARCHAR(128) NOT NULL,
    dimensions INT NOT NULL CHECK (dimensions > 0),
    vector_json TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 7. projects
CREATE TABLE IF NOT EXISTS projects (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name VARCHAR(150) NOT NULL,
    root_path TEXT NOT NULL,
    ide_command VARCHAR(255),
    description TEXT,
    tech_stack VARCHAR(255),
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'PAUSED', 'COMPLETED', 'ARCHIVED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_user_project_name UNIQUE (user_id, name)
);

-- 8. tasks
CREATE TABLE IF NOT EXISTS tasks (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    project_id BIGINT REFERENCES projects(id) ON DELETE SET NULL,
    title VARCHAR(255) NOT NULL,
    description TEXT,
    priority VARCHAR(16) NOT NULL DEFAULT 'MEDIUM' CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    status VARCHAR(32) NOT NULL DEFAULT 'TODO' CHECK (status IN ('TODO', 'IN_PROGRESS', 'DONE', 'CANCELLED')),
    due_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 9. reminders
CREATE TABLE IF NOT EXISTS reminders (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    title VARCHAR(255) NOT NULL,
    notes TEXT,
    remind_at TIMESTAMPTZ NOT NULL,
    is_triggered BOOLEAN NOT NULL DEFAULT FALSE,
    is_dismissed BOOLEAN NOT NULL DEFAULT FALSE,
    recurrence VARCHAR(32) NOT NULL DEFAULT 'NONE' CHECK (recurrence IN ('NONE', 'DAILY', 'WEEKLY', 'WEEKDAYS')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 10. automation_workflows
CREATE TABLE IF NOT EXISTS automation_workflows (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name VARCHAR(160) NOT NULL,
    description TEXT,
    trigger_phrase VARCHAR(255),
    schedule_cron VARCHAR(64),
    is_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    requires_approval BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_user_workflow_name UNIQUE (user_id, name)
);

-- 11. workflow_steps
CREATE TABLE IF NOT EXISTS workflow_steps (
    id BIGSERIAL PRIMARY KEY,
    workflow_id BIGINT NOT NULL REFERENCES automation_workflows(id) ON DELETE CASCADE,
    step_order INT NOT NULL CHECK (step_order >= 1),
    step_name VARCHAR(160) NOT NULL,
    action_type VARCHAR(64) NOT NULL,
    parameters_json TEXT NOT NULL DEFAULT '{}',
    condition_expr VARCHAR(255) NOT NULL DEFAULT 'ALWAYS',
    max_retries INT NOT NULL DEFAULT 0 CHECK (max_retries BETWEEN 0 AND 10),
    retry_delay_ms INT NOT NULL DEFAULT 1000 CHECK (retry_delay_ms >= 0),
    requires_approval BOOLEAN NOT NULL DEFAULT FALSE,
    risk_level VARCHAR(16) NOT NULL DEFAULT 'LOW' CHECK (risk_level IN ('LOW', 'MEDIUM', 'HIGH')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_workflow_step_order UNIQUE (workflow_id, step_order)
);

-- 12. workflow_executions
CREATE TABLE IF NOT EXISTS workflow_executions (
    id BIGSERIAL PRIMARY KEY,
    workflow_id BIGINT NOT NULL REFERENCES automation_workflows(id) ON DELETE CASCADE,
    triggered_by VARCHAR(64) NOT NULL DEFAULT 'MANUAL',
    status VARCHAR(32) NOT NULL CHECK (status IN ('RUNNING', 'AWAITING_APPROVAL', 'COMPLETED', 'FAILED', 'CANCELLED')),
    steps_completed INT NOT NULL DEFAULT 0 CHECK (steps_completed >= 0),
    total_steps INT NOT NULL DEFAULT 0 CHECK (total_steps >= 0),
    execution_log TEXT NOT NULL DEFAULT '',
    error_message TEXT,
    started_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 13. tool_permissions
CREATE TABLE IF NOT EXISTS tool_permissions (
    id BIGSERIAL PRIMARY KEY,
    tool_name VARCHAR(128) NOT NULL UNIQUE,
    description TEXT NOT NULL,
    risk_level VARCHAR(16) NOT NULL CHECK (risk_level IN ('LOW', 'MEDIUM', 'HIGH')),
    is_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    require_confirmation BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 14. action_approvals
CREATE TABLE IF NOT EXISTS action_approvals (
    id BIGSERIAL PRIMARY KEY,
    tool_name VARCHAR(128) NOT NULL,
    risk_level VARCHAR(16) NOT NULL CHECK (risk_level IN ('LOW', 'MEDIUM', 'HIGH')),
    action_summary TEXT NOT NULL,
    parameters_redacted TEXT,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED')),
    requested_by VARCHAR(64) NOT NULL DEFAULT 'AI_CORE',
    decided_by VARCHAR(64),
    decided_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 15. application_registry
CREATE TABLE IF NOT EXISTS application_registry (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    app_name VARCHAR(150) NOT NULL,
    alias_keywords VARCHAR(255),
    executable_path TEXT NOT NULL,
    arguments VARCHAR(255),
    os_platform VARCHAR(32) NOT NULL CHECK (os_platform IN ('ALL', 'LINUX', 'MACOS', 'WINDOWS')),
    is_favorite BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_user_app_name_os UNIQUE (user_id, app_name, os_platform)
);

-- 16. system_activity_logs
CREATE TABLE IF NOT EXISTS system_activity_logs (
    id BIGSERIAL PRIMARY KEY,
    event_category VARCHAR(64) NOT NULL,
    event_action VARCHAR(128) NOT NULL,
    risk_level VARCHAR(16) NOT NULL DEFAULT 'LOW' CHECK (risk_level IN ('LOW', 'MEDIUM', 'HIGH')),
    outcome VARCHAR(32) NOT NULL CHECK (outcome IN ('SUCCESS', 'FAILURE', 'DENIED', 'INFO')),
    details_redacted TEXT NOT NULL,
    actor VARCHAR(64) NOT NULL DEFAULT 'SYSTEM',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 17. ai_provider_configs (NOTE: stores ONLY encrypted secret reference, NEVER plaintext API keys!)
CREATE TABLE IF NOT EXISTS ai_provider_configs (
    id BIGSERIAL PRIMARY KEY,
    provider_id VARCHAR(64) NOT NULL UNIQUE,
    display_name VARCHAR(128) NOT NULL,
    provider_type VARCHAR(32) NOT NULL CHECK (provider_type IN ('OLLAMA', 'OPENAI_COMPATIBLE')),
    base_url TEXT NOT NULL,
    default_model VARCHAR(128) NOT NULL,
    vision_model VARCHAR(128),
    embedding_model VARCHAR(128),
    secret_key_ref VARCHAR(128),
    is_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    timeout_seconds INT NOT NULL DEFAULT 60 CHECK (timeout_seconds BETWEEN 5 AND 600),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 18. voice_settings
CREATE TABLE IF NOT EXISTS voice_settings (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    wake_phrase VARCHAR(64) NOT NULL DEFAULT 'Hey JARVIS',
    wake_sensitivity DOUBLE PRECISION NOT NULL DEFAULT 0.65 CHECK (wake_sensitivity BETWEEN 0.1 AND 0.99),
    always_listening BOOLEAN NOT NULL DEFAULT FALSE,
    stt_language VARCHAR(16) NOT NULL DEFAULT 'auto' CHECK (stt_language IN ('auto', 'en', 'id')),
    max_record_seconds INT NOT NULL DEFAULT 10 CHECK (max_record_seconds BETWEEN 2 AND 60),
    tts_engine VARCHAR(32) NOT NULL DEFAULT 'auto',
    tts_voice VARCHAR(128) NOT NULL DEFAULT 'default',
    tts_speed DOUBLE PRECISION NOT NULL DEFAULT 1.0 CHECK (tts_speed BETWEEN 0.5 AND 2.5),
    tts_volume DOUBLE PRECISION NOT NULL DEFAULT 0.85 CHECK (tts_volume BETWEEN 0.0 AND 1.0),
    retain_audio BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 19. device_settings
CREATE TABLE IF NOT EXISTS device_settings (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    microphone_device_name VARCHAR(255) NOT NULL DEFAULT 'DEFAULT',
    speaker_device_name VARCHAR(255) NOT NULL DEFAULT 'DEFAULT',
    screen_capture_indicator BOOLEAN NOT NULL DEFAULT TRUE,
    minimize_to_tray BOOLEAN NOT NULL DEFAULT TRUE,
    launch_on_startup BOOLEAN NOT NULL DEFAULT FALSE,
    quick_command_shortcut VARCHAR(64) NOT NULL DEFAULT 'Ctrl+Shift+Space',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Indexes for query performance
CREATE INDEX IF NOT EXISTS idx_conversations_user_updated ON conversations(user_id, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_messages_conversation_created ON messages(conversation_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_memories_user_category ON memories(user_id, category);
CREATE INDEX IF NOT EXISTS idx_memories_search ON memories(user_id, memory_key);
CREATE INDEX IF NOT EXISTS idx_reminders_due ON reminders(user_id, is_triggered, remind_at);
CREATE INDEX IF NOT EXISTS idx_workflow_executions_wf ON workflow_executions(workflow_id, started_at DESC);
CREATE INDEX IF NOT EXISTS idx_action_approvals_status ON action_approvals(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_activity_logs_created ON system_activity_logs(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_activity_logs_category ON system_activity_logs(event_category, outcome);

-- Attach updated_at triggers to all 19 tables
DO $$
DECLARE
    tbl TEXT;
BEGIN
    FOREACH tbl IN ARRAY ARRAY[
        'users', 'user_preferences', 'conversations', 'messages',
        'memories', 'memory_embeddings', 'projects', 'tasks',
        'reminders', 'automation_workflows', 'workflow_steps', 'workflow_executions',
        'tool_permissions', 'action_approvals', 'application_registry',
        'system_activity_logs', 'ai_provider_configs', 'voice_settings', 'device_settings'
    ]
    LOOP
        EXECUTE format('DROP TRIGGER IF EXISTS trg_%I_updated_at ON %I;', tbl, tbl);
        EXECUTE format(
            'CREATE TRIGGER trg_%I_updated_at BEFORE UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();',
            tbl, tbl
        );
    END LOOP;
END $$;
