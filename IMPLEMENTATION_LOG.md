# DueWise Implementation Log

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

