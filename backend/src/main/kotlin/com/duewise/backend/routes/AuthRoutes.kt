package com.duewise.backend.routes

import com.duewise.backend.db.AuditLogRepository
import com.duewise.backend.db.DeviceNotificationPreferences
import com.duewise.backend.db.DeviceRepository
import com.duewise.backend.db.DuplicateEmailException
import com.duewise.backend.db.GmailAccountRepository
import com.duewise.backend.db.RefreshTokenRepository
import com.duewise.backend.db.UserRecord
import com.duewise.backend.db.UserRepository
import com.duewise.backend.gmail.GmailAccessTokenProvider
import com.duewise.backend.gmail.GmailRateLimiter
import com.duewise.backend.gmail.GmailWatchService
import com.duewise.backend.gmail.GoogleOAuthClient
import com.duewise.backend.gmail.OAuthNotConfiguredException
import com.duewise.backend.gmail.SyncLockRegistry
import com.duewise.backend.security.EnvelopeEncryptor
import com.duewise.backend.security.GoogleIdTokenInvalidException
import com.duewise.backend.security.GoogleIdTokenVerifier
import com.duewise.backend.security.JwtService
import com.duewise.backend.security.PasswordHasher
import com.duewise.backend.security.SlidingWindowRateLimiter
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.ZoneId

@Serializable
data class RegisterRequest(
    val email: String,
    val password: String,
    val displayName: String? = null,
    val timezone: String = "UTC",
    val defaultCurrency: String = "₹"
)

@Serializable
data class LoginRequest(
    val email: String,
    val password: String
)

@Serializable
data class GoogleSignInRequest(
    val idToken: String,
    val nonce: String? = null,
    val timezone: String = "UTC",
    val defaultCurrency: String = "₹"
)

@Serializable
data class RefreshTokenRequest(
    val refreshToken: String
)

@Serializable
data class LogoutRequest(
    val refreshToken: String? = null,
    val fcmToken: String? = null
)

@Serializable
data class UserProfileDto(
    val id: String,
    val email: String,
    val displayName: String? = null,
    val timezone: String,
    val defaultCurrency: String,
    val createdAt: String
)

@Serializable
data class AuthResponse(
    val accessToken: String,
    val refreshToken: String? = null,
    val tokenType: String,
    val expiresInSeconds: Long,
    val user: UserProfileDto
)

@Serializable
data class LogoutResponse(
    val loggedOut: Boolean
)

@Serializable
data class DeleteAccountResponse(
    val deleted: Boolean,
    val revokedGmailAccounts: Int
)

@Serializable
data class ApiErrorResponse(
    val error: String,
    val message: String,
    val requestId: String? = null
)

private val emailRegex = Regex("""^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$""")
private val authJson = Json { ignoreUnknownKeys = true }

fun Route.authRoutes(
    userRepository: UserRepository,
    auditLogRepository: AuditLogRepository,
    passwordHasher: PasswordHasher,
    jwtService: JwtService,
    refreshTokenRepository: RefreshTokenRepository? = null,
    refreshTokenTtlSeconds: Long = 2_592_000L,
    gmailAccountRepository: GmailAccountRepository? = null,
    googleOAuthClient: GoogleOAuthClient? = null,
    tokenProvider: GmailAccessTokenProvider? = null,
    watchService: GmailWatchService? = null,
    envelopeEncryptor: EnvelopeEncryptor? = null,
    deviceRepository: DeviceRepository? = null,
    authRateLimiter: SlidingWindowRateLimiter? = null,
    syncLockRegistry: SyncLockRegistry? = null,
    gmailRateLimiter: GmailRateLimiter? = null,
    googleIdTokenVerifier: GoogleIdTokenVerifier? = null
) {
    route("/auth") {
        post("/register") {
            if (!call.checkAuthRateLimit(authRateLimiter, "register:${call.clientIpAddress()}")) {
                return@post
            }
            val request = call.receive<RegisterRequest>()
            val normalizedEmail = UserRepository.normalizeEmail(request.email)

            if (!emailRegex.matches(normalizedEmail)) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ApiErrorResponse("invalid_email", "Please provide a valid email address.")
                )
                return@post
            }

            if (request.password.length < 10 || request.password.length > 128) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ApiErrorResponse("weak_password", "Password must be between 10 and 128 characters.")
                )
                return@post
            }

            val validTimezone = runCatching { ZoneId.of(request.timezone.trim()) }.getOrNull()
            if (validTimezone == null) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ApiErrorResponse("invalid_timezone", "Unsupported IANA timezone identifier.")
                )
                return@post
            }

            val currency = request.defaultCurrency.trim().take(8).ifBlank { "₹" }
            val hash = passwordHasher.hash(request.password)

            val user = try {
                userRepository.createUser(
                    rawEmail = normalizedEmail,
                    passwordHash = hash,
                    displayName = request.displayName,
                    timezone = validTimezone.id,
                    defaultCurrency = currency
                )
            } catch (_: DuplicateEmailException) {
                call.respond(
                    HttpStatusCode.Conflict,
                    ApiErrorResponse("email_exists", "An account with this email already exists.")
                )
                return@post
            }

            auditLogRepository.record(
                userId = user.id,
                action = "USER_REGISTERED",
                actor = "USER",
                ipAddress = call.clientIpAddress(),
                metadataJson = AuditLogRepository.buildMetadata("timezone" to validTimezone.id)
            )

            val token = jwtService.issueAccessToken(user.id, user.email)
            val refresh = refreshTokenRepository?.issueToken(user.id, refreshTokenTtlSeconds)?.rawToken
            call.respond(
                HttpStatusCode.Created,
                AuthResponse(
                    accessToken = token.accessToken,
                    refreshToken = refresh,
                    tokenType = token.tokenType,
                    expiresInSeconds = token.expiresInSeconds,
                    user = user.toDto()
                )
            )
        }

        post("/login") {
            val clientIp = call.clientIpAddress()
            if (!call.checkAuthRateLimit(authRateLimiter, "login:ip:$clientIp")) {
                return@post
            }
            val request = call.receive<LoginRequest>()
            val normalizedEmail = UserRepository.normalizeEmail(request.email)
            if (!call.checkAuthRateLimit(authRateLimiter, "login:email:$normalizedEmail")) {
                return@post
            }
            val user = userRepository.findActiveByEmail(normalizedEmail)

            val existingHash = user?.passwordHash
            if (user == null || existingHash == null || !passwordHasher.verify(request.password, existingHash)) {
                if (user != null) {
                    auditLogRepository.record(
                        userId = user.id,
                        action = "USER_LOGIN_FAILED",
                        actor = "USER",
                        ipAddress = clientIp
                    )
                }
                if (user != null && existingHash == null) {
                    call.respond(
                        HttpStatusCode.Unauthorized,
                        ApiErrorResponse(
                            "google_sign_in_required",
                            "This account uses Google Sign-In. Tap Continue with Google to sign in."
                        )
                    )
                } else {
                    call.respond(
                        HttpStatusCode.Unauthorized,
                        ApiErrorResponse("invalid_credentials", "Invalid email or password.")
                    )
                }
                return@post
            }

            auditLogRepository.record(
                userId = user.id,
                action = "USER_LOGIN_SUCCESS",
                actor = "USER",
                ipAddress = clientIp
            )

            val token = jwtService.issueAccessToken(user.id, user.email)
            val refresh = refreshTokenRepository?.issueToken(user.id, refreshTokenTtlSeconds)?.rawToken
            call.respond(
                HttpStatusCode.OK,
                AuthResponse(
                    accessToken = token.accessToken,
                    refreshToken = refresh,
                    tokenType = token.tokenType,
                    expiresInSeconds = token.expiresInSeconds,
                    user = user.toDto()
                )
            )
        }

        post("/google") {
            val clientIp = call.clientIpAddress()
            if (!call.checkAuthRateLimit(authRateLimiter, "google:ip:$clientIp")) {
                return@post
            }
            val verifier = googleIdTokenVerifier ?: run {
                call.respond(
                    HttpStatusCode.ServiceUnavailable,
                    ApiErrorResponse(
                        "google_auth_not_configured",
                        "Google Sign-In is not configured on the backend."
                    )
                )
                return@post
            }

            val request = call.receive<GoogleSignInRequest>()
            val validTimezone = runCatching { ZoneId.of(request.timezone.trim()) }.getOrNull()
            if (validTimezone == null) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    ApiErrorResponse("invalid_timezone", "Unsupported IANA timezone identifier.")
                )
                return@post
            }

            val verifiedUser = try {
                verifier.verify(idToken = request.idToken, expectedNonce = request.nonce)
            } catch (_: OAuthNotConfiguredException) {
                call.respond(
                    HttpStatusCode.ServiceUnavailable,
                    ApiErrorResponse(
                        "google_auth_not_configured",
                        "Google OAuth Web Client ID is not configured on the backend."
                    )
                )
                return@post
            } catch (ex: GoogleIdTokenInvalidException) {
                call.respond(
                    HttpStatusCode.Unauthorized,
                    ApiErrorResponse(
                        "invalid_google_token",
                        ex.message ?: "Google ID token verification failed."
                    )
                )
                return@post
            }

            if (!call.checkAuthRateLimit(authRateLimiter, "google:sub:${verifiedUser.subject}")) {
                return@post
            }

            val currency = request.defaultCurrency.trim().take(8).ifBlank { "₹" }
            val resolution = userRepository.findOrCreateGoogleUser(
                googleSubject = verifiedUser.subject,
                rawVerifiedEmail = verifiedUser.email,
                displayName = verifiedUser.displayName,
                timezone = validTimezone.id,
                defaultCurrency = currency
            )
            val user = resolution.user

            auditLogRepository.record(
                userId = user.id,
                action = if (resolution.createdNew) "USER_GOOGLE_REGISTERED" else "USER_GOOGLE_LOGIN_SUCCESS",
                actor = "USER",
                ipAddress = clientIp,
                metadataJson = AuditLogRepository.buildMetadata("provider" to "GOOGLE")
            )

            val token = jwtService.issueAccessToken(user.id, user.email)
            val refresh = refreshTokenRepository?.issueToken(user.id, refreshTokenTtlSeconds)?.rawToken
            call.respond(
                if (resolution.createdNew) HttpStatusCode.Created else HttpStatusCode.OK,
                AuthResponse(
                    accessToken = token.accessToken,
                    refreshToken = refresh,
                    tokenType = token.tokenType,
                    expiresInSeconds = token.expiresInSeconds,
                    user = user.toDto()
                )
            )
        }

        post("/refresh") {
            if (!call.checkAuthRateLimit(authRateLimiter, "refresh:${call.clientIpAddress()}")) {
                return@post
            }
            val repo = refreshTokenRepository ?: run {
                call.respond(
                    HttpStatusCode.ServiceUnavailable,
                    ApiErrorResponse("refresh_unavailable", "Refresh token service is not enabled.")
                )
                return@post
            }
            val request = call.receive<RefreshTokenRequest>()
            val rotated = repo.rotateToken(request.refreshToken, refreshTokenTtlSeconds)
            if (rotated == null) {
                call.respond(
                    HttpStatusCode.Unauthorized,
                    ApiErrorResponse("invalid_refresh_token", "Refresh token is invalid, expired, or revoked.")
                )
                return@post
            }
            val user = userRepository.findActiveById(rotated.userId)
            if (user == null) {
                call.respond(
                    HttpStatusCode.Unauthorized,
                    ApiErrorResponse("unauthorized", "Account not found or deactivated.")
                )
                return@post
            }
            val token = jwtService.issueAccessToken(user.id, user.email)
            call.respond(
                HttpStatusCode.OK,
                AuthResponse(
                    accessToken = token.accessToken,
                    refreshToken = rotated.newRefreshToken,
                    tokenType = token.tokenType,
                    expiresInSeconds = token.expiresInSeconds,
                    user = user.toDto()
                )
            )
        }

        authenticate("auth-jwt") {
            get("/me") {
                val principal = call.principal<JWTPrincipal>()
                val userId = jwtService.extractUserId(principal)
                if (userId == null) {
                    call.respond(
                        HttpStatusCode.Unauthorized,
                        ApiErrorResponse("unauthorized", "Invalid authentication token.")
                    )
                    return@get
                }

                val user = userRepository.findActiveById(userId)
                if (user == null) {
                    call.respond(
                        HttpStatusCode.Unauthorized,
                        ApiErrorResponse("unauthorized", "Account not found or deactivated.")
                    )
                    return@get
                }

                call.respond(HttpStatusCode.OK, user.toDto())
            }

            post("/logout") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@post
                val rawBody = call.receiveText().trim()
                val req = if (rawBody.isBlank()) {
                    LogoutRequest()
                } else {
                    runCatching { authJson.decodeFromString<LogoutRequest>(rawBody) }
                        .getOrDefault(LogoutRequest())
                }

                if (!req.refreshToken.isNullOrBlank()) {
                    refreshTokenRepository?.revokeToken(req.refreshToken)
                } else {
                    refreshTokenRepository?.revokeAllForUser(userId)
                }
                if (!req.fcmToken.isNullOrBlank()) {
                    deviceRepository?.revokeDeviceToken(userId, req.fcmToken)
                }

                auditLogRepository.record(
                    userId = userId,
                    action = "USER_LOGOUT",
                    actor = "USER",
                    ipAddress = call.clientIpAddress()
                )
                call.respond(HttpStatusCode.OK, LogoutResponse(loggedOut = true))
            }

            delete("/me") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@delete
                val activeAccounts = gmailAccountRepository?.listActiveForUser(userId).orEmpty()
                var revokedCount = 0

                for (account in activeAccounts) {
                    watchService?.stopWatchBestEffort(userId, account.id)
                    if (envelopeEncryptor != null && gmailAccountRepository != null) {
                        val disconnected = gmailAccountRepository.disconnectAccount(
                            userId = userId,
                            accountId = account.id,
                            purgeDueItems = true,
                            encryptor = envelopeEncryptor
                        )
                        disconnected?.refreshTokenToRevoke?.let { token ->
                            googleOAuthClient?.revokeToken(token)
                        }
                    }
                    tokenProvider?.evict(account.id)
                    gmailRateLimiter?.evict(account.id)
                    syncLockRegistry?.evictAccount(account.id)
                    revokedCount++
                }
                syncLockRegistry?.evictUser(userId)

                val deleted = userRepository.deleteAccountAndPurgeData(userId)
                if (!deleted) {
                    call.respond(
                        HttpStatusCode.NotFound,
                        ApiErrorResponse("user_not_found", "Account not found.")
                    )
                    return@delete
                }

                auditLogRepository.record(
                    userId = null,
                    action = "USER_ACCOUNT_DELETED",
                    actor = "USER",
                    ipAddress = call.clientIpAddress(),
                    metadataJson = AuditLogRepository.buildMetadata("revokedGmailAccounts" to revokedCount)
                )

                call.respond(
                    HttpStatusCode.OK,
                    DeleteAccountResponse(
                        deleted = true,
                        revokedGmailAccounts = revokedCount
                    )
                )
            }
        }
    }
}

private suspend fun ApplicationCall.checkAuthRateLimit(
    limiter: SlidingWindowRateLimiter?,
    key: String
): Boolean {
    limiter ?: return true
    val decision = limiter.tryAcquire(key)
    if (!decision.allowed) {
        response.header(HttpHeaders.RetryAfter, decision.retryAfterSeconds.toString())
        respond(
            HttpStatusCode.TooManyRequests,
            ApiErrorResponse(
                "rate_limited",
                "Too many authentication attempts. Please retry in ${decision.retryAfterSeconds} seconds."
            )
        )
        return false
    }
    return true
}

private fun UserRecord.toDto(): UserProfileDto {
    return UserProfileDto(
        id = id.toString(),
        email = email,
        displayName = displayName,
        timezone = timezone,
        defaultCurrency = defaultCurrency,
        createdAt = createdAt.toString()
    )
}
