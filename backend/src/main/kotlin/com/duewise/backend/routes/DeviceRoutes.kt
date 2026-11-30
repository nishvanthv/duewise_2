package com.duewise.backend.routes

import com.duewise.backend.db.AuditLogRepository
import com.duewise.backend.db.DeviceNotificationPreferences
import com.duewise.backend.db.DeviceRegistrationRecord
import com.duewise.backend.db.DeviceRepository
import com.duewise.backend.db.UserRepository
import com.duewise.backend.security.JwtService
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

@Serializable
data class DeviceNotificationPreferencesDto(
    val notifyNewBills: Boolean = true,
    val notifyDueReminders: Boolean = true,
    val notifySyncUpdates: Boolean = false,
    val notifyAuthAlerts: Boolean = true
)

@Serializable
data class RegisterDeviceRequest(
    val fcmToken: String,
    val platform: String = "ANDROID",
    val appVersion: String = "1.0",
    val preferences: DeviceNotificationPreferencesDto = DeviceNotificationPreferencesDto()
)

@Serializable
data class UpdateDevicePreferencesRequest(
    val fcmToken: String? = null,
    val preferences: DeviceNotificationPreferencesDto
)

@Serializable
data class DeviceRegistrationDto(
    val id: String,
    val platform: String,
    val appVersion: String,
    val preferences: DeviceNotificationPreferencesDto,
    val lastSeenAt: String
)

@Serializable
data class DeleteDeviceResponse(
    val revoked: Boolean
)

@Serializable
data class UpdatePreferencesResponse(
    val updatedDevices: Int,
    val preferences: DeviceNotificationPreferencesDto
)

fun Route.deviceRoutes(
    userRepository: UserRepository,
    deviceRepository: DeviceRepository,
    auditLogRepository: AuditLogRepository,
    jwtService: JwtService
) {
    route("/devices") {
        authenticate("auth-jwt") {
            post("/register") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@post
                val req = call.receive<RegisterDeviceRequest>()
                val token = req.fcmToken.trim()
                if (token.length < 16 || token.length > 512) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_fcm_token", "fcmToken must be between 16 and 512 characters.")
                    )
                    return@post
                }

                val saved = deviceRepository.upsertDevice(
                    userId = userId,
                    fcmToken = token,
                    platform = req.platform,
                    appVersion = req.appVersion,
                    preferences = DeviceNotificationPreferences(
                        notifyNewBills = req.preferences.notifyNewBills,
                        notifyDueReminders = req.preferences.notifyDueReminders,
                        notifySyncUpdates = req.preferences.notifySyncUpdates,
                        notifyAuthAlerts = req.preferences.notifyAuthAlerts
                    )
                )

                auditLogRepository.record(
                    userId = userId,
                    action = "DEVICE_REGISTERED",
                    actor = "USER",
                    ipAddress = call.clientIpAddress(),
                    metadataJson = AuditLogRepository.buildMetadata("platform" to saved.platform)
                )

                call.respond(HttpStatusCode.OK, saved.toDto())
            }

            patch("/preferences") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@patch
                val req = call.receive<UpdateDevicePreferencesRequest>()
                val prefs = DeviceNotificationPreferences(
                    notifyNewBills = req.preferences.notifyNewBills,
                    notifyDueReminders = req.preferences.notifyDueReminders,
                    notifySyncUpdates = req.preferences.notifySyncUpdates,
                    notifyAuthAlerts = req.preferences.notifyAuthAlerts
                )
                val count = deviceRepository.updatePreferences(
                    userId = userId,
                    preferences = prefs,
                    fcmToken = req.fcmToken
                )
                call.respond(
                    HttpStatusCode.OK,
                    UpdatePreferencesResponse(
                        updatedDevices = count,
                        preferences = req.preferences
                    )
                )
            }

            delete("/register") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@delete
                val fcmToken = call.request.queryParameters["fcmToken"]?.trim().orEmpty()
                if (fcmToken.isBlank()) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("missing_fcm_token", "fcmToken query parameter is required.")
                    )
                    return@delete
                }
                val revoked = deviceRepository.revokeDeviceToken(userId, fcmToken)
                call.respond(HttpStatusCode.OK, DeleteDeviceResponse(revoked = revoked))
            }
        }
    }
}

private fun DeviceRegistrationRecord.toDto(): DeviceRegistrationDto {
    return DeviceRegistrationDto(
        id = id.toString(),
        platform = platform,
        appVersion = appVersion,
        preferences = DeviceNotificationPreferencesDto(
            notifyNewBills = preferences.notifyNewBills,
            notifyDueReminders = preferences.notifyDueReminders,
            notifySyncUpdates = preferences.notifySyncUpdates,
            notifyAuthAlerts = preferences.notifyAuthAlerts
        ),
        lastSeenAt = lastSeenAt.toString()
    )
}
