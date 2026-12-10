# DueWise

DueWise is a privacy-first Android app for keeping track of upcoming payments. It scans payment-related SMS messages, notifications, and Gmail, then extracts and organizes likely subscriptions, bills, and cash-on-delivery (COD) deliveries. Items can also be added or edited manually, and the app stores data locally for offline use.

The project includes an optional cloud account and sync backend. Android Google Sign-In is used for DueWise accounts; Gmail access is linked separately through Google OAuth so the backend can synchronize Gmail messages.

## Features

- Detect payment and delivery events from SMS and app notifications.
- Connect Gmail and scan relevant messages for upcoming dues.
- Extract transaction details such as amount, merchant, and due date using a shared Kotlin parsing engine.
- Review, edit, complete, and manually add due items.
- Persist data locally with Room and use the app offline.
- Optionally create an account, sync data with the backend, and sign in with Google.
- Receive push notifications through Firebase Cloud Messaging.

Scanning SMS and notifications requires the relevant Android permissions or notification access. Gmail scanning requires the user to link a Gmail account. Cloud account and sync features require a configured backend.

## Project structure

| Path | Description |
| --- | --- |
| `:app` | Android application, built with Kotlin, Jetpack Compose, Room, and Android platform integrations. |
| `:backend` | Ktor service for accounts, authentication, Gmail OAuth and sync, due-item APIs, and push/scheduled processing. |
| `:shared:transaction-engine` | JVM Kotlin library shared by the app and backend for parsing, normalization, classification, date and amount extraction, and deduplication. |
| `docs/BACKEND_SETUP.md` | Detailed local backend and Google Cloud setup and deployment guide. |
| `docs/ENVIRONMENT_VARIABLES.md` | Backend and Android build configuration reference. |
| `PROJECT_STATUS.md` | Most recently recorded build and test status. |
| `IMPLEMENTATION_LOG.md` | Implementation history and verification notes. |

## Requirements

- JDK 21 for the backend and shared module.
- Android Studio with Android SDK Platform 36 (including the configured 36.1 compile SDK) for Android development.
- Docker and Docker Compose for a local PostgreSQL 16 instance when running the backend.
- Google Cloud OAuth credentials for Google Sign-In and Gmail integration.
- A Firebase project/configuration for Firebase messaging features.

The repository includes the Gradle wrapper. Use `gradlew.bat` on Windows or `./gradlew` on macOS/Linux.

## Quick start: Android app

1. Clone the repository and open it in Android Studio, or build from the repository root.
2. Optionally configure the Android build values:
   - `DUEWISE_API_BASE_URL`: backend base URL; defaults to `https://api.duewise.app/`. For the Android emulator with a local backend, use `http://10.0.2.2:8080/`.
   - `GOOGLE_WEB_CLIENT_ID`: Google OAuth Web client ID used by Credential Manager for Google Sign-In. The build also accepts `GOOGLE_OAUTH_CLIENT_ID` as a fallback.
3. Build and install the debug app:

   ```bash
   ./gradlew :app:assembleDebug
   ./gradlew :app:installDebug
   ```

   On Windows, use:

   ```powershell
   .\gradlew.bat :app:assembleDebug
   .\gradlew.bat :app:installDebug
   ```

The Android module is configured for package `com.aistudio.applet.odwurs`, minimum SDK 24, and target SDK 36. Google Sign-In requires a Web OAuth client ID and a matching Android OAuth client configured with the app package name and signing certificate fingerprint. Do not put OAuth client secrets in the Android app.

## Quick start: backend

For the complete OAuth, Gmail push notification, Cloud Run, and production deployment instructions, see [docs/BACKEND_SETUP.md](docs/BACKEND_SETUP.md).

For local development:

1. Create a backend environment file from the template:

   ```bash
   cp backend/.env.example backend/.env
   ```

2. Set the required local values in `backend/.env`, including database credentials, a strong `JWT_SECRET`, a base64-encoded 32-byte `LOCAL_DEV_AES_KEY_BASE64`, and Google OAuth client ID and secret. Use [docs/ENVIRONMENT_VARIABLES.md](docs/ENVIRONMENT_VARIABLES.md) as the full reference.
3. Start PostgreSQL:

   ```bash
   docker compose --env-file backend/.env -f backend/docker-compose.yml up -d
   ```

4. Run the Ktor backend:

   ```bash
   set -a && source backend/.env && set +a
   ./gradlew :backend:run
   ```

   In PowerShell, load the variables from `backend/.env` into the process environment before running Gradle, or follow the Windows-specific setup in the backend guide.

The backend listens on port 8080 by default. Its health endpoints are `/health` and `/health/ready`. Configure `GOOGLE_OAUTH_REDIRECT_URI` to a URI registered for the Google OAuth Web client. For local emulator access, set the Android app's `DUEWISE_API_BASE_URL` to `http://10.0.2.2:8080/`.

Never commit `.env` files, OAuth client secrets, JWT signing keys, or database passwords. Use Google Cloud Secret Manager for deployed environments.

## Build and test

Run commands from the repository root:

```bash
# Android debug APK
./gradlew :app:assembleDebug

# Android unit and Robolectric tests
./gradlew :app:testDebugUnitTest

# Shared transaction engine tests
./gradlew :shared:transaction-engine:test

# Backend tests
./gradlew :backend:test

# Compile backend
./gradlew :backend:compileKotlin
```

Use `gradlew.bat` instead of `./gradlew` on Windows. The backend test suite may need local configuration as described in [docs/BACKEND_SETUP.md](docs/BACKEND_SETUP.md). Check [PROJECT_STATUS.md](PROJECT_STATUS.md) for the latest recorded verification results and known issues.

## API and integration notes

- Backend API base URL is configured at Android build time through `DUEWISE_API_BASE_URL`.
- `POST /auth/google` exchanges a Google ID token for a DueWise cloud session.
- Gmail linking is a separate OAuth flow; the Android Google Sign-In credential is not used to grant Gmail access.
- The backend supports Gmail initial and incremental synchronization, with Pub/Sub push events and scheduled watch renewal in deployed environments. These require Google Cloud setup; see the backend guide.
- Local backend setup uses PostgreSQL. Tests use the Gradle test tasks and the dependencies configured by each module.

## Security and privacy

DueWise processes payment-related messages to identify potential upcoming dues. Review the permissions and connected accounts you grant before enabling scanning. The app has local persistence, while account-based synchronization sends data to the configured DueWise backend. Keep credentials and signing secrets out of source control, and configure production secrets through a managed secret store.

## License

No license file is currently present in the repository. Unless a license is added, reuse and redistribution are not granted by this README.
