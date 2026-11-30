package com.duewise.backend.security

import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import com.duewise.backend.config.AuthConfig
import io.ktor.server.auth.jwt.JWTPrincipal
import java.time.Instant
import java.util.Date
import java.util.UUID

data class IssuedToken(
    val accessToken: String,
    val tokenType: String = "Bearer",
    val expiresInSeconds: Long
)

class JwtService(private val config: AuthConfig) {

    private val algorithm: Algorithm = Algorithm.HMAC256(config.jwtSecret)

    val verifier: JWTVerifier = JWT.require(algorithm)
        .withIssuer(config.jwtIssuer)
        .withAudience(config.jwtAudience)
        .withClaim("token_type", "access")
        .build()

    fun issueAccessToken(userId: UUID, email: String, now: Instant = Instant.now()): IssuedToken {
        val expiresAt = now.plusSeconds(config.accessTokenTtlSeconds)
        val token = JWT.create()
            .withIssuer(config.jwtIssuer)
            .withAudience(config.jwtAudience)
            .withSubject(userId.toString())
            .withJWTId(UUID.randomUUID().toString())
            .withClaim("email", email)
            .withClaim("token_type", "access")
            .withIssuedAt(Date.from(now))
            .withExpiresAt(Date.from(expiresAt))
            .sign(algorithm)

        return IssuedToken(
            accessToken = token,
            expiresInSeconds = config.accessTokenTtlSeconds
        )
    }

    fun extractUserId(principal: JWTPrincipal?): UUID? {
        val sub = principal?.subject ?: return null
        return runCatching { UUID.fromString(sub) }.getOrNull()
    }
}
