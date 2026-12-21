package com.duewise.backend.db

import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class IssuedRefreshToken(
    val rawToken: String,
    val expiresAt: Instant
)

data class RotatedRefreshToken(
    val userId: UUID,
    val newRefreshToken: String,
    val expiresAt: Instant
)

class RefreshTokenRepository(private val db: DatabaseFactory) {
    private val rng = SecureRandom()

    suspend fun issueToken(userId: UUID, ttlSeconds: Long = 2_592_000L): IssuedRefreshToken {
        val raw = generateOpaqueToken()
        val hash = sha256Hex(raw)
        val now = Instant.now()
        val expiresAt = now.plusSeconds(ttlSeconds)
        db.dbQuery(userId) {
            UserRefreshTokensTable.insert {
                it[id] = UUID.randomUUID()
                it[UserRefreshTokensTable.userId] = userId
                it[tokenHash] = hash
                it[UserRefreshTokensTable.expiresAt] = expiresAt
                it[revokedAt] = null
                it[createdAt] = now
            }
        }
        return IssuedRefreshToken(rawToken = raw, expiresAt = expiresAt)
    }

    suspend fun rotateToken(rawToken: String, ttlSeconds: Long = 2_592_000L): RotatedRefreshToken? {
        if (rawToken.isBlank()) return null
        val oldHash = sha256Hex(rawToken.trim())
        val now = Instant.now()
        val newRaw = generateOpaqueToken()
        val newHash = sha256Hex(newRaw)
        val newExpiresAt = now.plusSeconds(ttlSeconds)

        return db.dbQuerySystem {
            val row = UserRefreshTokensTable
                .selectAll()
                .where {
                    (UserRefreshTokensTable.tokenHash eq oldHash) and
                        UserRefreshTokensTable.revokedAt.isNull()
                }
                .singleOrNull() ?: return@dbQuerySystem null

            if (row[UserRefreshTokensTable.expiresAt].isBefore(now)) {
                UserRefreshTokensTable.update({ UserRefreshTokensTable.id eq row[UserRefreshTokensTable.id] }) {
                    it[revokedAt] = now
                }
                return@dbQuerySystem null
            }

            val userId = row[UserRefreshTokensTable.userId]
            val userActive = UsersTable
                .selectAll()
                .where { (UsersTable.id eq userId) and UsersTable.deletedAt.isNull() }
                .any()
            if (!userActive) {
                UserRefreshTokensTable.update({ UserRefreshTokensTable.id eq row[UserRefreshTokensTable.id] }) {
                    it[revokedAt] = now
                }
                return@dbQuerySystem null
            }

            val updatedCount = UserRefreshTokensTable.update(
                where = {
                    (UserRefreshTokensTable.id eq row[UserRefreshTokensTable.id]) and
                        UserRefreshTokensTable.revokedAt.isNull()
                }
            ) {
                it[revokedAt] = now
            }
            if (updatedCount != 1) return@dbQuerySystem null

            UserRefreshTokensTable.insert {
                it[id] = UUID.randomUUID()
                it[UserRefreshTokensTable.userId] = userId
                it[tokenHash] = newHash
                it[expiresAt] = newExpiresAt
                it[revokedAt] = null
                it[createdAt] = now
            }

            RotatedRefreshToken(
                userId = userId,
                newRefreshToken = newRaw,
                expiresAt = newExpiresAt
            )
        }
    }

    suspend fun revokeToken(rawToken: String) {
        if (rawToken.isBlank()) return
        val hash = sha256Hex(rawToken.trim())
        val now = Instant.now()
        db.dbQuerySystem {
            UserRefreshTokensTable.update(
                where = {
                    (UserRefreshTokensTable.tokenHash eq hash) and
                        UserRefreshTokensTable.revokedAt.isNull()
                }
            ) {
                it[revokedAt] = now
            }
        }
    }

    suspend fun revokeAllForUser(userId: UUID) {
        val now = Instant.now()
        db.dbQuery(userId) {
            UserRefreshTokensTable.update(
                where = {
                    (UserRefreshTokensTable.userId eq userId) and
                        UserRefreshTokensTable.revokedAt.isNull()
                }
            ) {
                it[revokedAt] = now
            }
        }
    }

    private fun generateOpaqueToken(): String {
        val bytes = ByteArray(36)
        rng.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun sha256Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
