package com.duewise.backend.gmail

import com.duewise.backend.config.GoogleOAuthConfig
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

data class GoogleOAuthEndpoints(
    val authorizationEndpoint: String = "https://accounts.google.com/o/oauth2/v2/auth",
    val tokenEndpoint: String = "https://oauth2.googleapis.com/token",
    val userInfoEndpoint: String = "https://openidconnect.googleapis.com/v1/userinfo",
    val revokeEndpoint: String = "https://oauth2.googleapis.com/revoke"
)

@Serializable
data class GoogleTokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Long = 3600L,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("scope") val scope: String = "",
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("id_token") val idToken: String? = null
)

@Serializable
data class GoogleUserInfo(
    @SerialName("sub") val subject: String = "",
    @SerialName("email") val email: String = "",
    @SerialName("email_verified") val emailVerified: Boolean = false
)

@Serializable
data class GoogleOAuthErrorPayload(
    @SerialName("error") val error: String = "oauth_error",
    @SerialName("error_description") val errorDescription: String? = null
)

class OAuthNotConfiguredException :
    IllegalStateException("Google OAuth client credentials are not configured on the backend.")

class OAuthTokenRevokedException(message: String) : RuntimeException(message)

class OAuthExchangeException(val errorCode: String, message: String) : RuntimeException(message)

class GoogleOAuthClient(
    private val config: GoogleOAuthConfig,
    private val httpClient: HttpClient,
    private val endpoints: GoogleOAuthEndpoints = GoogleOAuthEndpoints(),
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val logger = LoggerFactory.getLogger(GoogleOAuthClient::class.java)

    fun buildAuthorizationUrl(
        state: String,
        codeVerifier: String,
        loginHint: String? = null
    ): String {
        val clientId = config.clientId?.takeIf { it.isNotBlank() }
            ?: throw OAuthNotConfiguredException()
        val codeChallenge = computePkceChallenge(codeVerifier)

        return URLBuilder(endpoints.authorizationEndpoint).apply {
            parameters.append("client_id", clientId)
            parameters.append("redirect_uri", config.redirectUri)
            parameters.append("response_type", "code")
            parameters.append("scope", REQUIRED_SCOPES.joinToString(" "))
            parameters.append("access_type", "offline")
            parameters.append("prompt", "consent")
            parameters.append("include_granted_scopes", "true")
            parameters.append("state", state)
            parameters.append("code_challenge", codeChallenge)
            parameters.append("code_challenge_method", "S256")
            loginHint?.trim()?.takeIf { it.isNotBlank() }?.let {
                parameters.append("login_hint", it)
            }
        }.buildString()
    }

    suspend fun exchangeCode(code: String, codeVerifier: String): GoogleTokenResponse {
        val clientId = config.clientId?.takeIf { it.isNotBlank() }
            ?: throw OAuthNotConfiguredException()
        val clientSecret = config.clientSecret?.takeIf { it.isNotBlank() }
            ?: throw OAuthNotConfiguredException()

        val response = httpClient.submitForm(
            url = endpoints.tokenEndpoint,
            formParameters = Parameters.build {
                append("code", code)
                append("client_id", clientId)
                append("client_secret", clientSecret)
                append("redirect_uri", config.redirectUri)
                append("grant_type", "authorization_code")
                append("code_verifier", codeVerifier)
            }
        )

        if (!response.status.isSuccess()) {
            val raw = response.bodyAsText()
            val err = runCatching { json.decodeFromString<GoogleOAuthErrorPayload>(raw) }.getOrNull()
            val codeName = err?.error ?: "token_exchange_failed"
            val desc = err?.errorDescription ?: "Google token exchange failed with status ${response.status.value}"
            throw OAuthExchangeException(codeName, desc)
        }

        return response.body()
    }

    suspend fun refreshAccessToken(refreshToken: String): GoogleTokenResponse {
        val clientId = config.clientId?.takeIf { it.isNotBlank() }
            ?: throw OAuthNotConfiguredException()
        val clientSecret = config.clientSecret?.takeIf { it.isNotBlank() }
            ?: throw OAuthNotConfiguredException()

        val response = httpClient.submitForm(
            url = endpoints.tokenEndpoint,
            formParameters = Parameters.build {
                append("refresh_token", refreshToken)
                append("client_id", clientId)
                append("client_secret", clientSecret)
                append("grant_type", "refresh_token")
            }
        )

        if (!response.status.isSuccess()) {
            val raw = response.bodyAsText()
            val err = runCatching { json.decodeFromString<GoogleOAuthErrorPayload>(raw) }.getOrNull()
            val errCode = err?.error ?: "token_refresh_failed"
            val desc = err?.errorDescription ?: "Google token refresh failed with status ${response.status.value}"
            if (errCode == "invalid_grant" || errCode == "unauthorized_client") {
                throw OAuthTokenRevokedException("Gmail refresh token revoked or expired ($errCode): $desc")
            }
            throw OAuthExchangeException(errCode, desc)
        }

        return response.body()
    }

    suspend fun fetchUserInfo(accessToken: String): GoogleUserInfo {
        val response = httpClient.get(endpoints.userInfoEndpoint) {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
        }
        if (!response.status.isSuccess()) {
            throw OAuthExchangeException(
                "userinfo_failed",
                "Failed to verify Google account identity (status ${response.status.value})."
            )
        }
        return response.body()
    }

    suspend fun revokeToken(token: String): Boolean {
        if (token.isBlank()) return false
        return runCatching {
            val response = httpClient.submitForm(
                url = endpoints.revokeEndpoint,
                formParameters = Parameters.build {
                    append("token", token)
                }
            )
            if (!response.status.isSuccess()) {
                logger.warn("Google token revocation returned HTTP {}", response.status.value)
            }
            response.status.isSuccess()
        }.getOrElse { ex ->
            logger.warn("Best-effort Google token revocation failed: {}", ex.message)
            false
        }
    }

    companion object {
        const val SCOPE_OPENID = "openid"
        const val SCOPE_USERINFO_EMAIL = "https://www.googleapis.com/auth/userinfo.email"
        const val SCOPE_GMAIL_READONLY = "https://www.googleapis.com/auth/gmail.readonly"

        val REQUIRED_SCOPES = listOf(
            SCOPE_OPENID,
            SCOPE_USERINFO_EMAIL,
            SCOPE_GMAIL_READONLY
        )

        fun computePkceChallenge(codeVerifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(codeVerifier.toByteArray(StandardCharsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        fun hasRequiredGmailScope(grantedScopeHeader: String): Boolean {
            val granted = grantedScopeHeader.split(Regex("""\s+"""))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            return SCOPE_GMAIL_READONLY in granted
        }
    }
}
