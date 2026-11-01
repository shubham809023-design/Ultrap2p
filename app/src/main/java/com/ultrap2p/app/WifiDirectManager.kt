package com.ultrap2p.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pDeviceList
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.net.InetAddress
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class WifiDirectManager(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onPeers: (List<WifiP2pDevice>) -> Unit,
    private val onConnected: (InetAddress, Boolean) -> Unit,
    private val onDisconnected: () -> Unit
) {
    private val appContext = context.applicationContext
    private val manager =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel = manager.initialize(appContext, Looper.getMainLooper(), null)

    private var receiverRegistered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE,
                        -1
                    )
                    if (state == WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        onStatus("Wi-Fi Direct enabled")
                        requestConnectionInfoNow()
                    } else {
                        onDisconnected()
                        onStatus("Wi-Fi Direct disabled")
                    }
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    requestPeers()
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    // NetworkInfo may be stale or absent on some Android builds.
                    // Ask the P2P manager for the actual current group state instead
                    // of assuming that this broadcast alone proves disconnection.
                    requestConnectionInfoNow()
                }

                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    onStatus("Wi-Fi Direct device information updated")
                }
            }
        }
    }

    fun hasRequiredPermissions(): Boolean {
        val nearbyGranted =
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.NEARBY_WIFI_DEVICES
                ) == PackageManager.PERMISSION_GRANTED

        val locationGranted =
            Build.VERSION.SDK_INT >= 33 ||
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

        return nearbyGranted && locationGranted
    }

    fun register() {
        if (receiverRegistered) return

        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }

        if (Build.VERSION.SDK_INT >= 33) {
            // Wi-Fi P2P state/peer broadcasts can be delivered by privileged system
            // components on some Android builds. EXPORTED is required for those;
            // the actions here are system-protected broadcasts.
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(receiver, filter)
        }

        receiverRegistered = true
        onStatus("Wi-Fi Direct manager ready; checking existing connection...")

        // The screen may have been reopened while the system-level P2P group
        // remained connected. Broadcasts are not guaranteed to replay, so
        // query the current connection state explicitly whenever we register.
        requestConnectionInfoNow()
    }

    fun unregister() {
        if (!receiverRegistered) return

        try {
            appContext.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
        }

        receiverRegistered = false
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers() {
        if (!hasRequiredPermissions()) {
            onStatus("Wi-Fi Direct permissions required")
            return
        }

        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onStatus("Wi-Fi Direct discovery started")
            }

            override fun onFailure(reason: Int) {
                onStatus("Wi-Fi Direct discovery failed: ${reasonText(reason)}")
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun stopPeerDiscovery() {
        if (!hasRequiredPermissions()) return
        try {
            manager.stopPeerDiscovery(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = Unit
                override fun onFailure(reason: Int) = Unit
            })
        } catch (_: SecurityException) {
            // Permission may have been revoked while the screen was closing.
        } catch (_: Exception) {
            // Best-effort cleanup only; never crash while leaving the scanner.
        }
    }

    @SuppressLint("MissingPermission")
    fun requestPeers() {
        if (!hasRequiredPermissions()) {
            onStatus("Wi-Fi Direct permissions required")
            return
        }

        manager.requestPeers(channel) { peers: WifiP2pDeviceList ->
            onPeers(peers.deviceList.toList())
            onStatus("Found ${peers.deviceList.size} Wi-Fi Direct device(s)")
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(device: WifiP2pDevice) {
        if (!hasRequiredPermissions()) {
            onStatus("Wi-Fi Direct permissions required")
            return
        }

        val config = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
        }

        onStatus("Connecting to ${device.deviceName}...")

        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onStatus("Connection request submitted")
            }

            override fun onFailure(reason: Int) {
                onStatus("Connection failed: ${reasonText(reason)}")
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun requestConnectionInfoNow() {
        if (!hasRequiredPermissions()) {
            onStatus("Wi-Fi Direct permissions required")
            return
        }

        manager.requestConnectionInfo(channel) { info: WifiP2pInfo ->
            if (info.groupFormed && info.groupOwnerAddress != null) {
                onConnected(info.groupOwnerAddress, info.isGroupOwner)
                onStatus(
                    if (info.isGroupOwner) {
                        "Connected: this phone is Group Owner"
                    } else {
                        "Connected: remote phone is Group Owner"
                    }
                )
            } else {
                // Clear stale UI data when the P2P group no longer exists.
                onDisconnected()
                onStatus("Wi-Fi Direct disconnected")
            }
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun createGroup(config: WifiP2pConfig): Unit {
        if (!hasRequiredPermissions()) throw SecurityException("Wi-Fi Direct permission नहीं मिली।")
        try {
            cancelPending()
            removeGroup()
            awaitGroupCleared(GROUP_CLEAR_TIMEOUT_MS)
        } catch (_: Exception) { }
        retryAction("group बनाने") { callback ->
            manager.createGroup(channel, config, callback)
        }
    }

    /**
     * Best-effort group removal. Android reports ERROR/BUSY when there is no group
     * to remove, so those reasons must not turn startup into a multi-second retry.
     */
    @SuppressLint("MissingPermission")
    suspend fun removeGroup() {
        if (!hasRequiredPermissions()) return
        val first = removeGroupOnce()
        when (first) {
            WifiP2pManager.BUSY -> {
                delay(RETRY_DELAY_MS)
                removeGroupOnce()
            }
            WifiP2pManager.ERROR -> {
                // ERROR is also returned when no group exists; retry once cheaply.
                delay(GROUP_REMOVE_RETRY_DELAY_MS)
                removeGroupOnce()
            }
        }
    }

    private suspend fun removeGroupOnce(): Int? = try {
        withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            suspendCancellableCoroutine<Int?> { c ->
                manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { if (c.isActive) c.resume(null) }
                    override fun onFailure(reason: Int) { if (c.isActive) c.resume(reason) }
                })
            }
        }
    } catch (_: Exception) {
        null
    }

    /** Waits (bounded) until the system no longer reports a formed group. */
    @SuppressLint("MissingPermission")
    suspend fun awaitGroupCleared(timeoutMs: Long = GROUP_CLEAR_TIMEOUT_MS) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val group = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { requestGroupInfoOrNull() }
            if (group == null) return
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return
            delay(minOf(POLL_INTERVAL_MS, remaining))
        }
    }

    /** Clears stale connects/groups and waits for the group state to actually settle. */
    @SuppressLint("MissingPermission")
    suspend fun resetGroup() {
        if (!hasRequiredPermissions()) throw SecurityException("Wi-Fi Direct permission नहीं मिली।")
        try { cancelPending() } catch (_: Exception) { }
        try { removeGroup() } catch (_: Exception) { }
        try { awaitGroupCleared() } catch (_: Exception) { }
        // Extra safety: ensure no stale group remains
        try { removeGroup() } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission")
    suspend fun cancelPending() {
        try {
            withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                suspendCancellableCoroutine<Unit> { c ->
                    manager.cancelConnect(channel, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { if (c.isActive) c.resume(Unit) }
                        override fun onFailure(reason: Int) { if (c.isActive) c.resume(Unit) }
                    })
                }
            }
        } catch (_: Exception) { }
    }

    /**
     * Polls process-local group state until our group is formed and owned by us.
     */
    @SuppressLint("MissingPermission")
    suspend fun awaitGroupReady(
        expectedName: String,
        timeoutMs: Long = GROUP_READY_TIMEOUT_MS
    ): android.net.wifi.p2p.WifiP2pGroup {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var lastGroup: android.net.wifi.p2p.WifiP2pGroup? = null
        while (true) {
            val group = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { requestGroupInfoOrNull() }
            if (group != null) {
                lastGroup = group
                if (group.isGroupOwner && group.networkName == expectedName) return group
            }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            delay(minOf(POLL_INTERVAL_MS, remaining))
        }
        val observed = lastGroup
        val detail = when {
            observed == null -> "Wi-Fi Direct group नहीं बना"
            !observed.isGroupOwner -> "Receiver group owner नहीं बना"
            else -> "बना हुआ Wi-Fi Direct group अपेक्षित group से मेल नहीं खाता"
        }
        throw IllegalStateException("$detail। Retry करें।")
    }

    /**
     * Polls connection info with a single bounded loop shared by both UI flows.
     * Returns as soon as the group owner address is available.
     */
    @SuppressLint("MissingPermission")
    suspend fun awaitConnectionReady(timeoutMs: Long = CONNECTION_READY_TIMEOUT_MS): WifiP2pInfo {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val info = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { requestConnectionInfoOrNull() }
            if (info != null && info.groupFormed && info.groupOwnerAddress != null) return info
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            delay(minOf(POLL_INTERVAL_MS, remaining))
        }
        throw IllegalStateException("Wi-Fi Direct group से कनेक्शन नहीं बना। दोनों फ़ोन में Wi-Fi चालू करें और फिर कोशिश करें। (BUSY/ERROR के बाद साफ़ कर के Retry करें)")
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestGroupInfoOrNull(): android.net.wifi.p2p.WifiP2pGroup? =
        suspendCancellableCoroutine { continuation ->
            if (!hasRequiredPermissions()) {
                continuation.resumeWithException(SecurityException("Wi-Fi Direct permission नहीं मिली।"))
                return@suspendCancellableCoroutine
            }
            manager.requestGroupInfo(channel) { group ->
                if (continuation.isActive) continuation.resume(group)
            }
        }

    @SuppressLint("MissingPermission")
    private suspend fun requestConnectionInfoOrNull(): WifiP2pInfo? =
        suspendCancellableCoroutine { continuation ->
            if (!hasRequiredPermissions()) {
                continuation.resumeWithException(SecurityException("Wi-Fi Direct permission नहीं मिली।"))
                return@suspendCancellableCoroutine
            }
            manager.requestConnectionInfo(channel) { info ->
                if (continuation.isActive) continuation.resume(info)
            }
        }

    @SuppressLint("MissingPermission")
    private suspend fun requestPeersOrNull(): List<WifiP2pDevice>? =
        suspendCancellableCoroutine { continuation ->
            if (!hasRequiredPermissions()) {
                continuation.resumeWithException(SecurityException("Wi-Fi Direct permission नहीं मिली।"))
                return@suspendCancellableCoroutine
            }
            manager.requestPeers(channel) { peers ->
                if (continuation.isActive) continuation.resume(peers.deviceList.toList())
            }
        }

    @SuppressLint("MissingPermission")
    suspend fun requestGroupInfo(): android.net.wifi.p2p.WifiP2pGroup =
        suspendCancellableCoroutine { continuation ->
            if (!hasRequiredPermissions()) { continuation.resumeWithException(SecurityException("Wi-Fi Direct permission नहीं मिली।")); return@suspendCancellableCoroutine }
            manager.requestGroupInfo(channel) { group ->
                if (group != null) continuation.resume(group)
                else continuation.resumeWithException(IllegalStateException("Wi-Fi Direct group नहीं बना। Receiver पर दोबारा कोशिश करें।"))
            }
        }

    @SuppressLint("MissingPermission")
    suspend fun requestConnectionInfo(): WifiP2pInfo = suspendCancellableCoroutine { continuation ->
        if (!hasRequiredPermissions()) { continuation.resumeWithException(SecurityException("Wi-Fi Direct permission नहीं मिली।")); return@suspendCancellableCoroutine }
        manager.requestConnectionInfo(channel) { info ->
            if (info.groupFormed && info.groupOwnerAddress != null) continuation.resume(info)
            else continuation.resumeWithException(IllegalStateException("Wi-Fi Direct group से कनेक्शन नहीं बना। दोनों फ़ोन में Wi-Fi चालू करें और फिर कोशिश करें।"))
        }
    }

    private suspend fun retryAction(label: String, action: (WifiP2pManager.ActionListener) -> Unit) {
        if (!hasRequiredPermissions()) throw SecurityException("Wi-Fi Direct permission नहीं मिली。")
        var lastReason = WifiP2pManager.ERROR
        for (attempt in 0 until 6) {
            try {
                val result = withTimeoutOrNull(ACTION_TIMEOUT_MS) {
                    suspendCancellableCoroutine<Unit> { continuation ->
                        action(object : WifiP2pManager.ActionListener {
                            override fun onSuccess() { if (continuation.isActive) continuation.resume(Unit) }
                            override fun onFailure(reason: Int) {
                                lastReason = reason
                                if (continuation.isActive) continuation.resumeWithException(IllegalStateException(reasonText(reason)))
                            }
                        })
                    }
                }
                if (result == null) {
                    lastReason = WifiP2pManager.BUSY
                    if (attempt < 5) {
                        try { cancelPending() } catch (_: Exception) { }
                        delay(RETRY_DELAY_MS * (attempt + 1))
                        continue
                    }
                    throw IllegalStateException("Wi-Fi Direct में $label विफल: टाइमआउट। Retry दबाकर फिर कोशिश करें。")
                }
                return
            } catch (e: Exception) {
                val reason = when {
                    e.message?.contains("busy", ignoreCase = true) == true -> WifiP2pManager.BUSY
                    e.message?.contains("error", ignoreCase = true) == true || e.message?.contains("system", ignoreCase = true) == true -> WifiP2pManager.ERROR
                    else -> lastReason
                }
                lastReason = reason
                if (attempt == 5 || (reason != WifiP2pManager.BUSY && reason != WifiP2pManager.ERROR))
                    throw IllegalStateException("Wi-Fi Direct में $label विफल: ${reasonText(reason)}। Retry दबाकर फिर कोशिश करें。", e)
                try { cancelPending() } catch (_: Exception) { }
                delay(RETRY_DELAY_MS * (attempt + 1))
            }
        }
        throw IllegalStateException("Wi-Fi Direct में $label विफल: ${reasonText(lastReason)}। Retry दबाकर फिर कोशिश करें。")
    }

    private fun reasonText(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "unsupported"
        WifiP2pManager.BUSY -> "busy"
        WifiP2pManager.ERROR -> "system error"
        else -> "reason $reason"
    }

    private companion object {
        const val POLL_INTERVAL_MS = 200L
        const val PEER_POLL_INTERVAL_MS = 250L
        const val REQUEST_TIMEOUT_MS = 1_000L
        const val ACTION_TIMEOUT_MS = 5_000L
        const val GROUP_REMOVE_RETRY_DELAY_MS = 250L
        const val GROUP_READY_TIMEOUT_MS = 12_000L
        const val GROUP_CLEAR_TIMEOUT_MS = 2_000L
        const val CONNECTION_READY_TIMEOUT_MS = 30_000L
        const val PEER_DISCOVERY_TIMEOUT_MS = 8_000L
        const val PEER_DISCOVERY_SETTLE_TIMEOUT_MS = 3_000L
        const val RETRY_DELAY_MS = 800L
    }
}
