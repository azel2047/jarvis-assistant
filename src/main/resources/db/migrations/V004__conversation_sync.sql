CREATE TABLE IF NOT EXISTS conversation_sync_operations (
    operation_id UUID PRIMARY KEY,
    operation_kind VARCHAR(16) NOT NULL CHECK (operation_kind IN ('CREATE', 'MESSAGE', 'DELETE', 'METADATA')),
    result_id BIGINT,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
