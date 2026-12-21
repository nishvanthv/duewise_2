-- PostgreSQL Row-Level Security (RLS) defense-in-depth for DueWise tenant isolation.
-- Applied only when running against PostgreSQL (skipped automatically on in-memory H2 test runs).
-- Background workers / webhooks operate under a role or session setting with app.worker_scope = 'system'.
-- User-scoped queries running under a non-superuser app role evaluate app.current_user_id.

ALTER TABLE gmail_accounts ENABLE ROW LEVEL SECURITY;
ALTER TABLE oauth_states ENABLE ROW LEVEL SECURITY;
ALTER TABLE due_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE gmail_message_refs ENABLE ROW LEVEL SECURITY;
ALTER TABLE payment_references ENABLE ROW LEVEL SECURITY;
ALTER TABLE sync_jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE device_registrations ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_refresh_tokens ENABLE ROW LEVEL SECURITY;
ALTER TABLE users ENABLE ROW LEVEL SECURITY;
ALTER TABLE oauth_credentials ENABLE ROW LEVEL SECURITY;
ALTER TABLE gmail_sync_state ENABLE ROW LEVEL SECURITY;

-- FORCE RLS so the table owner is subject to policies during normal queries.
-- Migration/maintenance connections can still alter policies and tables.
ALTER TABLE users FORCE ROW LEVEL SECURITY;
ALTER TABLE gmail_accounts FORCE ROW LEVEL SECURITY;
ALTER TABLE oauth_states FORCE ROW LEVEL SECURITY;
ALTER TABLE due_items FORCE ROW LEVEL SECURITY;
ALTER TABLE gmail_message_refs FORCE ROW LEVEL SECURITY;
ALTER TABLE payment_references FORCE ROW LEVEL SECURITY;
ALTER TABLE sync_jobs FORCE ROW LEVEL SECURITY;
ALTER TABLE notification_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_events FORCE ROW LEVEL SECURITY;
ALTER TABLE audit_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit_logs FORCE ROW LEVEL SECURITY;
ALTER TABLE device_registrations FORCE ROW LEVEL SECURITY;
ALTER TABLE user_refresh_tokens FORCE ROW LEVEL SECURITY;
ALTER TABLE oauth_credentials FORCE ROW LEVEL SECURITY;
ALTER TABLE gmail_sync_state FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS duewise_tenant_users ON users;
CREATE POLICY duewise_tenant_users ON users
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

DROP POLICY IF EXISTS duewise_tenant_oauth_credentials ON oauth_credentials;
CREATE POLICY duewise_tenant_oauth_credentials ON oauth_credentials
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR EXISTS (
            SELECT 1 FROM gmail_accounts ga
            WHERE ga.id = oauth_credentials.gmail_account_id
              AND ga.user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
        )
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR EXISTS (
            SELECT 1 FROM gmail_accounts ga
            WHERE ga.id = oauth_credentials.gmail_account_id
              AND ga.user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
        )
    );

DROP POLICY IF EXISTS duewise_tenant_gmail_sync_state ON gmail_sync_state;
CREATE POLICY duewise_tenant_gmail_sync_state ON gmail_sync_state
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR EXISTS (
            SELECT 1 FROM gmail_accounts ga
            WHERE ga.id = gmail_sync_state.gmail_account_id
              AND ga.user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
        )
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR EXISTS (
            SELECT 1 FROM gmail_accounts ga
            WHERE ga.id = gmail_sync_state.gmail_account_id
              AND ga.user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
        )
    );

DROP POLICY IF EXISTS duewise_tenant_gmail_accounts ON gmail_accounts;
CREATE POLICY duewise_tenant_gmail_accounts ON gmail_accounts
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

DROP POLICY IF EXISTS duewise_tenant_oauth_states ON oauth_states;
CREATE POLICY duewise_tenant_oauth_states ON oauth_states
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

DROP POLICY IF EXISTS duewise_tenant_due_items ON due_items;
CREATE POLICY duewise_tenant_due_items ON due_items
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

DROP POLICY IF EXISTS duewise_tenant_gmail_message_refs ON gmail_message_refs;
CREATE POLICY duewise_tenant_gmail_message_refs ON gmail_message_refs
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

DROP POLICY IF EXISTS duewise_tenant_payment_references ON payment_references;
CREATE POLICY duewise_tenant_payment_references ON payment_references
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

DROP POLICY IF EXISTS duewise_tenant_sync_jobs ON sync_jobs;
CREATE POLICY duewise_tenant_sync_jobs ON sync_jobs
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

DROP POLICY IF EXISTS duewise_tenant_device_registrations ON device_registrations;
CREATE POLICY duewise_tenant_device_registrations ON device_registrations
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

DROP POLICY IF EXISTS duewise_tenant_user_refresh_tokens ON user_refresh_tokens;
CREATE POLICY duewise_tenant_user_refresh_tokens ON user_refresh_tokens
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

DROP POLICY IF EXISTS duewise_tenant_audit_logs ON audit_logs;
CREATE POLICY duewise_tenant_audit_logs ON audit_logs
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
    );

-- Pub/Sub event rows don't store user_id. Resolve the tenant through the
-- Gmail account email and keep service-wide processing inside worker scope.
DROP POLICY IF EXISTS duewise_tenant_notification_events ON notification_events;
CREATE POLICY duewise_tenant_notification_events ON notification_events
    USING (
        current_setting('app.worker_scope', true) = 'system'
        OR EXISTS (
            SELECT 1 FROM gmail_accounts ga
            WHERE lower(ga.gmail_email) = lower(notification_events.gmail_email)
              AND ga.user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
        )
    )
    WITH CHECK (
        current_setting('app.worker_scope', true) = 'system'
        OR EXISTS (
            SELECT 1 FROM gmail_accounts ga
            WHERE lower(ga.gmail_email) = lower(notification_events.gmail_email)
              AND ga.user_id = NULLIF(current_setting('app.current_user_id', true), '')::uuid
        )
    );
