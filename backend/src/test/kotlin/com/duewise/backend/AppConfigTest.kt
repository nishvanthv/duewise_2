package com.duewise.backend

import com.duewise.backend.config.AppConfigLoader
import com.duewise.backend.config.AppEnvironment
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppConfigTest {

    @Test
    fun `loads valid local configuration from environment map`() {
        val jwtSecret = TestSupport.randomJwtSecret()
        val env = mapOf(
            "APP_ENV" to "local",
            "PORT" to "9090",
            "DATABASE_URL" to "jdbc:postgresql://localhost:5432/duewise",
            "DATABASE_USER" to "duewise_user",
            "DATABASE_PASSWORD" to "ephemeral_test_pw",
            "JWT_SECRET" to jwtSecret,
            "LOCAL_DEV_AES_KEY_BASE64" to TestSupport.randomAesKeyBase64()
        )

        val config = AppConfigLoader.load(envMap = env)
        assertEquals(AppEnvironment.LOCAL, config.env)
        assertEquals(9090, config.port)
        assertEquals("duewise_user", config.database.username)
        assertEquals(jwtSecret, config.auth.jwtSecret)
        assertEquals("http://localhost:9090/gmail/callback", config.googleOAuth.redirectUri)
        assertFalse(config.googleOAuth.isConfigured)
    }

    @Test
    fun `rejects missing JWT_SECRET or short secret`() {
        val missingEnv = mapOf(
            "APP_ENV" to "local",
            "DATABASE_URL" to "jdbc:postgresql://localhost:5432/duewise",
            "DATABASE_USER" to "duewise_user",
            "DATABASE_PASSWORD" to "ephemeral_test_pw"
        )
        assertFailsWith<IllegalStateException> {
            AppConfigLoader.load(envMap = missingEnv)
        }

        val shortSecretEnv = missingEnv + ("JWT_SECRET" to "too-short")
        assertFailsWith<IllegalStateException> {
            AppConfigLoader.load(envMap = shortSecretEnv)
        }
    }

    @Test
    fun `rejects production config missing KMS settings, OAuth credentials, HTTPS redirect, or containing local AES key`() {
        val prodBase = mapOf(
            "APP_ENV" to "production",
            "CLOUD_SQL_CONNECTION_NAME" to "proj:region:instance",
            "DATABASE_USER" to "duewise_prod",
            "DATABASE_PASSWORD" to "ephemeral_prod_pw",
            "JWT_SECRET" to TestSupport.randomJwtSecret()
        )

        assertFailsWith<IllegalArgumentException> {
            AppConfigLoader.load(envMap = prodBase)
        }

        val prodWithLocalAes = prodBase + mapOf(
            "GCP_PROJECT_ID" to "proj",
            "GCP_KMS_KEY_RING" to "ring",
            "GCP_KMS_KEY_ID" to "kek",
            "LOCAL_DEV_AES_KEY_BASE64" to TestSupport.randomAesKeyBase64()
        )
        assertFailsWith<IllegalArgumentException> {
            AppConfigLoader.load(envMap = prodWithLocalAes)
        }

        // Missing Google OAuth client credentials in production fails fast
        val prodWithKmsNoOAuth = prodBase + mapOf(
            "GCP_PROJECT_ID" to "proj",
            "GCP_KMS_KEY_RING" to "ring",
            "GCP_KMS_KEY_ID" to "kek"
        )
        assertFailsWith<IllegalArgumentException> {
            AppConfigLoader.load(envMap = prodWithKmsNoOAuth)
        }

        // Non-HTTPS redirect URI in production fails fast
        val prodHttpRedirect = prodWithKmsNoOAuth + mapOf(
            "GOOGLE_OAUTH_CLIENT_ID" to "cid.apps.googleusercontent.com",
            "GOOGLE_OAUTH_CLIENT_SECRET" to "ephemeral_secret",
            "GOOGLE_OAUTH_REDIRECT_URI" to "http://api.duewise.app/gmail/callback"
        )
        assertFailsWith<IllegalArgumentException> {
            AppConfigLoader.load(envMap = prodHttpRedirect)
        }

        // Production missing Pub/Sub / Internal OIDC settings fails fast
        val prodWithOAuthNoPubsub = prodHttpRedirect + mapOf(
            "GOOGLE_OAUTH_REDIRECT_URI" to "https://api.duewise.app/gmail/callback",
            "APP_OAUTH_REDIRECT_URI" to "duewise://oauth/callback"
        )
        assertFailsWith<IllegalArgumentException> {
            AppConfigLoader.load(envMap = prodWithOAuthNoPubsub)
        }

        // Reject ALLOW_LOCAL_UNVERIFIED_INTERNAL_CALLS=true in production
        assertFailsWith<IllegalArgumentException> {
            AppConfigLoader.load(
                envMap = prodWithOAuthNoPubsub + mapOf(
                    "PUBSUB_TOPIC_NAME" to "projects/proj/topics/duewise-gmail-events",
                    "INTERNAL_AUTH_AUDIENCE" to "https://api.duewise.app",
                    "INTERNAL_ALLOWED_SERVICE_ACCOUNTS" to "duewise-pubsub-invoker@proj.iam.gserviceaccount.com",
                    "ALLOW_LOCAL_UNVERIFIED_INTERNAL_CALLS" to "true"
                )
            )
        }

        // Valid production config passes
        val validProd = prodWithOAuthNoPubsub + mapOf(
            "PUBSUB_TOPIC_NAME" to "projects/proj/topics/duewise-gmail-events",
            "INTERNAL_AUTH_AUDIENCE" to "https://api.duewise.app",
            "INTERNAL_ALLOWED_SERVICE_ACCOUNTS" to "duewise-pubsub-invoker@proj.iam.gserviceaccount.com, duewise-scheduler-invoker@proj.iam.gserviceaccount.com"
        )
        val loaded = AppConfigLoader.load(envMap = validProd)
        assertTrue(loaded.googleOAuth.isConfigured)
        assertTrue(loaded.gmailWatch.isConfigured)
        assertEquals("https://api.duewise.app/gmail/callback", loaded.googleOAuth.redirectUri)
        assertEquals("projects/proj/topics/duewise-gmail-events", loaded.gmailWatch.pubsubTopicName)
        assertEquals(2, loaded.internalAuth.allowedServiceAccounts.size)
    }
}
