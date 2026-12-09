# J.A.R.V.I.S PostgreSQL Entity-Relationship Diagram (ERD)

Database Name: `jarvis_assistant`  
Migration Tracking Table: `schema_migrations` (`version`, `filename`, `checksum`, `applied_at`)

All 19 domain tables enforce primary keys, foreign keys with appropriate `ON DELETE CASCADE` / `ON DELETE SET NULL` rules, check constraints, unique constraints, performance indexes, and automatic `updated_at` PL/pgSQL triggers. Plaintext API keys and raw voice recordings are **never** stored in PostgreSQL.

```mermaid
erDiagram
    users ||--o{ user_preferences : "has"
    users ||--o{ conversations : "owns"
    conversations ||--o{ messages : "contains"
    users ||--o{ memories : "stores"
    memories ||--o| memory_embeddings : "vectorized_by"
    users ||--o{ projects : "manages"
    users ||--o{ tasks : "tracks"
    projects ||--o{ tasks : "groups"
    users ||--o{ reminders : "schedules"
    users ||--o{ automation_workflows : "defines"
    automation_workflows ||--o{ workflow_steps : "executes"
    automation_workflows ||--o{ workflow_executions : "logs"
    users ||--o{ application_registry : "registers"
    users ||--|| voice_settings : "configures"
    users ||--|| device_settings : "configures"

    users {
        bigserial id PK
        varchar username UK
        varchar display_name
        varchar preferred_language
        varchar timezone
        varchar personality_profile
        boolean is_active
        timestamptz created_at
        timestamptz updated_at
    }

    user_preferences {
        bigserial id PK
        bigint user_id FK
        varchar pref_key
        text pref_value
        varchar category
        timestamptz created_at
        timestamptz updated_at
    }

    conversations {
        bigserial id PK
        bigint user_id FK
        varchar title
        varchar ai_mode
        varchar provider_name
        varchar model_name
        text summary
        boolean is_pinned
        boolean is_archived
        timestamptz created_at
        timestamptz updated_at
    }

    messages {
        bigserial id PK
        bigint conversation_id FK
        varchar role
        text content
        varchar provider_used
        varchar model_used
        varchar tool_name
        text tool_input_json
        varchar tool_status
        bigint latency_ms
        timestamptz created_at
        timestamptz updated_at
    }

    memories {
        bigserial id PK
        bigint user_id FK
        varchar category
        varchar memory_key
        text content
        int importance
        varchar source
        timestamptz expires_at
        timestamptz created_at
        timestamptz updated_at
    }

    memory_embeddings {
        bigserial id PK
        bigint memory_id FK
        varchar embedding_model
        int dimensions
        text vector_json
        timestamptz created_at
        timestamptz updated_at
    }

    projects {
        bigserial id PK
        bigint user_id FK
        varchar name
        text root_path
        varchar ide_command
        text description
        varchar tech_stack
        varchar status
        timestamptz created_at
        timestamptz updated_at
    }

    tasks {
        bigserial id PK
        bigint user_id FK
        bigint project_id FK
        varchar title
        text description
        varchar priority
        varchar status
        timestamptz due_at
        timestamptz created_at
        timestamptz updated_at
    }

    reminders {
        bigserial id PK
        bigint user_id FK
        varchar title
        text notes
        timestamptz remind_at
        boolean is_triggered
        boolean is_dismissed
        varchar recurrence
        timestamptz created_at
        timestamptz updated_at
    }

    automation_workflows {
        bigserial id PK
        bigint user_id FK
        varchar name
        text description
        varchar trigger_phrase
        varchar schedule_cron
        boolean is_enabled
        boolean requires_approval
        timestamptz created_at
        timestamptz updated_at
    }

    workflow_steps {
        bigserial id PK
        bigint workflow_id FK
        int step_order
        varchar step_name
        varchar action_type
        text parameters_json
        varchar condition_expr
        int max_retries
        int retry_delay_ms
        boolean requires_approval
        varchar risk_level
        timestamptz created_at
        timestamptz updated_at
    }

    workflow_executions {
        bigserial id PK
        bigint workflow_id FK
        varchar triggered_by
        varchar status
        int steps_completed
        int total_steps
        text execution_log
        text error_message
        timestamptz started_at
        timestamptz finished_at
        timestamptz created_at
        timestamptz updated_at
    }

    tool_permissions {
        bigserial id PK
        varchar tool_name UK
        text description
        varchar risk_level
        boolean is_enabled
        boolean require_confirmation
        timestamptz created_at
        timestamptz updated_at
    }

    action_approvals {
        bigserial id PK
        varchar tool_name
        varchar risk_level
        text action_summary
        text parameters_redacted
        varchar status
        varchar requested_by
        varchar decided_by
        timestamptz decided_at
        timestamptz created_at
        timestamptz updated_at
    }

    application_registry {
        bigserial id PK
        bigint user_id FK
        varchar app_name
        varchar alias_keywords
        text executable_path
        varchar arguments
        varchar os_platform
        boolean is_favorite
        timestamptz created_at
        timestamptz updated_at
    }

    system_activity_logs {
        bigserial id PK
        varchar event_category
        varchar event_action
        varchar risk_level
        varchar outcome
        text details_redacted
        varchar actor
        timestamptz created_at
        timestamptz updated_at
    }

    ai_provider_configs {
        bigserial id PK
        varchar provider_id UK
        varchar display_name
        varchar provider_type
        text base_url
        varchar default_model
        varchar vision_model
        varchar embedding_model
        varchar secret_key_ref
        boolean is_enabled
        int timeout_seconds
        timestamptz created_at
        timestamptz updated_at
    }

    voice_settings {
        bigserial id PK
        bigint user_id FK
        varchar wake_phrase
        float wake_sensitivity
        boolean always_listening
        varchar stt_language
        int max_record_seconds
        varchar tts_engine
        varchar tts_voice
        float tts_speed
        float tts_volume
        boolean retain_audio
        timestamptz created_at
        timestamptz updated_at
    }

    device_settings {
        bigserial id PK
        bigint user_id FK
        varchar microphone_device_name
        varchar speaker_device_name
        boolean screen_capture_indicator
        boolean minimize_to_tray
        boolean launch_on_startup
        varchar quick_command_shortcut
        timestamptz created_at
        timestamptz updated_at
    }
```

## Migration V003
`ai_provider_configs.provider_type` now allows `OLLAMA_CLOUD`; seeds `ollama-cloud` (`https://ollama.com/v1`, `secret_key_ref=JARVIS_OLLAMA_CLOUD_API_KEY`). Migrations: V001 base, V002 extensions, V003 Ollama Cloud.
