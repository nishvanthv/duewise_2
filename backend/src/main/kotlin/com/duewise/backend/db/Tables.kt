package com.duewise.backend.db

import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.javatime.timestamp

object UsersTable : Table("users") {
    val id = uuid("id")
    val email = varchar("email", 320).uniqueIndex()
    val passwordHash = varchar("password_hash", 120).nullable()
    val googleSubject = varchar("google_subject", 128).nullable().uniqueIndex("uq_users_google_subject")
    val authProvider = varchar("auth_provider", 32)
    val displayName = varchar("display_name", 120).nullable()
    val timezone = varchar("timezone", 64)
    val defaultCurrency = varchar("default_currency", 8)
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
    val deletedAt = timestamp("deleted_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

object GmailAccountsTable : Table("gmail_accounts") {
    val id = uuid("id")
    val userId = uuid("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val gmailEmail = varchar("gmail_email", 320)
    val status = varchar("status", 32)
    val allInboxScanEnabled = bool("all_inbox_scan_enabled")
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
    val disconnectedAt = timestamp("disconnected_at").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("uq_gmail_accounts_user_email", userId, gmailEmail)
    }
}

object OAuthStatesTable : Table("oauth_states") {
    val state = varchar("state", 128)
    val userId = uuid("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val codeVerifier = varchar("code_verifier", 128)
    val redirectAfter = varchar("redirect_after", 512).nullable()
    val expiresAt = timestamp("expires_at")
    val consumedAt = timestamp("consumed_at").nullable()
    val createdAt = timestamp("created_at")

    override val primaryKey = PrimaryKey(state)
}

object OAuthCredentialsTable : Table("oauth_credentials") {
    val id = uuid("id")
    val gmailAccountId = uuid("gmail_account_id")
        .references(GmailAccountsTable.id, onDelete = ReferenceOption.CASCADE)
        .uniqueIndex()
    val encryptedRefreshToken = binary("encrypted_refresh_token")
    val encryptedDek = binary("encrypted_dek")
    val encryptionIv = binary("encryption_iv")
    val kmsKeyVersion = varchar("kms_key_version", 512)
    val scope = text("scope")
    val tokenStatus = varchar("token_status", 32)
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")

    override val primaryKey = PrimaryKey(id)
}

object GmailSyncStateTable : Table("gmail_sync_state") {
    val gmailAccountId = uuid("gmail_account_id")
        .references(GmailAccountsTable.id, onDelete = ReferenceOption.CASCADE)
    val lastHistoryId = long("last_history_id").nullable()
    val watchExpirationAt = timestamp("watch_expiration_at").nullable()
    val lastSyncStartedAt = timestamp("last_sync_started_at").nullable()
    val lastSyncCompletedAt = timestamp("last_sync_completed_at").nullable()
    val lastSyncStatus = varchar("last_sync_status", 32)
    val lastErrorCode = varchar("last_error_code", 64).nullable()
    val lastErrorMessage = varchar("last_error_message", 512).nullable()
    val lastMessagesScanned = integer("last_messages_scanned")
    val lastItemsUpserted = integer("last_items_upserted")
    val watchTopicName = varchar("watch_topic_name", 256).nullable()
    val watchLastRenewedAt = timestamp("watch_last_renewed_at").nullable()
    val watchLastError = varchar("watch_last_error", 512).nullable()
    val updatedAt = timestamp("updated_at")

    override val primaryKey = PrimaryKey(gmailAccountId)
}

object DueItemsTable : Table("due_items") {
    val id = uuid("id")
    val userId = uuid("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val gmailAccountId = uuid("gmail_account_id")
        .references(GmailAccountsTable.id, onDelete = ReferenceOption.SET_NULL)
        .nullable()
    val title = varchar("title", 255)
    val amount = decimal("amount", 14, 2)
    val currencySymbol = varchar("currency_symbol", 8)
    val category = varchar("category", 32)
    val dueDateMs = long("due_date_ms").nullable()
    val billingCycle = varchar("billing_cycle", 32)
    val sourceType = varchar("source_type", 32)
    val sourceSender = varchar("source_sender", 255)
    val note = text("note")
    val isPaidOrCompleted = bool("is_paid_or_completed")
    val sourceFingerprint = varchar("source_fingerprint", 128)
    val mergedCount = integer("merged_count")
    val sourceBadges = varchar("source_badges", 128)
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
    val deletedAt = timestamp("deleted_at").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("uq_due_items_user_fingerprint", userId, sourceFingerprint)
    }
}

object GmailMessageRefsTable : Table("gmail_message_refs") {
    val id = uuid("id")
    val userId = uuid("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val gmailAccountId = uuid("gmail_account_id")
        .references(GmailAccountsTable.id, onDelete = ReferenceOption.CASCADE)
    val gmailMessageId = varchar("gmail_message_id", 128)
    val historyId = long("history_id").nullable()
    val internalDateMs = long("internal_date_ms").nullable()
    val parserVersion = integer("parser_version")
    val matchedDueItemId = uuid("matched_due_item_id")
        .references(DueItemsTable.id, onDelete = ReferenceOption.SET_NULL)
        .nullable()
    val processedAt = timestamp("processed_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("uq_gmail_message_refs_acct_msg", gmailAccountId, gmailMessageId)
    }
}

object PaymentReferencesTable : Table("payment_references") {
    val id = uuid("id")
    val userId = uuid("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val dueItemId = uuid("due_item_id").references(DueItemsTable.id, onDelete = ReferenceOption.CASCADE)
    val refKey = varchar("ref_key", 128)
    val refType = varchar("ref_type", 32)
    val createdAt = timestamp("created_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("uq_payment_references_item_key", userId, dueItemId, refKey)
    }
}

object SyncJobsTable : Table("sync_jobs") {
    val id = uuid("id")
    val userId = uuid("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val gmailAccountId = uuid("gmail_account_id")
        .references(GmailAccountsTable.id, onDelete = ReferenceOption.CASCADE)
    val jobType = varchar("job_type", 32)
    val idempotencyKey = varchar("idempotency_key", 160).uniqueIndex()
    val status = varchar("status", 32)
    val attemptCount = integer("attempt_count")
    val maxAttempts = integer("max_attempts")
    val nextRunAt = timestamp("next_run_at")
    val startedAt = timestamp("started_at").nullable()
    val finishedAt = timestamp("finished_at").nullable()
    val lastError = varchar("last_error", 512).nullable()
    val messagesScanned = integer("messages_scanned")
    val itemsUpserted = integer("items_upserted")
    val createdAt = timestamp("created_at")

    override val primaryKey = PrimaryKey(id)
}

object NotificationEventsTable : Table("notification_events") {
    val id = uuid("id")
    val pubsubMessageId = varchar("pubsub_message_id", 160).uniqueIndex()
    val gmailEmail = varchar("gmail_email", 320)
    val historyId = long("history_id")
    val receivedAt = timestamp("received_at")
    val processedAt = timestamp("processed_at").nullable()
    val status = varchar("status", 32)
    val errorDetail = varchar("error_detail", 512).nullable()
    val attemptCount = integer("attempt_count")
    val subscriptionName = varchar("subscription_name", 256).nullable()

    override val primaryKey = PrimaryKey(id)
}

object AuditLogsTable : Table("audit_logs") {
    val id = uuid("id")
    val userId = uuid("user_id").references(UsersTable.id, onDelete = ReferenceOption.SET_NULL).nullable()
    val gmailAccountId = uuid("gmail_account_id").nullable()
    val action = varchar("action", 64)
    val actor = varchar("actor", 64)
    val ipAddress = varchar("ip_address", 64).nullable()
    val metadataJson = text("metadata_json").nullable()
    val createdAt = timestamp("created_at")

    override val primaryKey = PrimaryKey(id)
}

object DeviceRegistrationsTable : Table("device_registrations") {
    val id = uuid("id")
    val userId = uuid("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val fcmToken = varchar("fcm_token", 512).uniqueIndex()
    val platform = varchar("platform", 32)
    val appVersion = varchar("app_version", 32)
    val notifyNewBills = bool("notify_new_bills")
    val notifyDueReminders = bool("notify_due_reminders")
    val notifySyncUpdates = bool("notify_sync_updates")
    val notifyAuthAlerts = bool("notify_auth_alerts")
    val lastSeenAt = timestamp("last_seen_at")
    val revokedAt = timestamp("revoked_at").nullable()
    val createdAt = timestamp("created_at")

    override val primaryKey = PrimaryKey(id)
}

object UserRefreshTokensTable : Table("user_refresh_tokens") {
    val id = uuid("id")
    val userId = uuid("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val tokenHash = varchar("token_hash", 128).uniqueIndex()
    val expiresAt = timestamp("expires_at")
    val revokedAt = timestamp("revoked_at").nullable()
    val createdAt = timestamp("created_at")

    override val primaryKey = PrimaryKey(id)
}

