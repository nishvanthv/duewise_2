-- DueWise Cloud Platform - V3 Watch & Event Tracking (Additive, Non-Destructive)
-- Adds Gmail watch metadata and Pub/Sub event attempt tracking.

ALTER TABLE gmail_sync_state
    ADD COLUMN watch_topic_name VARCHAR(256);

ALTER TABLE gmail_sync_state
    ADD COLUMN watch_last_renewed_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE gmail_sync_state
    ADD COLUMN watch_last_error VARCHAR(512);

ALTER TABLE notification_events
    ADD COLUMN attempt_count INT NOT NULL DEFAULT 1;

ALTER TABLE notification_events
    ADD COLUMN subscription_name VARCHAR(256);
