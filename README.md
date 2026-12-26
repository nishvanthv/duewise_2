# DueWise

A privacy-conscious Android application for tracking upcoming payments, bills, subscriptions, and cash-on-delivery deliveries. DueWise combines manual entry with consent-based extraction from SMS, Android notifications, and linked Gmail messages, then organizes detected items into a local-first due tracker with optional cloud synchronization.

## Problem

People receive payment reminders and delivery updates across different apps, email accounts, and messages. Important due dates can be missed when these reminders remain scattered. DueWise aims to consolidate likely upcoming commitments into one searchable, editable view while retaining local access when offline.

## What has been accomplished

### Android application

- Kotlin Android application using Jetpack Compose.
- Room local persistence for offline-first use.
- Manual creation, editing, completion, and review of due items.
- SMS and notification-intent scanning, subject to Android permissions and notification access.
- Paste-based extraction workflow.
- Account and settings UI, including Google Sign-In integration.
- Backend synchronization support.

### Shared transaction engine

- Shared Kotlin/JVM module used by app and backend.
- Parsing and normalization of payment-related content.
- Extraction of merchant, amount, date, and transaction details.
- Classification and deduplication logic.
- Regression tests for parsing and payment deduplication.

### Backend and cloud integration

- Ktor backend with PostgreSQL and Flyway migrations.
- JWT-based account system.
- Google Sign-In using Android Credential Manager and backend ID-token verification.
- Gmail linking as a separate OAuth consent flow from DueWise account sign-in.
- Gmail initial and incremental synchronization architecture.
- Due-item APIs and cloud synchronization.
- Firebase Cloud Messaging integration support.
- Environment configuration and deployment documentation for Google Cloud services.

### Architecture

```text
Android sources
 SMS / notifications / paste / manual entry / linked Gmail
                         |
                         v
             Shared transaction engine
       parsing / normalization / classification / dedup
                         |
              +----------+----------+
              |                     |
              v                     v
          Room database        Ktor backend
          offline-first        JWT / OAuth / APIs
                                    |
                                    v
                               PostgreSQL
                                    |
                         Gmail sync / scheduled jobs
                                    |
                                    v
                           Cloud synchronization
```

## Technology stack

- Kotlin and Android SDK
- Jetpack Compose
- Room
- Android Credential Manager
- Ktor
- PostgreSQL
- Flyway
- JWT authentication
- Google OAuth 2.0 and Gmail API
- Firebase Cloud Messaging
- Gradle multi-module build
- JUnit / Robolectric tests

## Project modules

| Module | Responsibility |
|---|---|
| `:app` | Android UI, local persistence, device integrations, and sync client |
| `:backend` | Ktor service, authentication, Gmail OAuth/sync, and due-item APIs |
| `:shared:transaction-engine` | Shared parsing, normalization, classification, and deduplication |

Useful project documentation:
- [Backend setup](docs/BACKEND_SETUP.md)
- [Environment variables](docs/ENVIRONMENT_VARIABLES.md)
- [Project status](PROJECT_STATUS.md)
- [Implementation log](IMPLEMENTATION_LOG.md)

## Build and test

Use the Gradle wrapper from the repository root.

### Windows PowerShell

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :shared:transaction-engine:test
.\gradlew.bat :backend:compileKotlin
.\gradlew.bat :backend:test
```

### macOS / Linux

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :shared:transaction-engine:test
./gradlew :backend:compileKotlin
./gradlew :backend:test
```

For backend configuration, PostgreSQL, Google OAuth, Gmail integration, and cloud deployment, follow [docs/BACKEND_SETUP.md](docs/BACKEND_SETUP.md).

## Recorded verification status

The repository's `PROJECT_STATUS.md`, last updated **6 December 2026**, records:

| Component / check | Recorded result |
|---|---|
| Android debug APK build | Passed |
| Android unit + Robolectric suite | 40/40 passed |
| Shared transaction-engine suite | 18/18 passed |
| Backend main Kotlin compilation | Passed |
| Backend test suite (H2) | Passed on 21 December 2026, per `PROJECT_STATUS.md` |

These are historical recorded results, not a claim that the entire repository was re-tested while this README was written. Re-run the commands above before making a release.

## Security and privacy considerations

DueWise can process sensitive financial reminders and message content.

- SMS and notification scanning must be explicitly permissioned by the device user.
- Gmail access requires a separate OAuth consent flow and should request only the minimum required scopes.
- Google account sign-in and Gmail mailbox linking are separate capabilities.
- Do not store OAuth client secrets, database passwords, JWT keys, or local encryption keys in source control.
- Use a managed secret store for deployed services.
- Provide clear controls to disconnect Gmail, revoke access, delete account data, and understand what is synchronized.
- Minimize retained message content; store extracted fields when possible rather than unnecessary raw message bodies.
- Protect logs and crash reports from leaking payment or message content.

## Current limitations and development roadmap

### P0 — Restore a fully green build and test pipeline

- [x] Fix the compilation errors in `SecurityAuditAndPoCTest.kt`.
- [ ] Run the complete backend test suite, not just backend main-source compilation.
- [ ] Run all Android, shared-engine, and backend tests in CI on every pull request.
- [ ] Re-run the full test matrix from a clean checkout and update `PROJECT_STATUS.md`.
- [x] Verify migrations and row-level security against a clean PostgreSQL 16 database (`backend/scripts/verify_postgres.sh`).
- [ ] Verify migrations against an existing upgraded database.

### P1 — Verify integrations end-to-end

- [ ] Test Google Sign-In with configured Web and Android OAuth clients.
- [ ] Test Gmail linking, consent, token refresh, disconnect, and revocation.
- [ ] Verify initial and incremental Gmail sync against a real test mailbox.
- [ ] Test Pub/Sub push delivery, watch renewal, retry behavior, and scheduled jobs in a controlled cloud project.
- [ ] Validate SMS and notification extraction across different message formats and Android versions.
- [ ] Add integration tests for duplicate reminders, timezone boundaries, partial dates, refunds, and recurring bills.

### P1 — Improve extraction accuracy and user trust

- [ ] Build a labelled, privacy-safe test corpus of synthetic and consented message examples.
- [ ] Measure precision, recall, and field-level extraction accuracy for merchant, amount, due date, and category.
- [ ] Add confidence scores and a review queue for uncertain extractions.
- [ ] Improve recurring-payment and subscription detection.
- [ ] Add robust currency and timezone handling.
- [ ] Prevent duplicate records across SMS, notification, and Gmail sources.
- [ ] Show the source and extraction explanation for each detected due item.

### P1 — Strengthen security and data governance

- [ ] Complete a threat model for local storage, backend APIs, OAuth tokens, and device permissions.
- [ ] Verify encryption at rest and in transit, including token storage and backup behavior.
- [ ] Add authorization tests to ensure users can access only their own due items and connected accounts.
- [ ] Add account export and deletion workflows with verified downstream data removal.
- [ ] Add audit events for sensitive account and integration actions without logging message contents or secrets.
- [ ] Add rate limiting, abuse protection, dependency scanning, and security regression tests.

### P2 — Product and release readiness

- [ ] Add a clear first-run onboarding and permission explanation.
- [ ] Add due-date calendar, recurring payment management, categories, and search/filtering.
- [ ] Improve sync status, retry visibility, and conflict resolution.
- [ ] Add accessibility checks, UI tests on multiple screen sizes, and performance profiling.
- [ ] Create signed release builds and a reproducible release checklist.
- [ ] Add screenshots, architecture diagrams, and a short demo showing manual entry, extraction review, offline use, and cloud sync.

## Definition of done for a resume-ready release

- [ ] All module builds and test suites pass in CI.
- [ ] Google Sign-In and Gmail linking are tested as separate user flows.
- [ ] Extraction quality is measured on a labelled evaluation set.
- [ ] Offline use and cloud synchronization are tested, including conflict cases.
- [ ] Privacy controls, account deletion, and credential handling are documented and tested.
- [ ] A release APK can be installed and demonstrated from a clean setup.
- [ ] The README and status report reflect the actual release branch.

## Resume-ready project description

**DueWise — Privacy-First Intelligent Payment and Subscription Tracker**

Developed a Kotlin Android application with Jetpack Compose and Room for local-first payment tracking, supported by a shared Kotlin transaction-extraction engine and a Ktor/PostgreSQL backend. Implemented consent-based message-source integrations, Google account authentication, Gmail synchronization architecture, and automated tests for parsing, deduplication, offline persistence, and synchronization.

