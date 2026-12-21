# DueWise Backend — Setup & Deployment Guide (Phases 1–5)

## 1. Prerequisites
- JDK 21 (Temurin / OpenJDK 21)
- Docker & Docker Compose (for local PostgreSQL 16)
- Google Cloud SDK (`gcloud`) for Cloud Run, Cloud SQL, KMS, Secret Manager, Pub/Sub, Cloud Scheduler, and Cloud Monitoring
- A Google Cloud OAuth 2.0 **Web application** client (used for backend Gmail OAuth and backend verification of Android Credential Manager Google ID tokens via `POST /auth/google`) with `https://<backend-domain>/gmail/callback` (and `http://localhost:8080/gmail/callback` for local development) in Authorized Redirect URIs.
- A Google Cloud OAuth 2.0 **Android** client registered with package name `com.aistudio.applet.odwurs` and your APK's SHA-1 signing certificate fingerprint(s) so Google Play Services Credential Manager can issue ID tokens.

## 2. Local Development Setup

1. **Create your local environment file (do not commit it):**
   ```bash
   cp backend/.env.example backend/.env
   ```
   Populate `DATABASE_USER`, `DATABASE_PASSWORD`, `JWT_SECRET` (`openssl rand -base64 48`), `LOCAL_DEV_AES_KEY_BASE64` (`openssl rand -base64 32`), `GOOGLE_OAUTH_CLIENT_ID`, and `GOOGLE_OAUTH_CLIENT_SECRET`.

2. **Start PostgreSQL 16 locally:**
   ```bash
   docker compose --env-file backend/.env -f backend/docker-compose.yml up -d
   ```

3. **Run unit and integration tests (pure-JVM `:shared:transaction-engine` + Ktor/H2/Flyway `:backend`):**
   ```bash
   ./gradlew :shared:transaction-engine:test :backend:test
   ```

4. **Run the Ktor server locally:**
   ```bash
   set -a && source backend/.env && set +a
   ./gradlew :backend:run
   ```

5. **Verify endpoints (Phases 1–5):**
   - Health: `curl http://localhost:8080/health` and `curl http://localhost:8080/health/ready`
   - Register & obtain JWT:
     ```bash
     curl -X POST http://localhost:8080/auth/register \
       -H "Content-Type: application/json" \
       -d '{"email":"user@example.com","password":"StrongPassword#2026","timezone":"Asia/Kolkata","defaultCurrency":"₹"}'
     ```
   - Verify Google Sign-In ID token exchange:
     `curl -X POST http://localhost:8080/auth/google -H "Content-Type: application/json" -d '{"idToken":"<GOOGLE_ID_TOKEN>","nonce":"<CLIENT_NONCE>","timezone":"Asia/Kolkata","defaultCurrency":"₹"}'`
   - Initiate Gmail OAuth connect (returns Google Consent URL with PKCE S256):
     `curl -H "Authorization: Bearer <TOKEN>" http://localhost:8080/gmail/connect`
   - List connected Gmail accounts:
     `curl -H "Authorization: Bearer <TOKEN>" http://localhost:8080/gmail/accounts`
   - Trigger initial/manual sync (`?wait=true` for synchronous response):
     `curl -X POST -H "Authorization: Bearer <TOKEN>" "http://localhost:8080/gmail/sync?wait=true"`
   - Check sync status, `lastHistoryId`, and `watchExpirationAt`:
     `curl -H "Authorization: Bearer <TOKEN>" http://localhost:8080/gmail/sync/status`
   - List normalized due items:
     `curl -H "Authorization: Bearer <TOKEN>" http://localhost:8080/due-items`
   - Disconnect, stop Gmail watch (`users.stop`), and revoke token:
     `curl -X DELETE -H "Authorization: Bearer <TOKEN>" http://localhost:8080/gmail/accounts/<ACCOUNT_UUID>`

## 2b. Google Cloud Console Setup for Android Google Sign-In & Gmail OAuth

1. **Configure OAuth Consent Screen (`Google Auth Platform -> Branding / Audience / Data Access`):**
   - Choose **External** (or Internal for Workspace).
   - Add scopes: `openid`, `https://www.googleapis.com/auth/userinfo.email`, `https://www.googleapis.com/auth/userinfo.profile`, and `https://www.googleapis.com/auth/gmail.readonly`.
   - While in **Testing** publishing status, add your test Gmail accounts under **Test users**.
2. **Create OAuth 2.0 Web Application Client (Client A):**
   - Authorized Redirect URIs: `http://localhost:8080/gmail/callback` (local) and `https://<YOUR_BACKEND_DOMAIN>/gmail/callback` (Cloud Run).
   - Set **Client ID** as `GOOGLE_OAUTH_CLIENT_ID` on `:backend` AND as `GOOGLE_WEB_CLIENT_ID` in AI Studio Secrets / Android build environment (`BuildConfig.GOOGLE_WEB_CLIENT_ID`).
   - Set **Client Secret** ONLY on `:backend` (`GOOGLE_OAUTH_CLIENT_SECRET`). Never place client secrets in `:app`.
3. **Create OAuth 2.0 Android Client (Client B):**
   - Application type: **Android**.
   - Package name: `com.aistudio.applet.odwurs`.
   - SHA-1 signing fingerprint: obtain from `keytool -list -v -keystore debug.keystore -alias androiddebugkey -storepass android -keypass android` for debug builds (and add your upload/Play release SHA-1 before store release).
4. **Configure Android App Secrets / Env:**
   - Set `GOOGLE_WEB_CLIENT_ID=<Client A Web Client ID>` and `DUEWISE_API_BASE_URL=<https://your-backend/ or http://10.0.2.2:8080/>` in AI Studio Secrets before building `:app`.

## 3. Exact Google Cloud Console Setup Steps (Phase 5 — Gmail Watch, Pub/Sub & Scheduler)

You can execute `backend/deploy/pubsub-and-scheduler.sh` via `gcloud` OR configure every resource manually in the **Google Cloud Console**:

### Step A: Enable Required APIs
In **Google Cloud Console → APIs & Services → Library**, enable:
- `run.googleapis.com` (Cloud Run)
- `sqladmin.googleapis.com` (Cloud SQL Admin)
- `cloudkms.googleapis.com` (Cloud KMS)
- `secretmanager.googleapis.com` (Secret Manager)
- `gmail.googleapis.com` (Gmail API)
- `pubsub.googleapis.com` (Cloud Pub/Sub)
- `cloudscheduler.googleapis.com` (Cloud Scheduler)
- `monitoring.googleapis.com` (Cloud Monitoring)
- `artifactregistry.googleapis.com` (Artifact Registry)

### Step B: Create Service Accounts & IAM Bindings
In **IAM & Admin → Service Accounts**, create three dedicated least-privilege service accounts:

| Service Account | Purpose | Required IAM Roles / Grants |
| :--- | :--- | :--- |
| `duewise-backend-runtime@<PROJECT>.iam.gserviceaccount.com` | Cloud Run runtime identity | `roles/cloudsql.client`, `roles/cloudkms.cryptoKeyEncrypterDecrypter` (scoped to `oauth-token-kek`), `roles/secretmanager.secretAccessor` (scoped to DueWise secrets), `roles/monitoring.metricWriter`, `roles/logging.logWriter` |
| `duewise-pubsub-invoker@<PROJECT>.iam.gserviceaccount.com` | OIDC identity attached to Pub/Sub Push deliveries | Grant `service-<PROJECT_NUMBER>@gcp-sa-pubsub.iam.gserviceaccount.com` the role **`roles/iam.serviceAccountTokenCreator`** on this service account (so Pub/Sub can mint OIDC tokens). Add its email to `INTERNAL_ALLOWED_SERVICE_ACCOUNTS`. |
| `duewise-scheduler-invoker@<PROJECT>.iam.gserviceaccount.com` | OIDC identity used by Cloud Scheduler jobs (`/internal/gmail/renew-watch` & `/internal/gmail/process`) | Add its email to `INTERNAL_ALLOWED_SERVICE_ACCOUNTS`. If Cloud Run restricts ingress/IAM, also grant `roles/run.invoker`. |

### Step C: Configure Cloud Pub/Sub Topic, Gmail Publisher IAM & Dead-Letter Queue
1. **Create Main Topic:** Go to **Pub/Sub → Topics → Create Topic** and create `duewise-gmail-events` (full name: `projects/<PROJECT_ID>/topics/duewise-gmail-events`).
2. **Grant Gmail API Push Publisher Rights (CRITICAL):**
   - Open `duewise-gmail-events` → **Permissions → Add Principal**.
   - Principal: **`gmail-api-push@system.gserviceaccount.com`** (Google's global Gmail push service account).
   - Role: **`Pub/Sub Publisher`** (`roles/pubsub.publisher`).
   *(Without this exact binding, `users.watch()` fails with HTTP `403`/`400`.)*
3. **Create Dead-Letter Topic & Inspection Subscription:**
   - Create topic `duewise-gmail-events-dlq` and a pull subscription `duewise-gmail-events-dlq-inspect` (7-day retention) to inspect permanently failing notifications.
   - Grant `service-<PROJECT_NUMBER>@gcp-sa-pubsub.iam.gserviceaccount.com` **`Pub/Sub Publisher`** (`roles/pubsub.publisher`) on `duewise-gmail-events-dlq`.
4. **Create Authenticated Push Subscription (`duewise-gmail-push`):**
   - Go to **Pub/Sub → Subscriptions → Create Subscription** on `duewise-gmail-events`.
   - **Delivery type:** **Push**
   - **Endpoint URL:** `https://<YOUR_BACKEND_DOMAIN>/internal/gmail/webhook`
   - **Authentication:** Check **Enable authentication** → Select **`duewise-pubsub-invoker@<PROJECT>.iam.gserviceaccount.com`** → Audience: `https://<YOUR_BACKEND_DOMAIN>` (matching `INTERNAL_AUTH_AUDIENCE`).
   - **Ack deadline:** `60` seconds.
   - **Retry policy:** **Retry after exponential backoff** — Min backoff `15s`, Max backoff `600s`.
   - **Dead lettering:** Enable dead lettering → Topic `duewise-gmail-events-dlq` → Max delivery attempts `5`.
   - Grant `service-<PROJECT_NUMBER>@gcp-sa-pubsub.iam.gserviceaccount.com` **`Pub/Sub Subscriber`** (`roles/pubsub.subscriber`) on `duewise-gmail-push`.

### Step D: Configure Cloud Scheduler for Automatic Watch Renewal & Retry Sweeps
Gmail `users.watch` expires every **7 days** and Google recommends renewing at least daily:
1. Go to **Cloud Scheduler → Create Job**:
   - **Name:** `duewise-gmail-watch-renewal`
   - **Frequency:** `0 */12 * * *` (UTC, every 12 hours)
   - **Target type:** HTTP → `POST https://<YOUR_BACKEND_DOMAIN>/internal/gmail/renew-watch`
   - **Headers:** `Content-Type: application/json`, Body: `{"forceAll":false}`
   - **Auth header:** **Add OIDC token** → Service account: `duewise-scheduler-invoker@<PROJECT>.iam.gserviceaccount.com` → Audience: `https://<YOUR_BACKEND_DOMAIN>`
2. Create a second job `duewise-gmail-retry-sweep`:
   - **Frequency:** `*/5 * * * *` (UTC, every 5 minutes)
   - **Target type:** HTTP → `POST https://<YOUR_BACKEND_DOMAIN>/internal/gmail/process`
   - **Headers:** `Content-Type: application/json`, Body: `{"limit":25}`
   - **Auth header:** **Add OIDC token** → Service account: `duewise-scheduler-invoker@<PROJECT>.iam.gserviceaccount.com` → Audience: `https://<YOUR_BACKEND_DOMAIN>`

### Step E: Provision Cloud SQL, KMS, Secret Manager & Deploy Cloud Run
1. Provision Cloud SQL PostgreSQL 16 (`duewise`) with automated backups and private IP / Cloud SQL Auth Proxy.
2. Create Cloud KMS KeyRing (`duewise-ring`) and symmetric `ENCRYPT_DECRYPT` key (`oauth-token-kek`) with 90-day rotation.
3. Create Secret Manager secrets: `duewise-db-user`, `duewise-db-password`, `duewise-jwt-secret`, `duewise-google-oauth-client-id`, `duewise-google-oauth-client-secret`.
4. Configure the OAuth Consent Screen with `openid`, `https://www.googleapis.com/auth/userinfo.email`, and `https://www.googleapis.com/auth/gmail.readonly`.
5. Deploy via `backend/cloudbuild.yaml` with `_CLOUD_SQL_INSTANCE`, `_RUNTIME_SA`, `_OAUTH_REDIRECT_URI`, `_PUBSUB_TOPIC_NAME`, `_INTERNAL_AUTH_AUDIENCE`, and `_INTERNAL_ALLOWED_SERVICE_ACCOUNTS`.

### Step F: Monitoring & Alerting Setup
- **Health & Readiness Probes:** Point Cloud Run startup/liveness probes at `GET /health` and `GET /health/ready`.
- **Authenticated Fleet & Sync Metrics:** Query `GET /internal/monitoring/metrics` (JSON) or `GET /internal/monitoring/metrics?format=prometheus` (Prometheus exposition format) using an allowed OIDC service account.
- **Recommended Cloud Monitoring Alerts:**
  1. **Dead-Letter Queue Depth:** Alert when `pubsub.googleapis.com/topic/num_unacked_messages` on `duewise-gmail-events-dlq-inspect` > `0`.
  2. **Push 5xx / NACK Spike:** Alert when `run.googleapis.com/request_count` on `/internal/gmail/webhook` with status `5xx` > `5` over 5 minutes.
  3. **Watch Renewal Failures / Expiring Watches:** Alert when `duewise_watches_expiring_soon` > `0` or `duewise_watches_failed_total` increases.
  4. **Sync Job Dead-Letters:** Alert when `duewise_failed_sync_jobs` or `duewise_reauth_required_accounts` spikes.

