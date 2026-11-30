# DueWise Platform — Phase 1 Repository Audit & Target Architecture

## 1. Existing Android Repository Map (`:app`)
- **Gradle & Build:** `settings.gradle.kts` includes `:app` (`namespace = "com.example"`, `applicationId = "com.aistudio.applet.odwurs"`, `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36`).
- **Entry & Services:**
  - `MainActivity.kt` — Edge-to-edge Jetpack Compose host, SMS/Notification permission launchers, legacy Play Services OAuth launchers, and `ACTION_SEND` email share handler.
  - `service/DueNotificationListenerService.kt` — `NotificationListenerService` buffering active and incoming notifications into Room (`captured_notifications`).
- **Domain & Local Storage:**
  - `data/model/DueModels.kt` — `DueCategory`, `BillingCycle`, `SourceType`, `ParsedTransactionCandidate`.
  - `data/local/DueWiseDatabase.kt` — Room v2 (`due_items`, `captured_notifications`) via `DueItemDao` & `CapturedNotificationDao`.
  - `data/local/DueItemRepository.kt` — Cross-source deduplication, consolidation, and legacy item pruning.
  - `data/local/LocalPreferencesRepository.kt` — DataStore preferences (`duewise_local_prefs`).
- **Scanners & Deterministic Parsing:**
  - `scanner/OnDeviceTransactionParser.kt` (`PARSER_VERSION = 5`) — Pure JVM regex/scoring parser for subscriptions, COD, bills, OTP/promo/settled filtering, sentence-aware amount scoring, due-date extraction, and SHA-256 fingerprinting.
  - `scanner/PaymentDeduplicator.kt` — Pure JVM cross-source deduplication via `TX:`/`ACCT:` keys and normalized sender stems.
  - `scanner/GmailScanner.kt` — Retrofit Gmail REST client (`messages.list` 30d/90d without pagination, `messages.get`) with `android.util.Base64` and `HtmlCompat.fromHtml`.
  - `scanner/GmailAuthManager.kt` — Client-side `AccountManager` + `AuthorizationClient` / `GoogleAuthUtil` acquiring short-lived access tokens only.
  - `scanner/SmsScanner.kt`, `scanner/NotificationScanner.kt`, `scanner/ScanCoordinator.kt`, `scanner/AppSignatureHelper.kt`.
- **UI:** `ui/DueWiseViewModel.kt`, `ui/DueWiseScreen.kt`, `ui/FormatUtils.kt`, `ui/components/*`, `ui/theme/*`.

## 2. Target Hybrid Cloud Architecture
- **`:backend` (Phase 2 Foundation Implemented):** Kotlin 2.4 / JVM 21 Ktor Netty server with HikariCP + PostgreSQL 16 + Flyway (`V1__initial_schema.sql`), JetBrains Exposed ORM, BCrypt + JWT authentication (`/auth/register`, `/auth/login`, `/auth/me`), GCP Cloud KMS envelope encryption foundation, Secret Manager abstraction, structured CallId/CallLogging, and `/health` + `/health/ready`.
- **`:shared:transaction-engine` (`shared/transaction-engine/`, Phase 6 Implemented):** Shared pure-JVM module organized into `models`, `normalization`, `classification`, `amount`, `dates`, `mime`, `fingerprints`, `validation`, `parser`, and `deduplication`, shared identically across `:backend` and `:app`.
- **Google Cloud Infrastructure (Planned Phases 3–5 & 8–9):** Cloud Run + Cloud SQL (PostgreSQL 16) + Cloud KMS + Secret Manager + Cloud Pub/Sub (`users.watch()` / `users.history.list`) + Cloud Scheduler/Tasks + FCM.

## 3. PostgreSQL Schema (`V1__initial_schema.sql`)
All 11 required domain tables plus `oauth_states`:
`users`, `gmail_accounts`, `oauth_states`, `oauth_credentials`, `gmail_sync_state`, `due_items`, `gmail_message_refs`, `payment_references`, `sync_jobs`, `notification_events`, `audit_logs`, `device_registrations`.

- **Zero Raw Email Body Retention:** `gmail_message_refs` stores message ID, history ID, timestamp, parser version, and matched `due_item_id`—never raw email bodies or snippets.
- **Tenant Isolation:** Every user-owned table carries `user_id` with cascading foreign keys and composite uniqueness constraints (`uq_due_items_user_fingerprint`, `uq_gmail_accounts_user_email`).
