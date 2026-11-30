package com.duewise.backend.routes

import com.duewise.backend.config.AppEnvironment
import com.duewise.backend.db.DatabaseFactory
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable
data class HealthResponse(
    val status: String,
    val service: String,
    val environment: String,
    val timestamp: String
)

@Serializable
data class ReadinessResponse(
    val status: String,
    val database: String,
    val timestamp: String
)

fun Route.healthRoutes(env: AppEnvironment, databaseFactory: DatabaseFactory) {
    get("/health") {
        call.respond(
            HttpStatusCode.OK,
            HealthResponse(
                status = "UP",
                service = "duewise-backend",
                environment = env.name.lowercase(),
                timestamp = Instant.now().toString()
            )
        )
    }

    get("/health/ready") {
        val dbHealthy = databaseFactory.checkReadiness()
        val statusCode = if (dbHealthy) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable
        call.respond(
            statusCode,
            ReadinessResponse(
                status = if (dbHealthy) "READY" else "DEGRADED",
                database = if (dbHealthy) "UP" else "DOWN",
                timestamp = Instant.now().toString()
            )
        )
    }
}
