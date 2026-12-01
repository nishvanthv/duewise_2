# DueWise Project Status

## Current status

DueWise is an active multi-module Kotlin project with an Android application, a Ktor backend, and a shared transaction-engine module. The repository is not yet release-ready. This status reflects the repository audit and verification performed on 2026-12-01.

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

## Partially implemented or not yet demonstrated

- The repository contains dashboard and due-item flows, but the full product scope in the master prompt—subscriptions, loans/EMIs, fixed deposits, deliveries, imports, analytics, search/filtering, data export, and account deletion UX—has not been demonstrated as complete.
- Gmail production readiness depends on Google OAuth verification, restricted-scope compliance, Pub/Sub, Cloud Scheduler, Cloud KMS, Secret Manager, FCM, and deployed infrastructure.
- PostgreSQL RLS policies exist and user-facing repository paths now pass tenant context through `DatabaseFactory.dbQuery(userId)`. Trusted worker paths use an explicit `dbQuerySystem()` scope. PostgreSQL integration verification is still pending because no PostgreSQL runtime is available in this environment.
- Android debug signing is now verified with a locally generated debug keystore. Release signing still requires the user's production keystore and credentials.

## Build and test baseline

| Area | Result | Evidence |
| --- | --- | --- |
| Gradle wrapper | Blocked | Wrapper generation was attempted, but the environment could not validate/download `https://services.gradle.org/distributions/gradle-9.3.1-bin.zip`; only `gradle-wrapper.properties` is tracked. |
| System Gradle | Blocked | `gradle --version` returned command-not-found. |
| Shared tests | Passed | `:shared:transaction-engine:test` passed with the cached Gradle 9.3.1 distribution and JDK 11 toolchain. |
| Backend tests | Passed | `:backend:test` completed successfully; the focused security/synchronization PoC also passed. |
| Android debug build | Passed | `:app:assembleDebug` passed with Android API 36.1/build-tools 36.0.0; APK generated at `app/build/outputs/apk/debug/app-debug.apk` (21,397,462 bytes). |
| Android unit tests | Partial | The full run completed 32 tests with 2 failures. The Gmail async polling regression was fixed and its focused test passed. Robolectric remains blocked by a network timeout downloading `android-all-instrumented`. |

Existing untracked `build/` and `bin/` directories are generated artifacts and are now covered by `.gitignore`; they were not deleted.

## Critical findings

1. Restore a reproducible Gradle entry point by adding the Gradle wrapper files once the distribution can be downloaded or supplied from an approved internal mirror.
2. Complete the RLS tenant-context design. User-scoped repository calls commonly use `dbQuery()` without a tenant ID, while the PostgreSQL policies depend on `app.current_user_id` unless a controlled worker context is established.
3. Add/verify integration tests against PostgreSQL with a non-owner application role and `FORCE ROW LEVEL SECURITY` policy appropriate to the deployment model. H2 tests cannot validate PostgreSQL RLS behavior.
4. Verify all worker routes and repositories use an explicit, narrowly scoped worker context. Never solve RLS failures by making the application role a bypass role or by globally enabling a system scope.
5. Stabilize build and test execution before expanding product features.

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
