package com.duewise.backend.security

import org.mindrot.jbcrypt.BCrypt

class PasswordHasher(private val workFactor: Int = 12) {

    init {
        require(workFactor in 10..15) { "BCrypt workFactor must be between 10 and 15" }
    }

    fun hash(rawPassword: String): String {
        require(rawPassword.isNotBlank()) { "Password must not be blank" }
        return BCrypt.hashpw(rawPassword, BCrypt.gensalt(workFactor))
    }

    fun verify(rawPassword: String, passwordHash: String): Boolean {
        if (rawPassword.isEmpty() || passwordHash.isBlank()) return false
        return runCatching {
            BCrypt.checkpw(rawPassword, passwordHash)
        }.getOrDefault(false)
    }
}
