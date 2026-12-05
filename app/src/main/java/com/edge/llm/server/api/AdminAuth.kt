package com.edge.llm.server.api

import java.security.MessageDigest

/**
 * LAN Admin PIN store used to protect /admin/* endpoints and Web UI remote controls.
 * Default PIN is "1357" and can be changed from the Android UI or Web UI.
 * Pure Kotlin (no Android deps) so it can be unit-tested on the JVM.
 */
object AdminPinStore {
    const val DEFAULT_PIN = "1357"
    const val MIN_PIN_LENGTH = 4

    @Volatile
    var pin: String = DEFAULT_PIN

    fun extractPin(xAdminPinHeader: String?, authorizationHeader: String?): String? {
        val direct = xAdminPinHeader?.trim()
        if (!direct.isNullOrEmpty()) return direct
        val auth = authorizationHeader?.trim().orEmpty()
        if (auth.isEmpty()) return null
        return if (auth.startsWith("Bearer ", ignoreCase = true)) {
            auth.substring(7).trim().ifEmpty { null }
        } else {
            auth
        }
    }

    fun verify(presented: String?): Boolean {
        val candidate = presented?.trim() ?: return false
        val expected = pin.trim()
        if (candidate.isEmpty() || expected.isEmpty()) return false
        return MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8)
        )
    }

    fun validatePinFormat(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length < MIN_PIN_LENGTH) {
            throw IllegalArgumentException("PIN must be at least $MIN_PIN_LENGTH characters.")
        }
        if (trimmed.any { it.isWhitespace() }) {
            throw IllegalArgumentException("PIN must not contain whitespace.")
        }
        return trimmed
    }
}
