package com.example.data.remote

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

interface DueWiseBackendApi {

    @POST("auth/register")
    suspend fun register(@Body request: RegisterRequestDto): Response<AuthResponseDto>

    @POST("auth/login")
    suspend fun login(@Body request: LoginRequestDto): Response<AuthResponseDto>

    @POST("auth/google")
    suspend fun googleSignIn(@Body request: GoogleSignInRequestDto): Response<AuthResponseDto>

    @POST("auth/refresh")
    suspend fun refreshToken(@Body request: RefreshTokenRequestDto): Response<AuthResponseDto>

    @GET("auth/me")
    suspend fun getProfile(): Response<UserProfileDto>

    @POST("auth/logout")
    suspend fun logout(@Body request: LogoutRequestDto): Response<LogoutResponseDto>

    @DELETE("auth/me")
    suspend fun deleteAccount(): Response<DeleteAccountResponseDto>

    @GET("gmail/connect")
    suspend fun getGmailConnectUrl(
        @Query("redirectAfter") redirectAfter: String = "duewise://oauth/callback"
    ): Response<GmailConnectResponseDto>

    @GET("gmail/accounts")
    suspend fun listGmailAccounts(): Response<GmailAccountsListResponseDto>

    @PATCH("gmail/accounts/{accountId}")
    suspend fun updateGmailAccount(
        @Path("accountId") accountId: String,
        @Body request: UpdateGmailAccountRequestDto
    ): Response<GmailAccountDto>

    @DELETE("gmail/accounts/{accountId}")
    suspend fun disconnectGmailAccount(
        @Path("accountId") accountId: String,
        @Query("purgeItems") purgeItems: Boolean = false
    ): Response<DisconnectGmailAccountResponseDto>

    @POST("gmail/sync")
    suspend fun triggerGmailSync(
        @Query("wait") wait: Boolean = false,
        @Body request: GmailSyncTriggerRequestDto = GmailSyncTriggerRequestDto()
    ): Response<GmailSyncTriggerResponseDto>

    @GET("gmail/sync/status")
    suspend fun getGmailSyncStatus(): Response<GmailSyncStatusResponseDto>

    @GET("due-items")
    suspend fun listDueItems(
        @Query("updatedAfter") updatedAfter: String? = null,
        @Query("includeDeleted") includeDeleted: Boolean? = null,
        @Query("limit") limit: Int = 200,
        @Query("offset") offset: Long = 0L
    ): Response<DueItemsListResponseDto>

    @PATCH("due-items/{id}")
    suspend fun updateDueItem(
        @Path("id") itemId: String,
        @Body request: UpdateDueItemRequestDto
    ): Response<DueItemDto>

    @DELETE("due-items/{id}")
    suspend fun deleteDueItem(
        @Path("id") itemId: String
    ): Response<DeleteDueItemResponseDto>

    @POST("devices/register")
    suspend fun registerDevice(
        @Body request: RegisterDeviceRequestDto
    ): Response<DeviceRegistrationDto>

    @PATCH("devices/preferences")
    suspend fun updateDevicePreferences(
        @Body request: UpdateDevicePreferencesRequestDto
    ): Response<UpdatePreferencesResponseDto>

    @DELETE("devices/register")
    suspend fun revokeDevice(
        @Query("fcmToken") fcmToken: String
    ): Response<DeleteDeviceResponseDto>
}
