package com.duewise.backend.routes

import com.duewise.backend.config.GoogleOAuthConfig
import com.duewise.backend.db.AuditLogRepository
import com.duewise.backend.db.GmailAccountRepository
import com.duewise.backend.db.GmailAccountSummary
import com.duewise.backend.db.MissingRefreshTokenException
import com.duewise.backend.db.OAuthStateRepository
import com.duewise.backend.db.UserRepository
import com.duewise.backend.gmail.GmailAccessTokenProvider
import com.duewise.backend.gmail.GmailRateLimiter
import com.duewise.backend.gmail.GmailWatchService
import com.duewise.backend.gmail.GoogleOAuthClient
import com.duewise.backend.gmail.OAuthExchangeException
import com.duewise.backend.gmail.OAuthNotConfiguredException
import com.duewise.backend.gmail.SyncCoordinatorService
import com.duewise.backend.gmail.SyncLockRegistry
import com.duewise.backend.notifications.FcmPushService
import com.duewise.backend.notifications.PushEventType
import com.duewise.backend.security.EnvelopeEncryptor
import com.duewise.backend.security.JwtService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.plugins.origin
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import java.net.URI
import java.util.UUID

@Serializable
data class GmailConnectResponse(
    val authorizationUrl: String,
    val state: String,
    val expiresAt: String,
    val scopes: List<String>
)

@Serializable
data class GmailAccountDto(
    val id: String,
    val gmailEmail: String,
    val status: String,
    val allInboxScanEnabled: Boolean,
    val tokenStatus: String,
    val scope: String,
    val lastHistoryId: Long? = null,
    val lastSyncStatus: String,
    val lastSyncStartedAt: String? = null,
    val lastSyncCompletedAt: String? = null,
    val lastMessagesScanned: Int,
    val lastItemsUpserted: Int,
    val lastErrorCode: String? = null,
    val lastErrorMessage: String? = null,
    val watchExpirationAt: String? = null,
    val watchLastError: String? = null,
    val createdAt: String,
    val updatedAt: String
)

@Serializable
data class GmailAccountsListResponse(
    val accounts: List<GmailAccountDto>
)

@Serializable
data class UpdateGmailAccountRequest(
    val allInboxScanEnabled: Boolean
)

@Serializable
data class DisconnectGmailAccountResponse(
    val accountId: String,
    val gmailEmail: String,
    val status: String,
    val googleTokenRevoked: Boolean,
    val softDeletedDueItems: Int
)

@Serializable
data class GmailCallbackSuccessResponse(
    val status: String,
    val account: GmailAccountDto,
    val initialSyncJobId: String
)

private val hintEmailRegex = Regex("""^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$""")

fun Route.gmailOAuthRoutes(
    oauthConfig: GoogleOAuthConfig,
    userRepository: UserRepository,
    oauthStateRepository: OAuthStateRepository,
    gmailAccountRepository: GmailAccountRepository,
    auditLogRepository: AuditLogRepository,
    googleOAuthClient: GoogleOAuthClient,
    tokenProvider: GmailAccessTokenProvider,
    syncCoordinatorService: SyncCoordinatorService,
    watchService: GmailWatchService? = null,
    envelopeEncryptor: EnvelopeEncryptor,
    jwtService: JwtService,
    fcmPushService: FcmPushService? = null,
    syncLockRegistry: SyncLockRegistry? = null,
    rateLimiter: GmailRateLimiter? = null
) {
    route("/gmail") {
        authenticate("auth-jwt") {
            get("/connect") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@get
                if (!oauthConfig.isConfigured) {
                    call.respond(
                        HttpStatusCode.ServiceUnavailable,
                        ApiErrorResponse(
                            "oauth_not_configured",
                            "Google OAuth client credentials are not configured on this server.",
                            call.callIdOrNull()
                        )
                    )
                    return@get
                }

                val loginHint = call.request.queryParameters["loginHint"]?.trim()
                if (!loginHint.isNullOrBlank() && !hintEmailRegex.matches(loginHint)) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_login_hint", "loginHint must be a valid email address.")
                    )
                    return@get
                }

                val requestedRedirect = call.request.queryParameters["redirectAfter"]?.trim()
                val safeRedirectAfter = if (!requestedRedirect.isNullOrBlank()) {
                    val validated = validateRedirectAfter(requestedRedirect, oauthConfig.appRedirectUri)
                    if (validated == null) {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ApiErrorResponse(
                                "invalid_redirect_after",
                                "redirectAfter URI is not permitted."
                            )
                        )
                        return@get
                    }
                    validated
                } else {
                    null
                }

                val stateRecord = oauthStateRepository.createState(
                    userId = userId,
                    redirectAfter = safeRedirectAfter,
                    ttlSeconds = oauthConfig.stateTtlSeconds
                )

                val authUrl = try {
                    googleOAuthClient.buildAuthorizationUrl(
                        state = stateRecord.state,
                        codeVerifier = stateRecord.codeVerifier,
                        loginHint = loginHint
                    )
                } catch (_: OAuthNotConfiguredException) {
                    call.respond(
                        HttpStatusCode.ServiceUnavailable,
                        ApiErrorResponse("oauth_not_configured", "Google OAuth is not configured.")
                    )
                    return@get
                }

                auditLogRepository.record(
                    userId = userId,
                    action = "GMAIL_OAUTH_INITIATED",
                    actor = "USER",
                    ipAddress = call.clientIpAddress()
                )

                call.respond(
                    HttpStatusCode.OK,
                    GmailConnectResponse(
                        authorizationUrl = authUrl,
                        state = stateRecord.state,
                        expiresAt = stateRecord.expiresAt.toString(),
                        scopes = GoogleOAuthClient.REQUIRED_SCOPES
                    )
                )
            }

            get("/accounts") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@get
                val accounts = gmailAccountRepository.listActiveForUser(userId)
                call.respond(
                    HttpStatusCode.OK,
                    GmailAccountsListResponse(accounts = accounts.map { it.toDto() })
                )
            }

            patch("/accounts/{id}") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@patch
                val accountId = call.parsePathUuid("id") ?: run {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_account_id", "Account id must be a valid UUID.")
                    )
                    return@patch
                }
                val request = call.receive<UpdateGmailAccountRequest>()

                val updated = gmailAccountRepository.updateAllInboxScan(
                    userId = userId,
                    accountId = accountId,
                    enabled = request.allInboxScanEnabled
                )
                if (updated == null) {
                    call.respond(
                        HttpStatusCode.NotFound,
                        ApiErrorResponse("account_not_found", "Connected Gmail account not found.")
                    )
                    return@patch
                }

                auditLogRepository.record(
                    userId = userId,
                    gmailAccountId = accountId,
                    action = "GMAIL_ACCOUNT_UPDATED",
                    actor = "USER",
                    ipAddress = call.clientIpAddress(),
                    metadataJson = AuditLogRepository.buildMetadata("allInboxScanEnabled" to request.allInboxScanEnabled)
                )

                call.respond(HttpStatusCode.OK, updated.toDto())
            }

            delete("/accounts/{id}") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@delete
                val accountId = call.parsePathUuid("id") ?: run {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_account_id", "Account id must be a valid UUID.")
                    )
                    return@delete
                }
                val purgeItems = call.request.queryParameters["purgeItems"]?.toBooleanStrictOrNull() ?: false

                val existingAccount = gmailAccountRepository.findActiveForUser(userId, accountId)
                if (existingAccount == null) {
                    call.respond(
                        HttpStatusCode.NotFound,
                        ApiErrorResponse("account_not_found", "Connected Gmail account not found.")
                    )
                    return@delete
                }

                watchService?.stopWatchBestEffort(userId, accountId)

                val disconnected = gmailAccountRepository.disconnectAccount(
                    userId = userId,
                    accountId = accountId,
                    purgeDueItems = purgeItems,
                    encryptor = envelopeEncryptor
                )
                if (disconnected == null) {
                    call.respond(
                        HttpStatusCode.NotFound,
                        ApiErrorResponse("account_not_found", "Connected Gmail account not found.")
                    )
                    return@delete
                }

                tokenProvider.evict(accountId)
                rateLimiter?.evict(accountId)
                syncLockRegistry?.evictAccount(accountId)
                val revokedAtGoogle = disconnected.refreshTokenToRevoke?.let { token ->
                    googleOAuthClient.revokeToken(token)
                } ?: false

                auditLogRepository.record(
                    userId = userId,
                    gmailAccountId = accountId,
                    action = "GMAIL_ACCOUNT_DISCONNECTED",
                    actor = "USER",
                    ipAddress = call.clientIpAddress(),
                    metadataJson = AuditLogRepository.buildMetadata(
                        "purgeItems" to purgeItems,
                        "googleTokenRevoked" to revokedAtGoogle,
                        "softDeletedDueItems" to disconnected.softDeletedDueItems
                    )
                )

                fcmPushService?.notifyUser(
                    userId = userId,
                    eventType = PushEventType.GMAIL_ACCOUNT_DISCONNECTED,
                    accountId = accountId
                )

                call.respond(
                    HttpStatusCode.OK,
                    DisconnectGmailAccountResponse(
                        accountId = disconnected.accountId.toString(),
                        gmailEmail = disconnected.gmailEmail,
                        status = "DISCONNECTED",
                        googleTokenRevoked = revokedAtGoogle,
                        softDeletedDueItems = disconnected.softDeletedDueItems
                    )
                )
            }

            post("/accounts/{id}/watch") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@post
                val accountId = call.parsePathUuid("id") ?: run {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_account_id", "Account id must be a valid UUID.")
                    )
                    return@post
                }
                val service = watchService ?: run {
                    call.respond(
                        HttpStatusCode.ServiceUnavailable,
                        ApiErrorResponse("watch_not_configured", "Gmail push watch is not configured.")
                    )
                    return@post
                }
                val account = gmailAccountRepository.findActiveForUser(userId, accountId)
                if (account == null) {
                    call.respond(
                        HttpStatusCode.NotFound,
                        ApiErrorResponse("account_not_found", "Connected Gmail account not found.")
                    )
                    return@post
                }
                val reg = service.ensureWatchRegistered(
                    userId = userId,
                    accountId = accountId,
                    isRenewal = account.watchExpirationAt != null
                )
                val status = when (reg.status) {
                    "REGISTERED", "RENEWED" -> HttpStatusCode.OK
                    "SKIPPED_NOT_CONFIGURED" -> HttpStatusCode.ServiceUnavailable
                    "REAUTH_REQUIRED" -> HttpStatusCode.Forbidden
                    else -> HttpStatusCode.BadGateway
                }
                call.respond(
                    status,
                    WatchRegistrationDto(
                        accountId = reg.accountId.toString(),
                        status = reg.status,
                        expirationAt = reg.expirationAt?.toString(),
                        historyId = reg.historyId,
                        errorCode = reg.errorCode,
                        errorMessage = reg.errorMessage
                    )
                )
            }
        }

        // Public Google OAuth redirect callback (protected by atomic single-use PKCE state in DB)
        get("/callback") {
            if (!oauthConfig.isConfigured) {
                call.respond(
                    HttpStatusCode.ServiceUnavailable,
                    ApiErrorResponse("oauth_not_configured", "Google OAuth is not configured.")
                )
                return@get
            }

            val oauthError = call.request.queryParameters["error"]?.trim()
            val stateToken = call.request.queryParameters["state"]?.trim().orEmpty()
            val code = call.request.queryParameters["code"]?.trim().orEmpty()

            if (!oauthError.isNullOrBlank()) {
                val consumed = if (stateToken.isNotBlank()) oauthStateRepository.consumeState(stateToken) else null
                auditLogRepository.record(
                    userId = consumed?.userId,
                    action = "GMAIL_OAUTH_CALLBACK_FAILED",
                    actor = "USER",
                    ipAddress = call.clientIpAddress(),
                    metadataJson = AuditLogRepository.buildMetadata("error" to oauthError)
                )
                val redirectTarget = consumed?.redirectAfter ?: oauthConfig.appRedirectUri
                if (!redirectTarget.isNullOrBlank() && !call.prefersJson()) {
                    val redirectUrl = URLBuilder(redirectTarget).apply {
                        parameters.append("status", "error")
                        parameters.append("reason", oauthError)
                    }.buildString()
                    call.respondRedirect(redirectUrl, permanent = false)
                } else {
                    call.respondCallbackError(
                        status = HttpStatusCode.BadRequest,
                        errorCode = "oauth_denied",
                        message = "Google authorization was declined or returned an error ($oauthError)."
                    )
                }
                return@get
            }

            if (stateToken.isBlank() || code.isBlank()) {
                call.respondCallbackError(
                    status = HttpStatusCode.BadRequest,
                    errorCode = "invalid_callback_params",
                    message = "Missing required OAuth 'state' or 'code' parameter."
                )
                return@get
            }

            val stateRecord = oauthStateRepository.consumeState(stateToken)
            if (stateRecord == null) {
                call.respondCallbackError(
                    status = HttpStatusCode.BadRequest,
                    errorCode = "invalid_or_expired_state",
                    message = "OAuth state token is invalid, expired, or has already been used."
                )
                return@get
            }

            val tokenResponse = try {
                googleOAuthClient.exchangeCode(code = code, codeVerifier = stateRecord.codeVerifier)
            } catch (ex: OAuthExchangeException) {
                auditLogRepository.record(
                    userId = stateRecord.userId,
                    action = "GMAIL_OAUTH_CALLBACK_FAILED",
                    actor = "SYSTEM",
                    ipAddress = call.clientIpAddress(),
                    metadataJson = AuditLogRepository.buildMetadata("error" to ex.errorCode)
                )
                call.respondCallbackError(
                    status = HttpStatusCode.BadGateway,
                    errorCode = ex.errorCode,
                    message = ex.message ?: "Failed to exchange Google authorization code."
                )
                return@get
            }

            if (!GoogleOAuthClient.hasRequiredGmailScope(tokenResponse.scope)) {
                val tokenToRevoke = tokenResponse.refreshToken ?: tokenResponse.accessToken
                googleOAuthClient.revokeToken(tokenToRevoke)
                auditLogRepository.record(
                    userId = stateRecord.userId,
                    action = "GMAIL_OAUTH_SCOPE_REJECTED",
                    actor = "USER",
                    ipAddress = call.clientIpAddress()
                )
                call.respondCallbackError(
                    status = HttpStatusCode.Forbidden,
                    errorCode = "insufficient_gmail_scope",
                    message = "Read-only Gmail permission (gmail.readonly) is required to sync bills and subscriptions."
                )
                return@get
            }

            val userInfo = try {
                googleOAuthClient.fetchUserInfo(tokenResponse.accessToken)
            } catch (ex: OAuthExchangeException) {
                call.respondCallbackError(
                    status = HttpStatusCode.BadGateway,
                    errorCode = ex.errorCode,
                    message = ex.message ?: "Unable to verify connected Google account."
                )
                return@get
            }

            if (!userInfo.emailVerified || userInfo.email.isBlank()) {
                call.respondCallbackError(
                    status = HttpStatusCode.Forbidden,
                    errorCode = "unverified_google_email",
                    message = "Connected Google account must have a verified email address."
                )
                return@get
            }

            val account = try {
                gmailAccountRepository.upsertConnectedAccount(
                    userId = stateRecord.userId,
                    gmailEmail = userInfo.email,
                    refreshToken = tokenResponse.refreshToken,
                    scope = tokenResponse.scope,
                    encryptor = envelopeEncryptor
                )
            } catch (missing: MissingRefreshTokenException) {
                call.respondCallbackError(
                    status = HttpStatusCode.BadRequest,
                    errorCode = "missing_refresh_token",
                    message = missing.message ?: "Offline refresh token was not granted."
                )
                return@get
            }

            tokenProvider.seedAccessToken(account.id, tokenResponse.accessToken, tokenResponse.expiresIn)

            val initialJob = syncCoordinatorService.triggerAsync(
                userId = stateRecord.userId,
                accountId = account.id,
                jobType = "INITIAL",
                idempotencyKey = "initial_${account.id}_${stateRecord.state.take(16)}"
            )

            auditLogRepository.record(
                userId = stateRecord.userId,
                gmailAccountId = account.id,
                action = "GMAIL_ACCOUNT_CONNECTED",
                actor = "USER",
                ipAddress = call.clientIpAddress(),
                metadataJson = AuditLogRepository.buildMetadata("gmailEmail" to account.gmailEmail)
            )

            fcmPushService?.notifyUser(
                userId = stateRecord.userId,
                eventType = PushEventType.GMAIL_ACCOUNT_CONNECTED,
                accountId = account.id
            )

            val redirectTarget = stateRecord.redirectAfter ?: oauthConfig.appRedirectUri
            if (!redirectTarget.isNullOrBlank() && !call.prefersJson()) {
                val redirectUrl = URLBuilder(redirectTarget).apply {
                    parameters.append("status", "connected")
                    parameters.append("accountId", account.id.toString())
                    parameters.append("email", account.gmailEmail)
                }.buildString()
                call.respondRedirect(redirectUrl, permanent = false)
            } else if (call.prefersJson()) {
                call.respond(
                    HttpStatusCode.OK,
                    GmailCallbackSuccessResponse(
                        status = "connected",
                        account = account.toDto(),
                        initialSyncJobId = initialJob.id.toString()
                    )
                )
            } else {
                val escapedEmail = escapeHtml(account.gmailEmail)
                call.respondText(
                    text = """
                        <!doctype html>
                        <html lang="en">
                        <head><meta charset="utf-8"><title>DueWise — Gmail Connected</title></head>
                        <body style="font-family:sans-serif;max-width:480px;margin:48px auto;padding:0 16px;">
                          <h2>Gmail Connected</h2>
                          <p><strong>$escapedEmail</strong> is now connected to DueWise and your initial inbox sync has started.</p>
                          <p>You can return to the DueWise app.</p>
                        </body>
                        </html>
                    """.trimIndent(),
                    contentType = ContentType.Text.Html,
                    status = HttpStatusCode.OK
                )
            }
        }
    }
}

internal suspend fun ApplicationCall.requireAuthenticatedUserId(
    jwtService: JwtService,
    userRepository: UserRepository
): UUID? {
    val principal = principal<JWTPrincipal>()
    val userId = jwtService.extractUserId(principal)
    if (userId == null || userRepository.findActiveById(userId) == null) {
        respond(
            HttpStatusCode.Unauthorized,
            ApiErrorResponse("unauthorized", "Invalid or inactive authentication token.")
        )
        return null
    }
    return userId
}

internal fun ApplicationCall.parsePathUuid(name: String): UUID? {
    val raw = parameters[name]?.trim()
    return raw?.let { runCatching { UUID.fromString(it) }.getOrNull() }
}

private fun ApplicationCall.callIdOrNull(): String? {
    return request.headers[HttpHeaders.XRequestId]
}

private fun ApplicationCall.prefersJson(): Boolean {
    val accept = request.headers[HttpHeaders.Accept].orEmpty()
    return accept.contains("application/json", ignoreCase = true) &&
        !accept.contains("text/html", ignoreCase = true)
}

private suspend fun ApplicationCall.respondCallbackError(
    status: HttpStatusCode,
    errorCode: String,
    message: String
) {
    if (prefersJson()) {
        respond(status, ApiErrorResponse(errorCode, message))
    } else {
        respondText(
            text = """
                <!doctype html>
                <html lang="en">
                <head><meta charset="utf-8"><title>DueWise — Connection Error</title></head>
                <body style="font-family:sans-serif;max-width:480px;margin:48px auto;padding:0 16px;">
                  <h2>Unable to Connect Gmail</h2>
                  <p>${escapeHtml(message)}</p>
                  <p>Code: <code>${escapeHtml(errorCode)}</code></p>
                </body>
                </html>
            """.trimIndent(),
            contentType = ContentType.Text.Html,
            status = status
        )
    }
}

internal fun ApplicationCall.clientIpAddress(): String {
    val forwarded = request.headers["X-Forwarded-For"]
        ?.split(',')
        ?.firstOrNull()
        ?.trim()
        ?.take(64)
    if (!forwarded.isNullOrBlank() && forwarded.matches(Regex("""^[A-Za-z0-9.:-]+$"""))) {
        return forwarded
    }
    return request.origin.remoteHost
}

internal fun validateRedirectAfter(rawUrl: String, configuredAppRedirectUri: String?): String? {
    val parsed = runCatching { URI(rawUrl) }.getOrNull() ?: return null
    if (parsed.userInfo != null) return null
    val scheme = parsed.scheme?.lowercase() ?: return null
    if (scheme == "duewise") {
        val hostOk = parsed.host.equals("oauth", ignoreCase = true)
        val pathOk = parsed.path == "/callback"
        return if (hostOk && pathOk) rawUrl else null
    }
    if (scheme == "https" && !configuredAppRedirectUri.isNullOrBlank()) {
        val allowed = runCatching { URI(configuredAppRedirectUri) }.getOrNull()
        if (allowed != null &&
            allowed.scheme.equals("https", ignoreCase = true) &&
            allowed.host.equals(parsed.host, ignoreCase = true) &&
            (allowed.path.isNullOrBlank() || parsed.path.orEmpty().startsWith(allowed.path))
        ) {
            return rawUrl
        }
    }
    return null
}

private fun escapeHtml(raw: String): String {
    return raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#x27;")
}

internal fun GmailAccountSummary.toDto(): GmailAccountDto {
    return GmailAccountDto(
        id = id.toString(),
        gmailEmail = gmailEmail,
        status = status,
        allInboxScanEnabled = allInboxScanEnabled,
        tokenStatus = tokenStatus,
        scope = scope,
        lastHistoryId = lastHistoryId,
        lastSyncStatus = lastSyncStatus,
        lastSyncStartedAt = lastSyncStartedAt?.toString(),
        lastSyncCompletedAt = lastSyncCompletedAt?.toString(),
        lastMessagesScanned = lastMessagesScanned,
        lastItemsUpserted = lastItemsUpserted,
        lastErrorCode = lastErrorCode,
        lastErrorMessage = lastErrorMessage,
        watchExpirationAt = watchExpirationAt?.toString(),
        watchLastError = watchLastError,
        createdAt = createdAt.toString(),
        updatedAt = updatedAt.toString()
    )
}
