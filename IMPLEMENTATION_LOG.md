# DueWise Implementation Log

## 2026-12-01 — Recovery audit and verification

### Stage

Repository recovery, build stabilization, and feature audit.

### Completed

- Recovered branch `codex/complete-duewise` at commit `c5b9ae0`.
- Preserved existing uncommitted work and audited Android, backend, shared engine, migrations, documentation, and tests.
- Added build-output ignores for generated `build/` and `bin/` directories.
- Removed the unavailable Foojay resolver plugin from `settings.gradle.kts`.
- Corrected stale backend PoC test APIs and parser fixtures.
- Added/updated `PROJECT_STATUS.md`, `TECHNICAL_DECISIONS.md`, and `DEPLOYMENT_GUIDE.md`.
- Added the feature verification matrix required by the recovery prompt.

### Verification

- `:shared:transaction-engine:test` — passed.
- `:backend:test` — passed.
- Focused security/synchronization PoC — passed.
- `git diff --check` — passed.

### Remaining work

- Android SDK/build/test verification.
- PostgreSQL integration and RLS isolation tests.
- CSV/PDF imports, dedicated subscriptions/EMI/fixed-deposit/delivery flows, search, and analytics.
- Production verification for Gmail, Firebase, KMS, Secret Manager, Pub/Sub, and deployment.
- Restore a Gradle wrapper when the distribution can be supplied or downloaded.

### Exact next task

Configure an Android SDK and PostgreSQL test instance, then run the Android test/build matrix and database/RLS integration suite before implementing the next missing product feature.

## 2026-12-01 — Android compatibility and debug verification

### Completed

- Installed the official Android command-line tools under `C:\Android\Sdk`.
- Installed Android API 36/36.1 platform components and build-tools 36.0.0.
- Generated a local debug keystore required by the repository's explicit debug signing configuration. This is not a production release key.
- Fixed `CloudSyncRepository.triggerGmailSyncAndPull()` so completed asynchronous Gmail jobs stop polling immediately instead of issuing all configured polls.

### Verification

- `:app:assembleDebug` — passed.
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`, 21,397,462 bytes.
- Initial Android unit run: 32 tests, 2 failures.
- Focused async Gmail regression after the fix — passed.
- Remaining Robolectric failure is environmental: Robolectric could not download `android-all-instrumented:16-robolectric-13921718-i7` because the Maven connection timed out.

### Remaining work

- Continue with PostgreSQL tenant-context/RLS integration, then imports and dedicated financial product flows.

## 2026-12-01 — Shared finance and RLS hardening

### Completed

- Added deterministic reducing-balance EMI schedules with exact money rounding, zero-rate support, totals, and installment rows in `shared/transaction-engine`.
- Added fixed-deposit maturity calculation with configurable compounding frequency.
- Added CSV financial-statement parsing with quoted-field handling, common date formats, amount normalization, column aliases, and per-row validation errors.
- Added unit tests for EMI, fixed-deposit, and CSV behavior.
- Added `DatabaseFactory.dbQuerySystem()` for explicit trusted-worker scope.
- Updated user-scoped due-item, Gmail account, sync-job, device, refresh-token, OAuth-state, and user repository paths to establish tenant context; worker-only paths now use the explicit system context.

### Verification

- `:shared:transaction-engine:test` — passed, including the new financial feature tests.
- `:backend:compileKotlin` — passed after correcting system-query labels.
- `:backend:test` — passed after the tenant-context changes.
- Rebuilt `:app:assembleDebug` after the shared-module changes — passed; APK remains `app/build/outputs/apk/debug/app-debug.apk`.

### Remaining work

- Run the full backend test suite after the RLS context changes.
- Add PostgreSQL integration tests with a non-owner/non-bypass role; Docker/PostgreSQL is not available in this environment.
- Connect CSV preview/import to Android file selection and Room, and add PDF extraction with a supported Android library.
