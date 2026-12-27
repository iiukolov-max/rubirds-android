package ru.rubirds.app.data.repository

import java.security.SecureRandom

internal object CardExternalId {
    private const val WIDTH = 10
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private val random = SecureRandom()

    fun generateId(): String = buildString(WIDTH) {
        repeat(WIDTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    // A previous POST may have succeeded before its response was lost.
    // Reuse the exact prefix persisted by 1C for legacy Android keys.
    fun forUpload(saved: String, hasServerId: Boolean): String = when {
        hasServerId -> saved
        saved.isBlank() -> generateId()
        else -> saved.take(WIDTH)
    }
}
