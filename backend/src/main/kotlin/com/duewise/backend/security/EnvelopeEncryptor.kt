package com.duewise.backend.security

import com.duewise.backend.config.AppEnvironment
import com.duewise.backend.config.CryptoConfig
import com.google.cloud.kms.v1.CryptoKeyName
import com.google.cloud.kms.v1.KeyManagementServiceClient
import com.google.protobuf.ByteString
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class EncryptedPayload(
    val ciphertext: ByteArray,
    val encryptedDek: ByteArray,
    val iv: ByteArray,
    val keyVersion: String
)

interface EnvelopeEncryptor {
    fun encrypt(plaintext: ByteArray): EncryptedPayload
    fun decrypt(payload: EncryptedPayload): ByteArray
}

/**
 * Envelope encryption using a per-record random 256-bit AES-GCM Data Encryption Key (DEK)
 * wrapped by Google Cloud KMS Key Encryption Key (KEK).
 */
class CloudKmsEnvelopeEncryptor(
    projectId: String,
    location: String,
    keyRing: String,
    keyId: String
) : EnvelopeEncryptor, AutoCloseable {

    private val keyName = CryptoKeyName.of(projectId, location, keyRing, keyId)
    private val kmsClient: KeyManagementServiceClient by lazy { KeyManagementServiceClient.create() }
    private val secureRandom = SecureRandom()

    override fun encrypt(plaintext: ByteArray): EncryptedPayload {
        val dek = ByteArray(32).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }

        val ciphertext = aesGcmEncrypt(dek, iv, plaintext)
        val kmsResponse = kmsClient.encrypt(keyName, ByteString.copyFrom(dek))
        dek.fill(0)

        return EncryptedPayload(
            ciphertext = ciphertext,
            encryptedDek = kmsResponse.ciphertext.toByteArray(),
            iv = iv,
            keyVersion = kmsResponse.name.ifBlank { keyName.toString() }
        )
    }

    override fun decrypt(payload: EncryptedPayload): ByteArray {
        val decryptResponse = kmsClient.decrypt(keyName, ByteString.copyFrom(payload.encryptedDek))
        val dek = decryptResponse.plaintext.toByteArray()
        return try {
            aesGcmDecrypt(dek, payload.iv, payload.ciphertext)
        } finally {
            dek.fill(0)
        }
    }

    override fun close() {
        runCatching { kmsClient.close() }
    }
}

/**
 * Local-development and unit-test envelope encryptor using an explicit 256-bit key
 * provided via LOCAL_DEV_AES_KEY_BASE64. Rejected in STAGING/PRODUCTION by AppConfigLoader.
 */
class LocalAesEnvelopeEncryptor(masterKeyBytes: ByteArray) : EnvelopeEncryptor {

    init {
        require(masterKeyBytes.size == 32) { "Local master key must be exactly 32 bytes (256-bit)" }
    }

    private val masterKey = masterKeyBytes.copyOf()
    private val secureRandom = SecureRandom()

    override fun encrypt(plaintext: ByteArray): EncryptedPayload {
        val dek = ByteArray(32).also { secureRandom.nextBytes(it) }
        val dataIv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val wrapIv = ByteArray(12).also { secureRandom.nextBytes(it) }

        val ciphertext = aesGcmEncrypt(dek, dataIv, plaintext)
        val wrappedDek = wrapIv + aesGcmEncrypt(masterKey, wrapIv, dek)
        dek.fill(0)

        return EncryptedPayload(
            ciphertext = ciphertext,
            encryptedDek = wrappedDek,
            iv = dataIv,
            keyVersion = "local-dev-aes256-gcm"
        )
    }

    override fun decrypt(payload: EncryptedPayload): ByteArray {
        require(payload.encryptedDek.size > 12) { "Malformed wrapped DEK" }
        val wrapIv = payload.encryptedDek.copyOfRange(0, 12)
        val wrappedCipher = payload.encryptedDek.copyOfRange(12, payload.encryptedDek.size)
        val dek = aesGcmDecrypt(masterKey, wrapIv, wrappedCipher)
        return try {
            aesGcmDecrypt(dek, payload.iv, payload.ciphertext)
        } finally {
            dek.fill(0)
        }
    }
}

object EnvelopeEncryptorFactory {
    fun create(env: AppEnvironment, crypto: CryptoConfig): EnvelopeEncryptor {
        if (env != AppEnvironment.LOCAL) {
            return CloudKmsEnvelopeEncryptor(
                projectId = requireNotNull(crypto.gcpProjectId),
                location = crypto.kmsLocation,
                keyRing = requireNotNull(crypto.kmsKeyRing),
                keyId = requireNotNull(crypto.kmsKeyId)
            )
        }

        if (!crypto.gcpProjectId.isNullOrBlank() &&
            !crypto.kmsKeyRing.isNullOrBlank() &&
            !crypto.kmsKeyId.isNullOrBlank()
        ) {
            return CloudKmsEnvelopeEncryptor(
                projectId = crypto.gcpProjectId,
                location = crypto.kmsLocation,
                keyRing = crypto.kmsKeyRing,
                keyId = crypto.kmsKeyId
            )
        }

        val base64Key = crypto.localDevAesKeyBase64
            ?: throw IllegalStateException(
                "Missing encryption key config: configure GCP Cloud KMS or LOCAL_DEV_AES_KEY_BASE64 in local mode."
            )
        val decoded = Base64.getDecoder().decode(base64Key)
        return LocalAesEnvelopeEncryptor(decoded)
    }
}

private fun aesGcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
    return cipher.doFinal(plaintext)
}

private fun aesGcmDecrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
    return cipher.doFinal(ciphertext)
}
