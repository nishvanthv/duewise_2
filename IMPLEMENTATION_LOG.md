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
## 2026-12-03 — Fix Async Gmail Sync Polling Loop (`CloudSyncRepository`)

### Root Cause
In `app/src/main/java/com/example/data/sync/CloudSyncRepository.kt` (`triggerGmailSyncAndPull`), the status polling loop used Kotlin's `repeat(maxStatusPolls) { ... }` with `if (!stillActive) return@repeat`. Because `return@repeat` only returns from a single iteration's lambda (behaving like `continue`, not `break`), the loop always exhausted all `maxStatusPolls` iterations even when `GET /gmail/sync/status` already returned `SUCCEEDED`.

### Change Applied
- **`app/src/main/java/com/example/data/sync/CloudSyncRepository.kt`** (lines 331–341):
  - Replaced `repeat(maxStatusPolls)` with `for (poll in 0 until maxStatusPolls)`.
  - Replaced `if (!stillActive) return@repeat` with `if (!stillActive) break`.
  - Preserved `pollDelayMs`, `maxStatusPolls`, `safeApiCall` error handling, fallback behavior, and all unrelated synchronization logic.

### Verification Results
- `gradle :app:testDebugUnitTest --tests "com.example.RoomMigrationAndCloudSyncTest" --rerun-tasks`: **PASS (3/3)** — `GET /gmail/sync/status` is now called once (`statusPollCount == 1`) when the job is immediately `SUCCEEDED`.
- `gradle :app:testDebugUnitTest --rerun-tasks`: **PASS (37/37)** across all 10 Android test classes (`BackendNetworkingAndAuthTest`: 3, `DueWiseCujRobolectricTest`: 5, `DueWiseUiStateTest`: 2, `EngineEquivalenceTest`: 2, `ExampleRobolectricTest`: 1, `ExampleUnitTest`: 1, `OnDeviceTransactionParserTest`: 13, `PaymentDeduplicatorTest`: 4, `RoomMigrationAndCloudSyncTest`: 3, `ScanCoordinatorAndOAuthNotificationsTest`: 3).
- `compile_applet` (`assembleDebug`): **PASS** — debug APK compiled cleanly.

### Workspace File Diff Summary
- Production Kotlin code modified: `app/src/main/java/com/example/data/sync/CloudSyncRepository.kt` (only the 2-line `for`/`break` fix in `triggerGmailSyncAndPull`).
- Prior import/verification workspace edits already present before this fix: `app/build.gradle.kts` (`secrets.ignoreList` excluding empty `.env.example` backend keys) and `app/src/test/java/com/example/DueWiseCujRobolectricTest.kt` (non-production Robolectric CUJ tests).
- Documentation created: `PROJECT_STATUS.md`, `IMPLEMENTATION_LOG.md`.
- GitHub sync: None performed.

## 2026-12-06 — Implement Google Sign-In (`CredentialManager` + Ktor `POST /auth/google`)

### Architecture Preserved
- Preserved multi-module Kotlin structure (`:app`, `:backend`, `:shared:transaction-engine`).
- Kept existing Ktor/PostgreSQL JWT account system and separated Cloud Account Sign-In (`Continue with Google` -> `POST /auth/google`) from Gmail Inbox OAuth linking (`SourcesBottomSheet` -> `GET /gmail/connect`).

### Changes Applied
- **Backend (`:backend`)**:
  - `backend/src/main/resources/db/migration/V5__google_sign_in.sql`: Nullable `password_hash`, `google_subject` (`uq_users_google_subject`), and `auth_provider`.
  - `backend/src/main/kotlin/com/duewise/backend/security/GoogleIdTokenVerifier.kt`: Verifies RS256 Google ID tokens via Google JWKS, `iss`, `aud` (`GOOGLE_OAUTH_CLIENT_ID`), `email_verified`, and constant-time `nonce`.
  - `backend/src/main/kotlin/com/duewise/backend/db/Tables.kt`, `UserRepository.kt`, `routes/AuthRoutes.kt`, `Application.kt`: Added `POST /auth/google`, user matching/linking (`findOrCreateGoogleUser`), `google_sign_in_required` guard on `/auth/login`, and `googleSubject` clearing on `DELETE /auth/me`.
  - `backend/src/test/kotlin/com/duewise/backend/GoogleSignInRoutesTest.kt`: Added backend tests for `POST /auth/google` user creation, account linking, passwordless guard, account deletion purge, and invalid token rejection.
- **Android (`:app`)**:
  - `app/build.gradle.kts`, `.env.example`: Added `BuildConfig.GOOGLE_WEB_CLIENT_ID`, ignored `DUEWISE_API_BASE_URL` and `GOOGLE_WEB_CLIENT_ID` in Secrets plugin, and enabled `androidx.credentials`, `androidx.credentials.play.services`, and `googleid`.
  - `app/src/main/java/com/example/scanner/GoogleSignInCoordinator.kt`: Credential Manager (`GetSignInWithGoogleOption`), `MutableContextWrapper(activityContext)`, secure nonce generator, response parser, and `clearCredentialState` on sign-out/account deletion.
  - `app/src/main/java/com/example/data/remote/DueWiseApiModels.kt`, `DueWiseBackendApi.kt`, `data/sync/CloudSyncRepository.kt`: Added `GoogleSignInRequestDto`, `@POST("auth/google")`, and `signInWithGoogle`.
  - `app/src/main/java/com/example/ui/components/AccountAuthSheet.kt`, `DueWiseScreen.kt`, `DueWiseViewModel.kt`, `MainActivity.kt`, `res/values/strings.xml`: Added `Continue with Google` CTA (`auth_google_button`) and Credential Manager launch flow.
  - `app/src/test/java/com/example/GoogleSignInTest.kt`: Added Robolectric/Compose UI, repository HTTP mock, and coordinator unit tests.
- **Docs**: Updated `docs/BACKEND_SETUP.md` (Cloud Console Web + Android OAuth setup) and `docs/ENVIRONMENT_VARIABLES.md`.

### Verification Results
- `compile_applet` (`assembleDebug`): **PASS**.
- `gradle :app:testDebugUnitTest :shared:transaction-engine:test --rerun-tasks`: **PASS** (`:app`: **40/40** across 11 classes; `:shared:transaction-engine`: **18/18** across 4 classes).
- `gradle :backend:compileKotlin`: **PASS**.
- `gradle :backend:compileTestKotlin`: **FAIL (pre-existing untouched file)**: 6 pre-existing compiler errors in `backend/src/test/kotlin/com/duewise/backend/SecurityAuditAndPoCTest.kt`; zero errors reported in `GoogleSignInRoutesTest.kt`.
- GitHub sync: None performed.

## 2026-12-21 - Merge conflict cleanup and PR validation

### Review and fixes

- Inspected merge commit `3ff8625` and both parents (`430551b` and `3b31808`), the complete repository tree, the four reported conflict files, Git tracking/ignore state, Android build configuration, sync repository, and backend user repository.
- Removed all actual Git conflict markers from `IMPLEMENTATION_LOG.md`, `PROJECT_STATUS.md`, `app/build.gradle.kts`, and `CloudSyncRepository.kt`. A repository-wide marker scan is clean.
- Kept the polling loop's early exit and backend-managed sync; retained Credential Manager and Google ID dependencies, removed obsolete `play-services-auth`, and preserved the rest of the Android application configuration.
- Preserved both branches' historical implementation notes and the existing current-status detail.
- Removed `.android/`, `.vscode/settings.json`, the master-prompt DOCX, and market-readiness PDF from Git tracking without deleting their local copies. Added ignore rules for these local files, keystores, and environment files.
- Changed the test-only JVM token cipher to use `java.util.Base64`; Android Keystore encryption continues to use Android's API 24-compatible Base64 implementation.
- Routed Google account lookup/link/create through the explicit system database context because pre-authentication has no tenant ID; this allows the configured FORCE RLS policy to work without weakening tenant-scoped repositories. Updated the database context documentation.

### Verification

- `:backend:test :shared:transaction-engine:test` ? passed; backend tests were rerun after the Google sign-in RLS context fix.
- `assembleDebug` ? passed using the SDK at `C:\Android\Sdk`.
- `lint` ? passed with the repository's existing lint warnings.
- `test` ? 34 of 40 Android unit tests passed. Six Robolectric/Compose tests remain blocked because Robolectric resolves `android-all-instrumented` to a malformed path containing literal `%20` in the Windows user directory; associated SQLite-native failures are downstream of that runtime-loading issue. No tests were disabled.
- The merge parent already had the same Android runtime path issue documented. PostgreSQL integration checks were not run because no PostgreSQL service was provisioned.
