# DueWise — Google OAuth & Restricted Scope Compliance Assessment

## 1. Scope Classification & Permitted Use Validation
- **Requested Gmail Scope (Phase 3 Implemented):** `https://www.googleapis.com/auth/gmail.readonly` (+ `openid`, `https://www.googleapis.com/auth/userinfo.email` for verified account identification).
- **Google Classification:** **Restricted Scope** (`gmail.readonly`) under the Google API Services User Data Policy.
- **Use-Case Eligibility:** Personal finance and subscription/bill obligation tracking is a **permitted use case** under Google's Limited Use policy because email extraction directly powers the core, prominent user-facing obligation dashboard inside DueWise.

## 2. Implemented Technical Controls (Phases 3–4)
1. **Backend-Only OAuth Client & Secret Isolation:**
   - The OAuth 2.0 Web Client ID, Client Secret, and refresh tokens live exclusively on the backend (`GoogleOAuthClient`, `SecretProvider` / Cloud Secret Manager). No OAuth client secrets or Gmail refresh tokens are stored in `:app` Android code.
   - `GET /gmail/connect` generates cryptographically random single-use `state` and PKCE `S256` `code_verifier` records (`oauth_states`) consumed atomically in `GET /gmail/callback` to prevent CSRF and replay attacks.
   - `GET /gmail/callback` enforces `email_verified == true` and explicitly validates that `https://www.googleapis.com/auth/gmail.readonly` was granted on Google's granular consent screen; otherwise the token is immediately revoked via `https://oauth2.googleapis.com/revoke`.
2. **Envelope Encryption & Instant Access Token Lifecycle:**
   - Refresh tokens are encrypted at rest in `oauth_credentials` using a per-record 256-bit AES-GCM DEK wrapped by Google Cloud KMS (`CloudKmsEnvelopeEncryptor`).
   - Short-lived access tokens are held only in process RAM (`GmailAccessTokenProvider`) and never written to PostgreSQL or logs.
3. **No Raw Email Body Retention:**
   - `GmailInitialSyncService` retrieves messages (`format=full`), extracts readable text transiently in memory via `GmailMimeExtractor`, parses normalized obligations via `OnDeviceTransactionParser`, and discards raw email payloads immediately.
   - PostgreSQL persists only normalized `due_items` (with a bounded `<= 280` char focused snippet), `payment_references`, and minimal `gmail_message_refs` (`gmail_message_id`, `history_id`, `internal_date_ms`, `parser_version`).
4. **No AI/ML Training or Ad Sharing:**
   - Extraction uses deterministic rules-based Kotlin matching (`:shared:transaction-engine`), never external LLMs or generalized ML training pipelines.
5. **User Revocation & Data Deletion:**
   - `DELETE /gmail/accounts/{id}` revokes the refresh token at Google's `/revoke` endpoint, deletes `oauth_credentials`, deletes `gmail_message_refs`, cancels pending sync jobs, resets `gmail_sync_state`, and optionally soft-deletes account-sourced `due_items`.

## 3. Mandatory Requirements Before Public Production Launch
1. **OAuth App Verification (Google Trust & Safety):**
   - Verified domain ownership in Google Search Console for the backend redirect domain (`https://<domain>/gmail/callback`) and homepage.
   - Public Privacy Policy & Terms of Service explicitly documenting Google API Services User Data Policy **Limited Use** compliance.
   - Demo video showing the complete user consent flow and prominent in-app display of extracted items.
2. **Annual CASA Security Assessment (App Defense Alliance):**
   - Because DueWise's Ktor backend retrieves and transiently parses restricted Gmail messages on server infrastructure, Google requires an annual third-party **CASA (Cloud Application Security Assessment)** with an authorized ADA lab and submission of a Letter of Validation (LOV) before lifting Google Cloud OAuth Testing mode (100-user cap).
