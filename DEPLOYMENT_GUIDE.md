# DueWise Deployment Guide

## Current release state

Deployment has not been executed from this workspace. The application requires external Google Cloud, PostgreSQL, Firebase, OAuth, and signing configuration before a production release can be claimed.

## Local backend prerequisites

1. Install a supported JDK for the versions declared by the Gradle modules.
2. Use the checked-in Gradle 9.3.1 wrapper (`gradlew.bat` on Windows, `./gradlew` on macOS/Linux).
3. Copy `backend/.env.example` to `backend/.env` and provide local PostgreSQL credentials, a random JWT secret, and a local AES key.
4. Start PostgreSQL using `backend/docker-compose.yml`.
5. Run shared and backend tests before starting the server.

## Android prerequisites

1. Install the Android SDK matching the declared compile and target SDK levels.
2. Configure `DUEWISE_API_BASE_URL` for the intended environment.
3. Supply Google services configuration only through the supported local configuration mechanism; do not commit secrets.
4. Configure release signing through `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD` in the build environment.
5. Build and verify both debug and release variants with the Gradle wrapper.

## Production prerequisites

- PostgreSQL/Cloud SQL with migrations applied and a least-privilege application role.
- Verified tenant isolation and PostgreSQL RLS tests against the real deployment role.
- HTTPS backend endpoint, Google OAuth consent configuration, restricted-scope verification, and registered callback URI.
- Gmail Pub/Sub topic and authenticated push subscription, Cloud Scheduler jobs, Cloud KMS key, Secret Manager bindings, and FCM configuration.
- Release signing credentials held outside the repository.

## Operational verification

Before release, verify health/readiness endpoints, authentication, account ownership checks, Gmail connect/disconnect, sync retry behavior, notification deduplication, account deletion, database migrations, and the absence of secrets or localhost endpoints in the release artifact.
