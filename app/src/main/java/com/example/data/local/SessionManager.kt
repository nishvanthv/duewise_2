package com.example.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dueWiseSessionStore: DataStore<Preferences> by preferencesDataStore(name = "duewise_secure_session")

data class UserSession(
    val userId: String,
    val email: String,
    val displayName: String? = null,
    val timezone: String = "UTC",
    val defaultCurrency: String = "₹",
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAtEpochMs: Long = 0L,
    val lastCloudSyncIso: String? = null
)

interface TokenCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String?
}

class AndroidKeystoreTokenCipher(
    private val keyAlias: String = "duewise_session_aes_key"
) : TokenCipher {

    override fun encrypt(plaintext: String): String {
        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val packed = ByteBuffer.allocate(4 + iv.size + encrypted.size)
            .putInt(iv.size)
            .put(iv)
            .put(encrypted)
            .array()
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    override fun decrypt(ciphertext: String): String? {
        return runCatching {
            val packed = Base64.decode(ciphertext, Base64.NO_WRAP)
            val buffer = ByteBuffer.wrap(packed)
            val ivLength = buffer.int
            if (ivLength !in 12..16) return null
            val iv = ByteArray(ivLength)
            buffer.get(iv)
            val encrypted = ByteArray(buffer.remaining())
            buffer.get(encrypted)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

class AesGcmJvmTokenCipher(
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
) : TokenCipher {
    private val rng = SecureRandom()

    override fun encrypt(plaintext: String): String {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val packed = ByteBuffer.allocate(4 + iv.size + encrypted.size)
            .putInt(iv.size)
            .put(iv)
            .put(encrypted)
            .array()
        return java.util.Base64.getEncoder().encodeToString(packed)
    }

    override fun decrypt(ciphertext: String): String? {
        return runCatching {
            val packed = java.util.Base64.getDecoder().decode(ciphertext)
            val buffer = ByteBuffer.wrap(packed)
            val ivLength = buffer.int
            if (ivLength !in 12..16) return null
            val iv = ByteArray(ivLength)
            buffer.get(iv)
            val encrypted = ByteArray(buffer.remaining())
            buffer.get(encrypted)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
        }.getOrNull()
    }
}

interface SessionBackingStore {
    val stateFlow: Flow<StoredSessionFields>
    suspend fun update(transform: (StoredSessionFields) -> StoredSessionFields)
}

data class StoredSessionFields(
    val userId: String? = null,
    val email: String? = null,
    val displayName: String? = null,
    val timezone: String? = null,
    val defaultCurrency: String? = null,
    val encryptedAccessToken: String? = null,
    val encryptedRefreshToken: String? = null,
    val expiresAtEpochMs: Long = 0L,
    val lastCloudSyncIso: String? = null,
    val encryptedFcmToken: String? = null
)

class InMemorySessionBackingStore : SessionBackingStore {
    private val mutable = MutableStateFlow(StoredSessionFields())
    override val stateFlow: Flow<StoredSessionFields> = mutable
    override suspend fun update(transform: (StoredSessionFields) -> StoredSessionFields) {
        mutable.update(transform)
    }
}

class DataStoreSessionBackingStore(private val context: Context) : SessionBackingStore {
    private object Keys {
        val USER_ID = stringPreferencesKey("user_id")
        val EMAIL = stringPreferencesKey("email")
        val DISPLAY_NAME = stringPreferencesKey("display_name")
        val TIMEZONE = stringPreferencesKey("timezone")
        val DEFAULT_CURRENCY = stringPreferencesKey("default_currency")
        val ENCRYPTED_ACCESS_TOKEN = stringPreferencesKey("enc_access_token")
        val ENCRYPTED_REFRESH_TOKEN = stringPreferencesKey("enc_refresh_token")
        val EXPIRES_AT_EPOCH_MS = longPreferencesKey("expires_at_epoch_ms")
        val LAST_CLOUD_SYNC_ISO = stringPreferencesKey("last_cloud_sync_iso")
        val ENCRYPTED_FCM_TOKEN = stringPreferencesKey("enc_fcm_token")
    }

    override val stateFlow: Flow<StoredSessionFields> = context.dueWiseSessionStore.data.map { prefs ->
        StoredSessionFields(
            userId = prefs[Keys.USER_ID],
            email = prefs[Keys.EMAIL],
            displayName = prefs[Keys.DISPLAY_NAME],
            timezone = prefs[Keys.TIMEZONE],
            defaultCurrency = prefs[Keys.DEFAULT_CURRENCY],
            encryptedAccessToken = prefs[Keys.ENCRYPTED_ACCESS_TOKEN],
            encryptedRefreshToken = prefs[Keys.ENCRYPTED_REFRESH_TOKEN],
            expiresAtEpochMs = prefs[Keys.EXPIRES_AT_EPOCH_MS] ?: 0L,
            lastCloudSyncIso = prefs[Keys.LAST_CLOUD_SYNC_ISO],
            encryptedFcmToken = prefs[Keys.ENCRYPTED_FCM_TOKEN]
        )
    }

    override suspend fun update(transform: (StoredSessionFields) -> StoredSessionFields) {
        context.dueWiseSessionStore.edit { prefs ->
            val current = StoredSessionFields(
                userId = prefs[Keys.USER_ID],
                email = prefs[Keys.EMAIL],
                displayName = prefs[Keys.DISPLAY_NAME],
                timezone = prefs[Keys.TIMEZONE],
                defaultCurrency = prefs[Keys.DEFAULT_CURRENCY],
                encryptedAccessToken = prefs[Keys.ENCRYPTED_ACCESS_TOKEN],
                encryptedRefreshToken = prefs[Keys.ENCRYPTED_REFRESH_TOKEN],
                expiresAtEpochMs = prefs[Keys.EXPIRES_AT_EPOCH_MS] ?: 0L,
                lastCloudSyncIso = prefs[Keys.LAST_CLOUD_SYNC_ISO],
                encryptedFcmToken = prefs[Keys.ENCRYPTED_FCM_TOKEN]
            )
            val next = transform(current)
            fun putOrRemove(key: Preferences.Key<String>, value: String?) {
                if (value == null) prefs.remove(key) else prefs[key] = value
            }
            putOrRemove(Keys.USER_ID, next.userId)
            putOrRemove(Keys.EMAIL, next.email)
            putOrRemove(Keys.DISPLAY_NAME, next.displayName)
            putOrRemove(Keys.TIMEZONE, next.timezone)
            putOrRemove(Keys.DEFAULT_CURRENCY, next.defaultCurrency)
            putOrRemove(Keys.ENCRYPTED_ACCESS_TOKEN, next.encryptedAccessToken)
            putOrRemove(Keys.ENCRYPTED_REFRESH_TOKEN, next.encryptedRefreshToken)
            prefs[Keys.EXPIRES_AT_EPOCH_MS] = next.expiresAtEpochMs
            putOrRemove(Keys.LAST_CLOUD_SYNC_ISO, next.lastCloudSyncIso)
            putOrRemove(Keys.ENCRYPTED_FCM_TOKEN, next.encryptedFcmToken)
        }
    }
}

class SessionManager(
    private val store: SessionBackingStore,
    private val cipher: TokenCipher
) {
    constructor(context: Context) : this(
        store = DataStoreSessionBackingStore(context.applicationContext),
        cipher = AndroidKeystoreTokenCipher()
    )

    val sessionFlow: Flow<UserSession?> = store.stateFlow.map { raw ->
        raw.toUserSession()
    }

    suspend fun currentSession(): UserSession? {
        return store.stateFlow.first().toUserSession()
    }

    suspend fun saveSession(session: UserSession) {
        val encAccess = cipher.encrypt(session.accessToken)
        val encRefresh = session.refreshToken?.takeIf { it.isNotBlank() }?.let { cipher.encrypt(it) }
        store.update { current ->
            current.copy(
                userId = session.userId,
                email = session.email,
                displayName = session.displayName,
                timezone = session.timezone,
                defaultCurrency = session.defaultCurrency,
                encryptedAccessToken = encAccess,
                encryptedRefreshToken = encRefresh,
                expiresAtEpochMs = session.expiresAtEpochMs,
                lastCloudSyncIso = session.lastCloudSyncIso ?: current.lastCloudSyncIso
            )
        }
    }

    suspend fun updateTokens(
        accessToken: String,
        refreshToken: String?,
        expiresAtEpochMs: Long
    ) {
        val encAccess = cipher.encrypt(accessToken)
        val encRefresh = refreshToken?.takeIf { it.isNotBlank() }?.let { cipher.encrypt(it) }
        store.update { current ->
            current.copy(
                encryptedAccessToken = encAccess,
                encryptedRefreshToken = encRefresh ?: current.encryptedRefreshToken,
                expiresAtEpochMs = expiresAtEpochMs
            )
        }
    }

    suspend fun updateLastCloudSyncIso(isoTimestamp: String?) {
        store.update { current ->
            current.copy(lastCloudSyncIso = isoTimestamp)
        }
    }

    suspend fun saveFcmToken(token: String) {
        val trimmed = token.trim()
        if (trimmed.isBlank()) return
        val enc = cipher.encrypt(trimmed)
        store.update { current ->
            current.copy(encryptedFcmToken = enc)
        }
    }

    suspend fun getFcmToken(): String? {
        val raw = store.stateFlow.first().encryptedFcmToken ?: return null
        return cipher.decrypt(raw)
    }

    suspend fun clearSession(keepFcmToken: Boolean = true) {
        store.update { current ->
            StoredSessionFields(
                encryptedFcmToken = if (keepFcmToken) current.encryptedFcmToken else null
            )
        }
    }

    private fun StoredSessionFields.toUserSession(): UserSession? {
        val uid = userId?.takeIf { it.isNotBlank() } ?: return null
        val mail = email?.takeIf { it.isNotBlank() } ?: return null
        val encAccess = encryptedAccessToken ?: return null
        val access = cipher.decrypt(encAccess)?.takeIf { it.isNotBlank() } ?: return null
        val refresh = encryptedRefreshToken?.let { cipher.decrypt(it) }?.takeIf { it.isNotBlank() }
        return UserSession(
            userId = uid,
            email = mail,
            displayName = displayName,
            timezone = timezone ?: "UTC",
            defaultCurrency = defaultCurrency ?: "₹",
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochMs = expiresAtEpochMs,
            lastCloudSyncIso = lastCloudSyncIso
        )
    }
}
