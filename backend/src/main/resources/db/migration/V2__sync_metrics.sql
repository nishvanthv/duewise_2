-- DueWise Cloud Platform - V2 Sync Metrics (Additive, Non-Destructive)
-- Adds sync observability counters to gmail_sync_state and sync_jobs.

ALTER TABLE gmail_sync_state
    ADD COLUMN last_messages_scanned INT NOT NULL DEFAULT 0;

ALTER TABLE gmail_sync_state
    ADD COLUMN last_items_upserted INT NOT NULL DEFAULT 0;

ALTER TABLE sync_jobs
    ADD COLUMN messages_scanned INT NOT NULL DEFAULT 0;

ALTER TABLE sync_jobs
    ADD COLUMN items_upserted INT NOT NULL DEFAULT 0;
