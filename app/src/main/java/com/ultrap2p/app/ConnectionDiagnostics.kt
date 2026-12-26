package com.ultrap2p.app

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Structured diagnostics logger for the UltraP2P connection flow.
 *
 * Tracks the complete 13-stage lifecycle from device selection to File Picker launch,
 * plus raw Wi-Fi Direct broadcast/connect/group events. Every line carries an explicit
 * wall-clock timestamp so a two-device Logcat capture can be correlated across phones.
 *
 * Filter with: adb logcat -s UltraP2P_Conn
 */
internal object ConnectionDiagnostics {
    private const val TAG = "UltraP2P_Conn"

    fun logStage(stageNum: Int, name: String, details: String = "") {
        val detailStr = if (details.isNotBlank()) " | $details" else ""
        Log.i(TAG, "${timestamp()} [Stage $stageNum: $name]$detailStr")
    }

    fun logFailure(
        stageNum: Int,
        name: String,
        error: Throwable,
        role: String = "Unknown",
        targetIp: String = "N/A",
        details: String = ""
    ) {
        val detailStr = if (details.isNotBlank()) " | $details" else ""
        val errorMsg = error.message ?: error.javaClass.simpleName
        Log.e(
            TAG,
            "${timestamp()} [Stage $stageNum: $name FAILED] Error: $errorMsg | Role: $role | TargetIP: $targetIp$detailStr",
            error
        )
    }

    /** Timestamped informational event from the Wi-Fi Direct layer. */
    fun logEvent(area: String, message: String) {
        Log.i(TAG, "${timestamp()} [$area] $message")
    }

    /** Timestamped warning for suspicious-but-recoverable P2P transitions. */
    fun logWarning(area: String, message: String) {
        Log.w(TAG, "${timestamp()} [$area] $message")
    }

    private fun timestamp(): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
}
