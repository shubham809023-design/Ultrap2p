package com.ultrap2p.app

import java.util.Locale

internal fun formatTransferSize(bytes: Long): String {
    if (bytes < 0L) return "Unknown"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return if (unit == 0) "${value.toLong()} ${units[unit]}" else String.format(Locale.US, "%.1f %s", value, units[unit])
}

internal fun formatTransferRate(bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0L) return "— MB/s"
    val mb = bytesPerSecond / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB/s", mb)
}

internal fun formatTransferDuration(seconds: Long): String {
    if (seconds < 0L) return "Calculating…"
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return when {
        hours > 0 -> "${hours}h ${minutes}m"
        minutes > 0 -> "${minutes}m ${secs}s"
        else -> "${secs}s"
    }
}
