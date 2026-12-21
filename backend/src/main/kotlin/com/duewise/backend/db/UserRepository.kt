package com.duewise.backend.db

import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.time.Instant
import java.util.Locale
import java.util.UUID

data class UserRecord(
    val id: UUID,
    val email: String,
    val passwordHash: String?,
    val googleSubject: String? = null,
    val authProvider: String = "EMAIL",
    val displayName: String?,
    val timezone: String,
    val defaultCurrency: String,
    val createdAt: Instant,
    val updatedAt: Instant,
    val deletedAt: Instant?
)

data class GoogleUserResolution(
    val user: UserRecord,
    val createdNew: Boolean
)

class DuplicateEmailException(email: String) : RuntimeException("An account with email '$email' already exists.")

class UserRepository(private val db: DatabaseFactory) {

    suspend fun findActiveByEmail(rawEmail: String): UserRecord? {
        val normalized = normalizeEmail(rawEmail)
        return db.dbQuerySystem {
            UsersTable
                .selectAll()
                .where { (UsersTable.email eq normalized) and UsersTable.deletedAt.isNull() }
                .singleOrNull()
                ?.toUserRecord()
        }
    }

    suspend fun findActiveById(userId: UUID): UserRecord? {
        return db.dbQuery(userId) {
            UsersTable
                .selectAll()
                .where { (UsersTable.id eq userId) and UsersTable.deletedAt.isNull() }
                .singleOrNull()
                ?.toUserRecord()
        }
    }

    suspend fun createUser(
        rawEmail: String,
        passwordHash: String,
        displayName: String?,
        timezone: String,
        defaultCurrency: String
    ): UserRecord {
        val normalized = normalizeEmail(rawEmail)
        val now = Instant.now()
        val newId = UUID.randomUUID()
        val cleanName = displayName?.trim()?.takeIf { name -> name.isNotEmpty() }?.take(120)

        return db.dbQuerySystem {
            val exists = UsersTable
                .selectAll()
                .where { UsersTable.email eq normalized }
                .any()
            if (exists) {
                throw DuplicateEmailException(normalized)
            }

            UsersTable.insert {
                it[id] = newId
                it[email] = normalized
                it[UsersTable.passwordHash] = passwordHash
                it[UsersTable.googleSubject] = null
                it[UsersTable.authProvider] = "EMAIL"
                it[UsersTable.displayName] = cleanName
                it[UsersTable.timezone] = timezone
                it[UsersTable.defaultCurrency] = defaultCurrency
                it[createdAt] = now
                it[updatedAt] = now
                it[deletedAt] = null
            }

            UserRecord(
                id = newId,
                email = normalized,
                passwordHash = passwordHash,
                googleSubject = null,
                authProvider = "EMAIL",
                displayName = cleanName,
                timezone = timezone,
                defaultCurrency = defaultCurrency,
                createdAt = now,
                updatedAt = now,
                deletedAt = null
            )
        }
    }

    suspend fun findOrCreateGoogleUser(
        googleSubject: String,
        rawVerifiedEmail: String,
        displayName: String?,
        timezone: String,
        defaultCurrency: String
    ): GoogleUserResolution {
        val normalizedEmail = normalizeEmail(rawVerifiedEmail)
        val cleanName = displayName?.trim()?.takeIf { it.isNotEmpty() }?.take(120)
        val now = Instant.now()

        return db.dbQuerySystem {
            val existingBySubject = UsersTable
                .selectAll()
                .where { (UsersTable.googleSubject eq googleSubject) and UsersTable.deletedAt.isNull() }
                .singleOrNull()
                ?.toUserRecord()

            if (existingBySubject != null) {
                val updatedDisplayName = existingBySubject.displayName ?: cleanName
                val updatedEmail = if (existingBySubject.email != normalizedEmail) {
                    val emailTaken = UsersTable
                        .selectAll()
                        .where { UsersTable.email eq normalizedEmail }
                        .any()
                    if (!emailTaken) normalizedEmail else existingBySubject.email
                } else {
                    existingBySubject.email
                }

                if (updatedDisplayName != existingBySubject.displayName || updatedEmail != existingBySubject.email) {
                    UsersTable.update({ UsersTable.id eq existingBySubject.id }) {
                        it[UsersTable.email] = updatedEmail
                        it[UsersTable.displayName] = updatedDisplayName
                        it[updatedAt] = now
                    }
                    return@dbQuerySystem GoogleUserResolution(
                        user = existingBySubject.copy(
                            email = updatedEmail,
                            displayName = updatedDisplayName,
                            updatedAt = now
                        ),
                        createdNew = false
                    )
                }

                return@dbQuerySystem GoogleUserResolution(user = existingBySubject, createdNew = false)
            }

            val existingByEmail = UsersTable
                .selectAll()
                .where { (UsersTable.email eq normalizedEmail) and UsersTable.deletedAt.isNull() }
                .singleOrNull()
                ?.toUserRecord()

            if (existingByEmail != null) {
                val updatedDisplayName = existingByEmail.displayName ?: cleanName
                UsersTable.update({ UsersTable.id eq existingByEmail.id }) {
                    it[UsersTable.googleSubject] = googleSubject
                    it[UsersTable.displayName] = updatedDisplayName
                    it[updatedAt] = now
                }
                return@dbQuerySystem GoogleUserResolution(
                    user = existingByEmail.copy(
                        googleSubject = googleSubject,
                        displayName = updatedDisplayName,
                        updatedAt = now
                    ),
                    createdNew = false
                )
            }

            val newId = UUID.randomUUID()
            UsersTable.insert {
                it[id] = newId
                it[email] = normalizedEmail
                it[passwordHash] = null
                it[UsersTable.googleSubject] = googleSubject
                it[authProvider] = "GOOGLE"
                it[UsersTable.displayName] = cleanName
                it[UsersTable.timezone] = timezone
                it[UsersTable.defaultCurrency] = defaultCurrency
                it[createdAt] = now
                it[updatedAt] = now
                it[deletedAt] = null
            }

            GoogleUserResolution(
                user = UserRecord(
                    id = newId,
                    email = normalizedEmail,
                    passwordHash = null,
                    googleSubject = googleSubject,
                    authProvider = "GOOGLE",
                    displayName = cleanName,
                    timezone = timezone,
                    defaultCurrency = defaultCurrency,
                    createdAt = now,
                    updatedAt = now,
                    deletedAt = null
                ),
                createdNew = true
            )
        }
    }

    suspend fun deleteAccountAndPurgeData(userId: UUID): Boolean {
        val now = Instant.now()
        return db.dbQuery(userId) {
            val activeUser = UsersTable
                .selectAll()
                .where { (UsersTable.id eq userId) and UsersTable.deletedAt.isNull() }
                .singleOrNull() ?: return@dbQuery false

            val accountIds = GmailAccountsTable
                .selectAll()
                .where { GmailAccountsTable.userId eq userId }
                .map { it[GmailAccountsTable.id] }

            if (accountIds.isNotEmpty()) {
                OAuthCredentialsTable.deleteWhere {
                    OAuthCredentialsTable.gmailAccountId inList accountIds
                }
            }
            OAuthStatesTable.deleteWhere { OAuthStatesTable.userId eq userId }
            GmailMessageRefsTable.deleteWhere { GmailMessageRefsTable.userId eq userId }
            SyncJobsTable.deleteWhere { SyncJobsTable.userId eq userId }
            PaymentReferencesTable.deleteWhere { PaymentReferencesTable.userId eq userId }

            GmailAccountsTable.update({ GmailAccountsTable.userId eq userId }) {
                it[status] = "DISCONNECTED"
                it[disconnectedAt] = now
                it[updatedAt] = now
            }

            DueItemsTable.deleteWhere { DueItemsTable.userId eq userId }
            AuditLogsTable.update({ AuditLogsTable.userId eq userId }) {
                it[AuditLogsTable.userId] = null
                it[metadataJson] = null
            }

            UserRefreshTokensTable.update({ UserRefreshTokensTable.userId eq userId }) {
                it[revokedAt] = now
            }
            DeviceRegistrationsTable.update({ DeviceRegistrationsTable.userId eq userId }) {
                it[revokedAt] = now
            }

            UsersTable.update({ UsersTable.id eq activeUser[UsersTable.id] }) {
                it[email] = "deleted_${userId}@deleted.duewise.invalid"
                it[passwordHash] = "!DELETED!"
                it[googleSubject] = null
                it[displayName] = null
                it[deletedAt] = now
                it[updatedAt] = now
            }
            true
        }
    }

    companion object {
        fun normalizeEmail(raw: String): String = raw.trim().lowercase(Locale.ROOT)
    }

    private fun ResultRow.toUserRecord(): UserRecord {
        return UserRecord(
            id = this[UsersTable.id],
            email = this[UsersTable.email],
            passwordHash = this[UsersTable.passwordHash],
            googleSubject = this[UsersTable.googleSubject],
            authProvider = this[UsersTable.authProvider],
            displayName = this[UsersTable.displayName],
            timezone = this[UsersTable.timezone],
            defaultCurrency = this[UsersTable.defaultCurrency],
            createdAt = this[UsersTable.createdAt],
            updatedAt = this[UsersTable.updatedAt],
            deletedAt = this[UsersTable.deletedAt]
        )
    }
}

