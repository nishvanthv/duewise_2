# DueWise Technical Decisions

## 2026 12 01 Audit baseline

### Preserve the existing three-module architecture

The Android client, Ktor backend, and shared transaction-engine module are retained. The master prompt requires completing the existing application, and the current boundaries already separate platform UI, cloud services, and deterministic parsing logic.

### Keep Room as the Android local source of offline records

Room remains the local persistence layer. New sync behavior must preserve existing local data, use explicit migrations, and represent pending uploads, deletions, conflicts, and retries rather than replacing local records with server snapshots.

### Keep Gmail credentials on the backend

The Android client initiates the flow, but OAuth client secrets and Gmail refresh tokens remain backend concerns. Refresh tokens are stored through the existing envelope-encryption abstraction; production KMS configuration remains mandatory.

### Treat PostgreSQL RLS as defense in depth, not as a substitute for repository authorization

Routes must continue to validate authenticated ownership, while database access must establish an explicit tenant or worker context. No global system context may be used for user-facing requests.

### Make build reproducibility a prerequisite

No feature is considered verified until it can be built and tested through a reproducible Gradle command. The missing wrapper entry point was a Stage 2 blocker and has now been restored.

## 2026 12 21 MVP direction

### Default to India and INR

The working MVP market is India with INR as the default currency. The app's existing rupee defaults are retained; currency remains user-configurable.

### Keep Gmail OAuth and mailbox sync on the backend

The backend PKCE/OAuth and Gmail synchronization flow is canonical. Unused Android AccountManager and direct Gmail REST implementations were removed so OAuth credentials and mailbox access stay on the server path.
