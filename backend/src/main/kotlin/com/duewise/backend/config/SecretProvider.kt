package com.duewise.backend.config

import com.google.cloud.secretmanager.v1.SecretManagerServiceClient
import com.google.cloud.secretmanager.v1.SecretVersionName
import org.slf4j.LoggerFactory

interface SecretProvider {
    fun getSecret(name: String): String?
}

class EnvSecretProvider(
    private val env: Map<String, String> = System.getenv()
) : SecretProvider {
    override fun getSecret(name: String): String? {
        return env[name]?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/**
 * Resolves secrets from Google Cloud Secret Manager when running in GCP,
 * falling back to explicit environment variables (e.g., Cloud Run secret mounts).
 */
class GcpSecretManagerProvider(
    private val projectId: String,
    private val fallback: SecretProvider = EnvSecretProvider()
) : SecretProvider, AutoCloseable {

    private val logger = LoggerFactory.getLogger(GcpSecretManagerProvider::class.java)
    private val client: SecretManagerServiceClient by lazy { SecretManagerServiceClient.create() }

    override fun getSecret(name: String): String? {
        fallback.getSecret(name)?.let { return it }

        return runCatching {
            val secretVersion = SecretVersionName.of(projectId, name, "latest")
            client.accessSecretVersion(secretVersion).payload.data.toStringUtf8().trim()
                .takeIf { it.isNotEmpty() }
        }.onFailure { err ->
            logger.warn("Unable to read secret '{}' from Secret Manager project '{}': {}", name, projectId, err.message)
        }.getOrNull()
    }

    override fun close() {
        runCatching { client.close() }
    }
}
