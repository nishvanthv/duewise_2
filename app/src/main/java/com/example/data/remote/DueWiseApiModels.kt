package com.example.data.remote

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class ApiErrorDto(
    val error: String = "unknown_error",
    val message: String = "Request failed.",
    val requestId: String? = null
)

@JsonClass(generateAdapter = true)
data class RegisterRequestDto(
    val email: String,
    val password: String,
    val displayName: String? = null,
    val timezone: String = "UTC",
    val defaultCurrency: String = "₹"
)

@JsonClass(generateAdapter = true)
data class LoginRequestDto(
    val email: String,
    val password: String
)

@JsonClass(generateAdapter = true)
data class GoogleSignInRequestDto(
    val idToken: String,
    val nonce: String? = null,
    val timezone: String = "UTC",
    val defaultCurrency: String = "₹"
)

@JsonClass(generateAdapter = true)
data class RefreshTokenRequestDto(
    val refreshToken: String
)

@JsonClass(generateAdapter = true)
data class LogoutRequestDto(
    val refreshToken: String? = null,
    val fcmToken: String? = null
)

@JsonClass(generateAdapter = true)
data class UserProfileDto(
    val id: String,
    val email: String,
    val displayName: String? = null,
    val timezone: String = "UTC",
    val defaultCurrency: String = "₹",
    val createdAt: String = ""
)

@JsonClass(generateAdapter = true)
data class AuthResponseDto(
    val accessToken: String,
    val refreshToken: String? = null,
    val tokenType: String = "Bearer",
    val expiresInSeconds: Long = 3600L,
    val user: UserProfileDto
)

@JsonClass(generateAdapter = true)
data class LogoutResponseDto(
    val loggedOut: Boolean
)

@JsonClass(generateAdapter = true)
data class DeleteAccountResponseDto(
    val deleted: Boolean,
    val revokedGmailAccounts: Int = 0
)

@JsonClass(generateAdapter = true)
data class GmailConnectResponseDto(
    val authorizationUrl: String,
    val state: String? = null,
    val expiresAt: String? = null,
    val expiresInSeconds: Long = 600L,
    val scopes: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GmailAccountDto(
    val id: String,
    val gmailEmail: String,
    val status: String,
    val tokenStatus: String = "ACTIVE",
    val allInboxScanEnabled: Boolean = true,
    val connectedAt: String? = null,
    val lastSyncStartedAt: String? = null,
    val lastSyncCompletedAt: String? = null,
    val lastHistoryId: Long? = null,
    val watchExpirationAt: String? = null,
    val lastErrorCode: String? = null,
    val lastErrorMessage: String? = null,
    val lastMessagesScanned: Int = 0,
    val lastItemsUpserted: Int = 0
)

@JsonClass(generateAdapter = true)
data class GmailAccountsListResponseDto(
    val accounts: List<GmailAccountDto> = emptyList(),
    val count: Int = 0
)

@JsonClass(generateAdapter = true)
data class UpdateGmailAccountRequestDto(
    val allInboxScanEnabled: Boolean
)

@JsonClass(generateAdapter = true)
data class DisconnectGmailAccountResponseDto(
    val accountId: String,
    val gmailEmail: String? = null,
    val status: String,
    @Json(name = "softDeletedDueItems") val dueItemsPurged: Int = 0,
    val googleTokenRevoked: Boolean = false
)

@JsonClass(generateAdapter = true)
data class GmailSyncTriggerRequestDto(
    val accountId: String? = null
)

@JsonClass(generateAdapter = true)
data class SyncResultDto(
    val jobId: String,
    val accountId: String,
    val gmailEmail: String? = null,
    val status: String,
    val messagesListed: Int = 0,
    val newMessagesInspected: Int = 0,
    val itemsUpserted: Int = 0,
    val lastHistoryId: Long? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null
)

@JsonClass(generateAdapter = true)
data class GmailSyncTriggerResponseDto(
    val mode: String,
    val jobs: List<SyncJobDto> = emptyList(),
    val results: List<SyncResultDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class SyncJobDto(
    val id: String,
    val gmailAccountId: String,
    @Json(name = "jobType") val triggerType: String = "MANUAL",
    val status: String,
    val attemptCount: Int = 1,
    val messagesListed: Int = 0,
    @Json(name = "messagesScanned") val messagesProcessed: Int = 0,
    val itemsUpserted: Int = 0,
    val errorCode: String? = null,
    @Json(name = "lastError") val errorMessage: String? = null,
    val startedAt: String? = null,
    val finishedAt: String? = null,
    val createdAt: String? = null
)

@JsonClass(generateAdapter = true)
data class GmailSyncStatusResponseDto(
    val accounts: List<GmailAccountDto> = emptyList(),
    val recentJobs: List<SyncJobDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class DueItemDto(
    val id: String,
    val gmailAccountId: String? = null,
    val title: String,
    val amount: Double,
    val currencySymbol: String = "₹",
    val category: String,
    val dueDateMs: Long? = null,
    val billingCycle: String = "ONE_TIME",
    val sourceType: String = "GMAIL",
    val sourceSender: String = "",
    val note: String = "",
    val isPaidOrCompleted: Boolean = false,
    val sourceFingerprint: String,
    val mergedCount: Int = 1,
    val sourceBadges: List<String> = emptyList(),
    val referenceKeys: List<String> = emptyList(),
    val createdAt: String = "",
    val updatedAt: String = "",
    val deletedAt: String? = null
)

@JsonClass(generateAdapter = true)
data class DueItemsListResponseDto(
    val items: List<DueItemDto> = emptyList(),
    val count: Int = 0,
    val serverTime: String = ""
)

@JsonClass(generateAdapter = true)
data class UpdateDueItemRequestDto(
    val title: String? = null,
    val amount: Double? = null,
    val currencySymbol: String? = null,
    val category: String? = null,
    val dueDateMs: Long? = null,
    val clearDueDate: Boolean = false,
    val billingCycle: String? = null,
    val note: String? = null,
    val isPaidOrCompleted: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class DeleteDueItemResponseDto(
    val id: String,
    val deleted: Boolean
)

@JsonClass(generateAdapter = true)
data class DeviceNotificationPreferencesDto(
    val notifyNewBills: Boolean = true,
    val notifyDueReminders: Boolean = true,
    val notifySyncUpdates: Boolean = false,
    val notifyAuthAlerts: Boolean = true
)

@JsonClass(generateAdapter = true)
data class RegisterDeviceRequestDto(
    val fcmToken: String,
    val platform: String = "ANDROID",
    val appVersion: String = "1.0",
    val preferences: DeviceNotificationPreferencesDto = DeviceNotificationPreferencesDto()
)

@JsonClass(generateAdapter = true)
data class UpdateDevicePreferencesRequestDto(
    val fcmToken: String? = null,
    val preferences: DeviceNotificationPreferencesDto
)

@JsonClass(generateAdapter = true)
data class DeviceRegistrationDto(
    val id: String,
    val platform: String,
    val appVersion: String,
    val preferences: DeviceNotificationPreferencesDto,
    val lastSeenAt: String
)

@JsonClass(generateAdapter = true)
data class UpdatePreferencesResponseDto(
    val updatedDevices: Int,
    val preferences: DeviceNotificationPreferencesDto
)

@JsonClass(generateAdapter = true)
data class DeleteDeviceResponseDto(
    val revoked: Boolean
)
