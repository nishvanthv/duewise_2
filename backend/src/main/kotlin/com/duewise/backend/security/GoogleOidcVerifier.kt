package com.duewise.backend.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import com.duewise.backend.config.AppEnvironment
import com.duewise.backend.config.InternalAuthConfig
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.math.BigInteger
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.time.Instant
import java.util.Base64
import java.util.Locale

data class VerifiedInternalCaller(
    val subject: String,
    val email: String,
    val audience: String,
    val issuer: String
)

class InternalUnauthorizedException(message: String) : RuntimeException(message)
class InternalForbiddenException(message: String) : RuntimeException(message)

@Serializable
data class JwksDocument(
    val keys: List<JwkKey> = emptyList()
)

@Serializable
data class JwkKey(
    val kty: String,
    val kid: String? = null,
    val use: String? = null,
    val alg: String? = null,
    val n: String? = null,
    val e: String? = null
)

/**
 * Verifies Google OIDC RS256 Bearer tokens issued by Cloud Pub/Sub Push, Cloud Scheduler, and Cloud Tasks.
 */
class GoogleOidcVerifier(
    private val env: AppEnvironment,
    private val config: InternalAuthConfig,
    private val httpClient: HttpClient,
    private val clock: () -> Instant = { Instant.now() }
) {
    private val jwksMutex = Mutex()
    @Volatile
    private var cachedKeys: Map<String, RSAPublicKey> = emptyMap()
    @Volatile
    private var cacheExpiresAt: Instant = Instant.EPOCH

    suspend fun verifyRequest(
        authorizationHeader: String?,
        requestPath: String,
        verificationTokenParam: String? = null
    ): VerifiedInternalCaller {
        if (!config.pubsubVerificationToken.isNullOrBlank()) {
            val expectedBytes = config.pubsubVerificationToken.toByteArray(StandardCharsets.UTF_8)
            val actualBytes = verificationTokenParam?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
            if (actualBytes.isEmpty() || !MessageDigest.isEqual(expectedBytes, actualBytes)) {
                throw InternalUnauthorizedException("Invalid or missing internal verification token.")
            }
        }

        val bearer = extractBearerToken(authorizationHeader)
        if (bearer == null) {
            if (env == AppEnvironment.LOCAL && config.allowLocalUnverifiedInternalCalls) {
                return VerifiedInternalCaller(
                    subject = "local-dev-caller",
                    email = "local-dev@localhost",
                    audience = config.expectedAudience ?: "http://localhost",
                    issuer = "local-dev"
                )
            }
            throw InternalUnauthorizedException("Missing Bearer OIDC token.")
        }

        val decoded = try {
            JWT.decode(bearer)
        } catch (_: Exception) {
            throw InternalUnauthorizedException("Malformed OIDC JWT.")
        }

        val keyId = decoded.keyId?.takeIf { it.isNotBlank() }
            ?: throw InternalUnauthorizedException("OIDC JWT is missing 'kid' header.")
        if (!decoded.algorithm.equals("RS256", ignoreCase = true)) {
            throw InternalUnauthorizedException("Unsupported OIDC signing algorithm.")
        }

        val publicKey = resolvePublicKey(keyId)
            ?: throw InternalUnauthorizedException("Signing key '$keyId' not found in Google OIDC JWKS.")

        val verified = try {
            JWT.require(Algorithm.RSA256(publicKey, null))
                .acceptLeeway(5L)
                .build()
                .verify(bearer)
        } catch (ex: JWTVerificationException) {
            throw InternalUnauthorizedException("OIDC JWT verification failed: ${ex.message}")
        }

        val issuer = verified.issuer?.trim().orEmpty()
        if (issuer !in ALLOWED_ISSUERS) {
            throw InternalUnauthorizedException("Untrusted OIDC issuer.")
        }

        val expectedAudience = config.expectedAudience?.trim()
        if (expectedAudience.isNullOrBlank()) {
            throw InternalUnauthorizedException("INTERNAL_AUTH_AUDIENCE is not configured.")
        }

        val audiences = verified.audience.orEmpty()
        val matchedAudience = audiences.firstOrNull { aud ->
            matchesExpectedAudience(aud, expectedAudience, requestPath)
        } ?: throw InternalForbiddenException("OIDC token audience does not match expected backend audience.")

        val emailVerified = verified.getClaim("email_verified")?.asBoolean() ?: false
        val email = verified.getClaim("email")?.asString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (!emailVerified || email.isBlank()) {
            throw InternalForbiddenException("OIDC token lacks a verified service account email.")
        }

        if (config.allowedServiceAccounts.isNotEmpty() && email !in config.allowedServiceAccounts) {
            throw InternalForbiddenException("Caller service account '$email' is not authorized for internal endpoints.")
        }

        return VerifiedInternalCaller(
            subject = verified.subject ?: email,
            email = email,
            audience = matchedAudience,
            issuer = issuer
        )
    }

    private suspend fun resolvePublicKey(kid: String): RSAPublicKey? {
        val now = clock()
        val current = cachedKeys[kid]
        if (current != null && now.isBefore(cacheExpiresAt)) {
            return current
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
        val response = httpClient.get(config.oidcJwksUrl)
        if (!response.status.isSuccess()) {
            throw InternalUnauthorizedException("Unable to fetch OIDC JWKS (HTTP ${response.status.value}).")
        }
        val doc: JwksDocument = response.body()
        val keyFactory = KeyFactory.getInstance("RSA")
        val decoder = Base64.getUrlDecoder()
        val parsedKeys = buildMap<String, RSAPublicKey> {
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
        cachedKeys = parsedKeys
        cacheExpiresAt = clock().plusSeconds(maxAgeSeconds.coerceIn(60L, 3600L))
    }

    private fun parseCacheMaxAge(cacheControl: String?): Long {
        if (cacheControl.isNullOrBlank()) return 300L
        val match = CACHE_MAX_AGE_REGEX.find(cacheControl) ?: return 300L
        return match.groupValues[1].toLongOrNull() ?: 300L
    }

    private fun extractBearerToken(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val parts = header.trim().split(' ', limit = 2)
        if (parts.size != 2 || !parts[0].equals("Bearer", ignoreCase = true)) return null
        return parts[1].trim().takeIf { it.isNotBlank() }
    }

    companion object {
        private val ALLOWED_ISSUERS = setOf("https://accounts.google.com", "accounts.google.com")
        private val CACHE_MAX_AGE_REGEX = Regex("""max-age=(\d+)""", RegexOption.IGNORE_CASE)

        internal fun matchesExpectedAudience(
            tokenAud: String,
            expectedAudience: String,
            requestPath: String
        ): Boolean {
            if (tokenAud == expectedAudience) return true

            val expectedUri = runCatching { URI(expectedAudience) }.getOrNull() ?: return false
            val tokenUri = runCatching { URI(tokenAud) }.getOrNull() ?: return false
            if (!expectedUri.scheme.equals(tokenUri.scheme, ignoreCase = true)) return false
            if (!expectedUri.host.equals(tokenUri.host, ignoreCase = true)) return false
            if (expectedUri.port != tokenUri.port) return false

            val expectedPath = expectedUri.path?.trimEnd('/').orEmpty()
            val tokenPath = tokenUri.path?.trimEnd('/').orEmpty()
            val cleanReqPath = requestPath.trimEnd('/')

            // Accept exact expectedAudience, or base expectedAudience + current internal requestPath
            return expectedPath.isEmpty() && (tokenPath.isEmpty() || tokenPath == cleanReqPath)
        }
    }
}
