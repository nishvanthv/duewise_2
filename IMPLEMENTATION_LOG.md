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

## 2026-12-21 — Readiness baseline and Gradle wrapper

### Completed

- Reviewed the 15-page engineering and market-readiness guide and reconciled its release roadmap with the repository's preservation/preview plan.
- Generated the Gradle 9.3.1 wrapper from the locally cached distribution after the distribution URL probe was blocked. Restored URL validation and kept the official HTTPS distribution URL in `gradle-wrapper.properties`.
- Removed the unused Android direct Gmail scanner/account-manager path and its Play Services Auth dependency after confirming backend-managed OAuth/sync as the canonical flow.
- Extended PostgreSQL RLS migration coverage to the users, audit logs, and notification event tables and enabled `FORCE ROW LEVEL SECURITY` across tenant tables.
- Recorded India/INR as the working MVP market/default-currency choice.
- Refreshed `PROJECT_STATUS.md` with current build, test, and device evidence.

### Verification

- `gradlew.bat --version` — passed (Gradle 9.3.1).
- `gradlew.bat :shared:transaction-engine:test :backend:test :app:assembleDebug` — passed after Gmail cleanup and RLS migration changes; 43 tasks executed and 5 were up-to-date.
- `gradlew.bat :app:testDebugUnitTest` — 32 tests ran, 31 passed. One Robolectric test failed because its native runtime loader looked for `android-all-instrumented` under a path with `%20` instead of the actual space in the Windows user directory. The artifact exists at the correctly spaced `.m2` path.
- `gradlew.bat :app:lintDebug :app:assembleDebug` — passed after fixing all five lint errors; lint reports 75 remaining warnings.
- `adb devices -l` — ADB started, but no emulator or device was attached.

### Remaining work

- Fix the Robolectric path issue and rerun all Android unit tests; perform emulator/device QA.
- Add PostgreSQL integration tests using `FORCE ROW LEVEL SECURITY` and a non-owner, non-bypass role.
- Run the PostgreSQL-only V5 migration against a real PostgreSQL instance; Docker and PostgreSQL client/server tools are not installed in this workspace.
- Agree on permanent app identity, launch market, MVP scope, canonical Gmail path, privacy/data-retention policy, and production API/OAuth/Firebase configuration before market-facing work.
- Complete import UX, product-scope decisions, deployed cloud verification, production signing, and release evidence described in the engineering guide.
