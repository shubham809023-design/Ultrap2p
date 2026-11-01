package com.ultrap2p.app

import android.net.wifi.p2p.WifiP2pDevice
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * QR-free session controller for the sender side.
 *
 * UI layer (NearbyDevicesScreen + HomeScreen) only calls [connectSenderSession]
 * and consumes progress through [onStage]. All Wi-Fi Direct and TCP work stays
 * inside WifiDirectManager / TcpTransport; no sockets live in the UI layer.
 */
internal object P2pSession {

    /** TCP port every UltraP2P receiver listens on (same value as TcpTransport.Server default). */
    const val TRANSFER_PORT = 45821

    data class SenderTarget(
        val goHost: String,
        val localBind: java.net.InetAddress,
        val sessionToken: String
    )

    /**
     * One-shot entry for a Nearby-device tap.
     *
     * Case A (no group): clean connect to the tapped device.
     * Case B (usable group already formed): reuse it — short readiness probe first,
     *     reusing the same manager jump-starts the handshake before any reset.
     * Case C (stale / wrong-device group): probe fails → safe reset → fresh connect.
     */
    @RequiresPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
    suspend fun connectSenderSession(
        manager: WifiDirectManager,
        device: WifiP2pDevice,
        onStage: (SendFlowStage, String) -> Unit = { _, _ -> }
    ): SenderTarget = withContext(Dispatchers.IO) {
        val token = newSessionToken()
        if (!manager.hasRequiredPermissions()) {
            throw IllegalStateException("Wi-Fi Direct permission नहीं मिली। Settings में अनुमति दें।")
        }

        // Case B probe: if a group already exists, awaitConnectionReady returns on the
        // first poll; a short timeout keeps the worst case bounded before any cleanup.
        val reused = try {
            manager.awaitConnectionReady(timeoutMs = 2_500L)
        } catch (_: Exception) {
            null
        }

        val connection = if (reused != null && reused.groupFormed && reused.groupOwnerAddress != null) {
            onStage(SendFlowStage.JOINING_GROUP, "पहले से जुड़े Wi-Fi Direct group का पुन: प्रयोग…")
            reused
        } else {
            // Case A / Case C: clear any stale local group, then connect by invitation.
            onStage(SendFlowStage.JOINING_GROUP, "Wi-Fi Direct connection शुरू किया जा रहा है…")
            try { manager.cancelPending() } catch (_: Exception) { }
            try { manager.resetGroup() } catch (_: Exception) { }
            delay(300)
            try { manager.discoverPeers() } catch (_: Exception) { }
            delay(250)
            manager.connect(device)
            // connect() is callback-based; group info broadcasts drive requestConnectionInfo.
            awaitConnectionInfo(manager, onStage)
        }

        val target = connection.groupOwnerAddress
            ?: throw IllegalStateException("Receiver का Group Owner IP नहीं मिला।")
        val local = WifiDirectAddress.awaitP2pLocalAddress()
            ?: throw IllegalStateException("Sender का Wi-Fi Direct IP नहीं मिला।")

        onStage(SendFlowStage.VERIFYING, "Receiver को पहचान जाँची जा रही है…")
        TcpTransport.handshake(target.hostAddress ?: "", TRANSFER_PORT, token, local)

        SenderTarget(target.hostAddress ?: "", local, token)
    }

    /**
     * Polls Wi-Fi Direct connection info until the group is formed.
     * announce: ORIGINAL awaitConnectionReady is used for re-probing; here we
     * keep an independent bounded loop so UI stage text can be emitted while
     * the system invitation dialog is pending on the receiver device.
     */
    private suspend fun awaitConnectionInfo(
        manager: WifiDirectManager,
        onStage: (SendFlowStage, String) -> Unit
    ): android.net.wifi.p2p.WifiP2pInfo {
        val info = manager.awaitConnectionReady(timeoutMs = 30_000L)
        onStage(SendFlowStage.JOINING_GROUP, "Wi-Fi Direct connection बन गया")
        return info
    }
}
