package com.duewise.backend

import com.duewise.backend.config.AppConfig
import com.duewise.backend.config.AppEnvironment
import com.duewise.backend.config.AuthConfig
import com.duewise.backend.config.CryptoConfig
import com.duewise.backend.config.DatabaseConfig
import com.duewise.backend.config.GmailSyncConfig
import com.duewise.backend.config.GmailWatchConfig
import com.duewise.backend.config.GoogleOAuthConfig
import com.duewise.backend.config.InternalAuthConfig
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

object TestSupport {
    private val rng = SecureRandom()

    fun randomJwtSecret(): String {
        val bytes = ByteArray(48)
        rng.nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun randomAesKeyBase64(): String {
        val bytes = ByteArray(32)
        rng.nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun createTestConfig(
        dbName: String = "test_${UUID.randomUUID().toString().replace("-", "")}",
        appRedirectUri: String? = "duewise://oauth/callback",
        gmailWatch: GmailWatchConfig = GmailWatchConfig(),
        internalAuth: InternalAuthConfig = InternalAuthConfig()
    ): AppConfig {
        return AppConfig(
            env = AppEnvironment.LOCAL,
            host = "127.0.0.1",
            port = 8080,
            database = DatabaseConfig(
                jdbcUrl = "jdbc:h2:mem:$dbName;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
                username = "sa",
                password = "",
                maxPoolSize = 4,
                minIdle = 1,
                runMigrations = true
            ),
            auth = AuthConfig(
                jwtSecret = randomJwtSecret(),
                jwtIssuer = "https://test.duewise.app",
                jwtAudience = "duewise-test-clients",
                accessTokenTtlSeconds = 3600L,
                bcryptWorkFactor = 10
            ),
            crypto = CryptoConfig(
                gcpProjectId = null,
                kmsLocation = "global",
                kmsKeyRing = null,
                kmsKeyId = null,
                localDevAesKeyBase64 = randomAesKeyBase64()
            ),
            googleOAuth = GoogleOAuthConfig(
                clientId = "test-google-client-id.apps.googleusercontent.com",
                clientSecret = "test-google-client-secret",
                redirectUri = "https://api.test.duewise.app/gmail/callback",
                appRedirectUri = appRedirectUri,
                stateTtlSeconds = 600L
            ),
            gmailSync = GmailSyncConfig(
                pageSize = 50,
                maxPagesPerQuery = 5,
                batchConcurrency = 4,
                minRequestIntervalMs = 0L
            ),
            gmailWatch = gmailWatch,
            internalAuth = internalAuth,
            logLevel = "INFO"
        )
    }
}
