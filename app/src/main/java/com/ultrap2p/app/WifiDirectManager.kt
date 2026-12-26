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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Outcome of an application-level Wi-Fi Direct recovery run.
 *
 * This never represents a phone-wide Wi-Fi reset: only operations the app is
 * allowed to perform through the public WifiP2pManager API are included.
 */
data class WifiDirectResetResult(
    val success: Boolean,
    val discoveryWasRunning: Boolean,
    val groupWasPresent: Boolean,
    val message: String
)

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

    @Volatile
    private var closed = false

    private val mainHandler = android.os.Handler(Looper.getMainLooper())

    /**
     * Incremented for every connection-info query so a delayed disconnect
     * confirmation from an older query cannot override newer state.
     */
    @Volatile
    private var connectionCheckGeneration = 0

    /**
     * The platform reports a lost channel when the P2P service restarts (for example
     * after Wi-Fi is toggled). Reinitialize once so discovery/session calls keep working.
     */
    private val channelListener = WifiP2pManager.ChannelListener {
        if (!closed) {
            onStatus("Wi-Fi Direct channel lost; reinitializing…")
            reinitializeChannel()
        }
    }

    private var channel: WifiP2pManager.Channel =
        manager.initialize(appContext, Looper.getMainLooper(), channelListener)

    private var receiverRegistered = false
    private val groupLifecycleMutex = Mutex()

    @Volatile
    private var discoveryInFlight = false

    @Volatile
    private var discoveryStartedAt = 0L

    /**
     * Address of the peer whose connect() request is currently in flight.
     * A second connect() for the same peer while one is pending makes the
     * remote device show a fresh approval dialog and aborts the negotiation.
     */
    @Volatile
    private var connectInFlightAddress: String? = null

    /**
     * Timestamp of the last accepted connect() request. Used to suppress a second
     * request for the same peer for a short grace window without blocking a
     * deliberate retry after the group negotiation actually failed.
     */
    @Volatile
    private var connectInFlightAt = 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE,
                        -1
                    )
                    ConnectionDiagnostics.logEvent(
                        "broadcast",
                        "STATE_CHANGED wifiState=$state (${if (state == WifiP2pManager.WIFI_P2P_STATE_ENABLED) "ENABLED" else "DISABLED"})"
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
                    ConnectionDiagnostics.logEvent("broadcast", "PEERS_CHANGED -> requestPeers()")
                    requestPeers()
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    // NetworkInfo may be stale or absent on some Android builds.
                    // Ask the P2P manager for the actual current group state instead
                    // of assuming that this broadcast alone proves disconnection.
                    val networkInfo = intent.getParcelableExtra(
                        WifiP2pManager.EXTRA_NETWORK_INFO
                    ) as? android.net.NetworkInfo
                    ConnectionDiagnostics.logEvent(
                        "broadcast",
                        "CONNECTION_CHANGED networkInfoConnected=${networkInfo?.isConnected} " +
                            "detailedState=${networkInfo?.detailedState} -> requestConnectionInfo()"
                    )
                    requestConnectionInfoNow()
                }

                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    ConnectionDiagnostics.logEvent("broadcast", "THIS_DEVICE_CHANGED")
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
        if (receiverRegistered || closed) return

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

    fun close() {
        closed = true
        connectionCheckGeneration++
        mainHandler.removeCallbacksAndMessages(null)
        unregister()
        try {
            channel.close()
        } catch (_: Exception) {
        }
    }

    private fun reinitializeChannel() {
        if (closed) return
        try {
            channel.close()
        } catch (_: Exception) {
        }
        channel = try {
            manager.initialize(appContext, Looper.getMainLooper(), channelListener)
        } catch (e: Exception) {
            onStatus("Wi-Fi Direct channel reinitialize failed: ${e.message ?: "unknown error"}")
            return
        }
        onStatus("Wi-Fi Direct channel ready")
        if (receiverRegistered) requestConnectionInfoNow()
    }

    /**
     * Starts peer discovery. Concurrent requests are rejected locally instead of
     * letting the platform return BUSY for every rapid Refresh tap.
     *
     * @param onResult null on success, or the platform failure reason (for backoff).
     */
    @SuppressLint("MissingPermission")
    fun discoverPeers(onResult: ((Int?) -> Unit)? = null) {
        if (!hasRequiredPermissions()) {
            onStatus("Wi-Fi Direct permissions required")
            onResult?.invoke(WifiP2pManager.ERROR)
            return
        }
        if (discoveryInFlight) {
            val stale = SystemClock.elapsedRealtime() - discoveryStartedAt > DISCOVERY_STALE_MS
            if (!stale) {
                onResult?.invoke(WifiP2pManager.BUSY)
                return
            }
            discoveryInFlight = false
        }

        discoveryInFlight = true
        discoveryStartedAt = SystemClock.elapsedRealtime()
        try {
            manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    discoveryInFlight = false
                    onStatus("Wi-Fi Direct discovery started")
                    onResult?.invoke(null)
                }

                override fun onFailure(reason: Int) {
                    discoveryInFlight = false
                    if (reason == WifiP2pManager.BUSY) {
                        onStatus("Wi-Fi Direct discovery busy; retrying…")
                    } else {
                        onStatus("Wi-Fi Direct discovery failed: ${reasonText(reason)}")
                    }
                    onResult?.invoke(reason)
                }
            })
        } catch (e: Exception) {
            discoveryInFlight = false
            onStatus("Wi-Fi Direct discovery failed: ${e.message ?: reasonText(WifiP2pManager.ERROR)}")
            onResult?.invoke(WifiP2pManager.ERROR)
        }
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
            val list = peers.deviceList.toList()
            onPeers(list)
            ConnectionDiagnostics.logEvent(
                "peers",
                "requestPeers -> ${list.size} device(s): " +
                    list.joinToString { "${it.deviceName.ifBlank { "?" }}@${it.deviceAddress}(status=${it.status})" }
            )
            onStatus("Found ${peers.deviceList.size} Wi-Fi Direct device(s)")
        }
    }

    /**
     * Android 10–12 require a system location toggle (not just the runtime
     * permission) for Wi-Fi Direct discovery. Newer versions no longer do.
     */
    fun isSystemLocationEnabled(): Boolean {
        if (Build.VERSION.SDK_INT >= 33) return true
        return try {
            val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            lm?.isLocationEnabled ?: true
        } catch (_: Exception) {
            true
        }
    }

    /**
     * Suspending connect request with bounded retries.
     *
     * Returns null when the platform accepted the request (or when the
     * ActionListener timed out while the request may already be pending), or the
     * last failure reason code when every retry was exhausted.
     *
     * IMPORTANT: stopping discovery before connect() clears the framework's peer
     * list on many OEM stacks, which makes the following connect() fail with
     * BUSY/ERROR. This function never calls [stopPeerDiscovery]; on a NOT_FOUND
     * failure it refreshes discovery and waits for the peer to reappear first.
     */
    @SuppressLint("MissingPermission")
    suspend fun connectDirect(device: WifiP2pDevice): Int? {
        if (!hasRequiredPermissions()) {
            throw SecurityException("Wi-Fi Direct permission नहीं मिली।")
        }

        val address = device.deviceAddress ?: ""
        if (address.isBlank()) {
            ConnectionDiagnostics.logWarning("connect", "connectDirect() aborted: peer has no deviceAddress")
            return WifiP2pManager.ERROR
        }

        // Never let the same peer have two overlapping connect() requests. The
        // grace window is long enough to cover the remote approval dialog but
        // short enough to allow a deliberate retry after a failed negotiation.
        val now = SystemClock.elapsedRealtime()
        if (isConnectStillInFlight(
                connectInFlightAddress,
                connectInFlightAt,
                now,
                address,
                CONNECT_IN_FLIGHT_GRACE_MS
            )
        ) {
            ConnectionDiagnostics.logWarning(
                "connect",
                "connectDirect() suppressed: already in flight for ${device.deviceName} ($address)"
            )
            return null
        }

        val config = WifiP2pConfig().apply {
            deviceAddress = address
            // 0 = least inclination to be Group Owner (GROUP_OWNER_INTENT_MIN);
            // the receiver owns the group.
            groupOwnerIntent = SENDER_GROUP_OWNER_INTENT
        }

        onStatus("Connecting to ${device.deviceName}...")
        var lastReason: Int? = null

        for (attempt in 1..CONNECT_MAX_ATTEMPTS) {
            connectInFlightAddress = address
            connectInFlightAt = SystemClock.elapsedRealtime()
            val startedAt = SystemClock.elapsedRealtime()

            ConnectionDiagnostics.logEvent(
                "connect",
                "connect() attempt=$attempt/$CONNECT_MAX_ATTEMPTS -> name=${device.deviceName} " +
                    "address=$address groupOwnerIntent=$SENDER_GROUP_OWNER_INTENT"
            )

            val failure = requestConnect(address, config, startedAt)
            if (failure == null) {
                // Accepted, or the listener timed out while the system dialog may
                // still be pending. Keep the in-flight mark and let the caller wait.
                connectInFlightAt = SystemClock.elapsedRealtime()
                ConnectionDiagnostics.logEvent(
                    "connect",
                    "connect() submitted for $address (attempt=$attempt)"
                )
                return null
            }

            lastReason = failure
            val action = nextConnectAction(failureKind(failure), attempt, CONNECT_MAX_ATTEMPTS)
            ConnectionDiagnostics.logWarning(
                "connect",
                "connect() failed attempt=$attempt reason=${reasonText(failure)}($failure) action=$action"
            )

            // Clear the in-flight mark before backing off so the retry is allowed.
            connectInFlightAddress = null
            connectInFlightAt = 0L

            when (action) {
                ConnectRetryAction.FAIL_FATAL, ConnectRetryAction.GIVE_UP -> return failure
                ConnectRetryAction.RETRY_SOON -> {
                    onStatus("Wi-Fi Direct busy; retrying…")
                    delay(CONNECT_BUSY_RETRY_DELAY_MS * attempt)
                }
                ConnectRetryAction.REFRESH_PEERS_AND_RETRY -> {
                    onStatus("Device list refresh करके फिर कोशिश हो रही है…")
                    // Keep discovery running; only ask the framework to rescan.
                    discoverPeers()
                    val visible = awaitPeerInList(address, CONNECT_PEER_REFRESH_TIMEOUT_MS)
                    ConnectionDiagnostics.logEvent(
                        "connect",
                        "peer refresh before retry: visible=$visible address=$address"
                    )
                    requestPeers()
                    if (!visible) delay(CONNECT_REFRESH_SETTLE_MS)
                }
            }
        }

        return lastReason ?: WifiP2pManager.ERROR
    }

    /** One connect() round-trip. Null means accepted or listener timeout. */
    @SuppressLint("MissingPermission")
    private suspend fun requestConnect(
        address: String,
        config: WifiP2pConfig,
        startedAt: Long
    ): Int? {
        var callbackReceived = false
        var failureReason: Int? = null

        withTimeoutOrNull(ACTION_TIMEOUT_MS) {
            suspendCancellableCoroutine<Unit> { continuation ->
                try {
                    manager.connect(channel, config, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            callbackReceived = true
                            failureReason = null
                            ConnectionDiagnostics.logEvent(
                                "connect",
                                "connect() onSuccess after ${SystemClock.elapsedRealtime() - startedAt} ms for $address"
                            )
                            if (continuation.isActive) continuation.resume(Unit)
                        }

                        override fun onFailure(reason: Int) {
                            callbackReceived = true
                            failureReason = reason
                            ConnectionDiagnostics.logWarning(
                                "connect",
                                "connect() onFailure after ${SystemClock.elapsedRealtime() - startedAt} ms " +
                                    "for $address reason=${reasonText(reason)}($reason)"
                            )
                            if (continuation.isActive) continuation.resume(Unit)
                        }
                    })
                } catch (e: Exception) {
                    callbackReceived = true
                    failureReason = WifiP2pManager.ERROR
                    ConnectionDiagnostics.logWarning(
                        "connect",
                        "connect() threw after ${SystemClock.elapsedRealtime() - startedAt} ms: ${e.message}"
                    )
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
        }

        if (!callbackReceived) {
            ConnectionDiagnostics.logWarning(
                "connect",
                "connect() ActionListener timeout after ${SystemClock.elapsedRealtime() - startedAt} ms " +
                    "for $address; treated as submitted"
            )
            return null
        }
        return failureReason
    }

    /** Bounded wait until [address] is present in the framework peer list. */
    @SuppressLint("MissingPermission")
    private suspend fun awaitPeerInList(address: String, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val peers = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                suspendCancellableCoroutine<WifiP2pDeviceList?> { continuation ->
                    manager.requestPeers(channel) { list ->
                        if (continuation.isActive) continuation.resume(list)
                    }
                }
            }
            if (peers?.deviceList?.any { it.deviceAddress.equals(address, ignoreCase = true) } == true) {
                return true
            }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return false
            delay(minOf(PEER_POLL_INTERVAL_MS, remaining))
        }
    }

    private fun failureKind(reason: Int): P2pFailureKind = when (reason) {
        WifiP2pManager.BUSY -> P2pFailureKind.BUSY
        WifiP2pManager.ERROR -> P2pFailureKind.NOT_FOUND
        WifiP2pManager.P2P_UNSUPPORTED -> P2pFailureKind.UNSUPPORTED
        else -> P2pFailureKind.OTHER
    }

    fun reasonDescription(reason: Int): String = reasonText(reason)

    /**
     * Fast one-shot query for current connection state without polling loops.
     */
    @SuppressLint("MissingPermission")
    suspend fun getCurrentConnectionInfo(): WifiP2pInfo? = try {
        withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            requestConnectionInfoOrNull()
        }.also { info ->
            ConnectionDiagnostics.logEvent(
                "connectionInfo",
                "getCurrentConnectionInfo groupFormed=${info?.groupFormed} " +
                    "isGroupOwner=${info?.isGroupOwner} goAddress=${info?.groupOwnerAddress?.hostAddress ?: "null"}"
            )
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /**
     * Fast one-shot query for current group state without polling loops.
     */
    @SuppressLint("MissingPermission")
    suspend fun getCurrentGroupInfo(): android.net.wifi.p2p.WifiP2pGroup? = try {
        withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            requestGroupInfoOrNull()
        }.also { group ->
            ConnectionDiagnostics.logEvent(
                "group",
                "getCurrentGroupInfo networkName=${group?.networkName} " +
                    "isGroupOwner=${group?.isGroupOwner} owner=${group?.owner?.deviceName}" +
                    "@${group?.owner?.deviceAddress} clients=${group?.clientList?.size ?: 0}"
            )
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    @SuppressLint("MissingPermission")
    fun requestConnectionInfoNow() {
        if (!hasRequiredPermissions()) {
            onStatus("Wi-Fi Direct permissions required")
            return
        }

        val generation = ++connectionCheckGeneration
        queryConnectionState(generation, confirmAttempt = 0)
    }

    /**
     * CONNECTION_CHANGED also fires while a group is being negotiated or while a
     * client briefly leaves. A single "not formed" result is not proof of a
     * disconnect, so re-query a few times AND check group info before tearing
     * down the receiver's TCP server.
     */
    @SuppressLint("MissingPermission")
    private fun queryConnectionState(generation: Int, confirmAttempt: Int) {
        if (generation != connectionCheckGeneration) return
        manager.requestConnectionInfo(channel) { info: WifiP2pInfo ->
            if (generation != connectionCheckGeneration) return@requestConnectionInfo
            ConnectionDiagnostics.logEvent(
                "connectionInfo",
                "groupFormed=${info.groupFormed} isGroupOwner=${info.isGroupOwner} " +
                    "groupOwnerAddress=${info.groupOwnerAddress?.hostAddress ?: "null"} " +
                    "generation=$generation attempt=$confirmAttempt"
            )
            if (info.groupFormed && info.groupOwnerAddress != null) {
                onConnected(info.groupOwnerAddress, info.isGroupOwner)
                onStatus(
                    if (info.isGroupOwner) {
                        "Connected: this phone is Group Owner"
                    } else {
                        "Connected: remote phone is Group Owner"
                    }
                )
                return@requestConnectionInfo
            }

            if (confirmAttempt < DISCONNECT_CONFIRM_ATTEMPTS) {
                ConnectionDiagnostics.logWarning(
                    "connectionInfo",
                    "not formed; re-check (${confirmAttempt + 1}/$DISCONNECT_CONFIRM_ATTEMPTS) " +
                        "in ${DISCONNECT_CONFIRM_DELAY_MS} ms (generation=$generation)"
                )
                mainHandler.postDelayed({
                    queryConnectionState(generation, confirmAttempt + 1)
                }, DISCONNECT_CONFIRM_DELAY_MS)
                return@requestConnectionInfo
            }

            // Connection info stayed empty. If a group still exists, negotiation
            // may simply be slow; do not tear down a live receiver server on a
            // transient CONNECTION_CHANGED broadcast.
            manager.requestGroupInfo(channel) { group ->
                if (generation != connectionCheckGeneration) return@requestGroupInfo
                if (group != null) {
                    ConnectionDiagnostics.logWarning(
                        "connectionInfo",
                        "no connection info but group still exists (network=${group.networkName}); " +
                            "keeping session alive (generation=$generation)"
                    )
                } else {
                    ConnectionDiagnostics.logWarning(
                        "connectionInfo",
                        "disconnect confirmed: no connection info and no group (generation=$generation)"
                    )
                    onDisconnected()
                    onStatus("Wi-Fi Direct disconnected")
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun createGroup(): Unit = createGroupInternal(null)

    @SuppressLint("MissingPermission")
    suspend fun createGroup(config: WifiP2pConfig): Unit = createGroupInternal(config)

    /**
     * Single owner of group cleanup. Every create request clears a stale group and
     * verifies that it is actually gone before asking the platform for a new one.
     */
    private suspend fun createGroupInternal(config: WifiP2pConfig?) {
        if (!hasRequiredPermissions()) throw SecurityException("Wi-Fi Direct permission नहीं मिली।")
        groupLifecycleMutex.withLock {
            ConnectionDiagnostics.logEvent(
                "group",
                "createGroup() start (config=${if (config == null) "default/autonomous" else "explicit"})"
            )
            cleanupForNewGroup()
            createGroupWithRetry(config)
            ConnectionDiagnostics.logEvent("group", "createGroup() confirmed")
        }
    }

    /**
     * createGroup() can (a) report BUSY while the old group is still tearing down,
     * (b) never deliver a callback, or (c) deliver a callback after the group was
     * actually created. A fixed 5 s timeout with cancelConnect() between attempts
     * made all three cases worse, so this uses a longer timeout and verifies the
     * real group state before retrying.
     */
    @SuppressLint("MissingPermission")
    private suspend fun createGroupWithRetry(config: WifiP2pConfig?) {
        var lastReason = WifiP2pManager.ERROR
        for (attempt in 1..GROUP_CREATE_ATTEMPTS) {
            var callbackReceived = false
            var failure: Int? = null

            withTimeoutOrNull(GROUP_ACTION_TIMEOUT_MS) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    try {
                        val listener = object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                callbackReceived = true
                                failure = null
                                if (continuation.isActive) continuation.resume(Unit)
                            }

                            override fun onFailure(reason: Int) {
                                callbackReceived = true
                                failure = reason
                                if (continuation.isActive) continuation.resume(Unit)
                            }
                        }
                        if (config == null) {
                            manager.createGroup(channel, listener)
                        } else {
                            manager.createGroup(channel, config, listener)
                        }
                    } catch (e: Exception) {
                        callbackReceived = true
                        failure = WifiP2pManager.ERROR
                        ConnectionDiagnostics.logWarning(
                            "group",
                            "createGroup() threw on attempt=$attempt: ${e.message}"
                        )
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
            }

            if (callbackReceived && failure == null) return

            // Timeout may still have created the group; never create a second one.
            if (!callbackReceived) {
                val group = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { requestGroupInfoOrNull() }
                if (group != null && group.isGroupOwner) {
                    ConnectionDiagnostics.logEvent(
                        "group",
                        "createGroup() callback timed out but group is ready network=${group.networkName}"
                    )
                    return
                }
                lastReason = WifiP2pManager.BUSY
            } else {
                lastReason = failure ?: WifiP2pManager.ERROR
                if (lastReason == WifiP2pManager.P2P_UNSUPPORTED) {
                    throw IllegalStateException("यह फ़ोन Wi-Fi Direct Group नहीं बना सकता।")
                }
            }

            ConnectionDiagnostics.logWarning(
                "group",
                "createGroup() attempt=$attempt failed reason=${reasonText(lastReason)}"
            )
            if (attempt < GROUP_CREATE_ATTEMPTS) {
                connectInFlightAddress = null
                connectInFlightAt = 0L
                delay(RETRY_DELAY_MS * attempt)
                // Do not cancelPending() here: it can abort a group that is about
                // to be created, which is the root cause of the createGroup loop.
            }
        }
        throw IllegalStateException(
            "Wi-Fi Direct group नहीं बना (${reasonText(lastReason)})। Retry दबाकर फिर कोशिश करें।"
        )
    }

    private suspend fun cleanupForNewGroup() {
        ConnectionDiagnostics.logEvent("group", "cleanupForNewGroup(): cancelPending + removeGroup")
        cancelPending()
        removeGroup()
        if (!awaitGroupCleared(GROUP_CLEAR_TIMEOUT_MS)) {
            // Some OEM stacks keep reporting a stale group long after it was
            // removed. Failing here made the receiver unusable; retry removal
            // once, then let createGroup() itself surface a real problem.
            ConnectionDiagnostics.logWarning(
                "group",
                "Old group still reported after ${GROUP_CLEAR_TIMEOUT_MS} ms; forcing a second removal"
            )
            removeGroup()
            if (!awaitGroupCleared(GROUP_CLEAR_TIMEOUT_MS)) {
                ConnectionDiagnostics.logWarning(
                    "group",
                    "Old group still reported; proceeding and letting createGroup() decide"
                )
            }
        } else {
            ConnectionDiagnostics.logEvent("group", "Old group cleared")
        }
    }

    /**
     * Best-effort group removal. Android reports ERROR when no group exists,
     * which must not cause unnecessary retry delays.
     */
    @SuppressLint("MissingPermission")
    suspend fun removeGroup() {
        if (!hasRequiredPermissions()) return
        ConnectionDiagnostics.logEvent("group", "removeGroup() requested")
        val first = removeGroupOnce()
        ConnectionDiagnostics.logEvent("group", "removeGroup() first result=${first?.let { reasonText(it) } ?: "cleared"}")
        if (first == WifiP2pManager.BUSY) {
            delay(RETRY_DELAY_MS)
            val second = removeGroupOnce()
            ConnectionDiagnostics.logEvent("group", "removeGroup() retry result=${second?.let { reasonText(it) } ?: "cleared"}")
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
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /**
     * Waits (bounded) until the system no longer reports a formed group.
     *
     * @return true only when the platform explicitly reported "no group". A request
     * timeout is not proof that cleanup succeeded and therefore returns false.
     */
    @SuppressLint("MissingPermission")
    suspend fun awaitGroupCleared(timeoutMs: Long = GROUP_CLEAR_TIMEOUT_MS): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            var callbackReceived = false
            val group = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                requestGroupInfoOrNull().also { callbackReceived = true }
            }
            if (callbackReceived && group == null) return true
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return false
            delay(minOf(POLL_INTERVAL_MS, remaining))
        }
    }

    /** Clears stale connects/groups and waits for the group state to actually settle. */
    @SuppressLint("MissingPermission")
    suspend fun resetGroup() {
        if (!hasRequiredPermissions()) throw SecurityException("Wi-Fi Direct permission नहीं मिली।")
        ConnectionDiagnostics.logEvent("group", "resetGroup() start")
        groupLifecycleMutex.withLock {
            cleanupForNewGroup()
        }
        ConnectionDiagnostics.logEvent("group", "resetGroup() done")
    }

    /**
     * Maximum safe, application-level Wi-Fi Direct recovery.
     *
     * Sequence (serialized, single-flight): stop discovery -> cancel a pending
     * connect -> remove an existing group and wait until it is really gone ->
     * clear transient state -> leave the manager idle. It never creates a group,
     * never connects to a peer and never starts discovery again, so the user
     * always begins a fresh connection manually afterwards.
     *
     * This cannot reset the phone's entire Wi-Fi subsystem; Android exposes only
     * the per-app Wi-Fi Direct operations used here.
     */
    @SuppressLint("MissingPermission")
    suspend fun resetWifiDirect(): WifiDirectResetResult {
        if (!RESET_IN_PROGRESS.compareAndSet(false, true)) {
            ConnectionDiagnostics.logWarning("reset", "Reset ignored: another reset is already running")
            return WifiDirectResetResult(
                success = false,
                discoveryWasRunning = discoveryInFlight,
                groupWasPresent = false,
                message = "Wi-Fi Direct reset पहले से चल रहा है। पूरा होने का इंतजार करें।"
            )
        }
        try {
            ConnectionDiagnostics.logEvent("reset", "Reset requested")
            if (!hasRequiredPermissions()) {
                ConnectionDiagnostics.logWarning("reset", "Aborted: Wi-Fi Direct permissions missing")
                return WifiDirectResetResult(
                    success = false,
                    discoveryWasRunning = false,
                    groupWasPresent = false,
                    message = "Wi-Fi Direct permission नहीं मिली। Settings में अनुमति देकर फिर Reset करें।"
                )
            }

            // Delayed connection-info confirmations from before the reset must not
            // be able to override the clean state established below.
            connectionCheckGeneration++

            // Step 1: stop peer discovery.
            val discoveryWasRunning = discoveryInFlight
            ConnectionDiagnostics.logEvent(
                "reset",
                "Discovery state before reset: running=$discoveryWasRunning startedAt=$discoveryStartedAt"
            )
            val discoveryStopped = stopDiscoveryAwait()
            discoveryInFlight = false
            discoveryStartedAt = 0L
            ConnectionDiagnostics.logEvent(
                "reset",
                "Discovery stopped/cancelled: attempted=true result=$discoveryStopped"
            )

            // Step 2: cancel a pending connect request.
            ConnectionDiagnostics.logEvent("reset", "Cancelling pending connection attempt")
            connectInFlightAddress = null
            connectInFlightAt = 0L
            cancelPending()
            ConnectionDiagnostics.logEvent("reset", "Pending connection state cleared")

            // Step 3: remove an existing group, serialized against group creation.
            var groupWasPresent = false
            var groupRemoved = true
            groupLifecycleMutex.withLock {
                val group = getCurrentGroupInfo()
                groupWasPresent = group != null
                ConnectionDiagnostics.logEvent(
                    "reset",
                    "Existing group: " + (group?.let {
                        "networkName=${it.networkName} isGroupOwner=${it.isGroupOwner} clients=${it.clientList?.size ?: 0}"
                    } ?: "none")
                )
                if (group != null) {
                    removeGroup()
                    groupRemoved = awaitGroupCleared(GROUP_CLEAR_TIMEOUT_MS)
                    if (!groupRemoved) {
                        ConnectionDiagnostics.logWarning(
                            "reset",
                            "Group still reported after ${GROUP_CLEAR_TIMEOUT_MS} ms; forcing a second removal"
                        )
                        removeGroup()
                        groupRemoved = awaitGroupCleared(GROUP_CLEAR_TIMEOUT_MS)
                    }
                }
            }
            ConnectionDiagnostics.logEvent(
                "reset",
                "Group removal result: present=$groupWasPresent removed=$groupRemoved"
            )

            // Step 4/5: final clean idle state. No auto-reconnect, no discovery.
            connectInFlightAddress = null
            connectInFlightAt = 0L
            discoveryInFlight = false
            discoveryStartedAt = 0L
            ConnectionDiagnostics.logEvent(
                "reset",
                "Final recovery state: pendingConnect=none discoveryRunning=false " +
                    "groupPresent=${!groupRemoved}"
            )

            return WifiDirectResetResult(
                success = groupRemoved,
                discoveryWasRunning = discoveryWasRunning,
                groupWasPresent = groupWasPresent,
                message = if (groupRemoved) {
                    "Wi-Fi Direct reset complete"
                } else {
                    "Wi-Fi Direct group अभी भी हटा नहीं जा सका (system busy)। कुछ सेकंड बाद फिर Reset करें।"
                }
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ConnectionDiagnostics.logWarning(
                "reset",
                "Reset failed: ${e.message ?: e.javaClass.simpleName}"
            )
            return WifiDirectResetResult(
                success = false,
                discoveryWasRunning = discoveryInFlight,
                groupWasPresent = false,
                message = "Wi-Fi Direct reset पूरा नहीं हो सका: ${e.message ?: e.javaClass.simpleName}"
            )
        } finally {
            RESET_IN_PROGRESS.set(false)
            ConnectionDiagnostics.logEvent("reset", "Reset operation finished (single-flight released)")
        }
    }

    /**
     * Stops discovery and waits (bounded) for the platform callback so the reset
     * sequence does not remove the group while discovery is still winding down.
     * ERROR/BUSY here normally mean "nothing was running" and are treated as stopped.
     */
    @SuppressLint("MissingPermission")
    private suspend fun stopDiscoveryAwait(): Boolean {
        if (!hasRequiredPermissions()) return false
        return try {
            withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                suspendCancellableCoroutine<Boolean> { c ->
                    manager.stopPeerDiscovery(channel, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            ConnectionDiagnostics.logEvent("reset", "stopPeerDiscovery() onSuccess")
                            if (c.isActive) c.resume(true)
                        }

                        override fun onFailure(reason: Int) {
                            val treatedAsStopped = reason != WifiP2pManager.P2P_UNSUPPORTED
                            ConnectionDiagnostics.logEvent(
                                "reset",
                                "stopPeerDiscovery() onFailure reason=${reasonText(reason)} " +
                                    "treatedAsStopped=$treatedAsStopped"
                            )
                            if (c.isActive) c.resume(treatedAsStopped)
                        }
                    })
                }
            } ?: run {
                ConnectionDiagnostics.logWarning(
                    "reset",
                    "stopPeerDiscovery() callback timeout; clearing local discovery state anyway"
                )
                true
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun cancelPending() {
        ConnectionDiagnostics.logEvent("connect", "cancelConnect() requested")
        try {
            withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                suspendCancellableCoroutine<Unit> { c ->
                    manager.cancelConnect(channel, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            ConnectionDiagnostics.logEvent("connect", "cancelConnect() onSuccess")
                            if (c.isActive) c.resume(Unit)
                        }

                        override fun onFailure(reason: Int) {
                            ConnectionDiagnostics.logEvent("connect", "cancelConnect() onFailure reason=${reasonText(reason)}")
                            if (c.isActive) c.resume(Unit)
                        }
                    })
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            // Allow a deliberate retry after the pending request was cancelled.
            connectInFlightAddress = null
            connectInFlightAt = 0L
        }
    }

    /**
     * Polls process-local group state until our group is formed and owned by us.
     */
    @SuppressLint("MissingPermission")
    suspend fun awaitGroupReady(
        expectedName: String? = null,
        timeoutMs: Long = GROUP_READY_TIMEOUT_MS
    ): android.net.wifi.p2p.WifiP2pGroup {
        ConnectionDiagnostics.logEvent(
            "group",
            "awaitGroupReady() start expectedName=$expectedName timeoutMs=$timeoutMs"
        )
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var lastGroup: android.net.wifi.p2p.WifiP2pGroup? = null
        while (true) {
            val group = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { requestGroupInfoOrNull() }
            if (group != null) {
                lastGroup = group
                if (group.isGroupOwner && (expectedName.isNullOrBlank() || group.networkName == expectedName)) {
                    ConnectionDiagnostics.logEvent(
                        "group",
                        "awaitGroupReady() ready networkName=${group.networkName} " +
                            "isGroupOwner=${group.isGroupOwner} clients=${group.clientList?.size ?: 0}"
                    )
                    return group
                }
            }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            delay(minOf(POLL_INTERVAL_MS, remaining))
        }
        val observed = lastGroup
        ConnectionDiagnostics.logWarning(
            "group",
            "awaitGroupReady() timed out; lastGroup networkName=${observed?.networkName} " +
                "isGroupOwner=${observed?.isGroupOwner}"
        )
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
        ConnectionDiagnostics.logEvent("connectionInfo", "awaitConnectionReady() start timeoutMs=$timeoutMs")
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val info = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { requestConnectionInfoOrNull() }
            if (info != null && info.groupFormed && info.groupOwnerAddress != null) {
                ConnectionDiagnostics.logEvent(
                    "connectionInfo",
                    "awaitConnectionReady() ready groupFormed=${info.groupFormed} " +
                        "isGroupOwner=${info.isGroupOwner} goAddress=${info.groupOwnerAddress?.hostAddress}"
                )
                return info
            }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            delay(minOf(POLL_INTERVAL_MS, remaining))
        }
        ConnectionDiagnostics.logWarning(
            "connectionInfo",
            "awaitConnectionReady() timed out after $timeoutMs ms"
        )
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



    private fun reasonText(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "unsupported"
        WifiP2pManager.BUSY -> "busy"
        WifiP2pManager.ERROR -> "system error"
        else -> "reason $reason"
    }

    private companion object {
        /**
         * Process-wide single-flight guard: even if two manager instances exist
         * (Home creates a short-lived recovery manager), only one reset can run.
         */
        val RESET_IN_PROGRESS = AtomicBoolean(false)

        /**
         * WifiP2pConfig.groupOwnerIntent 0..15 maps to GROUP_OWNER_INTENT_MIN
         * (0 = least inclination to be Group Owner) and GROUP_OWNER_INTENT_MAX
         * (15 = most inclination), per the official WifiP2pConfig docs. The
         * receiver owns the group, so the sender must advertise the weakest
         * intent (0): a higher value lets the sender win the GO negotiation,
         * after which P2pSession correctly rejects the broken role contract
         * but the transfer can never start.
         */
        const val SENDER_GROUP_OWNER_INTENT = 0
        const val POLL_INTERVAL_MS = 200L
        const val PEER_POLL_INTERVAL_MS = 250L
        const val REQUEST_TIMEOUT_MS = 1_000L
        const val ACTION_TIMEOUT_MS = 5_000L
        const val GROUP_REMOVE_RETRY_DELAY_MS = 250L
        const val GROUP_READY_TIMEOUT_MS = 20_000L
        const val GROUP_CLEAR_TIMEOUT_MS = 5_000L
        const val GROUP_ACTION_TIMEOUT_MS = 15_000L
        const val GROUP_CREATE_ATTEMPTS = 3
        const val CONNECTION_READY_TIMEOUT_MS = 30_000L
        const val PEER_DISCOVERY_TIMEOUT_MS = 8_000L
        const val PEER_DISCOVERY_SETTLE_TIMEOUT_MS = 3_000L
        const val DISCOVERY_STALE_MS = 12_000L
        const val RETRY_DELAY_MS = 800L
        const val CONNECT_MAX_ATTEMPTS = 3
        const val CONNECT_BUSY_RETRY_DELAY_MS = 900L
        const val CONNECT_PEER_REFRESH_TIMEOUT_MS = 3_000L
        const val CONNECT_REFRESH_SETTLE_MS = 700L
        const val CONNECT_IN_FLIGHT_GRACE_MS = 20_000L
        const val DISCONNECT_CONFIRM_DELAY_MS = 1_500L
        const val DISCONNECT_CONFIRM_ATTEMPTS = 3
    }
}
