package com.example.data.local

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Salted SHA-256 helper for the 4-digit parent child-lock PIN.
 * Plaintext PINs are never persisted on disk or logged.
 */
object PinSecurity {
    private val secureRandom = SecureRandom()
    private val pinRegex = Regex("^\\d{4}$")

    fun isValidPin(pin: String): Boolean = pinRegex.matches(pin.trim())

    fun generateSalt(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.toHex()
    }

    fun hashPin(pin: String, salt: String): String {
        val input = "${salt.trim()}:${pin.trim()}".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(input)
        return digest.toHex()
    }

    fun verifyPin(pin: String, salt: String, expectedHashHex: String): Boolean {
        if (!isValidPin(pin) || salt.isBlank() || expectedHashHex.isBlank()) return false
        val actual = hashPin(pin, salt).toByteArray(Charsets.US_ASCII)
        val expected = expectedHashHex.trim().lowercase().toByteArray(Charsets.US_ASCII)
        return MessageDigest.isEqual(actual, expected)
    }

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        for (b in this@toHex) {
            append(String.format("%02x", b))
        }
    }
}
