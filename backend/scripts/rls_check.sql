-- Checks tenant isolation as the application role. Any failed check aborts the script.
BEGIN;
SELECT set_config('app.worker_scope', 'system', true);
INSERT INTO users (id, email) VALUES
    ('11111111-1111-1111-1111-111111111111', 'a@example.test'),
    ('22222222-2222-2222-2222-222222222222', 'b@example.test');
INSERT INTO due_items (id, user_id, title, amount, category, source_type, source_fingerprint) VALUES
    (gen_random_uuid(), '11111111-1111-1111-1111-111111111111', 'A bill', 1, 'BILL', 'MANUAL', 'fa'),
    (gen_random_uuid(), '22222222-2222-2222-2222-222222222222', 'B bill', 1, 'BILL', 'MANUAL', 'fb');
-- Audit rows are written with no user on failed sign-ins; this must be allowed in system scope.
INSERT INTO audit_logs (id, action, actor) VALUES (gen_random_uuid(), 'LOGIN_FAILED', 'anonymous');
COMMIT;

DO $$
BEGIN
    IF (SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user) THEN
        RAISE EXCEPTION 'Run this as an ordinary role: superusers bypass row-level security';
    END IF;

    ASSERT (SELECT count(*) FROM due_items) = 0, 'rows are visible with no tenant set';

    PERFORM set_config('app.current_user_id', '11111111-1111-1111-1111-111111111111', true);
    ASSERT (SELECT array_agg(title) FROM due_items) = ARRAY['A bill'::varchar], 'user A does not see exactly their own rows';
    ASSERT (SELECT count(*) FROM users) = 1, 'user A can see other users';

    UPDATE due_items SET title = 'changed' WHERE title = 'B bill';
    ASSERT NOT FOUND, 'user A can update user B''s row';

    BEGIN
        INSERT INTO due_items (id, user_id, title, amount, category, source_type, source_fingerprint)
        VALUES (gen_random_uuid(), '22222222-2222-2222-2222-222222222222', 'forged', 1, 'BILL', 'MANUAL', 'fx');
        RAISE EXCEPTION 'user A can insert a row owned by user B';
    EXCEPTION WHEN insufficient_privilege THEN
        NULL; -- expected
    END;
END $$;

\echo Row-level security checks passed
