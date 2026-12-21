package com.duewise.backend

import com.duewise.backend.config.AppConfig
import com.duewise.backend.config.AppConfigLoader
import com.duewise.backend.db.AuditLogRepository
import com.duewise.backend.db.DatabaseFactory
import com.duewise.backend.db.DeviceRepository
import com.duewise.backend.db.DueItemCloudRepository
import com.duewise.backend.db.GmailAccountRepository
import com.duewise.backend.db.MonitoringRepository
import com.duewise.backend.db.NotificationEventRepository
import com.duewise.backend.db.OAuthStateRepository
import com.duewise.backend.db.RefreshTokenRepository
import com.duewise.backend.db.SyncJobRepository
import com.duewise.backend.db.UserRepository
import com.duewise.backend.gmail.GmailAccessTokenProvider
import com.duewise.backend.gmail.GmailApiClient
import com.duewise.backend.gmail.GmailHistorySyncService
import com.duewise.backend.gmail.GmailInitialSyncService
import com.duewise.backend.gmail.GmailRateLimiter
import com.duewise.backend.gmail.SyncLockRegistry
import com.duewise.backend.gmail.GmailWatchService
import com.duewise.backend.gmail.GoogleOAuthClient
import com.duewise.backend.gmail.GoogleOAuthEndpoints
import com.duewise.backend.gmail.SyncCoordinatorService
import com.duewise.backend.monitoring.SyncMetricsRegistry
import com.duewise.backend.notifications.FcmPushService
import com.duewise.backend.routes.ApiErrorResponse
import com.duewise.backend.routes.authRoutes
import com.duewise.backend.routes.deviceRoutes
import com.duewise.backend.routes.dueItemsRoutes
import com.duewise.backend.routes.gmailOAuthRoutes
import com.duewise.backend.routes.gmailSyncRoutes
import com.duewise.backend.routes.healthRoutes
import com.duewise.backend.routes.internalGmailRoutes
import com.duewise.backend.security.EnvelopeEncryptor
import com.duewise.backend.security.EnvelopeEncryptorFactory
import com.duewise.backend.security.GoogleIdTokenVerifier
import com.duewise.backend.security.GoogleOidcVerifier
import com.duewise.backend.security.JwtService
import com.duewise.backend.security.PasswordHasher
import com.duewise.backend.security.SlidingWindowRateLimiter
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import java.io.ByteArrayOutputStream
import java.util.UUID

class PayloadTooLargeException(val maxBytes: Long) : RuntimeException("Request body exceeds maximum allowed size of $maxBytes bytes.")

data class BackendServices(
    val config: AppConfig,
    val databaseFactory: DatabaseFactory,
    val userRepository: UserRepository,
    val oauthStateRepository: OAuthStateRepository,
    val gmailAccountRepository: GmailAccountRepository,
    val syncJobRepository: SyncJobRepository,
    val dueItemRepository: DueItemCloudRepository,
    val notificationEventRepository: NotificationEventRepository,
    val monitoringRepository: MonitoringRepository,
    val auditLogRepository: AuditLogRepository,
    val passwordHasher: PasswordHasher,
    val jwtService: JwtService,
    val googleOidcVerifier: GoogleOidcVerifier,
    val googleIdTokenVerifier: GoogleIdTokenVerifier,
    val envelopeEncryptor: EnvelopeEncryptor,
    val httpClient: HttpClient,
    val googleOAuthClient: GoogleOAuthClient,
    val tokenProvider: GmailAccessTokenProvider,
    val gmailApiClient: GmailApiClient,
    val metricsRegistry: SyncMetricsRegistry,
    val watchService: GmailWatchService,
    val initialSyncService: GmailInitialSyncService,
    val historySyncService: GmailHistorySyncService,
    val syncCoordinatorService: SyncCoordinatorService,
    val refreshTokenRepository: RefreshTokenRepository,
    val deviceRepository: DeviceRepository,
    val fcmPushService: FcmPushService,
    val gmailRateLimiter: GmailRateLimiter,
    val syncLockRegistry: SyncLockRegistry,
    val authRateLimiter: SlidingWindowRateLimiter
) : AutoCloseable {
    override fun close() {
        runCatching { watchService.close() }
        runCatching { syncCoordinatorService.close() }
        runCatching { httpClient.close() }
        (envelopeEncryptor as? AutoCloseable)?.let { runCatching { it.close() } }
        databaseFactory.close()
    }

    companion object {
        fun createDefaultHttpClient(): HttpClient {
            return HttpClient(OkHttp) {
                install(ClientContentNegotiation) {
                    json(Json { ignoreUnknownKeys = true })
                }
                install(HttpTimeout) {
                    connectTimeoutMillis = 15_000L
                    requestTimeoutMillis = 30_000L
                    socketTimeoutMillis = 25_000L
                }
            }
        }

        fun build(
            config: AppConfig,
            httpClientOverride: HttpClient? = null,
            oauthEndpoints: GoogleOAuthEndpoints = GoogleOAuthEndpoints(),
            gmailBaseUrl: String = "https://gmail.googleapis.com",
            rateLimiterOverride: GmailRateLimiter? = null,
            googleJwksUrl: String = GoogleIdTokenVerifier.DEFAULT_JWKS_URL
        ): BackendServices {
            val dbFactory = DatabaseFactory(config.database)
            val userRepo = UserRepository(dbFactory)
            val oauthStateRepo = OAuthStateRepository(dbFactory)
            val gmailAccountRepo = GmailAccountRepository(dbFactory)
            val syncJobRepo = SyncJobRepository(dbFactory)
            val syncLockRegistry = SyncLockRegistry()
            val dueItemRepo = DueItemCloudRepository(dbFactory, syncLockRegistry)
            val notificationEventRepo = NotificationEventRepository(dbFactory)
            val monitoringRepo = MonitoringRepository(dbFactory)
            val auditRepo = AuditLogRepository(dbFactory)
            val passwordHasher = PasswordHasher(config.auth.bcryptWorkFactor)
            val jwtService = JwtService(config.auth)
            val encryptor = EnvelopeEncryptorFactory.create(config.env, config.crypto)
            val httpClient = httpClientOverride ?: createDefaultHttpClient()
            val oidcVerifier = GoogleOidcVerifier(
                env = config.env,
                config = config.internalAuth,
                httpClient = httpClient
            )
            val googleIdTokenVerifier = GoogleIdTokenVerifier(
                oauthConfig = config.googleOAuth,
                httpClient = httpClient,
                jwksUrl = googleJwksUrl
            )
            val metricsRegistry = SyncMetricsRegistry()

            val googleOAuthClient = GoogleOAuthClient(
                config = config.googleOAuth,
                httpClient = httpClient,
                endpoints = oauthEndpoints
            )
            val tokenProvider = GmailAccessTokenProvider(
                accountRepository = gmailAccountRepo,
                googleOAuthClient = googleOAuthClient,
                encryptor = encryptor
            )
            val gmailApiClient = GmailApiClient(
                httpClient = httpClient,
                baseUrl = gmailBaseUrl
            )
            val rateLimiter = rateLimiterOverride ?: GmailRateLimiter(
                minIntervalMs = config.gmailSync.minRequestIntervalMs
            )
            val authRateLimiter = SlidingWindowRateLimiter(
                maxRequestsPerWindow = config.auth.authRateLimitPerMinute.coerceAtLeast(1),
                windowMillis = 60_000L
            )
            val refreshTokenRepo = RefreshTokenRepository(dbFactory)
            val deviceRepo = DeviceRepository(dbFactory)
            val fcmPushService = FcmPushService(
                fcmConfig = config.fcm,
                deviceRepository = deviceRepo,
                httpClient = httpClient
            )
            val watchService = GmailWatchService(
                watchConfig = config.gmailWatch,
                accountRepository = gmailAccountRepo,
                auditLogRepository = auditRepo,
                tokenProvider = tokenProvider,
                gmailApiClient = gmailApiClient,
                rateLimiter = rateLimiter,
                metricsRegistry = metricsRegistry
            )
            val initialSyncService = GmailInitialSyncService(
                syncConfig = config.gmailSync,
                userRepository = userRepo,
                accountRepository = gmailAccountRepo,
                syncJobRepository = syncJobRepo,
                dueItemRepository = dueItemRepo,
                auditLogRepository = auditRepo,
                tokenProvider = tokenProvider,
                gmailApiClient = gmailApiClient,
                rateLimiter = rateLimiter,
                watchService = watchService,
                autoRegisterWatchOnSync = config.gmailWatch.autoRegisterOnSync,
                fcmPushService = fcmPushService,
                syncLockRegistry = syncLockRegistry
            )
            val historySyncService = GmailHistorySyncService(
                syncConfig = config.gmailSync,
                userRepository = userRepo,
                accountRepository = gmailAccountRepo,
                syncJobRepository = syncJobRepo,
                dueItemRepository = dueItemRepo,
                notificationEventRepository = notificationEventRepo,
                auditLogRepository = auditRepo,
                tokenProvider = tokenProvider,
                gmailApiClient = gmailApiClient,
                rateLimiter = rateLimiter,
                initialSyncService = initialSyncService,
                metricsRegistry = metricsRegistry,
                fcmPushService = fcmPushService,
                syncLockRegistry = syncLockRegistry
            )
            val syncCoordinator = SyncCoordinatorService(
                initialSyncService = initialSyncService,
                syncJobRepository = syncJobRepo
            )

            return BackendServices(
                config = config,
                databaseFactory = dbFactory,
                userRepository = userRepo,
                oauthStateRepository = oauthStateRepo,
                gmailAccountRepository = gmailAccountRepo,
                syncJobRepository = syncJobRepo,
                dueItemRepository = dueItemRepo,
                notificationEventRepository = notificationEventRepo,
                monitoringRepository = monitoringRepo,
                auditLogRepository = auditRepo,
                passwordHasher = passwordHasher,
                jwtService = jwtService,
                googleOidcVerifier = oidcVerifier,
                googleIdTokenVerifier = googleIdTokenVerifier,
                envelopeEncryptor = encryptor,
                httpClient = httpClient,
                googleOAuthClient = googleOAuthClient,
                tokenProvider = tokenProvider,
                gmailApiClient = gmailApiClient,
                metricsRegistry = metricsRegistry,
                watchService = watchService,
                initialSyncService = initialSyncService,
                historySyncService = historySyncService,
                syncCoordinatorService = syncCoordinator,
                refreshTokenRepository = refreshTokenRepo,
                deviceRepository = deviceRepo,
                fcmPushService = fcmPushService,
                gmailRateLimiter = rateLimiter,
                syncLockRegistry = syncLockRegistry,
                authRateLimiter = authRateLimiter
            )
        }
    }
}

fun main() {
    val logger = LoggerFactory.getLogger("com.duewise.backend.Main")
    val config = AppConfigLoader.load()
    val services = BackendServices.build(config)

    logger.info("Starting DueWise backend on {}:{} in {} mode", config.host, config.port, config.env)
    embeddedServer(Netty, host = config.host, port = config.port) {
        configureDueWiseBackend(services)
    }.start(wait = true)
}

fun Application.configureDueWiseBackend(services: BackendServices) {
    val logger = LoggerFactory.getLogger("com.duewise.backend.Application")

    services.watchService.startBackgroundRenewalIfConfigured()

    monitor.subscribe(ApplicationStopped) {
        services.close()
    }

    install(DefaultHeaders) {
        header("X-Content-Type-Options", "nosniff")
        header("X-Frame-Options", "DENY")
        header("Cache-Control", "no-store")
    }

    install(CallId) {
        header(HttpHeaders.XRequestId)
        generate { UUID.randomUUID().toString() }
        verify { it.isNotBlank() && it.length <= 128 }
    }

    install(CallLogging) {
        level = Level.INFO
        callIdMdc("requestId")
        filter { call -> !call.request.path().startsWith("/health") }
        format { call ->
            val status = call.response.status()
            val method = call.request.local.method.value
            val path = call.request.path()
            "$method $path -> $status"
        }
    }

    install(ContentNegotiation) {
        json(
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
        )
    }

    val maxBodyBytes = services.config.auth.maxRequestBodyBytes
    val payloadLimitPlugin = createApplicationPlugin("PayloadSizeLimit") {
        onCall { call ->
            val contentLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (contentLength != null && contentLength > maxBodyBytes) {
                throw PayloadTooLargeException(maxBodyBytes)
            }
        }
        onCallReceive { call ->
            transformBody { data ->
                val contentLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (contentLength != null && contentLength > maxBodyBytes) {
                    throw PayloadTooLargeException(maxBodyBytes)
                }
                val bufferStream = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var totalRead = 0L
                while (!data.isClosedForRead) {
                    val read = data.readAvailable(chunk, 0, chunk.size)
                    if (read <= 0) break
                    totalRead += read
                    if (totalRead > maxBodyBytes) {
                        throw PayloadTooLargeException(maxBodyBytes)
                    }
                    bufferStream.write(chunk, 0, read)
                }
                ByteReadChannel(bufferStream.toByteArray())
            }
        }
    }
    install(payloadLimitPlugin)

    install(StatusPages) {
        exception<PayloadTooLargeException> { call, cause ->
            call.respond(
                HttpStatusCode.PayloadTooLarge,
                ApiErrorResponse("payload_too_large", cause.message ?: "Request body is too large.", call.callId)
            )
        }
        exception<BadRequestException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("bad_request", cause.message ?: "Invalid request payload.", call.callId)
            )
        }
        exception<SerializationException> { call, _ ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("invalid_json", "Malformed JSON request body.", call.callId)
            )
        }
        exception<Throwable> { call, cause ->
            logger.error("Unhandled request error requestId={}", call.callId, cause)
            call.respond(
                HttpStatusCode.InternalServerError,
                ApiErrorResponse("internal_error", "An unexpected error occurred.", call.callId)
            )
        }
    }

    install(Authentication) {
        jwt("auth-jwt") {
            realm = "duewise-api"
            verifier(services.jwtService.verifier)
            validate { credential ->
                val userId = credential.payload.subject?.let { sub ->
                    runCatching { UUID.fromString(sub) }.getOrNull()
                }
                if (userId != null) JWTPrincipal(credential.payload) else null
            }
            challenge { _, _ ->
                call.respond(
                    HttpStatusCode.Unauthorized,
                    ApiErrorResponse("unauthorized", "Missing or invalid bearer token.", call.callId)
                )
            }
        }
    }

    routing {
        healthRoutes(services.config.env, services.databaseFactory)
        authRoutes(
            userRepository = services.userRepository,
            auditLogRepository = services.auditLogRepository,
            passwordHasher = services.passwordHasher,
            jwtService = services.jwtService,
            refreshTokenRepository = services.refreshTokenRepository,
            refreshTokenTtlSeconds = services.config.auth.refreshTokenTtlSeconds,
            gmailAccountRepository = services.gmailAccountRepository,
            googleOAuthClient = services.googleOAuthClient,
            tokenProvider = services.tokenProvider,
            watchService = services.watchService,
            envelopeEncryptor = services.envelopeEncryptor,
            deviceRepository = services.deviceRepository,
            authRateLimiter = services.authRateLimiter,
            syncLockRegistry = services.syncLockRegistry,
            gmailRateLimiter = services.gmailRateLimiter,
            googleIdTokenVerifier = services.googleIdTokenVerifier
        )
        deviceRoutes(
            userRepository = services.userRepository,
            deviceRepository = services.deviceRepository,
            auditLogRepository = services.auditLogRepository,
            jwtService = services.jwtService
        )
        gmailOAuthRoutes(
            oauthConfig = services.config.googleOAuth,
            userRepository = services.userRepository,
            oauthStateRepository = services.oauthStateRepository,
            gmailAccountRepository = services.gmailAccountRepository,
            auditLogRepository = services.auditLogRepository,
            googleOAuthClient = services.googleOAuthClient,
            tokenProvider = services.tokenProvider,
            syncCoordinatorService = services.syncCoordinatorService,
            watchService = services.watchService,
            envelopeEncryptor = services.envelopeEncryptor,
            jwtService = services.jwtService,
            fcmPushService = services.fcmPushService,
            syncLockRegistry = services.syncLockRegistry,
            rateLimiter = services.gmailRateLimiter
        )
        gmailSyncRoutes(
            userRepository = services.userRepository,
            accountRepository = services.gmailAccountRepository,
            syncJobRepository = services.syncJobRepository,
            syncCoordinatorService = services.syncCoordinatorService,
            jwtService = services.jwtService
        )
        dueItemsRoutes(
            userRepository = services.userRepository,
            dueItemRepository = services.dueItemRepository,
            auditLogRepository = services.auditLogRepository,
            jwtService = services.jwtService
        )
        internalGmailRoutes(
            oidcVerifier = services.googleOidcVerifier,
            watchConfig = services.config.gmailWatch,
            watchService = services.watchService,
            historySyncService = services.historySyncService,
            monitoringRepository = services.monitoringRepository,
            metricsRegistry = services.metricsRegistry,
            dueItemRepository = services.dueItemRepository,
            fcmPushService = services.fcmPushService
        )
    }
}
