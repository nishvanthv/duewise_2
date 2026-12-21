package com.duewise.backend.db

import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.less
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class OAuthStateRecord(
    val state: String,
    val userId: UUID,
    val codeVerifier: String,
    val redirectAfter: String?,
    val expiresAt: Instant,
    val consumedAt: Instant?
)

class OAuthStateRepository(private val db: DatabaseFactory) {

    private val secureRandom = SecureRandom()

    suspend fun createState(
        userId: UUID,
        redirectAfter: String?,
        ttlSeconds: Long
    ): OAuthStateRecord {
        val state = randomUrlSafeToken(32)
        val codeVerifier = randomUrlSafeToken(48)
        val now = Instant.now()
        val expiresAt = now.plusSeconds(ttlSeconds)

        return db.dbQuery(userId) {
            // Opportunistically remove expired state records for this user
            OAuthStatesTable.deleteWhere {
                (OAuthStatesTable.userId eq userId) and (OAuthStatesTable.expiresAt less now)
            }

            OAuthStatesTable.insert {
                it[OAuthStatesTable.state] = state
                it[OAuthStatesTable.userId] = userId
                it[OAuthStatesTable.codeVerifier] = codeVerifier
                it[OAuthStatesTable.redirectAfter] = redirectAfter?.take(512)
                it[OAuthStatesTable.expiresAt] = expiresAt
                it[OAuthStatesTable.consumedAt] = null
                it[OAuthStatesTable.createdAt] = now
            }

            OAuthStateRecord(
                state = state,
                userId = userId,
                codeVerifier = codeVerifier,
                redirectAfter = redirectAfter?.take(512),
                expiresAt = expiresAt,
                consumedAt = null
            )
        }
    }

    /**
     * Atomically consumes an unconsumed, unexpired OAuth state token.
     * Returns null if missing, expired, or already consumed (replay protection).
     */
    suspend fun consumeState(stateToken: String): OAuthStateRecord? {
        if (stateToken.isBlank() || stateToken.length > 128) return null
        val now = Instant.now()

        return db.dbQuerySystem {
            val updated = OAuthStatesTable.update(
                where = {
                    (OAuthStatesTable.state eq stateToken) and
                        OAuthStatesTable.consumedAt.isNull() and
                        (OAuthStatesTable.expiresAt greater now)
                }
            ) {
                it[consumedAt] = now
            }
            if (updated != 1) return@dbQuerySystem null

            OAuthStatesTable
                .selectAll()
                .where { OAuthStatesTable.state eq stateToken }
                .singleOrNull()
                ?.toRecord()
        }
    }

    private fun randomUrlSafeToken(numBytes: Int): String {
        val bytes = ByteArray(numBytes)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun ResultRow.toRecord(): OAuthStateRecord {
        return OAuthStateRecord(
            state = this[OAuthStatesTable.state],
            userId = this[OAuthStatesTable.userId],
            codeVerifier = this[OAuthStatesTable.codeVerifier],
            redirectAfter = this[OAuthStatesTable.redirectAfter],
            expiresAt = this[OAuthStatesTable.expiresAt],
            consumedAt = this[OAuthStatesTable.consumedAt]
        )
    }
}
