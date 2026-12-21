package com.duewise.backend.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import com.duewise.backend.config.GoogleOAuthConfig
import com.duewise.backend.gmail.OAuthNotConfiguredException
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.time.Instant
import java.util.Base64
import java.util.Locale

data class VerifiedGoogleIdUser(
    val subject: String,
    val email: String,
    val displayName: String?
)

class GoogleIdTokenInvalidException(message: String) : RuntimeException(message)

/**
 * Verifies end-user Google ID tokens issued by Android Credential Manager / Google Identity Services
 * against Google's RS256 OIDC JWK Set, enforcing issuer, Web Client ID audience, optional nonce,
 * expiration, and verified email status.
 */
class GoogleIdTokenVerifier(
    private val oauthConfig: GoogleOAuthConfig,
    private val httpClient: HttpClient,
    private val jwksUrl: String = DEFAULT_JWKS_URL,
    private val clock: () -> Instant = { Instant.now() }
) {
    private val jwksMutex = Mutex()

    @Volatile
    private var cachedKeys: Map<String, RSAPublicKey> = emptyMap()

    @Volatile
    private var cacheExpiresAt: Instant = Instant.EPOCH

    suspend fun verify(idToken: String, expectedNonce: String? = null): VerifiedGoogleIdUser {
        val clientId = oauthConfig.clientId?.trim()?.takeIf { it.isNotBlank() }
            ?: throw OAuthNotConfiguredException()

        val trimmedToken = idToken.trim()
        if (trimmedToken.isBlank()) {
            throw GoogleIdTokenInvalidException("Missing Google ID token.")
        }

        val decoded = try {
            JWT.decode(trimmedToken)
        } catch (_: Exception) {
            throw GoogleIdTokenInvalidException("Malformed Google ID token.")
        }

        val keyId = decoded.keyId?.trim()?.takeIf { it.isNotBlank() }
            ?: throw GoogleIdTokenInvalidException("Google ID token is missing key identifier.")

        if (!decoded.algorithm.equals("RS256", ignoreCase = true)) {
            throw GoogleIdTokenInvalidException("Unsupported Google ID token signing algorithm.")
        }

        val publicKey = resolvePublicKey(keyId)
            ?: throw GoogleIdTokenInvalidException("Google ID token signing key '$keyId' not found.")

        val verified = try {
            JWT.require(Algorithm.RSA256(publicKey, null))
                .acceptLeeway(5L)
                .build()
                .verify(trimmedToken)
        } catch (ex: JWTVerificationException) {
            throw GoogleIdTokenInvalidException("Google ID token verification failed: ${ex.message}")
        }

        val issuer = verified.issuer?.trim().orEmpty()
        if (issuer !in ALLOWED_ISSUERS) {
            throw GoogleIdTokenInvalidException("Untrusted Google ID token issuer.")
        }

        val audiences = verified.audience.orEmpty()
        if (clientId !in audiences) {
            throw GoogleIdTokenInvalidException("Google ID token audience does not match this DueWise client.")
        }

        val tokenNonce = verified.getClaim("nonce")?.asString()?.trim()?.takeIf { it.isNotBlank() }
        val normalizedExpectedNonce = expectedNonce?.trim()?.takeIf { it.isNotBlank() }
        if (normalizedExpectedNonce != null) {
            if (tokenNonce == null || !MessageDigest.isEqual(
                    normalizedExpectedNonce.toByteArray(StandardCharsets.UTF_8),
                    tokenNonce.toByteArray(StandardCharsets.UTF_8)
                )
            ) {
                throw GoogleIdTokenInvalidException("Google ID token nonce mismatch.")
            }
        } else if (tokenNonce != null) {
            throw GoogleIdTokenInvalidException("Unexpected nonce claim in Google ID token.")
        }

        val subject = verified.subject?.trim()?.takeIf { it.isNotBlank() }
            ?: throw GoogleIdTokenInvalidException("Google ID token is missing subject identifier.")
        val emailVerified = verified.getClaim("email_verified")?.asBoolean() ?: false
        val email = verified.getClaim("email")?.asString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (!emailVerified || email.isBlank()) {
            throw GoogleIdTokenInvalidException("Google account email must be verified to sign in.")
        }

        val displayName = verified.getClaim("name")
            ?.asString()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.take(120)

        return VerifiedGoogleIdUser(
            subject = subject,
            email = email,
            displayName = displayName
        )
    }

    private suspend fun resolvePublicKey(kid: String): RSAPublicKey? {
        val now = clock()
        val cached = cachedKeys[kid]
        if (cached != null && now.isBefore(cacheExpiresAt)) {
            return cached
        }

        return jwksMutex.withLock {
            val recheck = cachedKeys[kid]
            if (recheck != null && clock().isBefore(cacheExpiresAt)) {
                return@withLock recheck
            }
            refreshJwksLocked()
            cachedKeys[kid]
        }
    }

    private suspend fun refreshJwksLocked() {
        val response = httpClient.get(jwksUrl)
        if (!response.status.isSuccess()) {
            throw GoogleIdTokenInvalidException("Unable to fetch Google OIDC signing keys (HTTP ${response.status.value}).")
        }
        val doc: JwksDocument = response.body()
        val keyFactory = KeyFactory.getInstance("RSA")
        val decoder = Base64.getUrlDecoder()
        val parsed = buildMap<String, RSAPublicKey> {
            for (jwk in doc.keys) {
                if (!jwk.kty.equals("RSA", ignoreCase = true)) continue
                val kid = jwk.kid?.takeIf { it.isNotBlank() } ?: continue
                val n = jwk.n?.takeIf { it.isNotBlank() } ?: continue
                val e = jwk.e?.takeIf { it.isNotBlank() } ?: continue
                val modulus = BigInteger(1, decoder.decode(n))
                val exponent = BigInteger(1, decoder.decode(e))
                val spec = RSAPublicKeySpec(modulus, exponent)
                val pub = keyFactory.generatePublic(spec) as? RSAPublicKey ?: continue
                put(kid, pub)
            }
        }
        val maxAgeSeconds = parseCacheMaxAge(response.headers[HttpHeaders.CacheControl])
        cachedKeys = parsed
        cacheExpiresAt = clock().plusSeconds(maxAgeSeconds.coerceIn(60L, 3600L))
    }

    private fun parseCacheMaxAge(cacheControl: String?): Long {
        if (cacheControl.isNullOrBlank()) return 300L
        val match = CACHE_MAX_AGE_REGEX.find(cacheControl) ?: return 300L
        return match.groupValues[1].toLongOrNull() ?: 300L
    }

    companion object {
        const val DEFAULT_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs"
        private val ALLOWED_ISSUERS = setOf("https://accounts.google.com", "accounts.google.com")
        private val CACHE_MAX_AGE_REGEX = Regex("""max-age=(\d+)""", RegexOption.IGNORE_CASE)
    }
}
