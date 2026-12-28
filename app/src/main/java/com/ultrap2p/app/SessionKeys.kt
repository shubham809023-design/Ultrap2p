package com.ultrap2p.app

import java.security.SecureRandom

/**
 * Session secrets shared by both devices.
 *
 * The group key protects the Wi-Fi Direct link; the session token travels
 * inside the HELLO frame. In QR-free mode the receiver rejects blank tokens,
 * binds the first sender's token, and allows a fresh token rotation only when
 * the receiver is idle (no active transfer or open sender file picker).
 */
internal fun newSessionToken(): String {
    val random = SecureRandom()
    val bytes = ByteArray(32).also { random.nextBytes(it) }
    val hex = CharArray(bytes.size * 2)
    val digits = "0123456789abcdef"
    for ((i, byte) in bytes.withIndex()) {
        val value = byte.toInt() and 0xff
        hex[i * 2] = digits[value ushr 4]
        hex[i * 2 + 1] = digits[value and 0x0f]
    }
    return String(hex)
}

internal fun newGroupKey(): String {
    val random = SecureRandom()
    return buildString(20) {
        repeat(20) { append(GROUP_KEY_ALPHABET[random.nextInt(GROUP_KEY_ALPHABET.length)]) }
    }
}

private const val GROUP_KEY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

internal fun tokensMatch(expected: String, received: String): Boolean {
    if (expected.isBlank() || received.isBlank()) return false
    return java.security.MessageDigest.isEqual(
        expected.trim().lowercase().toByteArray(Charsets.US_ASCII),
        received.trim().lowercase().toByteArray(Charsets.US_ASCII)
    )
}
