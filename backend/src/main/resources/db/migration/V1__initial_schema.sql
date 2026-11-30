-- DueWise Cloud Platform - V1 Initial PostgreSQL Schema
-- All tenant-owned records include user_id for strict tenant isolation.
-- Raw email bodies are NEVER persisted in cloud storage.

CREATE TABLE users (
    id UUID PRIMARY KEY,
    email VARCHAR(320) NOT NULL UNIQUE,
    password_hash VARCHAR(120) NOT NULL,
    display_name VARCHAR(120),
    timezone VARCHAR(64) NOT NULL DEFAULT 'UTC',
    default_currency VARCHAR(8) NOT NULL DEFAULT 'INR',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted_at TIMESTAMP WITH TIME ZONE
);

CREATE INDEX idx_users_active_email ON users (email, deleted_at);

CREATE TABLE gmail_accounts (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    gmail_email VARCHAR(320) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    all_inbox_scan_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    disconnected_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_gmail_accounts_user_email UNIQUE (user_id, gmail_email)
);

CREATE INDEX idx_gmail_accounts_user_id ON gmail_accounts (user_id);
CREATE INDEX idx_gmail_accounts_email_active ON gmail_accounts (gmail_email, disconnected_at);

CREATE TABLE oauth_states (
    state VARCHAR(128) PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    code_verifier VARCHAR(128) NOT NULL,
    redirect_after VARCHAR(512),
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    consumed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_oauth_states_user_expires ON oauth_states (user_id, expires_at);

CREATE TABLE oauth_credentials (
    id UUID PRIMARY KEY,
    gmail_account_id UUID NOT NULL UNIQUE REFERENCES gmail_accounts(id) ON DELETE CASCADE,
    encrypted_refresh_token BYTEA NOT NULL,
    encrypted_dek BYTEA NOT NULL,
    encryption_iv BYTEA NOT NULL,
    kms_key_version VARCHAR(512) NOT NULL,
    scope TEXT NOT NULL,
    token_status VARCHAR(32) NOT NULL DEFAULT 'VALID',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE gmail_sync_state (
    gmail_account_id UUID PRIMARY KEY REFERENCES gmail_accounts(id) ON DELETE CASCADE,
    last_history_id BIGINT,
    watch_expiration_at TIMESTAMP WITH TIME ZONE,
    last_sync_started_at TIMESTAMP WITH TIME ZONE,
    last_sync_completed_at TIMESTAMP WITH TIME ZONE,
    last_sync_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    last_error_code VARCHAR(64),
    last_error_message VARCHAR(512),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_gmail_sync_state_watch_exp ON gmail_sync_state (watch_expiration_at);

CREATE TABLE due_items (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    gmail_account_id UUID REFERENCES gmail_accounts(id) ON DELETE SET NULL,
    title VARCHAR(255) NOT NULL,
    amount NUMERIC(14, 2) NOT NULL,
    currency_symbol VARCHAR(8) NOT NULL DEFAULT '₹',
    category VARCHAR(32) NOT NULL,
    due_date_ms BIGINT,
    billing_cycle VARCHAR(32) NOT NULL DEFAULT 'ONE_TIME',
    source_type VARCHAR(32) NOT NULL,
    source_sender VARCHAR(255) NOT NULL DEFAULT '',
    note TEXT NOT NULL DEFAULT '',
    is_paid_or_completed BOOLEAN NOT NULL DEFAULT FALSE,
    source_fingerprint VARCHAR(128) NOT NULL,
    merged_count INT NOT NULL DEFAULT 1,
    source_badges VARCHAR(128) NOT NULL DEFAULT '',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_due_items_user_fingerprint UNIQUE (user_id, source_fingerprint)
);

CREATE INDEX idx_due_items_user_category_status ON due_items (user_id, category, is_paid_or_completed);
CREATE INDEX idx_due_items_user_updated ON due_items (user_id, updated_at);

CREATE TABLE gmail_message_refs (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    gmail_account_id UUID NOT NULL REFERENCES gmail_accounts(id) ON DELETE CASCADE,
    gmail_message_id VARCHAR(128) NOT NULL,
    history_id BIGINT,
    internal_date_ms BIGINT,
    parser_version INT NOT NULL,
    matched_due_item_id UUID REFERENCES due_items(id) ON DELETE SET NULL,
    processed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_gmail_message_refs_acct_msg UNIQUE (gmail_account_id, gmail_message_id)
);

CREATE INDEX idx_gmail_message_refs_user_acct ON gmail_message_refs (user_id, gmail_account_id);

CREATE TABLE payment_references (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    due_item_id UUID NOT NULL REFERENCES due_items(id) ON DELETE CASCADE,
    ref_key VARCHAR(128) NOT NULL,
    ref_type VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_payment_references_item_key UNIQUE (user_id, due_item_id, ref_key)
);

CREATE INDEX idx_payment_references_user_key ON payment_references (user_id, ref_key);

CREATE TABLE sync_jobs (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    gmail_account_id UUID NOT NULL REFERENCES gmail_accounts(id) ON DELETE CASCADE,
    job_type VARCHAR(32) NOT NULL,
    idempotency_key VARCHAR(160) NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    attempt_count INT NOT NULL DEFAULT 0,
    max_attempts INT NOT NULL DEFAULT 5,
    next_run_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at TIMESTAMP WITH TIME ZONE,
    finished_at TIMESTAMP WITH TIME ZONE,
    last_error VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_sync_jobs_status_next_run ON sync_jobs (status, next_run_at);
CREATE INDEX idx_sync_jobs_user_acct ON sync_jobs (user_id, gmail_account_id);

CREATE TABLE notification_events (
    id UUID PRIMARY KEY,
    pubsub_message_id VARCHAR(160) NOT NULL UNIQUE,
    gmail_email VARCHAR(320) NOT NULL,
    history_id BIGINT NOT NULL,
    received_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processed_at TIMESTAMP WITH TIME ZONE,
    status VARCHAR(32) NOT NULL DEFAULT 'RECEIVED',
    error_detail VARCHAR(512)
);

CREATE INDEX idx_notification_events_email_history ON notification_events (gmail_email, history_id);

CREATE TABLE audit_logs (
    id UUID PRIMARY KEY,
    user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    gmail_account_id UUID,
    action VARCHAR(64) NOT NULL,
    actor VARCHAR(64) NOT NULL,
    ip_address VARCHAR(64),
    metadata_json TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_audit_logs_user_created ON audit_logs (user_id, created_at);

CREATE TABLE device_registrations (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    fcm_token VARCHAR(512) NOT NULL UNIQUE,
    platform VARCHAR(32) NOT NULL DEFAULT 'ANDROID',
    app_version VARCHAR(32) NOT NULL DEFAULT '',
    last_seen_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    revoked_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_device_registrations_user_id ON device_registrations (user_id);
