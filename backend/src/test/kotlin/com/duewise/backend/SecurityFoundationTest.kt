package com.duewise.backend

import com.duewise.backend.security.EnvelopeEncryptorFactory
import com.duewise.backend.security.JwtService
import com.duewise.backend.security.PasswordHasher
import org.junit.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SecurityFoundationTest {

    @Test
    fun `bcrypt hashes and verifies passwords with unique salts`() {
        val hasher = PasswordHasher(workFactor = 10)
        val hashA = hasher.hash("StrongPass!2026")
        val hashB = hasher.hash("StrongPass!2026")

        assertNotEquals(hashA, hashB)
        assertTrue(hasher.verify("StrongPass!2026", hashA))
        assertFalse(hasher.verify("WrongPass!2026", hashA))
    }

    @Test
    fun `jwt service issues verifiable access token with expected claims`() {
        val config = TestSupport.createTestConfig()
        val jwtService = JwtService(config.auth)
        val userId = UUID.randomUUID()

        val issued = jwtService.issueAccessToken(userId, "user@example.com", Instant.now())
        val decoded = jwtService.verifier.verify(issued.accessToken)

        assertEquals(userId.toString(), decoded.subject)
        assertEquals("user@example.com", decoded.getClaim("email").asString())
        assertEquals("access", decoded.getClaim("token_type").asString())
    }

    @Test
    fun `envelope encryptor encrypts and decrypts payloads with unique per-record DEKs`() {
        val config = TestSupport.createTestConfig()
        val encryptor = EnvelopeEncryptorFactory.create(config.env, config.crypto)
        val secretBytes = "sample-oauth-token-payload".encodeToByteArray()

        val encrypted1 = encryptor.encrypt(secretBytes)
        val encrypted2 = encryptor.encrypt(secretBytes)

        assertFalse(encrypted1.ciphertext.contentEquals(secretBytes))
        assertFalse(encrypted1.encryptedDek.contentEquals(encrypted2.encryptedDek))
        assertContentEquals(secretBytes, encryptor.decrypt(encrypted1))
        assertContentEquals(secretBytes, encryptor.decrypt(encrypted2))
    }
}
