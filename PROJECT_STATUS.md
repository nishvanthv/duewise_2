# DueWise Project Status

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
