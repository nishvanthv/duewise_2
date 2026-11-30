package com.example.data.remote

import com.example.BuildConfig
import com.example.data.local.SessionManager
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit

object BackendClientFactory {

    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

    fun validateBaseUrl(
        rawUrl: String,
        allowLoopbackCleartext: Boolean = BuildConfig.DEBUG
    ): String {
        val normalized = rawUrl.trim().let { if (it.endsWith("/")) it else "$it/" }
        val parsed = normalized.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid DueWise backend base URL: $rawUrl")

        if (parsed.scheme.equals("https", ignoreCase = true)) {
            return normalized
        }

        val isLoopback = parsed.host.lowercase() in LOOPBACK_HOSTS
        if (allowLoopbackCleartext && isLoopback && parsed.scheme.equals("http", ignoreCase = true)) {
            return normalized
        }

        throw SecurityException(
            "DueWise requires HTTPS for backend communication (rejected URL: ${parsed.scheme}://${parsed.host})."
        )
    }

    fun create(
        sessionManager: SessionManager,
        baseUrl: String = BuildConfig.DUEWISE_API_BASE_URL,
        allowLoopbackCleartext: Boolean = BuildConfig.DEBUG,
        onSessionExpired: () -> Unit = {},
        onClientsCreated: ((List<OkHttpClient>) -> Unit)? = null
    ): DueWiseBackendApi {
        val validatedUrl = validateBaseUrl(baseUrl, allowLoopbackCleartext)
        val moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        // Bare OkHttp client solely for POST /auth/refresh (avoids recursive Authenticator calls)
        val refreshClientBuilder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)

        if (BuildConfig.DEBUG) {
            refreshClientBuilder.addInterceptor(createRedactedLogger())
        }

        val refreshClient = refreshClientBuilder.build()
        val refreshApi = Retrofit.Builder()
            .baseUrl(validatedUrl)
            .client(refreshClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(DueWiseBackendApi::class.java)

        val authenticator = TokenAuthenticator(
            sessionManager = sessionManager,
            refreshCall = { refreshToken ->
                val resp = refreshApi.refreshToken(RefreshTokenRequestDto(refreshToken))
                if (resp.isSuccessful) resp.body() else null
            },
            onSessionExpired = onSessionExpired
        )

        val mainClientBuilder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(AuthHeaderInterceptor(sessionManager))
            .addInterceptor(IdempotentGetRetryInterceptor())
            .authenticator(authenticator)

        if (BuildConfig.DEBUG) {
            mainClientBuilder.addInterceptor(createRedactedLogger())
        }

        val mainClient = mainClientBuilder.build()
        onClientsCreated?.invoke(listOf(mainClient, refreshClient))

        return Retrofit.Builder()
            .baseUrl(validatedUrl)
            .client(mainClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(DueWiseBackendApi::class.java)
    }

    private fun createRedactedLogger(): HttpLoggingInterceptor {
        return HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
            redactHeader("Authorization")
            redactHeader("Cookie")
        }
    }
}

private class AuthHeaderInterceptor(
    private val sessionManager: SessionManager
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val path = original.url.encodedPath
        val skipAuth = path.endsWith("/auth/login") ||
            path.endsWith("/auth/register") ||
            path.endsWith("/auth/refresh") ||
            path.endsWith("/health") ||
            path.endsWith("/health/ready")

        if (skipAuth || original.header("Authorization") != null) {
            return chain.proceed(original)
        }

        val token = runBlocking { sessionManager.currentSession()?.accessToken }
        val request = if (!token.isNullOrBlank()) {
            original.newBuilder()
                .header("Authorization", "Bearer $token")
                .build()
        } else {
            original
        }
        return chain.proceed(request)
    }
}

private class IdempotentGetRetryInterceptor(
    private val maxRetries: Int = 2
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!request.method.equals("GET", ignoreCase = true)) {
            return chain.proceed(request)
        }

        var attempt = 0
        var lastException: IOException? = null
        val backoffsMs = longArrayOf(200L, 500L)

        while (attempt <= maxRetries) {
            try {
                val response = chain.proceed(request)
                if (response.code !in setOf(502, 503, 504) || attempt == maxRetries) {
                    return response
                }
                response.close()
            } catch (io: IOException) {
                lastException = io
                if (attempt == maxRetries) throw io
            }

            val delayMs = backoffsMs.getOrElse(attempt) { 500L }
            runCatching { Thread.sleep(delayMs) }
            attempt++
        }

        throw lastException ?: IOException("Request failed after retries")
    }
}
