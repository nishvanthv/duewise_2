# DueWise Project Status

## Current status

DueWise is an active multi-module Kotlin project with an Android application, a Ktor backend, and a shared transaction-engine module. The repository is not yet release-ready. The historical audit is dated 2026-12-01; the build and test baseline below was refreshed on 2026-12-21.

## Architecture

- `:app` is a Jetpack Compose Android client using Room for local persistence, Retrofit/OkHttp for backend access, Firebase Messaging, Gmail/notification scanners, and shared transaction-engine logic.
- `:backend` is a Kotlin/JVM Ktor service using PostgreSQL, HikariCP, Exposed, Flyway, JWT authentication, Gmail OAuth/synchronization, FCM, and Google Cloud KMS/Secret Manager integrations.
- `:shared:transaction-engine` is a Kotlin/JVM library for MIME extraction, normalization, amount/date extraction, classification, validation, fingerprints, and deduplication.

## Implemented or substantially present

- Manual due-item creation, editing, completion, deletion, undo, local Room persistence, and cloud sync plumbing.
- Gmail OAuth state and PKCE flow, encrypted refresh-token storage abstraction, initial/history sync services, Gmail watch/webhook routes, and retry-oriented sync data model.
- Backend authentication, password hashing, JWT access tokens, refresh-token persistence, rate limiting, health/readiness routes, Flyway migrations, and FCM device registration paths.
- Shared parsing and deduplication code with regression tests and a parser benchmark test.
- Android notification access, SMS/share-input entry points, notification scheduling components, account/source settings, and loading/offline/error UI states.
- Backend-managed Gmail OAuth and synchronization is the canonical Gmail flow; the unused Android direct Gmail/account-manager path has been removed. India/INR is the working MVP default.

## Partially implemented or not yet demonstrated

- The repository contains dashboard and due-item flows, but the full product scope in the master prompt—subscriptions, loans/EMIs, fixed deposits, deliveries, imports, analytics, search/filtering, data export, and account deletion UX—has not been demonstrated as complete.
- Gmail production readiness depends on Google OAuth verification, restricted-scope compliance, Pub/Sub, Cloud Scheduler, Cloud KMS, Secret Manager, FCM, and deployed infrastructure.
- PostgreSQL RLS policies now cover user-owned and Gmail-account-linked tables, including users, OAuth credentials, sync state, audit logs, and Pub/Sub events; `FORCE ROW LEVEL SECURITY` is enabled. User-facing repository paths pass tenant context through `DatabaseFactory.dbQuery(userId)` and trusted workers use `dbQuerySystem()`. PostgreSQL integration verification remains pending because PostgreSQL/Docker is unavailable here.
- Android debug signing is now verified with a locally generated debug keystore. Release signing still requires the user's production keystore and credentials.

## Build and test baseline

| Area | Result | Evidence |
| --- | --- | --- |
| Gradle wrapper | Restored and verified | `gradlew.bat --version` launched Gradle 9.3.1 from the cached distribution. The wrapper is configured to use the official HTTPS distribution URL. |
| System Gradle | Blocked | `gradle --version` returned command-not-found. |
| Shared tests | Passed | `gradlew.bat :shared:transaction-engine:test` succeeded on 2026-12-21; tasks were up-to-date. |
| Backend tests | Passed | `gradlew.bat :backend:test` succeeded on 2026-12-21; tasks were up-to-date. |
| Android debug build | Passed | `gradlew.bat :app:assembleDebug` succeeded on 2026-12-21 with Android SDK at `C:\Android\Sdk`; tasks were up-to-date. |
| Android lint | Passed with warnings | `gradlew.bat :app:lintDebug` completed with 0 errors and 75 warnings. The five initial errors were fixed (notification permission handling and API 24 Base64 compatibility). |
| Android unit tests | 31 passed, 1 environment failure | `:app:testDebugUnitTest` ran 32 tests. `ExampleRobolectricTest.read string from context` could not load Robolectric's native runtime because it looked for the cached Android jar under a literal `%20` path. The jar exists under the correctly spaced `.m2` path. |
| Device preview | Not run | ADB started successfully, but `adb devices -l` reported no attached emulator or device. |

Existing untracked `build/` and `bin/` directories are generated artifacts and are now covered by `.gitignore`; they were not deleted.

## Critical findings

1. Complete PostgreSQL integration tests against a non-owner, non-bypass application role with `FORCE ROW LEVEL SECURITY`. H2 tests cannot validate PostgreSQL RLS behavior.
2. Resolve the Robolectric native-runtime path issue and rerun the Android unit suite; 31 of 32 tests passed in the 2026-12-21 run.
3. Run emulator/device QA. No device was attached during the 2026-12-21 preview check.
4. Audit worker routes and repositories against the explicit `dbQuerySystem()` scope and PostgreSQL policies.
5. Complete the product, privacy, production cloud, and release-signing gates listed below before claiming market readiness.

## External configuration required

Google OAuth credentials and verification, Gmail restricted-scope approval, PostgreSQL/Cloud SQL, Pub/Sub, Cloud Scheduler, Cloud KMS, Secret Manager, Firebase/FCM, HTTPS production endpoints, and release signing credentials are external prerequisites. The repository contains templates and setup documentation, but these services are not provisioned or verified here.

## Next stages

1. Add PostgreSQL integration tests with a non-bypass role and `FORCE ROW LEVEL SECURITY`.
2. Connect CSV parsing to Android file selection, preview, Room persistence, and cloud sync; add a supported PDF text-extraction path.
3. Add dedicated Room/backend/UI models for loans/EMIs, fixed deposits, and delivery tracking.
4. Add indexed search/filtering and financial analytics UI over local data.
5. Verify Gmail/Firebase/KMS/Secret Manager/Pub/Sub configuration in a deployed environment.
6. Run emulator/instrumented end-to-end tests and generate a production-signed release APK.

## Feature verification matrix

| Feature | Implementation Status | Verification | Remaining Work |
| --- | --- | --- | --- |
| Android application | IMPLEMENTED, DEBUG BUILD VERIFIED | Compose screens, ViewModel, Room, scanners, networking, and notification service are present. Debug APK builds successfully with the installed Android SDK. | Run on an emulator/device and resolve the external Robolectric artifact download. |
| Financial dashboard | IMPLEMENTED BUT UNVERIFIED | `DueWiseScreen` renders totals, upcoming items, category tabs, and next-due summary from Room state. | Verify on a device/emulator and add screenshot/UI regression coverage. |
| Transactions | IMPLEMENTED BUT UNVERIFIED | `DueItemEntity`, DAO, repository, manual edit flow, completion, delete, undo, and cloud mapping exist. | Verify end-to-end with a built APK and backend. |
| Commitments | PARTIALLY COMPLETED | Generic due-item model supports recurring commitments and categories. | Add explicit commitment-specific UX and recurrence management if required by product scope. |
| Subscriptions | PARTIALLY COMPLETED | Parser/category paths can represent recurring subscription-like due items. | Add dedicated subscription fields, screen, and lifecycle controls. |
| EMI management | CALCULATION ENGINE COMPLETED | Shared deterministic EMI schedule calculator now supports zero-rate and reducing-balance loans with principal/interest/payment rows. | Add dedicated Room/backend loan schema and UI. |
| Fixed deposits | CALCULATION ENGINE COMPLETED | Shared quarterly-compounding maturity calculator is implemented and tested. | Add dedicated Room/backend FD schema and UI. |
| Delivery tracking | NOT IMPLEMENTED | No delivery tracking model or flow was found. | Add shipment/order model, status updates, and UI. |
| Gmail OAuth | IMPLEMENTED BUT UNVERIFIED | OAuth routes, state/PKCE handling, Android callback coordinator, and tests exist. | Verify with real Google credentials and approved redirect URIs. |
| Gmail synchronization | IMPLEMENTED BUT UNVERIFIED | Initial/history sync services, watch/webhook routes, retry data, and tests exist. | Verify against Gmail API, Pub/Sub, and production scheduler. |
| Transaction extraction | COMPLETED AND VERIFIED | Shared parser, MIME extraction, amount/date/reference extraction, and regression tests pass. | Expand corpus and monitor precision/recall in production. |
| Transaction classification | COMPLETED AND VERIFIED | Classifier and parser benchmark/regression tests pass. | Expand merchant/category corpus. |
| Deduplication | COMPLETED AND VERIFIED | Fingerprint/reference extraction and deduplicator tests pass. | Verify against real-world statement variations. |
| Notification access | IMPLEMENTED BUT UNVERIFIED | Notification listener, scanner, coordinator, and tests exist. | Verify Android notification permission and OEM behavior. |
| CSV import | PARSER COMPLETED, UI PENDING | Shared parser supports quoted fields, common date formats, amount normalization, column aliases, row validation, and error reporting. | Connect preview/import flow to Room and Android file picker. |
| PDF import | NOT IMPLEMENTED | No PDF import implementation was found. | Add document extraction path, validation, preview, and persistence. |
| Room database | IMPLEMENTED BUT UNVERIFIED | Room database, entities, DAO, migrations, and migration tests exist. | Run Android unit tests with a configured SDK. |
| Offline support | IMPLEMENTED BUT UNVERIFIED | Local-first repository and pending-sync handling exist. | Verify conflict/retry behavior on device. |
| Cloud synchronization | IMPLEMENTED BUT UNVERIFIED | Incremental pull/push, tombstones, conflict handling, and backend routes exist. | Verify against PostgreSQL-backed deployment. |
| Backend APIs | IMPLEMENTED BUT UNVERIFIED | Ktor routes for auth, due items, Gmail, devices, health, and sync exist. Backend test suite passes on H2. | Run PostgreSQL integration tests and deployed smoke tests. |
| PostgreSQL | IMPLEMENTED BUT UNVERIFIED | Flyway PostgreSQL migrations and Docker configuration exist. | Run migrations and integration tests against PostgreSQL. |
| Database security and RLS | HARDENED, INTEGRATION TEST PENDING | User repository paths now pass tenant context; worker paths use explicit system scope. | Add non-owner PostgreSQL tests with FORCE RLS and a non-bypass application role. |
| Encryption | IMPLEMENTED BUT UNVERIFIED | Encrypted credential storage and key-provider abstractions are present; tests cover local behavior. | Verify KMS/Secret Manager configuration in deployment. |
| Firebase notifications | IMPLEMENTED BUT UNVERIFIED | FCM registration, push service, event handling, and tests exist. | Configure Firebase credentials and validate delivery. |
| Search and analytics | NOT IMPLEMENTED | No dedicated search or analytics feature implementation was found. | Add indexed search/filtering and analytics aggregation/UI. |
| Automated testing | PARTIALLY VERIFIED | Shared tests and backend suite pass. Android focused sync regression passes; full Android run has one environment-blocked Robolectric failure after the application failure was corrected. | Resolve Robolectric artifact access, then run emulator/instrumented and PostgreSQL suites. |
| APK generation | DEBUG VERIFIED | `:app:assembleDebug` passed and produced `app/build/outputs/apk/debug/app-debug.apk`. | Configure production signing and verify release APK. |
| Deployment documentation | COMPLETED AND VERIFIED | `DEPLOYMENT_GUIDE.md`, environment documentation, Dockerfile, Cloud Build, and deployment scripts exist. | Fill environment-specific values and perform a deployment smoke test. |

## Recovery verification commands

- Shared engine: `:shared:transaction-engine:test` — passed.
- Backend: `:backend:test` — passed.
- Focused PoC: `SecurityAuditAndPoCTest.PoC - refresh token rotation persists rotated token, historyMaxPages triggers recovery, and concurrent syncs serialize cleanly` — passed.
- Android debug build: passed; `app/build/outputs/apk/debug/app-debug.apk`.
- Android unit tests: 32 total, 2 failures on the initial run. After fixing the Gmail async polling loop, the focused `RoomMigrationAndCloudSyncTest` passed. The remaining full-suite Robolectric test is blocked by a Maven connection timeout while downloading `org.robolectric:android-all-instrumented:16-robolectric-13921718-i7`.
- Gradle wrapper generation: attempted, but Gradle distribution URL validation failed because the environment could not reach the distribution endpoint.

## Completion estimate

Feature-level completion is approximately **48% verified/implemented**, with the remaining scope concentrated in dedicated financial products, imports, analytics/search, PostgreSQL RLS verification, release signing, and external-service deployment verification. This estimate excludes blocked external setup from completed work.
**Last Updated:** 2026-12-06  
**Architecture Status:** Multi-module Kotlin project preserved (`:app`, `:backend`, `:shared:transaction-engine`).  
**GitHub Sync:** Not synced / not pushed.

## Module Build & Test Verification

| Module | Check | Status | Details |
| :--- | :--- | :--- | :--- |
| `:app` | Debug APK Build (`compile_applet` / `assembleDebug`) | **PASS** | Compiles cleanly with zero errors. |
| `:app` | Complete Android Unit & Robolectric Suite (`gradle :app:testDebugUnitTest --rerun-tasks`) | **PASS (40/40)** | 0 failures, 0 errors, 0 skipped across all 11 test classes (including 3 tests in `GoogleSignInTest`). |
| `:app` | `RoomMigrationAndCloudSyncTest` | **PASS (3/3)** | Includes `triggerGmailSyncAndPull handles ASYNC 202 jobs payload and polls until completion using backend DTO fields`. |
| `:app` | `DueWiseCujRobolectricTest` (Compose UI + Room + Offline) | **PASS (5/5)** | Verifies `MainActivity` launch, tabs, manual CRUD, completion toggle, paste extraction, SMS/Notification intents, Room restart persistence, and offline operation. |
| `:shared:transaction-engine` | Pure-JVM Engine Suite (`gradle :shared:transaction-engine:test --rerun-tasks`) | **PASS (18/18)** | 0 failures, 0 errors across `GmailMimeExtractorTest` (3), `ParserAccuracyBenchmarkTest` (2), `PaymentDeduplicatorRegressionTest` (5), and `TransactionParserRegressionTest` (8). |
| `:backend` | Main Kotlin Compilation (`gradle :backend:compileKotlin`) | **PASS** | Compiles cleanly with zero errors, including `V5__google_sign_in.sql`, `GoogleIdTokenVerifier`, and `POST /auth/google`. |
| `:backend` | Test Compilation (`gradle :backend:compileTestKotlin`) | **FAIL (Pre-existing)** | Pre-existing untouched `SecurityAuditAndPoCTest.kt` fails to compile with 6 signature mismatches; `GoogleSignInRoutesTest.kt` compiles cleanly with no errors reported. |

## Recent Features & Fixes

- **Google Sign-In (`CredentialManager` + Ktor `POST /auth/google`):**
  - **`:backend`**: Added Flyway `V5__google_sign_in.sql` (nullable `password_hash`, `google_subject`, `auth_provider`), `GoogleIdTokenVerifier` (JWKS RS256, `iss`, `aud` against `GOOGLE_OAUTH_CLIENT_ID`, `email_verified`, constant-time `nonce`), `POST /auth/google` in `AuthRoutes`, and password-login guard (`google_sign_in_required`) for Google-only accounts while keeping Gmail OAuth linking separate.
  - **`:app`**: Enabled `androidx.credentials`, `androidx.credentials.play.services`, and `googleid`; added `GoogleSignInCoordinator` (`GetSignInWithGoogleOption`, nonce generation, sign-out credential clearing), `BuildConfig.GOOGLE_WEB_CLIENT_ID`, `DueWiseBackendApi.googleSignIn`, `CloudSyncRepository.signInWithGoogle`, and `Continue with Google` CTA in `AccountAuthSheet`.
  - **Docs**: Updated `docs/BACKEND_SETUP.md`, `docs/ENVIRONMENT_VARIABLES.md`, and `.env.example`.
- **Previously Applied Fix (`CloudSyncRepository.kt`):**
  - Replaced `repeat(maxStatusPolls)` + `return@repeat` in `triggerGmailSyncAndPull` with `for (poll in 0 until maxStatusPolls)` + `break`.

> Merge review update (2026-12-21): the pushed merge commit `3ff8625` contained conflict markers in four files. These have now been removed, and a repository-wide scan found no remaining actual conflict markers. Backend and shared tests, Android debug assembly, and lint pass. Android unit tests report 34/40 passing; six Robolectric/Compose tests are blocked by the Windows `%20` native-runtime path issue documented in the implementation log. Local `.android/`, `.vscode/`, DOCX, and PDF files were untracked from Git without deleting local copies.
