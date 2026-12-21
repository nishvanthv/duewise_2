-- DueWise Cloud Platform - V5 Google Sign-In Support
-- Allows passwordless Google Credential Manager accounts and stores verified Google subject IDs.

ALTER TABLE users
    ALTER COLUMN password_hash DROP NOT NULL;

ALTER TABLE users
    ADD COLUMN google_subject VARCHAR(128);

ALTER TABLE users
    ADD COLUMN auth_provider VARCHAR(32) NOT NULL DEFAULT 'EMAIL';

CREATE UNIQUE INDEX uq_users_google_subject ON users (google_subject);
