package com.duewise.backend.db

import com.duewise.backend.security.EncryptedPayload
import com.duewise.backend.security.EnvelopeEncryptor
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Locale
import java.util.UUID

data class GmailAccountSummary(
    val id: UUID,
    val userId: UUID,
    val gmailEmail: String,
    val status: String,
    val allInboxScanEnabled: Boolean,
    val tokenStatus: String,
    val scope: String,
    val lastHistoryId: Long?,
    val lastSyncStartedAt: Instant?,
    val lastSyncCompletedAt: Instant?,
    val lastSyncStatus: String,
    val lastErrorCode: String?,
    val lastErrorMessage: String?,
    val lastMessagesScanned: Int,
    val lastItemsUpserted: Int,
    val watchExpirationAt: Instant? = null,
    val watchTopicName: String? = null,
    val watchLastRenewedAt: Instant? = null,
    val watchLastError: String? = null,
    val createdAt: Instant,
    val updatedAt: Instant
)

data class DecryptedRefreshCredential(
    val accountId: UUID,
    val userId: UUID,
    val gmailEmail: String,
    val refreshToken: String,
    val scope: String,
    val tokenStatus: String
)

data class DisconnectedAccountResult(
    val accountId: UUID,
    val gmailEmail: String,
    val refreshTokenToRevoke: String?,
    val softDeletedDueItems: Int
)

class MissingRefreshTokenException(message: String) : RuntimeException(message)

class GmailAccountRepository(private val db: DatabaseFactory) {

    suspend fun upsertConnectedAccount(
        userId: UUID,
        gmailEmail: String,
        refreshToken: String?,
        scope: String,
        encryptor: EnvelopeEncryptor
    ): GmailAccountSummary {
        val normalizedEmail = gmailEmail.trim().lowercase(Locale.ROOT)
        val encrypted = refreshToken?.takeIf { it.isNotBlank() }?.let { token ->
            encryptor.encrypt(token.toByteArray(StandardCharsets.UTF_8))
        }
        val now = Instant.now()

        val accountId = db.dbQuery(userId) {
            val existing = GmailAccountsTable
                .selectAll()
                .where {
                    (GmailAccountsTable.userId eq userId) and
                        (GmailAccountsTable.gmailEmail eq normalizedEmail)
                }
                .singleOrNull()

            val targetAccountId = if (existing == null) {
                val newId = UUID.randomUUID()
                GmailAccountsTable.insert {
                    it[id] = newId
                    it[GmailAccountsTable.userId] = userId
                    it[GmailAccountsTable.gmailEmail] = normalizedEmail
                    it[status] = "ACTIVE"
                    it[allInboxScanEnabled] = true
                    it[createdAt] = now
                    it[updatedAt] = now
                    it[disconnectedAt] = null
                }
                newId
            } else {
                val existingId = existing[GmailAccountsTable.id]
                GmailAccountsTable.update({ GmailAccountsTable.id eq existingId }) {
                    it[status] = "ACTIVE"
                    it[disconnectedAt] = null
                    it[updatedAt] = now
                }
                existingId
            }

            val existingCred = OAuthCredentialsTable
                .selectAll()
                .where { OAuthCredentialsTable.gmailAccountId eq targetAccountId }
                .singleOrNull()

            if (encrypted != null) {
                if (existingCred == null) {
                    OAuthCredentialsTable.insert {
                        it[id] = UUID.randomUUID()
                        it[gmailAccountId] = targetAccountId
                        it[encryptedRefreshToken] = encrypted.ciphertext
                        it[encryptedDek] = encrypted.encryptedDek
                        it[encryptionIv] = encrypted.iv
                        it[kmsKeyVersion] = encrypted.keyVersion
                        it[OAuthCredentialsTable.scope] = scope
                        it[tokenStatus] = "VALID"
                        it[createdAt] = now
                        it[updatedAt] = now
                    }
                } else {
                    OAuthCredentialsTable.update({ OAuthCredentialsTable.gmailAccountId eq targetAccountId }) {
                        it[encryptedRefreshToken] = encrypted.ciphertext
                        it[encryptedDek] = encrypted.encryptedDek
                        it[encryptionIv] = encrypted.iv
                        it[kmsKeyVersion] = encrypted.keyVersion
                        it[OAuthCredentialsTable.scope] = scope
                        it[tokenStatus] = "VALID"
                        it[updatedAt] = now
                    }
                }
            } else {
                if (existingCred == null) {
                    throw MissingRefreshTokenException(
                        "Google did not return an offline refresh token. Please re-consent with offline access."
                    )
                }
                OAuthCredentialsTable.update({ OAuthCredentialsTable.gmailAccountId eq targetAccountId }) {
                    it[OAuthCredentialsTable.scope] = scope
                    it[tokenStatus] = "VALID"
                    it[updatedAt] = now
                }
            }

            val existingSync = GmailSyncStateTable
                .selectAll()
                .where { GmailSyncStateTable.gmailAccountId eq targetAccountId }
                .singleOrNull()

            if (existingSync == null) {
                GmailSyncStateTable.insert {
                    it[gmailAccountId] = targetAccountId
                    it[lastHistoryId] = null
                    it[watchExpirationAt] = null
                    it[lastSyncStartedAt] = null
                    it[lastSyncCompletedAt] = null
                    it[lastSyncStatus] = "PENDING"
                    it[lastErrorCode] = null
                    it[lastErrorMessage] = null
                    it[lastMessagesScanned] = 0
                    it[lastItemsUpserted] = 0
                    it[updatedAt] = now
                }
            } else {
                GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq targetAccountId }) {
                    it[lastSyncStatus] = "PENDING"
                    it[lastErrorCode] = null
                    it[lastErrorMessage] = null
                    it[updatedAt] = now
                }
            }

            targetAccountId
        }

        return requireNotNull(findActiveForUser(userId, accountId))
    }

    suspend fun listActiveForUser(userId: UUID): List<GmailAccountSummary> {
        return db.dbQuery(userId) {
            val accounts = GmailAccountsTable
                .selectAll()
                .where { (GmailAccountsTable.userId eq userId) and GmailAccountsTable.disconnectedAt.isNull() }
                .orderBy(GmailAccountsTable.createdAt, SortOrder.ASC)
                .toList()
            hydrateSummariesBatch(accounts)
        }
    }

    suspend fun findActiveForUser(userId: UUID, accountId: UUID): GmailAccountSummary? {
        return db.dbQuery(userId) {
            val row = GmailAccountsTable
                .selectAll()
                .where {
                    (GmailAccountsTable.id eq accountId) and
                        (GmailAccountsTable.userId eq userId) and
                        GmailAccountsTable.disconnectedAt.isNull()
                }
                .singleOrNull() ?: return@dbQuery null
            hydrateSummary(row)
        }
    }

    suspend fun findActiveAccountsByEmail(gmailEmail: String): List<GmailAccountSummary> {
        val normalized = gmailEmail.trim().lowercase(Locale.ROOT)
        if (normalized.isBlank()) return emptyList()
        return db.dbQuerySystem {
            val rows = GmailAccountsTable
                .selectAll()
                .where {
                    (GmailAccountsTable.gmailEmail eq normalized) and
                        GmailAccountsTable.disconnectedAt.isNull()
                }
                .orderBy(GmailAccountsTable.createdAt, SortOrder.ASC)
                .toList()
            hydrateSummariesBatch(rows)
        }
    }

    suspend fun listAccountsNeedingWatchRenewal(
        renewBefore: Instant,
        forceAll: Boolean = false,
        limit: Int = 100
    ): List<GmailAccountSummary> {
        return db.dbQuerySystem {
            val activeRows = GmailAccountsTable
                .selectAll()
                .where {
                    (GmailAccountsTable.status eq "ACTIVE") and
                        GmailAccountsTable.disconnectedAt.isNull()
                }
                .orderBy(GmailAccountsTable.createdAt, SortOrder.ASC)
                .toList()

            hydrateSummariesBatch(activeRows)
                .filter { summary ->
                    summary.tokenStatus == "VALID" && (
                        forceAll ||
                            summary.watchExpirationAt == null ||
                            !summary.watchExpirationAt.isAfter(renewBefore)
                        )
                }
                .take(limit.coerceIn(1, 500))
        }
    }

    suspend fun updateWatchSuccess(
        accountId: UUID,
        topicName: String,
        expirationAt: Instant,
        historyId: Long?
    ) {
        val now = Instant.now()
        db.dbQuerySystem {
            val existingHistory = GmailSyncStateTable
                .selectAll()
                .where { GmailSyncStateTable.gmailAccountId eq accountId }
                .singleOrNull()
                ?.get(GmailSyncStateTable.lastHistoryId)
            val resolvedHistory = listOfNotNull(existingHistory, historyId).maxOrNull()

            GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq accountId }) {
                if (resolvedHistory != null) {
                    it[lastHistoryId] = resolvedHistory
                }
                it[watchTopicName] = topicName.take(256)
                it[watchExpirationAt] = expirationAt
                it[watchLastRenewedAt] = now
                it[watchLastError] = null
                it[updatedAt] = now
            }
        }
    }

    suspend fun updateWatchError(accountId: UUID, errorMessage: String) {
        val now = Instant.now()
        db.dbQuerySystem {
            GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq accountId }) {
                it[watchLastError] = errorMessage.take(512)
                it[updatedAt] = now
            }
        }
    }

    suspend fun getDecryptedRefreshToken(
        userId: UUID,
        accountId: UUID,
        encryptor: EnvelopeEncryptor
    ): DecryptedRefreshCredential? {
        val rowData = db.dbQuery(userId) {
            val accountRow = GmailAccountsTable
                .selectAll()
                .where {
                    (GmailAccountsTable.id eq accountId) and
                        (GmailAccountsTable.userId eq userId) and
                        GmailAccountsTable.disconnectedAt.isNull()
                }
                .singleOrNull() ?: return@dbQuery null

            val credRow = OAuthCredentialsTable
                .selectAll()
                .where { OAuthCredentialsTable.gmailAccountId eq accountId }
                .singleOrNull() ?: return@dbQuery null

            Triple(
                accountRow[GmailAccountsTable.gmailEmail],
                credRow[OAuthCredentialsTable.tokenStatus],
                credRow[OAuthCredentialsTable.scope]
            ) to EncryptedPayload(
                ciphertext = credRow[OAuthCredentialsTable.encryptedRefreshToken],
                encryptedDek = credRow[OAuthCredentialsTable.encryptedDek],
                iv = credRow[OAuthCredentialsTable.encryptionIv],
                keyVersion = credRow[OAuthCredentialsTable.kmsKeyVersion]
            )
        } ?: return null

        val (meta, payload) = rowData
        val tokenBytes = encryptor.decrypt(payload)
        val refreshToken = String(tokenBytes, StandardCharsets.UTF_8)
        tokenBytes.fill(0)

        return DecryptedRefreshCredential(
            accountId = accountId,
            userId = userId,
            gmailEmail = meta.first,
            refreshToken = refreshToken,
            scope = meta.third,
            tokenStatus = meta.second
        )
    }

    suspend fun updateRotatedRefreshToken(
        accountId: UUID,
        newRefreshToken: String,
        encryptor: EnvelopeEncryptor
    ) {
        if (newRefreshToken.isBlank()) return
        val encrypted = encryptor.encrypt(newRefreshToken.toByteArray(StandardCharsets.UTF_8))
        val now = Instant.now()
        db.dbQuerySystem {
            OAuthCredentialsTable.update({ OAuthCredentialsTable.gmailAccountId eq accountId }) {
                it[encryptedRefreshToken] = encrypted.ciphertext
                it[encryptedDek] = encrypted.encryptedDek
                it[encryptionIv] = encrypted.iv
                it[kmsKeyVersion] = encrypted.keyVersion
                it[tokenStatus] = "VALID"
                it[updatedAt] = now
            }
        }
    }

    suspend fun markTokenStatus(
        accountId: UUID,
        tokenStatus: String,
        accountStatus: String,
        errorCode: String?,
        errorMessage: String?
    ) {
        val now = Instant.now()
        db.dbQuerySystem {
            OAuthCredentialsTable.update({ OAuthCredentialsTable.gmailAccountId eq accountId }) {
                it[OAuthCredentialsTable.tokenStatus] = tokenStatus
                it[updatedAt] = now
            }
            GmailAccountsTable.update({ GmailAccountsTable.id eq accountId }) {
                it[status] = accountStatus
                it[updatedAt] = now
            }
            GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq accountId }) {
                it[lastSyncStatus] = "FAILED"
                it[lastErrorCode] = errorCode?.take(64)
                it[lastErrorMessage] = errorMessage?.take(512)
                it[updatedAt] = now
            }
        }
    }

    suspend fun updateAllInboxScan(
        userId: UUID,
        accountId: UUID,
        enabled: Boolean
    ): GmailAccountSummary? {
        val now = Instant.now()
        val updated = db.dbQuery(userId) {
            GmailAccountsTable.update(
                where = {
                    (GmailAccountsTable.id eq accountId) and
                        (GmailAccountsTable.userId eq userId) and
                        GmailAccountsTable.disconnectedAt.isNull()
                }
            ) {
                it[allInboxScanEnabled] = enabled
                it[updatedAt] = now
            }
        }
        return if (updated == 1) findActiveForUser(userId, accountId) else null
    }

    /**
     * Disconnects a Gmail account for the owning tenant, permanently deleting encrypted
     * OAuth credentials and Gmail message reference metadata, and optionally soft-deleting
     * due items sourced solely from that account.
     */
    suspend fun disconnectAccount(
        userId: UUID,
        accountId: UUID,
        purgeDueItems: Boolean,
        encryptor: EnvelopeEncryptor
    ): DisconnectedAccountResult? {
        val existingCredential = runCatching {
            getDecryptedRefreshToken(userId, accountId, encryptor)
        }.getOrNull()

        val now = Instant.now()
        return db.dbQuery(userId) {
            val accountRow = GmailAccountsTable
                .selectAll()
                .where {
                    (GmailAccountsTable.id eq accountId) and
                        (GmailAccountsTable.userId eq userId) and
                        GmailAccountsTable.disconnectedAt.isNull()
                }
                .singleOrNull() ?: return@dbQuery null

            val gmailEmail = accountRow[GmailAccountsTable.gmailEmail]

            OAuthCredentialsTable.deleteWhere {
                OAuthCredentialsTable.gmailAccountId eq accountId
            }
            GmailMessageRefsTable.deleteWhere {
                (GmailMessageRefsTable.userId eq userId) and
                    (GmailMessageRefsTable.gmailAccountId eq accountId)
            }
            SyncJobsTable.deleteWhere {
                (SyncJobsTable.userId eq userId) and
                    (SyncJobsTable.gmailAccountId eq accountId) and
                    (SyncJobsTable.status eq "PENDING")
            }

            val softDeletedCount = if (purgeDueItems) {
                DueItemsTable.update(
                    where = {
                        (DueItemsTable.userId eq userId) and
                            (DueItemsTable.gmailAccountId eq accountId) and
                            DueItemsTable.deletedAt.isNull()
                    }
                ) {
                    it[deletedAt] = now
                    it[updatedAt] = now
                }
            } else {
                0
            }

            GmailSyncStateTable.update({ GmailSyncStateTable.gmailAccountId eq accountId }) {
                it[lastHistoryId] = null
                it[watchExpirationAt] = null
                it[watchTopicName] = null
                it[watchLastRenewedAt] = null
                it[watchLastError] = null
                it[lastSyncStatus] = "DISCONNECTED"
                it[lastErrorCode] = null
                it[lastErrorMessage] = null
                it[updatedAt] = now
            }

            GmailAccountsTable.update({ GmailAccountsTable.id eq accountId }) {
                it[status] = "DISCONNECTED"
                it[disconnectedAt] = now
                it[updatedAt] = now
            }

            DisconnectedAccountResult(
                accountId = accountId,
                gmailEmail = gmailEmail,
                refreshTokenToRevoke = existingCredential?.refreshToken,
                softDeletedDueItems = softDeletedCount
            )
        }
    }

    private fun hydrateSummariesBatch(accountRows: List<ResultRow>): List<GmailAccountSummary> {
        if (accountRows.isEmpty()) return emptyList()
        val accountIds = accountRows.map { it[GmailAccountsTable.id] }
        val credsByAccount = OAuthCredentialsTable
            .selectAll()
            .where { OAuthCredentialsTable.gmailAccountId inList accountIds }
            .associateBy { it[OAuthCredentialsTable.gmailAccountId] }
        val syncsByAccount = GmailSyncStateTable
            .selectAll()
            .where { GmailSyncStateTable.gmailAccountId inList accountIds }
            .associateBy { it[GmailSyncStateTable.gmailAccountId] }

        return accountRows.map { accountRow ->
            toSummary(
                accountRow = accountRow,
                credRow = credsByAccount[accountRow[GmailAccountsTable.id]],
                syncRow = syncsByAccount[accountRow[GmailAccountsTable.id]]
            )
        }
    }

    private fun hydrateSummary(accountRow: ResultRow): GmailAccountSummary {
        val accountId = accountRow[GmailAccountsTable.id]
        val credRow = OAuthCredentialsTable
            .selectAll()
            .where { OAuthCredentialsTable.gmailAccountId eq accountId }
            .singleOrNull()
        val syncRow = GmailSyncStateTable
            .selectAll()
            .where { GmailSyncStateTable.gmailAccountId eq accountId }
            .singleOrNull()
        return toSummary(accountRow, credRow, syncRow)
    }

    private fun toSummary(
        accountRow: ResultRow,
        credRow: ResultRow?,
        syncRow: ResultRow?
    ): GmailAccountSummary {
        val accountId = accountRow[GmailAccountsTable.id]
        return GmailAccountSummary(
            id = accountId,
            userId = accountRow[GmailAccountsTable.userId],
            gmailEmail = accountRow[GmailAccountsTable.gmailEmail],
            status = accountRow[GmailAccountsTable.status],
            allInboxScanEnabled = accountRow[GmailAccountsTable.allInboxScanEnabled],
            tokenStatus = credRow?.get(OAuthCredentialsTable.tokenStatus) ?: "MISSING",
            scope = credRow?.get(OAuthCredentialsTable.scope) ?: "",
            lastHistoryId = syncRow?.get(GmailSyncStateTable.lastHistoryId),
            lastSyncStartedAt = syncRow?.get(GmailSyncStateTable.lastSyncStartedAt),
            lastSyncCompletedAt = syncRow?.get(GmailSyncStateTable.lastSyncCompletedAt),
            lastSyncStatus = syncRow?.get(GmailSyncStateTable.lastSyncStatus) ?: "PENDING",
            lastErrorCode = syncRow?.get(GmailSyncStateTable.lastErrorCode),
            lastErrorMessage = syncRow?.get(GmailSyncStateTable.lastErrorMessage),
            lastMessagesScanned = syncRow?.get(GmailSyncStateTable.lastMessagesScanned) ?: 0,
            lastItemsUpserted = syncRow?.get(GmailSyncStateTable.lastItemsUpserted) ?: 0,
            watchExpirationAt = syncRow?.get(GmailSyncStateTable.watchExpirationAt),
            watchTopicName = syncRow?.get(GmailSyncStateTable.watchTopicName),
            watchLastRenewedAt = syncRow?.get(GmailSyncStateTable.watchLastRenewedAt),
            watchLastError = syncRow?.get(GmailSyncStateTable.watchLastError),
            createdAt = accountRow[GmailAccountsTable.createdAt],
            updatedAt = accountRow[GmailAccountsTable.updatedAt]
        )
    }
}
