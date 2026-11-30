package com.example.data.remote

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import retrofit2.Response
import java.io.IOException

sealed class ApiResult<out T> {
    data class Success<T>(val data: T) : ApiResult<T>()
    data class Failure(val error: BackendApiException) : ApiResult<Nothing>()
}

class BackendApiException(
    val httpStatus: Int?,
    val errorCode: String,
    override val message: String,
    val requestId: String? = null,
    val isNetworkError: Boolean = false,
    val isAuthExpired: Boolean = false
) : Exception(message)

object BackendErrorParser {
    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val errorAdapter = moshi.adapter(ApiErrorDto::class.java)

    fun parse(response: Response<*>): BackendApiException {
        val code = response.code()
        val raw = runCatching { response.errorBody()?.string() }.getOrNull()
        val parsed = raw?.takeIf { it.isNotBlank() }?.let { json ->
            runCatching { errorAdapter.fromJson(json) }.getOrNull()
        }
        val errorCode = parsed?.error ?: "http_$code"
        val userMessage = parsed?.message?.takeIf { it.isNotBlank() } ?: defaultMessageForStatus(code)
        return BackendApiException(
            httpStatus = code,
            errorCode = errorCode,
            message = userMessage,
            requestId = parsed?.requestId,
            isNetworkError = false,
            isAuthExpired = code == 401
        )
    }

    private fun defaultMessageForStatus(code: Int): String {
        return when (code) {
            400 -> "Please check the entered details and try again."
            401 -> "Your DueWise session expired. Please sign in again."
            403 -> "You don't have permission for this action."
            404 -> "The requested item was not found on DueWise Cloud."
            409 -> "An account with this email already exists."
            429 -> "Too many sync requests. Please wait a moment and try again."
            in 500..599 -> "DueWise Cloud is temporarily unavailable. Using cached data."
            else -> "Request failed (HTTP $code)."
        }
    }
}

suspend fun <T> safeApiCall(block: suspend () -> Response<T>): ApiResult<T> {
    return try {
        val response = block()
        val body = response.body()
        if (response.isSuccessful && body != null) {
            ApiResult.Success(body)
        } else {
            ApiResult.Failure(BackendErrorParser.parse(response))
        }
    } catch (io: IOException) {
        ApiResult.Failure(
            BackendApiException(
                httpStatus = null,
                errorCode = "network_error",
                message = "Unable to reach DueWise Cloud. Check your connection.",
                isNetworkError = true
            )
        )
    } catch (ex: Exception) {
        ApiResult.Failure(
            BackendApiException(
                httpStatus = null,
                errorCode = "client_error",
                message = ex.localizedMessage ?: "Unexpected error communicating with DueWise Cloud."
            )
        )
    }
}
