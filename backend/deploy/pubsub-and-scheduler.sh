#!/usr/bin/env bash
# DueWise Phase 5 — Google Cloud Pub/Sub, IAM, Cloud Scheduler & Monitoring Provisioning Script
# Review variables below and run manually in an authenticated gcloud session.
set -euo pipefail

PROJECT_ID="${PROJECT_ID:?Set PROJECT_ID}"
REGION="${REGION:-asia-southeast1}"
BACKEND_BASE_URL="${BACKEND_BASE_URL:?Set BACKEND_BASE_URL (e.g., https://api.duewise.app)}"

TOPIC_NAME="${TOPIC_NAME:-duewise-gmail-events}"
DLQ_TOPIC_NAME="${DLQ_TOPIC_NAME:-duewise-gmail-events-dlq}"
PUSH_SUB_NAME="${PUSH_SUB_NAME:-duewise-gmail-push}"
DLQ_SUB_NAME="${DLQ_SUB_NAME:-duewise-gmail-events-dlq-inspect}"

PUBSUB_INVOKER_SA="duewise-pubsub-invoker@${PROJECT_ID}.iam.gserviceaccount.com"
SCHEDULER_INVOKER_SA="duewise-scheduler-invoker@${PROJECT_ID}.iam.gserviceaccount.com"
PROJECT_NUMBER="$(gcloud projects describe "${PROJECT_ID}" --format='value(projectNumber)')"
PUBSUB_SERVICE_AGENT="service-${PROJECT_NUMBER}@gcp-sa-pubsub.iam.gserviceaccount.com"

echo "1. Enabling required APIs..."
gcloud services enable \
  pubsub.googleapis.com \
  cloudscheduler.googleapis.com \
  monitoring.googleapis.com \
  gmail.googleapis.com \
  --project="${PROJECT_ID}"

echo "2. Creating dedicated invoker service accounts..."
gcloud iam service-accounts create duewise-pubsub-invoker \
  --display-name="DueWise Pub/Sub Push Webhook Invoker" \
  --project="${PROJECT_ID}" || true

gcloud iam service-accounts create duewise-scheduler-invoker \
  --display-name="DueWise Cloud Scheduler Internal Invoker" \
  --project="${PROJECT_ID}" || true

# Allow Pub/Sub service agent to mint OIDC tokens for duewise-pubsub-invoker
gcloud iam service-accounts add-iam-policy-binding "${PUBSUB_INVOKER_SA}" \
  --member="serviceAccount:${PUBSUB_SERVICE_AGENT}" \
  --role="roles/iam.serviceAccountTokenCreator" \
  --project="${PROJECT_ID}"

echo "3. Creating Pub/Sub topic and Dead-Letter Topic..."
gcloud pubsub topics create "${TOPIC_NAME}" --project="${PROJECT_ID}" || true
gcloud pubsub topics create "${DLQ_TOPIC_NAME}" --project="${PROJECT_ID}" || true
gcloud pubsub subscriptions create "${DLQ_SUB_NAME}" \
  --topic="${DLQ_TOPIC_NAME}" \
  --message-retention-duration=7d \
  --project="${PROJECT_ID}" || true

echo "4. Granting Gmail push publisher permission (gmail-api-push@system.gserviceaccount.com)..."
gcloud pubsub topics add-iam-policy-binding "${TOPIC_NAME}" \
  --member="serviceAccount:gmail-api-push@system.gserviceaccount.com" \
  --role="roles/pubsub.publisher" \
  --project="${PROJECT_ID}"

# Allow Pub/Sub service agent to forward dead-letter messages and ack source messages
gcloud pubsub topics add-iam-policy-binding "${DLQ_TOPIC_NAME}" \
  --member="serviceAccount:${PUBSUB_SERVICE_AGENT}" \
  --role="roles/pubsub.publisher" \
  --project="${PROJECT_ID}"

echo "5. Creating authenticated Pub/Sub Push subscription with retry backoff & DLQ..."
gcloud pubsub subscriptions create "${PUSH_SUB_NAME}" \
  --topic="${TOPIC_NAME}" \
  --push-endpoint="${BACKEND_BASE_URL}/internal/gmail/webhook" \
  --push-auth-service-account="${PUBSUB_INVOKER_SA}" \
  --push-auth-token-audience="${BACKEND_BASE_URL}" \
  --ack-deadline=60 \
  --min-retry-delay=15s \
  --max-retry-delay=600s \
  --max-delivery-attempts=5 \
  --dead-letter-topic="${DLQ_TOPIC_NAME}" \
  --project="${PROJECT_ID}" || true

gcloud pubsub subscriptions add-iam-policy-binding "${PUSH_SUB_NAME}" \
  --member="serviceAccount:${PUBSUB_SERVICE_AGENT}" \
  --role="roles/pubsub.subscriber" \
  --project="${PROJECT_ID}"

echo "6. Creating Cloud Scheduler jobs for automatic Gmail watch renewal and retry sweeps..."
gcloud scheduler jobs create http duewise-gmail-watch-renewal \
  --location="${REGION}" \
  --schedule="0 */12 * * *" \
  --time-zone="UTC" \
  --uri="${BACKEND_BASE_URL}/internal/gmail/renew-watch" \
  --http-method=POST \
  --headers="Content-Type=application/json" \
  --message-body='{"forceAll":false}' \
  --oidc-service-account-email="${SCHEDULER_INVOKER_SA}" \
  --oidc-token-audience="${BACKEND_BASE_URL}" \
  --project="${PROJECT_ID}" || true

gcloud scheduler jobs create http duewise-gmail-retry-sweep \
  --location="${REGION}" \
  --schedule="*/5 * * * *" \
  --time-zone="UTC" \
  --uri="${BACKEND_BASE_URL}/internal/gmail/process" \
  --http-method=POST \
  --headers="Content-Type=application/json" \
  --message-body='{"limit":25}' \
  --oidc-service-account-email="${SCHEDULER_INVOKER_SA}" \
  --oidc-token-audience="${BACKEND_BASE_URL}" \
  --project="${PROJECT_ID}" || true

gcloud scheduler jobs create http duewise-due-reminders \
  --location="${REGION}" \
  --schedule="0 9 * * *" \
  --time-zone="UTC" \
  --uri="${BACKEND_BASE_URL}/internal/notifications/due-reminders" \
  --http-method=POST \
  --headers="Content-Type=application/json" \
  --message-body='{"lookaheadHours":48}' \
  --oidc-service-account-email="${SCHEDULER_INVOKER_SA}" \
  --oidc-token-audience="${BACKEND_BASE_URL}" \
  --project="${PROJECT_ID}" || true

echo "Provisioning complete. Verify Cloud SQL PITR + automated backups & Monitoring uptime alerts."
echo "Set Cloud Run env vars:"
echo "  PUBSUB_TOPIC_NAME=projects/${PROJECT_ID}/topics/${TOPIC_NAME}"
echo "  INTERNAL_AUTH_AUDIENCE=${BACKEND_BASE_URL}"
echo "  INTERNAL_ALLOWED_SERVICE_ACCOUNTS=${PUBSUB_INVOKER_SA},${SCHEDULER_INVOKER_SA}"
