package com.ultrap2p.app

import android.net.wifi.p2p.WifiP2pDevice
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.InetAddress

/**
 * QR-free session controller for the sender side.
 *
 * Intentional Features:
 * - QR-free Wi-Fi Direct peer selection (no QR scanner or manual IP entry).
 * - Receiver-owns-group contract: sender connects with groupOwnerIntent = 0
 *   and validates `!connection.isGroupOwner` before opening TCP.
 * - Conservative group reuse via `decideGroupReuse` only with positive evidence.
 * - Bounded 15s TCP handshake probe (`HELLO`/`HELLO_OK`) that never destroys a
 *   healthy P2P group on transient probe failure.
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
     * Canonical role contract: the receiver creates and owns the Wi-Fi Direct
     * group; the sender joins it as a client. A formed group owned by the sender
     * is treated as stale and cleaned up instead of guessing a hardcoded client IP.
     */
    suspend fun connectSenderSession(
        manager: WifiDirectManager,
        device: WifiP2pDevice,
        onStage: (SendFlowStage, String) -> Unit = { _, _ -> }
    ): SenderTarget = withContext(Dispatchers.IO) {
        val token = newSessionToken()
        ConnectionDiagnostics.logStage(1, "Device selected", "Device: ${device.deviceName} (${device.deviceAddress})")

        if (!manager.hasRequiredPermissions()) {
            val err = IllegalStateException("Wi-Fi Direct permission नहीं मिली। Settings में अनुमति दें।")
            ConnectionDiagnostics.logFailure(1, "Permission check", err)
            throw err
        }

        val existingConn = manager.getCurrentConnectionInfo()
        val isGroupFormed = existingConn != null &&
            existingConn.groupFormed &&
            existingConn.groupOwnerAddress != null

        if (existingConn != null && isGroupFormed) {
            val senderOwnsGroup = existingConn.isGroupOwner

            // Group info can lag the connection broadcast by a moment. Re-query
            // once before deciding that an apparently formed group is stale.
            var group = manager.getCurrentGroupInfo()
            if (group == null) {
                delay(400L)
                group = manager.getCurrentGroupInfo()
            }

            val decision = if (group == null) {
                GroupReuseDecision.RESET
            } else {
                decideGroupReuse(
                    senderIsGroupOwner = senderOwnsGroup,
                    ownerAddress = group.owner?.deviceAddress,
                    clientAddresses = group.clientList?.map { it.deviceAddress },
                    networkName = group.networkName,
                    ownerName = group.owner?.deviceName,
                    targetAddress = device.deviceAddress ?: "",
                    targetName = device.deviceName ?: ""
                )
            }

            if (decision == GroupReuseDecision.REUSE) {
                val goAddress = existingConn.groupOwnerAddress
                val targetIp = goAddress?.hostAddress
                if (targetIp.isNullOrBlank()) {
                    throw IllegalStateException("Receiver का Group Owner IP नहीं मिला। Retry करें।")
                }
                onStage(SendFlowStage.JOINING_GROUP, "पहले से जुड़े Wi-Fi Direct group का पुन: प्रयोग…")
                ConnectionDiagnostics.logStage(
                    3,
                    "Reusing existing group",
                    "target=$targetIp, senderIsGroupOwner=$senderOwnsGroup"
                )

                val local = WifiDirectAddress.awaitP2pLocalAddress(
                    timeoutMs = 8_000L,
                    groupOwnerAddress = goAddress
                )
                if (local == null) {
                    // Never tear down a group that may be healthy just because the
                    // local address has not been assigned yet.
                    val err = IllegalStateException(
                        "मौजूदा Wi-Fi Direct group पर local IP नहीं मिला। Wi-Fi बंद/चालू करके Retry करें।"
                    )
                    ConnectionDiagnostics.logFailure(6, "Local P2P address resolution (existing group)", err)
                    throw err
                }

                val handshakeError = awaitTcpHandshake(targetIp, local, token, onStage)
                if (handshakeError != null) {
                    val err = IllegalStateException(
                        "Receiver से संपर्क नहीं हो पाया (${handshakeError.message ?: "टाइमआउट"})। " +
                            "मौजूदा Wi-Fi Direct group सुरक्षित रखा गया है; Receiver पर Receive स्क्रीन खोलकर Retry करें।",
                        handshakeError
                    )
                    ConnectionDiagnostics.logFailure(10, "TCP handshake (existing group)", err, targetIp = targetIp)
                    throw err
                }

                ConnectionDiagnostics.logStage(11, "Sender connection ready (reused group)", "Host: $targetIp, Local: ${local.hostAddress}")
                return@withContext SenderTarget(targetIp, local, token)
            }

            // The group belongs to another device (or to the sender, which violates
            // the receiver-owns-group contract). Clean it before a fresh connection.
            ConnectionDiagnostics.logStage(3, "Stale Wi-Fi Direct group; cleaning before reconnect")
            try { manager.resetGroup() } catch (_: Exception) { }
        } else {
            // No formed connection. A leftover owner-only group can make the next
            // connect() fail with BUSY on several OEM stacks; clear it first.
            val staleGroup = manager.getCurrentGroupInfo()
            if (staleGroup != null) {
                ConnectionDiagnostics.logStage(3, "Leftover Wi-Fi Direct group; cleaning before connect")
                try { manager.resetGroup() } catch (_: Exception) { }
            }
        }

        // Fresh connection flow: submit exactly one connect request for the peer
        // that was selected. The device address must be preserved verbatim.
        onStage(SendFlowStage.JOINING_GROUP, "Wi-Fi Direct connection शुरू किया जा रहा है…")
        ConnectionDiagnostics.logStage(
            2,
            "Wi-Fi Direct connection request submitted",
            "peer=${device.deviceName} address=${device.deviceAddress} " +
                "receiverOwnsGroupContract=true"
        )
        val connectFailure = manager.connectDirect(device)
        if (connectFailure != null) {
            val err = IllegalStateException(
                "Wi-Fi Direct connection विफल: ${manager.reasonDescription(connectFailure)}। " +
                    "Receiver पर Receive स्क्रीन खुली रखें और फिर Retry करें।"
            )
            ConnectionDiagnostics.logFailure(
                2,
                "Wi-Fi Direct connection request",
                err,
                details = "Reason: ${manager.reasonDescription(connectFailure)}"
            )
            throw err
        }

        // A successful connect() callback means the request was submitted, not
        // that group negotiation has finished. Never automatically issue a second
        // connect() after a wait timeout: Android may still be showing the first
        // invitation/negotiation, and a duplicate request can restart that dialog.
        // Let the user retry explicitly after the first attempt has settled.
        val connection = try {
            awaitConnectionInfo(manager, onStage)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = IllegalStateException(
                "Wi-Fi Direct connection अभी पूरा नहीं हुआ (${e.message ?: "टाइमआउट"})। " +
                    "पहला connection request दोबारा नहीं भेजा गया है। दोनों फ़ोन पास रखें, " +
                    "Receiver पर Receive स्क्रीन खुली रखें और थोड़ी देर बाद Retry करें।",
                e
            )
            ConnectionDiagnostics.logFailure(3, "Wi-Fi Direct group formation", err)
            throw err
        }

        ConnectionDiagnostics.logStage(3, "Wi-Fi Direct connection established")
        if (connection.isGroupOwner) {
            val err = IllegalStateException(
                "Receiver Wi-Fi Direct Group Owner नहीं बना; सुरक्षित endpoint तय नहीं किया जा सकता। " +
                    "Receiver पर Receive स्क्रीन खोलकर Retry करें।"
            )
            ConnectionDiagnostics.logFailure(4, "Group Owner role validation", err)
            throw err
        }

        val goAddress = connection.groupOwnerAddress
            ?: throw IllegalStateException("Receiver का Group Owner IP नहीं मिला।")
        ConnectionDiagnostics.logStage(4, "Connection information received", "role=Client (Sender), goAddress=${goAddress.hostAddress}")

        val group = manager.getCurrentGroupInfo()
        ConnectionDiagnostics.logStage(5, "Group information received", "networkName=${group?.networkName}, clients=${group?.clientList?.size ?: 0}")

        onStage(SendFlowStage.JOINING_GROUP, "Local Wi-Fi Direct IP प्राप्त किया जा रहा है…")
        val local = WifiDirectAddress.awaitP2pLocalAddress(
            timeoutMs = 8_000L,
            groupOwnerAddress = goAddress
        )
        if (local == null) {
            val err = IllegalStateException("Sender का Wi-Fi Direct IP नहीं मिला। Wi-Fi बंद/चालू करके Retry करें।")
            ConnectionDiagnostics.logFailure(6, "Local P2P address resolution", err)
            throw err
        }
        ConnectionDiagnostics.logStage(6, "Local P2P address resolved", "localIP=${local.hostAddress}")

        val receiverIp = goAddress.hostAddress
            ?: throw IllegalStateException("Receiver IP address उपलब्ध नहीं है।")
        ConnectionDiagnostics.logStage(7, "Receiver endpoint resolved", "endpoint=$receiverIp:$TRANSFER_PORT")

        val handshakeError = awaitTcpHandshake(receiverIp, local, token, onStage)
        if (handshakeError != null) {
            val err = IllegalStateException(
                "Receiver से संपर्क नहीं हो पाया (${handshakeError.message ?: "टाइमआउट"})। " +
                    "Receiver पर Receive स्क्रीन खुली रखें।",
                handshakeError
            )
            ConnectionDiagnostics.logFailure(10, "TCP handshake", err, targetIp = receiverIp)
            throw err
        }

        ConnectionDiagnostics.logStage(11, "Sender connection ready", "Host: $receiverIp, Local: ${local.hostAddress}")
        SenderTarget(receiverIp, local, token)
    }

    /**
     * Bounded TCP readiness probe. A failed probe never destroys the Wi-Fi Direct
     * group; the caller decides whether to retry or report a clear error.
     */
    private suspend fun awaitTcpHandshake(
        host: String,
        local: InetAddress,
        token: String,
        onStage: (SendFlowStage, String) -> Unit
    ): Throwable? {
        ConnectionDiagnostics.logStage(8, "TCP server availability check started", "Target: $host:$TRANSFER_PORT, local: ${local.hostAddress}")
        var lastError: Throwable? = null
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        var attempt = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            attempt++
            try {
                ConnectionDiagnostics.logStage(9, "TCP handshake attempt", "Attempt $attempt to $host:$TRANSFER_PORT")
                onStage(SendFlowStage.VERIFYING, "Receiver सेवा से संपर्क हो रहा है (प्रयास $attempt)…")
                TcpTransport.handshake(host, TRANSFER_PORT, token, local, timeoutMs = 2_000)
                ConnectionDiagnostics.logStage(10, "TCP handshake success", "Handshake succeeded on attempt $attempt")
                return null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                ConnectionDiagnostics.logStage(9, "TCP handshake attempt failed", "Attempt $attempt: ${e.message}")
                delay(400L)
            }
        }
        return lastError ?: IllegalStateException("TCP handshake timed out")
    }

    internal fun isGroupUsable(
        ownerAddress: String?,
        clientAddresses: Collection<String>?,
        networkName: String?,
        ownerName: String?,
        targetAddress: String,
        targetName: String
    ): Boolean = decideGroupReuse(
        senderIsGroupOwner = false,
        ownerAddress = ownerAddress,
        clientAddresses = clientAddresses,
        networkName = networkName,
        ownerName = ownerName,
        targetAddress = targetAddress,
        targetName = targetName
    ) == GroupReuseDecision.REUSE

    internal fun isGroupUsableForDevice(
        group: android.net.wifi.p2p.WifiP2pGroup?,
        device: WifiP2pDevice
    ): Boolean {
        // Unknown group state is never trusted: reuse only with positive evidence.
        if (group == null) return false
        val clientAddrs = group.clientList?.map { it.deviceAddress } ?: emptyList()
        return isGroupUsable(
            ownerAddress = group.owner?.deviceAddress,
            clientAddresses = clientAddrs,
            networkName = group.networkName,
            ownerName = group.owner?.deviceName,
            targetAddress = device.deviceAddress ?: "",
            targetName = device.deviceName ?: ""
        )
    }

    private suspend fun awaitConnectionInfo(
        manager: WifiDirectManager,
        onStage: (SendFlowStage, String) -> Unit
    ): android.net.wifi.p2p.WifiP2pInfo {
        val info = manager.awaitConnectionReady(timeoutMs = 30_000L)
        onStage(SendFlowStage.JOINING_GROUP, "Wi-Fi Direct connection बन गया")
        return info
    }
}
