package com.duewise.backend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.duewise.backend.config.AppEnvironment
import com.duewise.backend.config.InternalAuthConfig
import com.duewise.backend.security.GoogleOidcVerifier
import com.duewise.backend.security.InternalForbiddenException
import com.duewise.backend.security.InternalUnauthorizedException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal object OidcTestKeySupport {
    private val b64Url = Base64.getUrlEncoder().withoutPadding()

    fun generateRsaKeyPair(): KeyPair {
        return KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    }

    fun buildJwksJson(vararg keys: Pair<String, RSAPublicKey>): String {
        val entries = keys.joinToString(",") { (kid, pub) ->
            val n = b64Url.encodeToString(toUnsignedBytes(pub.modulus))
            val e = b64Url.encodeToString(toUnsignedBytes(pub.publicExponent))
            """{"kty":"RSA","kid":"$kid","use":"sig","alg":"RS256","n":"$n","e":"$e"}"""
        }
        return """{"keys":[$entries]}"""
    }

    fun signOidcJwt(
        keyPair: KeyPair,
        kid: String,
        issuer: String = "https://accounts.google.com",
        audience: String = "https://api.duewise.app",
        email: String = "duewise-pubsub-invoker@proj.iam.gserviceaccount.com",
        emailVerified: Boolean = true,
        issuedAt: Instant = Instant.now().minusSeconds(10),
        expiresAt: Instant = Instant.now().plusSeconds(300)
    ): String {
        val alg = Algorithm.RSA256(keyPair.public as RSAPublicKey, keyPair.private as RSAPrivateKey)
        return JWT.create()
            .withKeyId(kid)
            .withIssuer(issuer)
            .withAudience(audience)
            .withSubject("sa-sub-12345")
            .withClaim("email", email)
            .withClaim("email_verified", emailVerified)
            .withIssuedAt(Date.from(issuedAt))
            .withExpiresAt(Date.from(expiresAt))
            .sign(alg)
    }

    private fun toUnsignedBytes(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return if (raw.size > 1 && raw[0].toInt() == 0) raw.copyOfRange(1, raw.size) else raw
    }
}

class GoogleOidcVerifierTest {

    @Test
    fun `verifies valid RS256 Google OIDC token and handles JWKS rotation`(): Unit = runBlocking {
        val kp1 = OidcTestKeySupport.generateRsaKeyPair()
        val kp2 = OidcTestKeySupport.generateRsaKeyPair()
        var currentJwks = OidcTestKeySupport.buildJwksJson("kid-1" to (kp1.public as RSAPublicKey))

        val mockHttp = HttpClient(MockEngine { _ ->
            respond(
                content = currentJwks,
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
                    HttpHeaders.CacheControl to listOf("public, max-age=300")
                )
            )
        }) {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val verifier = GoogleOidcVerifier(
            env = AppEnvironment.PRODUCTION,
            config = InternalAuthConfig(
                expectedAudience = "https://api.duewise.app",
                allowedServiceAccounts = setOf("duewise-pubsub-invoker@proj.iam.gserviceaccount.com"),
                pubsubVerificationToken = "push-secret-xyz",
                oidcJwksUrl = "https://www.googleapis.com/oauth2/v3/certs"
            ),
            httpClient = mockHttp
        )

        val token1 = OidcTestKeySupport.signOidcJwt(
            keyPair = kp1,
            kid = "kid-1",
            audience = "https://api.duewise.app/internal/gmail/webhook"
        )
        val caller1 = verifier.verifyRequest(
            authorizationHeader = "Bearer $token1",
            requestPath = "/internal/gmail/webhook",
            verificationTokenParam = "push-secret-xyz"
        )
        assertEquals("duewise-pubsub-invoker@proj.iam.gserviceaccount.com", caller1.email)

        // Simulate Google rotating signing key to kid-2
        currentJwks = OidcTestKeySupport.buildJwksJson("kid-2" to (kp2.public as RSAPublicKey))
        val token2 = OidcTestKeySupport.signOidcJwt(keyPair = kp2, kid = "kid-2")
        val caller2 = verifier.verifyRequest(
            authorizationHeader = "Bearer $token2",
            requestPath = "/internal/gmail/renew-watch",
            verificationTokenParam = "push-secret-xyz"
        )
        assertEquals("duewise-pubsub-invoker@proj.iam.gserviceaccount.com", caller2.email)
    }

    @Test
    fun `rejects missing token, expired token, wrong audience, wrong issuer, unverified email, and unauthorized caller`(): Unit = runBlocking {
        val kp = OidcTestKeySupport.generateRsaKeyPair()
        val mockHttp = HttpClient(MockEngine { _ ->
            respond(
                content = OidcTestKeySupport.buildJwksJson("kid-1" to (kp.public as RSAPublicKey)),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }) {
            install(ClientContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
        }

        val verifier = GoogleOidcVerifier(
            env = AppEnvironment.PRODUCTION,
            config = InternalAuthConfig(
                expectedAudience = "https://api.duewise.app",
                allowedServiceAccounts = setOf("duewise-pubsub-invoker@proj.iam.gserviceaccount.com"),
                pubsubVerificationToken = "push-secret-xyz"
            ),
            httpClient = mockHttp
        )

        val validToken = OidcTestKeySupport.signOidcJwt(keyPair = kp, kid = "kid-1")

        // Wrong verification token
        assertFailsWith<InternalUnauthorizedException> {
            verifier.verifyRequest("Bearer $validToken", "/internal/gmail/webhook", "wrong-secret")
        }

        // Missing Bearer header
        assertFailsWith<InternalUnauthorizedException> {
            verifier.verifyRequest(null, "/internal/gmail/webhook", "push-secret-xyz")
        }

        // Expired JWT
        val expiredToken = OidcTestKeySupport.signOidcJwt(
            keyPair = kp,
            kid = "kid-1",
            issuedAt = Instant.now().minusSeconds(600),
            expiresAt = Instant.now().minusSeconds(120)
        )
        assertFailsWith<InternalUnauthorizedException> {
            verifier.verifyRequest("Bearer $expiredToken", "/internal/gmail/webhook", "push-secret-xyz")
        }

        // Untrusted issuer
        val badIssuerToken = OidcTestKeySupport.signOidcJwt(
            keyPair = kp,
            kid = "kid-1",
            issuer = "https://evil.example.com"
        )
        assertFailsWith<InternalUnauthorizedException> {
            verifier.verifyRequest("Bearer $badIssuerToken", "/internal/gmail/webhook", "push-secret-xyz")
        }

        // Wrong audience (subdomain/host spoofing attempt)
        val badAudToken = OidcTestKeySupport.signOidcJwt(
            keyPair = kp,
            kid = "kid-1",
            audience = "https://api.duewise.app.evil.com/internal/gmail/webhook"
        )
        assertFailsWith<InternalForbiddenException> {
            verifier.verifyRequest("Bearer $badAudToken", "/internal/gmail/webhook", "push-secret-xyz")
        }

        // Unverified email
        val unverifiedEmailToken = OidcTestKeySupport.signOidcJwt(
            keyPair = kp,
            kid = "kid-1",
            emailVerified = false
        )
        assertFailsWith<InternalForbiddenException> {
            verifier.verifyRequest("Bearer $unverifiedEmailToken", "/internal/gmail/webhook", "push-secret-xyz")
        }

        // Unauthorized service account email
        val wrongCallerToken = OidcTestKeySupport.signOidcJwt(
            keyPair = kp,
            kid = "kid-1",
            email = "attacker@other-project.iam.gserviceaccount.com"
        )
        assertFailsWith<InternalForbiddenException> {
            verifier.verifyRequest("Bearer $wrongCallerToken", "/internal/gmail/webhook", "push-secret-xyz")
        }
    }
}
