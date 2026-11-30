-- DueWise Cloud Platform - V4 Session Refresh Tokens, FCM Notification Preferences & Incremental Sync
-- Additive, non-destructive migration compatible with PostgreSQL and H2 PostgreSQL mode.

CREATE TABLE user_refresh_tokens (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash VARCHAR(128) NOT NULL UNIQUE,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_user_refresh_tokens_user_id ON user_refresh_tokens (user_id);

ALTER TABLE device_registrations
    ADD COLUMN notify_new_bills BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE device_registrations
    ADD COLUMN notify_due_reminders BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE device_registrations
    ADD COLUMN notify_sync_updates BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE device_registrations
    ADD COLUMN notify_auth_alerts BOOLEAN NOT NULL DEFAULT TRUE;
