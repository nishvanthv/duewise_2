# DueWise Backend — Environment Variables & Secrets Reference

Never commit `.env` files, OAuth client secrets, JWT signing keys, or database passwords into Git. In staging and production on Google Cloud Run, store sensitive values in **Google Cloud Secret Manager** and bind them via `--set-secrets` or `GCP_SECRET_PROJECT_ID`.

| Variable | Required | Default | Description |
| :--- | :--- | :--- | :--- |
| `APP_ENV` | No | `local` | Runtime environment: `local`, `staging`, or `production`. Staging/production enforce strict KMS, OAuth, and HTTPS redirect checks. |
| `SERVER_HOST` | No | `0.0.0.0` | HTTP bind host for Ktor Netty. |
| `PORT` | No | `8080` | TCP listening port (Cloud Run injects `PORT=8080`). |
| `LOG_LEVEL` | No | `INFO` | Root Logback log level (`DEBUG`, `INFO`, `WARN`, `ERROR`). |
| `DATABASE_URL` | Conditional | — | Full JDBC URL (e.g., `jdbc:postgresql://localhost:5432/duewise`). Optional if `DATABASE_HOST` or `CLOUD_SQL_CONNECTION_NAME` is set. |
| `DATABASE_HOST` | Conditional | — | PostgreSQL hostname when not using `DATABASE_URL` or Cloud SQL socket factory. |
| `DATABASE_PORT` | No | `5432` | PostgreSQL TCP port when `DATABASE_HOST` is used. |
| `DATABASE_NAME` | No | `duewise` | PostgreSQL database name when `DATABASE_HOST` or `CLOUD_SQL_CONNECTION_NAME` is used. |
| `CLOUD_SQL_CONNECTION_NAME` | Conditional | — | Cloud SQL instance connection string (`project:region:instance`) for Cloud Run IAM/Unix socket connection. |
| `DATABASE_USER` | **Yes** | — | PostgreSQL username (Secret Manager in prod). |
| `DATABASE_PASSWORD` | **Yes** | — | PostgreSQL password (Secret Manager in prod). |
| `DATABASE_POOL_MAX` | No | `10` | HikariCP maximum pool size (`2..50`). |
| `RUN_DB_MIGRATIONS` | No | `true` | Runs Flyway `classpath:db/migration` (`V1`, `V2`, ...) automatically on startup. |
| `JWT_SECRET` | **Yes** | — | HMAC-SHA256 signing secret (**minimum 32 bytes**). Generate with `openssl rand -base64 48`. |
| `JWT_ISSUER` | No | `https://api.duewise.app` | Expected `iss` claim in issued/verified JWTs. |
| `JWT_AUDIENCE` | No | `duewise-clients` | Expected `aud` claim in issued/verified JWTs. |
| `JWT_ACCESS_TTL_SECONDS` | No | `3600` | Access token lifetime in seconds (`>= 60`). |
| `BCRYPT_WORK_FACTOR` | No | `12` | BCrypt cost factor (`10..15`). |
| `GCP_PROJECT_ID` | Prod/Staging | — | Google Cloud project ID hosting KMS and Cloud Run. |
| `GCP_SECRET_PROJECT_ID` | Optional | — | When set, `GcpSecretManagerProvider` queries Secret Manager (`latest`) if env var is unset. |
| `GCP_KMS_LOCATION` | No | `global` | Cloud KMS key ring location (e.g., `global`, `asia-southeast1`). |
| `GCP_KMS_KEY_RING` | Prod/Staging | — | Cloud KMS KeyRing ID. |
| `GCP_KMS_KEY_ID` | Prod/Staging | — | Cloud KMS symmetric `ENCRYPT_DECRYPT` key ID (`oauth-token-kek`). |
| `LOCAL_DEV_AES_KEY_BASE64` | Local only | — | Base64-encoded 32-byte AES-256 key for local testing without GCP KMS (`openssl rand -base64 32`). **Rejected in staging/production.** |
| `GOOGLE_OAUTH_CLIENT_ID` | Prod/Staging (and OAuth/Google Sign-In) | — | Web Application OAuth 2.0 Client ID from Google Cloud Console (used for Gmail OAuth and backend `POST /auth/google` audience validation; never stores secret on Android). |
| `GOOGLE_OAUTH_CLIENT_SECRET` | Prod/Staging (and OAuth local) | — | Web Application OAuth 2.0 Client Secret (Secret Manager in prod; never placed in Android source). |
| `GOOGLE_WEB_CLIENT_ID` | Android build (`:app`) | `""` | Public Google Web OAuth Client ID (same ID as `GOOGLE_OAUTH_CLIENT_ID`) read at Gradle build time into `BuildConfig.GOOGLE_WEB_CLIENT_ID` for Credential Manager. |
| `DUEWISE_API_BASE_URL` | Android build (`:app`) | `https://api.duewise.app/` | Base HTTPS URL (or `http://10.0.2.2:8080/` in debug emulator) baked into `BuildConfig.DUEWISE_API_BASE_URL`. |
| `GOOGLE_OAUTH_REDIRECT_URI` | Prod/Staging | `http://localhost:$PORT/gmail/callback` | Authorized backend callback URI registered in Google Cloud Console. **Must be `https://` in staging/production.** |
| `APP_OAUTH_REDIRECT_URI` | Optional | `duewise://oauth/callback` | Deep-link or HTTPS return URI used after `/gmail/callback` completes (never carries tokens). |
| `OAUTH_STATE_TTL_SECONDS` | No | `600` | Single-use PKCE `oauth_states` expiration window in seconds (`>= 60`). |
| `SYNC_PAGE_SIZE` | No | `100` | `messages.list` page size (`10..500`). |
| `SYNC_MAX_PAGES_PER_QUERY` | No | `5` | Maximum paginated `nextPageToken` iterations per Gmail query during initial/manual sync (`1..25`). |
| `SYNC_BATCH_CONCURRENCY` | No | `4` | Bounded parallel `messages.get` fetch batch size (`1..10`). |
| `SYNC_MIN_REQUEST_INTERVAL_MS` | No | `50` | Minimum per-account interval in ms between Gmail API calls (`0..2000`). |
| `HISTORY_PAGE_SIZE` | No | `100` | `users.history.list` page size (`10..500`). |
| `HISTORY_MAX_PAGES` | No | `20` | Maximum `nextPageToken` pages fetched per History API incremental sync (`1..100`). |
| `SYNC_RETRY_BASE_SECONDS` | No | `30` | Initial exponential backoff delay in seconds when rescheduling transient failed `sync_jobs` (`5..300`). |
| `SYNC_RETRY_MAX_SECONDS` | No | `900` | Maximum exponential backoff delay in seconds for `sync_jobs` retries (`30..3600`). |
| `PUBSUB_TOPIC_NAME` | **Prod/Staging** | — | Full Cloud Pub/Sub topic name (`projects/<project-id>/topics/<topic-name>`) passed to Gmail `users.watch`. |
| `WATCH_RENEW_BEFORE_HOURS` | No | `48` | Renews active Gmail watches automatically when less than this many hours remain before 7-day expiration (`1..144`). |
| `WATCH_AUTO_REGISTER_ON_SYNC` | No | `true` | Automatically registers `users.watch` after successful initial/manual sync when `PUBSUB_TOPIC_NAME` is configured. |
| `WATCH_BACKGROUND_RENEWAL_INTERVAL_MINUTES` | No | `0` | Optional in-process renewal loop interval in minutes (`0` disables in favor of Cloud Scheduler `POST /internal/gmail/renew-watch`). |
| `INTERNAL_AUTH_AUDIENCE` | **Prod/Staging** | — | Expected HTTPS audience (`aud`) in Google OIDC Bearer tokens sent by Pub/Sub Push and Cloud Scheduler (e.g., `https://api.duewise.app`). |
| `INTERNAL_ALLOWED_SERVICE_ACCOUNTS` | **Prod/Staging** | — | Comma-separated allowlist of Google service account emails permitted to invoke `/internal/*` endpoints. |
| `INTERNAL_OIDC_JWKS_URL` | No | `https://www.googleapis.com/oauth2/v3/certs` | Google OIDC JWK Set URL used to verify RS256 signatures on internal push/scheduler requests. |
| `PUBSUB_VERIFICATION_TOKEN` | Optional | — | Optional defense-in-depth shared secret checked via constant-time comparison against `?token=` or `X-PubSub-Verification-Token` (Secret Manager in prod). |
| `ALLOW_LOCAL_UNVERIFIED_INTERNAL_CALLS` | Local only | `false` | Local-only convenience bypass when OIDC tokens are unavailable. **Rejected in staging/production.** |
