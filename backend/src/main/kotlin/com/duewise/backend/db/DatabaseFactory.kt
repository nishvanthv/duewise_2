package com.duewise.backend.db

import com.duewise.backend.config.DatabaseConfig
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction
import org.slf4j.LoggerFactory

class DatabaseFactory(private val config: DatabaseConfig) : AutoCloseable {

    private val logger = LoggerFactory.getLogger(DatabaseFactory::class.java)
    private val dataSource: HikariDataSource
    val database: Database
    val isPostgres: Boolean = config.jdbcUrl.startsWith("jdbc:postgresql:", ignoreCase = true)

    init {
        val hikariConfig = HikariConfig().apply {
            jdbcUrl = config.jdbcUrl
            username = config.username
            password = config.password
            maximumPoolSize = config.maxPoolSize
            minimumIdle = config.minIdle
            connectionTimeout = config.connectionTimeoutMs
            isAutoCommit = false
            transactionIsolation = "TRANSACTION_REPEATABLE_READ"
            validate()
        }
        dataSource = HikariDataSource(hikariConfig)

        if (config.runMigrations) {
            logger.info("Running Flyway database migrations...")
            val locations = if (isPostgres) {
                arrayOf("classpath:db/migration", "classpath:db/migration_postgres")
            } else {
                arrayOf("classpath:db/migration")
            }
            val result = Flyway.configure()
                .dataSource(dataSource)
                .locations(*locations)
                .validateOnMigrate(true)
                .load()
                .migrate()
            logger.info("Flyway applied {} migration(s).", result.migrationsExecuted)
        }

        database = Database.connect(dataSource)
    }

    suspend fun <T> dbQuery(tenantUserId: java.util.UUID? = null, block: suspend Transaction.() -> T): T {
        return newSuspendedTransaction(Dispatchers.IO, db = database) {
            if (isPostgres && tenantUserId != null) {
                exec("SELECT set_config('app.current_user_id', '${tenantUserId}', true)")
            }
            block()
        }
    }

    /**
     * Explicit context for trusted system operations, including background workers
     * and pre-authentication identity resolution. Keeping this separate from
     * tenant queries prevents an omitted tenant id from silently becoming
     * system-scoped.
     */
    suspend fun <T> dbQuerySystem(block: suspend Transaction.() -> T): T {
        return newSuspendedTransaction(Dispatchers.IO, db = database) {
            if (isPostgres) {
                exec("SELECT set_config('app.worker_scope', 'system', true)")
            }
            block()
        }
    }

    fun checkReadiness(): Boolean {
        return runCatching {
            dataSource.connection.use { conn ->
                conn.prepareStatement("SELECT 1").use { stmt ->
                    stmt.executeQuery().use { rs ->
                        rs.next() && rs.getInt(1) == 1
                    }
                }
            }
        }.onFailure { err ->
            logger.error("Database readiness probe failed: {}", err.message)
        }.getOrDefault(false)
    }

    override fun close() {
        runCatching { dataSource.close() }
    }
}
