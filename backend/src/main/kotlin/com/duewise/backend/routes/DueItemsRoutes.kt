package com.duewise.backend.routes

import com.duewise.backend.db.AuditLogRepository
import com.duewise.backend.db.DueItemCloudRepository
import com.duewise.backend.db.DueItemPatch
import com.duewise.backend.db.DueItemRecord
import com.duewise.backend.db.UserRepository
import com.duewise.backend.security.JwtService
import com.duewise.engine.models.BillingCycle
import com.duewise.engine.models.DueCategory
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class DueItemDto(
    val id: String,
    val gmailAccountId: String? = null,
    val title: String,
    val amount: Double,
    val currencySymbol: String,
    val category: String,
    val dueDateMs: Long? = null,
    val billingCycle: String,
    val sourceType: String,
    val sourceSender: String,
    val note: String,
    val isPaidOrCompleted: Boolean,
    val sourceFingerprint: String,
    val mergedCount: Int,
    val sourceBadges: List<String>,
    val referenceKeys: List<String>,
    val createdAt: String,
    val updatedAt: String,
    val deletedAt: String? = null
)

@Serializable
data class DueItemsListResponse(
    val items: List<DueItemDto>,
    val count: Int,
    val serverTime: String = ""
)

@Serializable
data class UpdateDueItemRequest(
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

@Serializable
data class DeleteDueItemResponse(
    val id: String,
    val deleted: Boolean
)

fun Route.dueItemsRoutes(
    userRepository: UserRepository,
    dueItemRepository: DueItemCloudRepository,
    auditLogRepository: AuditLogRepository,
    jwtService: JwtService
) {
    route("/due-items") {
        authenticate("auth-jwt") {
            get {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@get

                val categoryParam = call.request.queryParameters["category"]?.trim()
                val category = if (!categoryParam.isNullOrBlank()) {
                    runCatching { DueCategory.valueOf(categoryParam.uppercase()) }.getOrNull()
                        ?: run {
                            call.respond(
                                HttpStatusCode.BadRequest,
                                ApiErrorResponse("invalid_category", "Supported categories: SUBSCRIPTION, COD, BILL.")
                            )
                            return@get
                        }
                } else {
                    null
                }

                val isPaidParam = call.request.queryParameters["isPaid"]?.trim()
                val isPaid = if (!isPaidParam.isNullOrBlank()) {
                    isPaidParam.toBooleanStrictOrNull() ?: run {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ApiErrorResponse("invalid_is_paid", "isPaid must be 'true' or 'false'.")
                        )
                        return@get
                    }
                } else {
                    null
                }

                val accountParam = call.request.queryParameters["gmailAccountId"]?.trim()
                val gmailAccountId = if (!accountParam.isNullOrBlank()) {
                    runCatching { UUID.fromString(accountParam) }.getOrNull() ?: run {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ApiErrorResponse("invalid_account_id", "gmailAccountId must be a valid UUID.")
                        )
                        return@get
                    }
                } else {
                    null
                }

                val updatedAfterParam = call.request.queryParameters["updatedAfter"]?.trim()
                val updatedAfter = if (!updatedAfterParam.isNullOrBlank()) {
                    runCatching { java.time.Instant.parse(updatedAfterParam) }.getOrNull() ?: run {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ApiErrorResponse("invalid_updated_after", "updatedAfter must be an ISO-8601 timestamp.")
                        )
                        return@get
                    }
                } else {
                    null
                }

                val includeDeleted = call.request.queryParameters["includeDeleted"]
                    ?.trim()
                    ?.toBooleanStrictOrNull() ?: (updatedAfter != null)

                val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 100
                val offset = call.request.queryParameters["offset"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

                val serverTime = java.time.Instant.now().toString()
                val items = dueItemRepository.listForUser(
                    userId = userId,
                    category = category,
                    isPaid = isPaid,
                    gmailAccountId = gmailAccountId,
                    updatedAfter = updatedAfter,
                    includeDeleted = includeDeleted,
                    limit = limit,
                    offset = offset
                )
                call.respond(
                    HttpStatusCode.OK,
                    DueItemsListResponse(
                        items = items.map { it.toDto() },
                        count = items.size,
                        serverTime = serverTime
                    )
                )
            }

            get("/{id}") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@get
                val itemId = call.parsePathUuid("id")
                if (itemId == null) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_item_id", "Item id must be a valid UUID.")
                    )
                    return@get
                }

                val item = dueItemRepository.getByIdForUser(userId, itemId)
                if (item == null) {
                    call.respond(
                        HttpStatusCode.NotFound,
                        ApiErrorResponse("due_item_not_found", "Due item not found.")
                    )
                    return@get
                }

                call.respond(HttpStatusCode.OK, item.toDto())
            }

            patch("/{id}") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@patch
                val itemId = call.parsePathUuid("id")
                if (itemId == null) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_item_id", "Item id must be a valid UUID.")
                    )
                    return@patch
                }

                val req = call.receive<UpdateDueItemRequest>()
                if (req.title != null && req.title.isBlank()) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_title", "title must not be blank.")
                    )
                    return@patch
                }
                if (req.amount != null && (req.amount <= 0.0 || req.amount > 5_000_000.0)) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_amount", "amount must be between 0 and 5,000,000.")
                    )
                    return@patch
                }

                val category = req.category?.let { raw ->
                    runCatching { DueCategory.valueOf(raw.trim().uppercase()) }.getOrNull() ?: run {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ApiErrorResponse("invalid_category", "Supported categories: SUBSCRIPTION, COD, BILL.")
                        )
                        return@patch
                    }
                }

                val billingCycle = req.billingCycle?.let { raw ->
                    runCatching { BillingCycle.valueOf(raw.trim().uppercase()) }.getOrNull() ?: run {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ApiErrorResponse("invalid_billing_cycle", "Supported billing cycles: ONE_TIME, WEEKLY, MONTHLY, YEARLY.")
                        )
                        return@patch
                    }
                }

                val updated = dueItemRepository.updateForUser(
                    userId = userId,
                    itemId = itemId,
                    patch = DueItemPatch(
                        title = req.title,
                        amount = req.amount,
                        currencySymbol = req.currencySymbol,
                        category = category,
                        dueDateMs = req.dueDateMs,
                        clearDueDate = req.clearDueDate,
                        billingCycle = billingCycle,
                        note = req.note,
                        isPaidOrCompleted = req.isPaidOrCompleted
                    )
                )
                if (updated == null) {
                    call.respond(
                        HttpStatusCode.NotFound,
                        ApiErrorResponse("due_item_not_found", "Due item not found.")
                    )
                    return@patch
                }

                auditLogRepository.record(
                    userId = userId,
                    gmailAccountId = updated.gmailAccountId,
                    action = "DUE_ITEM_UPDATED",
                    actor = "USER",
                    ipAddress = call.clientIpAddress(),
                    metadataJson = AuditLogRepository.buildMetadata(
                        "dueItemId" to itemId.toString(),
                        "isPaid" to updated.isPaidOrCompleted
                    )
                )

                call.respond(HttpStatusCode.OK, updated.toDto())
            }

            delete("/{id}") {
                val userId = call.requireAuthenticatedUserId(jwtService, userRepository) ?: return@delete
                val itemId = call.parsePathUuid("id")
                if (itemId == null) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        ApiErrorResponse("invalid_item_id", "Item id must be a valid UUID.")
                    )
                    return@delete
                }

                val deleted = dueItemRepository.softDeleteForUser(userId, itemId)
                if (!deleted) {
                    call.respond(
                        HttpStatusCode.NotFound,
                        ApiErrorResponse("due_item_not_found", "Due item not found.")
                    )
                    return@delete
                }

                auditLogRepository.record(
                    userId = userId,
                    action = "DUE_ITEM_DELETED",
                    actor = "USER",
                    ipAddress = call.clientIpAddress(),
                    metadataJson = AuditLogRepository.buildMetadata("dueItemId" to itemId.toString())
                )

                call.respond(
                    HttpStatusCode.OK,
                    DeleteDueItemResponse(id = itemId.toString(), deleted = true)
                )
            }
        }
    }
}

private fun DueItemRecord.toDto(): DueItemDto {
    return DueItemDto(
        id = id.toString(),
        gmailAccountId = gmailAccountId?.toString(),
        title = title,
        amount = amount,
        currencySymbol = currencySymbol,
        category = category.name,
        dueDateMs = dueDateMs,
        billingCycle = billingCycle.name,
        sourceType = sourceType.name,
        sourceSender = sourceSender,
        note = note,
        isPaidOrCompleted = isPaidOrCompleted,
        sourceFingerprint = sourceFingerprint,
        mergedCount = mergedCount,
        sourceBadges = sourceBadges.sorted(),
        referenceKeys = referenceKeys.sorted(),
        createdAt = createdAt.toString(),
        updatedAt = updatedAt.toString(),
        deletedAt = deletedAt?.toString()
    )
}
