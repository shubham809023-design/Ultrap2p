package com.ultrap2p.app

private const val FALLBACK_NAME = "received_file"
private const val MAX_NAME_CHARS = 200
private const val MAX_EXTENSION_CHARS = 20

/**
 * Sanitizes a sender-provided display name before it reaches SAF [createDocument].
 *
 * The ContentProvider treats this as a display name (not a path), but stripping
 * separators, control characters and dot-only names still prevents surprising or
 * unsafe values and keeps names usable across storage providers.
 */
internal fun sanitizeFileName(raw: String): String {
    val base = raw.substringAfterLast('/').substringAfterLast('\\')
    val cleaned = buildString(base.length) {
        for (ch in base) {
            if (ch.code < 0x20 || ch.code == 0x7f) continue
            append(ch)
        }
    }.trim().trim('.', ' ')

    if (cleaned.isBlank() || cleaned == "." || cleaned == "..") return FALLBACK_NAME
    if (cleaned.length <= MAX_NAME_CHARS) return cleaned

    val dot = cleaned.lastIndexOf('.')
    val extension = if (dot in 1 until cleaned.length - 1 && cleaned.length - dot <= MAX_EXTENSION_CHARS) {
        cleaned.substring(dot)
    } else {
        ""
    }
    val head = cleaned.substring(0, MAX_NAME_CHARS - extension.length).trimEnd('.', ' ')
    return (head + extension).ifBlank { FALLBACK_NAME }
}

/**
 * Returns [name], or "name (n).ext" for the first free n in [existing].
 * Pure so the collision rule can be unit-tested without SAF.
 */
internal fun uniqueDisplayName(name: String, existing: Set<String>): String {
    if (name !in existing) return name
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var n = 1
    while ("$base ($n)$ext" in existing) n++
    return "$base ($n)$ext"
}
