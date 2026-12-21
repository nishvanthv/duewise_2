# DueWise Preservation & Preview Readiness Plan

Preserve the imported multi-module DueWise project—native Kotlin Android app, Room local persistence, shared transaction engine, and Ktor/PostgreSQL backend—completely intact while confirming on-device preview readiness and optional backend connectivity paths.

## User Review & Critical Decisions

> [!IMPORTANT]
> Clarifying questions were dismissed, so this plan defaults to **strict preservation**: zero source code rewrites, zero restyling, zero GitHub syncing, and keeping all original modules untouched. Approve to confirm preservation-only verification, or request revisions if you want to wire a live backend URL or investigate the single failing Android unit test.

- **Preservation Posture (Default)**: Keep the Android UI, Room schema, shared transaction engine, and Ktor/PostgreSQL backend untouched; keep only the existing build configuration adjustment that prevents empty backend environment placeholders from breaking Android compilation.
- **Preview Mode (Default)**: Run the native Android APK in standalone on-device mode using Room, DataStore, SMS/Notification scanning, and local text/share extraction without requiring backend or Firebase credentials.
- **Optional Cloud & Test Follow-Ups**: Only if you choose to proceed with verification or cloud testing later, run the pure-JVM shared engine and Ktor backend test suites, optionally configure a reachable backend base URL, or inspect the one failing async-polling assertion in the Android cloud sync test suite.

---

## 1. Overview & Core Concept

- **What It Does**: DueWise is a privacy-first payment radar that detects upcoming subscriptions, cash-on-delivery orders, and bills from local SMS messages, captured app notifications, shared/pasted text, manual entries, and optional cloud-synced Gmail inboxes.
- **Target Audience**: Android users who want immediate on-device tracking of upcoming financial obligations without surrendering raw message bodies to third-party servers, with optional encrypted cloud backup and Gmail History API sync.
- **Key Value**: The imported repository retains the complete end-to-end architecture across mobile, shared parsing logic, and cloud backend—allowing immediate native Android previewing on-device while preserving every production backend capability intact.

---

## 2. User Experience & Visual Design

- **Key User Flows**:
  - **Dashboard & Triage**: Users switch across Subscriptions, COD, and Bills tabs, inspect the hero total and next-due summary, expand or collapse Past Dates, toggle Completed items, and open detail sheets to mark items paid/delivered, reopen, edit, or delete with an Undo snackbar.
  - **Local Capture & Extraction**: Users tap Sync & Scan to inspect permitted local SMS and buffered notifications, tap Add for manual entry, or use Paste Email or Text / Android Share to parse raw text locally into deduplicated entries.
  - **Sources & Cloud Account Sheets**: Users manage SMS and Notification Listener permissions, toggle All-Inbox Sync, configure notification alert preferences, and optionally sign in, connect Gmail via PKCE OAuth Custom Tabs, or trigger cloud sync when a backend is reachable.
- **Visual Identity & Theme**:
  - *Aesthetic Direction*: High-contrast obsidian dark fintech radar with crisp hairline borders and high-legibility numeric hierarchy.
  - *Color Palette & Mood*: Deep obsidian canvas (`#0B0D0E`), layered charcoal (`#14171A`) and slate onyx (`#1B2024`) surfaces, electric lime (`#C8FF00`) primary action/accent highlights, pure mist (`#F4F6F8`) and cool ash (`#8B95A1`) text hierarchy, plus amber (`#FFB020`), coral (`#FF5A5F`), and emerald (`#34D399`) status indicators.
  - *Typography & Hierarchy*: Bold geometric display headings paired with clean sans-serif body and uppercase micro-labels for totals, due dates, and source badges.
  - *Component Styling & Layout*: Edge-to-edge Material 3 layout with safe-drawing insets, floating action button, modal bottom sheets, 48dp+ touch targets, and subtle pulsing/fading status feedback.
- **Interactive Feedback & Motion**: Animated scanning status indicators, dismissible warning/success banners, and snackbar Undo recovery on item status changes or deletions.

---

## 3. Key Product Decisions & Trade-Offs

- **Decision 1: Strict Preservation Over Compatibility Rewrites**
  - *Chosen Approach*: Keep the native multi-module Kotlin Android app, Ktor server, PostgreSQL migrations, Room storage, and shared transaction engine exactly as imported.
  - *Why*: The native Android APK already compiles and launches directly in the streaming emulator; rewriting or mocking components would destroy original behavior and architectural fidelity.
  - *Alternatives Considered*: Replacing backend calls with in-memory stubs or simplifying modules—rejected to protect original production code.

- **Decision 2: Isolate Backend Secrets from Android Build Generation**
  - *Chosen Approach*: Keep backend-only environment variable keys excluded from Android's `BuildConfig` generator while leaving the shared environment template intact for the Ktor server.
  - *Why*: Empty backend placeholders in the shared template otherwise produce invalid Java syntax during Android compilation and risk bundling server-side secret names into the mobile APK.
  - *Alternatives Considered*: Removing the backend template or populating fake values—rejected because the backend relies on those variable definitions and fake values would leak into client builds.

- **Decision 3: Defer Cloud & Push Credentials Until Needed**
  - *Chosen Approach*: Allow on-device previewing with the default API endpoint fallback and optional Firebase configuration rather than blocking startup on backend, OAuth, or FCM setup.
  - *Why*: Local Room storage, parsing, and UI flows function offline, whereas Cloud Sync, Gmail OAuth, and FCM require external PostgreSQL, Google OAuth, and Firebase services.
  - *Alternatives Considered*: Requiring live backend and Firebase credentials upfront—rejected because it blocks local previewing.

---

## 4. Technical Architecture & Data Strategy *(Technical Reference)*

- **Architecture & Component Diagram**:

```text
┌────────────────────────────────────────────────────────────────────┐
│                       Android Client App                           │
│                                                                    │
│  ┌──────────────────────┐        ┌──────────────────────────────┐  │
│  │  Jetpack Compose UI  │◄──────►│        App ViewModel         │  │
│  │  (Tabs, Cards,       │        │  (StateFlow, Permission &    │  │
│  │   Bottom Sheets)     │        │   Sync Orchestration)        │  │
│  └──────────────────────┘        └──────────────┬───────────────┘  │
│                                                 │                  │
│          ┌──────────────────────┬───────────────┴──────────┐       │
│          ▼                      ▼                          ▼       │
│  ┌───────────────┐      ┌───────────────┐        ┌──────────────┐  │
│  │ Local Scanners│      │ Room +        │        │ Cloud Sync   │  │
│  │ (SMS, Notif,  │─────►│ DataStore     │◄──────►│ HTTP Client  │  │
│  │  Share/Paste) │      │ Persistence   │        │ (Retrofit)   │  │
│  └───────┬───────┘      └───────────────┘        └──────┬───────┘  │
│          │                                              │          │
└──────────┼──────────────────────────────────────────────┼──────────┘
           │                                              │ HTTPS
           ▼                                              ▼
┌──────────────────────────┐                 ┌───────────────────────┐
│ Shared JVM Transaction   │                 │   Ktor Cloud Backend  │
│ Engine                   │◄────────────────┤                       │
│ (Parser, Classifier,     │   Shared Logic  │  Auth, OAuth PKCE,    │
│  Amount/Date Extractors, │                 │  Gmail Sync/Watch,    │
│  Deduplicator, MIME)     │                 │  FCM Push, KMS Crypto │
└──────────────────────────┘                 └───────────┬───────────┘
                                                         │ JDBC / Flyway
                                                         ▼
                                             ┌───────────────────────┐
                                             │  PostgreSQL Database  │
                                             │  (RLS & Migrations)   │
                                             └───────────────────────┘
```

- **Data Model & State**:
  - **On-Device Storage**: Versioned Room database storing normalized due items (category, amount, currency, due timestamp, billing cycle, source provenance, deduplication fingerprints, reference keys, and cloud sync state) alongside captured notification snapshots, plus DataStore for user preferences and JWT/session metadata.
  - **Cloud Storage**: Flyway-managed PostgreSQL schema with tenant-isolated user accounts, encrypted Gmail OAuth credentials, PKCE state tokens, sync cursor/watch state, sync jobs, normalized due items, message references (without retaining raw email bodies), and device FCM registrations.
- **Interactive Component & State Mapping**:
  - Local user actions (manual create/edit, completion toggle, soft delete/undo, paste/share extraction, local SMS/notification scan) mutate Room and DataStore immediately and update reactive `StateFlow` UI state offline.
  - Cloud-dependent actions (register/sign-in, Gmail OAuth connect, incremental pull/push sync, account deletion) check network availability and route through authenticated Retrofit calls, surfacing clear offline or error banners when no backend is reachable.
- **Key Sequences & Integrations**:
  - **Android Preview Verification**: Confirm debug APK compilation and emulator availability with zero source modifications.
  - **Optional Verification Upon Approval**: Execute the pure-JVM shared engine and backend test suites (`H2`/Flyway in-memory) and report exact results, leaving all production code unchanged.
