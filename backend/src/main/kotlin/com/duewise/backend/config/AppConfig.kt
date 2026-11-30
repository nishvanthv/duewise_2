package com.duewise.backend.config

enum class AppEnvironment {
    LOCAL,
    STAGING,
    PRODUCTION;

    companion object {
        fun parse(raw: String?): AppEnvironment {
            return when (raw?.trim()?.lowercase()) {
                "prod", "production" -> PRODUCTION
                "staging", "stage" -> STAGING
                "local", "dev", "development", null, "" -> LOCAL
                else -> throw IllegalArgumentException("Unsupported APP_ENV value: '$raw'")
            }
        }
    }
}

data class DatabaseConfig(
    val jdbcUrl: String,
    val username: String,
    val password: String,
    val maxPoolSize: Int = 10,
    val minIdle: Int = 2,
    val connectionTimeoutMs: Long = 10_000L,
    val runMigrations: Boolean = true
)

data class AuthConfig(
    val jwtSecret: String,
    val jwtIssuer: String,
    val jwtAudience: String,
    val accessTokenTtlSeconds: Long,
    val bcryptWorkFactor: Int,
    val refreshTokenTtlSeconds: Long = 2_592_000L,
    val authRateLimitPerMinute: Int = 30,
    val maxRequestBodyBytes: Long = 262_144L
)

data class CryptoConfig(
    val gcpProjectId: String?,
    val kmsLocation: String,
    val kmsKeyRing: String?,
    val kmsKeyId: String?,
    val localDevAesKeyBase64: String?
)

data class GoogleOAuthConfig(
    val clientId: String?,
    val clientSecret: String?,
    val redirectUri: String,
    val appRedirectUri: String?,
    val stateTtlSeconds: Long = 600L
) {
    val isConfigured: Boolean
        get() = !clientId.isNullOrBlank() && !clientSecret.isNullOrBlank()
}

data class GmailSyncConfig(
    val pageSize: Int = 100,
    val maxPagesPerQuery: Int = 5,
    val batchConcurrency: Int = 4,
    val minRequestIntervalMs: Long = 50L,
    val historyPageSize: Int = 100,
    val historyMaxPages: Int = 20,
    val retryBaseSeconds: Long = 30L,
    val retryMaxSeconds: Long = 900L
)

data class GmailWatchConfig(
    val pubsubTopicName: String? = null,
    val renewBeforeHours: Long = 48L,
    val autoRegisterOnSync: Boolean = true,
    val backgroundRenewalIntervalMinutes: Long = 0L
) {
    val isConfigured: Boolean
        get() = !pubsubTopicName.isNullOrBlank()
}

data class InternalAuthConfig(
    val expectedAudience: String? = null,
    val allowedServiceAccounts: Set<String> = emptySet(),
    val pubsubVerificationToken: String? = null,
    val oidcJwksUrl: String = "https://www.googleapis.com/oauth2/v3/certs",
    val allowLocalUnverifiedInternalCalls: Boolean = false
)

data class FcmConfig(
    val projectId: String? = null,
    val accessTokenOverride: String? = null,
    val endpointOverride: String? = null
) {
    val isConfigured: Boolean
        get() = !projectId.isNullOrBlank()
}

data class AppConfig(
    val env: AppEnvironment,
    val host: String,
    val port: Int,
    val database: DatabaseConfig,
    val auth: AuthConfig,
    val crypto: CryptoConfig,
    val googleOAuth: GoogleOAuthConfig,
    val gmailSync: GmailSyncConfig,
    val gmailWatch: GmailWatchConfig,
    val internalAuth: InternalAuthConfig,
    val logLevel: String,
    val fcm: FcmConfig = FcmConfig()
)

private val pubsubTopicRegex = Regex("""^projects/[A-Za-z0-9-]+/topics/[A-Za-z0-9\-_.~+%]+$""")

object AppConfigLoader {

    fun load(
        envMap: Map<String, String> = System.getenv(),
        secretProviderOverride: SecretProvider? = null
    ): AppConfig {
        val envSecret = EnvSecretProvider(envMap)
        val appEnv = AppEnvironment.parse(envSecret.getSecret("APP_ENV"))
        val gcpSecretProject = envSecret.getSecret("GCP_SECRET_PROJECT_ID")

        val secretProvider = secretProviderOverride ?: if (gcpSecretProject != null) {
            GcpSecretManagerProvider(gcpSecretProject, envSecret)
        } else {
            envSecret
        }

        val host = envSecret.getSecret("SERVER_HOST") ?: "0.0.0.0"
        val port = (envSecret.getSecret("PORT") ?: "8080").toIntOrNull()
            ?.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("PORT must be a valid TCP port between 1 and 65535")

        val jdbcUrl = resolveDatabaseJdbcUrl(appEnv, secretProvider)
        val dbUser = secretProvider.getSecret("DATABASE_USER")
            ?: throw IllegalStateException("Missing required configuration: DATABASE_USER")
        val dbPassword = secretProvider.getSecret("DATABASE_PASSWORD")
            ?: throw IllegalStateException("Missing required configuration: DATABASE_PASSWORD")

        val maxPoolSize = (envSecret.getSecret("DATABASE_POOL_MAX") ?: "10").toIntOrNull()
            ?.coerceIn(2, 50) ?: 10
        val runMigrations = (envSecret.getSecret("RUN_DB_MIGRATIONS") ?: "true").toBooleanStrictOrNull() ?: true

        val jwtSecret = secretProvider.getSecret("JWT_SECRET")
            ?: throw IllegalStateException("Missing required configuration: JWT_SECRET")
        if (jwtSecret.toByteArray(Charsets.UTF_8).size < 32) {
            throw IllegalStateException("JWT_SECRET must be at least 32 bytes for HMAC-SHA256 security")
        }

        val jwtIssuer = envSecret.getSecret("JWT_ISSUER") ?: "https://api.duewise.app"
        val jwtAudience = envSecret.getSecret("JWT_AUDIENCE") ?: "duewise-clients"
        val accessTtl = (envSecret.getSecret("JWT_ACCESS_TTL_SECONDS") ?: "3600").toLongOrNull()
            ?.takeIf { it >= 60L }
            ?: throw IllegalArgumentException("JWT_ACCESS_TTL_SECONDS must be >= 60")
        val bcryptCost = (envSecret.getSecret("BCRYPT_WORK_FACTOR") ?: "12").toIntOrNull()
            ?.coerceIn(10, 15) ?: 12
        val authRateLimitPerMinute = (envSecret.getSecret("AUTH_RATE_LIMIT_PER_MINUTE") ?: "30").toIntOrNull()
            ?.coerceIn(0, 600) ?: 30
        val maxRequestBodyBytes = (envSecret.getSecret("MAX_REQUEST_BODY_BYTES") ?: "262144").toLongOrNull()
            ?.coerceIn(8_192L, 2_097_152L) ?: 262_144L

        val gcpProjectId = envSecret.getSecret("GCP_PROJECT_ID") ?: gcpSecretProject
        val kmsLocation = envSecret.getSecret("GCP_KMS_LOCATION") ?: "global"
        val kmsKeyRing = envSecret.getSecret("GCP_KMS_KEY_RING")
        val kmsKeyId = envSecret.getSecret("GCP_KMS_KEY_ID")
        val localAesKey = secretProvider.getSecret("LOCAL_DEV_AES_KEY_BASE64")

        if (appEnv != AppEnvironment.LOCAL) {
            require(!gcpProjectId.isNullOrBlank()) { "GCP_PROJECT_ID is required in ${appEnv.name} mode" }
            require(!kmsKeyRing.isNullOrBlank()) { "GCP_KMS_KEY_RING is required in ${appEnv.name} mode" }
            require(!kmsKeyId.isNullOrBlank()) { "GCP_KMS_KEY_ID is required in ${appEnv.name} mode" }
            require(localAesKey == null) { "LOCAL_DEV_AES_KEY_BASE64 must not be set in ${appEnv.name} mode" }
        }

        val oauthClientId = secretProvider.getSecret("GOOGLE_OAUTH_CLIENT_ID")
        val oauthClientSecret = secretProvider.getSecret("GOOGLE_OAUTH_CLIENT_SECRET")
        val oauthRedirectUri = envSecret.getSecret("GOOGLE_OAUTH_REDIRECT_URI")
            ?: "http://localhost:$port/gmail/callback"
        val appOAuthRedirectUri = envSecret.getSecret("APP_OAUTH_REDIRECT_URI")
        val oauthStateTtl = (envSecret.getSecret("OAUTH_STATE_TTL_SECONDS") ?: "600").toLongOrNull()
            ?.takeIf { it >= 60L }
            ?: throw IllegalArgumentException("OAUTH_STATE_TTL_SECONDS must be >= 60")

        if (appEnv != AppEnvironment.LOCAL) {
            require(!oauthClientId.isNullOrBlank()) { "GOOGLE_OAUTH_CLIENT_ID is required in ${appEnv.name} mode" }
            require(!oauthClientSecret.isNullOrBlank()) { "GOOGLE_OAUTH_CLIENT_SECRET is required in ${appEnv.name} mode" }
            require(oauthRedirectUri.startsWith("https://")) {
                "GOOGLE_OAUTH_REDIRECT_URI must use https:// in ${appEnv.name} mode"
            }
        }

        val syncPageSize = (envSecret.getSecret("SYNC_PAGE_SIZE") ?: "100").toIntOrNull()
            ?.coerceIn(10, 500) ?: 100
        val syncMaxPages = (envSecret.getSecret("SYNC_MAX_PAGES_PER_QUERY") ?: "5").toIntOrNull()
            ?.coerceIn(1, 25) ?: 5
        val syncConcurrency = (envSecret.getSecret("SYNC_BATCH_CONCURRENCY") ?: "4").toIntOrNull()
            ?.coerceIn(1, 10) ?: 4
        val syncIntervalMs = (envSecret.getSecret("SYNC_MIN_REQUEST_INTERVAL_MS") ?: "50").toLongOrNull()
            ?.coerceIn(0L, 2_000L) ?: 50L
        val historyPageSize = (envSecret.getSecret("HISTORY_PAGE_SIZE") ?: "100").toIntOrNull()
            ?.coerceIn(10, 500) ?: 100
        val historyMaxPages = (envSecret.getSecret("HISTORY_MAX_PAGES") ?: "20").toIntOrNull()
            ?.coerceIn(1, 100) ?: 20
        val retryBaseSeconds = (envSecret.getSecret("SYNC_RETRY_BASE_SECONDS") ?: "30").toLongOrNull()
            ?.coerceIn(5L, 300L) ?: 30L
        val retryMaxSeconds = (envSecret.getSecret("SYNC_RETRY_MAX_SECONDS") ?: "900").toLongOrNull()
            ?.coerceIn(30L, 3_600L) ?: 900L

        val pubsubTopicName = envSecret.getSecret("PUBSUB_TOPIC_NAME")
        if (!pubsubTopicName.isNullOrBlank()) {
            require(pubsubTopicRegex.matches(pubsubTopicName)) {
                "PUBSUB_TOPIC_NAME must match projects/<project-id>/topics/<topic-name>"
            }
        }
        val renewBeforeHours = (envSecret.getSecret("WATCH_RENEW_BEFORE_HOURS") ?: "48").toLongOrNull()
            ?.coerceIn(1L, 144L) ?: 48L
        val autoRegisterOnSync = (envSecret.getSecret("WATCH_AUTO_REGISTER_ON_SYNC") ?: "true")
            .toBooleanStrictOrNull() ?: true
        val bgRenewalMinutes = (envSecret.getSecret("WATCH_BACKGROUND_RENEWAL_INTERVAL_MINUTES") ?: "0").toLongOrNull()
            ?.coerceIn(0L, 1440L) ?: 0L

        val internalAudience = envSecret.getSecret("INTERNAL_AUTH_AUDIENCE")
        val allowedServiceAccounts = envSecret.getSecret("INTERNAL_ALLOWED_SERVICE_ACCOUNTS")
            ?.split(",")
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()
        val pubsubVerificationToken = secretProvider.getSecret("PUBSUB_VERIFICATION_TOKEN")
        val oidcJwksUrl = envSecret.getSecret("INTERNAL_OIDC_JWKS_URL")
            ?: "https://www.googleapis.com/oauth2/v3/certs"
        val allowLocalUnverified = (envSecret.getSecret("ALLOW_LOCAL_UNVERIFIED_INTERNAL_CALLS") ?: "false")
            .toBooleanStrictOrNull() ?: false

        if (appEnv != AppEnvironment.LOCAL) {
            require(!allowLocalUnverified) {
                "ALLOW_LOCAL_UNVERIFIED_INTERNAL_CALLS must be false in ${appEnv.name} mode"
            }
            require(!pubsubTopicName.isNullOrBlank()) {
                "PUBSUB_TOPIC_NAME is required in ${appEnv.name} mode"
            }
            require(!internalAudience.isNullOrBlank() && internalAudience.startsWith("https://")) {
                "INTERNAL_AUTH_AUDIENCE (https://...) is required in ${appEnv.name} mode"
            }
            require(allowedServiceAccounts.isNotEmpty()) {
                "INTERNAL_ALLOWED_SERVICE_ACCOUNTS is required in ${appEnv.name} mode"
            }
        }

        val fcmProjectId = envSecret.getSecret("FCM_PROJECT_ID") ?: gcpProjectId
        val fcmAccessToken = secretProvider.getSecret("FCM_ACCESS_TOKEN")

        return AppConfig(
            env = appEnv,
            host = host,
            port = port,
            database = DatabaseConfig(
                jdbcUrl = jdbcUrl,
                username = dbUser,
                password = dbPassword,
                maxPoolSize = maxPoolSize,
                minIdle = minOf(2, maxPoolSize),
                runMigrations = runMigrations
            ),
            auth = AuthConfig(
                jwtSecret = jwtSecret,
                jwtIssuer = jwtIssuer,
                jwtAudience = jwtAudience,
                accessTokenTtlSeconds = accessTtl,
                bcryptWorkFactor = bcryptCost,
                authRateLimitPerMinute = authRateLimitPerMinute,
                maxRequestBodyBytes = maxRequestBodyBytes
            ),
            crypto = CryptoConfig(
                gcpProjectId = gcpProjectId,
                kmsLocation = kmsLocation,
                kmsKeyRing = kmsKeyRing,
                kmsKeyId = kmsKeyId,
                localDevAesKeyBase64 = localAesKey
            ),
            googleOAuth = GoogleOAuthConfig(
                clientId = oauthClientId,
                clientSecret = oauthClientSecret,
                redirectUri = oauthRedirectUri,
                appRedirectUri = appOAuthRedirectUri,
                stateTtlSeconds = oauthStateTtl
            ),
            gmailSync = GmailSyncConfig(
                pageSize = syncPageSize,
                maxPagesPerQuery = syncMaxPages,
                batchConcurrency = syncConcurrency,
                minRequestIntervalMs = syncIntervalMs,
                historyPageSize = historyPageSize,
                historyMaxPages = historyMaxPages,
                retryBaseSeconds = retryBaseSeconds,
                retryMaxSeconds = retryMaxSeconds
            ),
            gmailWatch = GmailWatchConfig(
                pubsubTopicName = pubsubTopicName,
                renewBeforeHours = renewBeforeHours,
                autoRegisterOnSync = autoRegisterOnSync,
                backgroundRenewalIntervalMinutes = bgRenewalMinutes
            ),
            internalAuth = InternalAuthConfig(
                expectedAudience = internalAudience,
                allowedServiceAccounts = allowedServiceAccounts,
                pubsubVerificationToken = pubsubVerificationToken,
                oidcJwksUrl = oidcJwksUrl,
                allowLocalUnverifiedInternalCalls = allowLocalUnverified
            ),
            logLevel = envSecret.getSecret("LOG_LEVEL") ?: "INFO",
            fcm = FcmConfig(
                projectId = fcmProjectId,
                accessTokenOverride = fcmAccessToken
            )
        )
    }

    private fun resolveDatabaseJdbcUrl(appEnv: AppEnvironment, secrets: SecretProvider): String {
        val explicitUrl = secrets.getSecret("DATABASE_URL")
        if (!explicitUrl.isNullOrBlank()) return explicitUrl

        val host = secrets.getSecret("DATABASE_HOST")
        val dbName = secrets.getSecret("DATABASE_NAME") ?: "duewise"
        val dbPort = secrets.getSecret("DATABASE_PORT") ?: "5432"
        val cloudSqlConnectionName = secrets.getSecret("CLOUD_SQL_CONNECTION_NAME")

        return when {
            !cloudSqlConnectionName.isNullOrBlank() ->
                "jdbc:postgresql:///$dbName?cloudSqlInstance=$cloudSqlConnectionName&socketFactory=com.google.cloud.sql.postgres.SocketFactory"
            !host.isNullOrBlank() -> {
                val sslMode = if (appEnv == AppEnvironment.LOCAL) "prefer" else "require"
                "jdbc:postgresql://$host:$dbPort/$dbName?sslmode=$sslMode"
            }
            else -> throw IllegalStateException(
                "Missing database configuration: set DATABASE_URL, DATABASE_HOST, or CLOUD_SQL_CONNECTION_NAME"
            )
        }
    }
}
