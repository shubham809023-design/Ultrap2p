package com.ultrap2p.app

/**
 * Pure, Android-free decision logic for the Wi-Fi Direct connect path.
 *
 * Keeping this separate makes the retry/reuse rules unit-testable on the JVM:
 * a wrong decision here directly causes either a duplicate invitation dialog or
 * a connection attempt against a stale group / stale peer.
 */

/** Normalized failure categories for [android.net.wifi.p2p.WifiP2pManager] reason codes. */
internal enum class P2pFailureKind {
    /** Another P2P operation (usually discovery) is still in flight. */
    BUSY,
    /** The peer was not in the framework's current peer list, or the stack reported ERROR. */
    NOT_FOUND,
    /** P2P is not supported by this device. */
    UNSUPPORTED,
    /** Any other reason code. */
    OTHER
}

internal enum class ConnectRetryAction {
    /** Wait briefly and call connect() again. No discovery restart. */
    RETRY_SOON,
    /** Refresh discovery so the peer is back in the internal list, then retry. */
    REFRESH_PEERS_AND_RETRY,
    /** Retrying cannot help (P2P unsupported). */
    FAIL_FATAL,
    /** Retry budget exhausted. */
    GIVE_UP
}

/**
 * @param attempt 1-based attempt number that just failed.
 * @param maxAttempts total allowed attempts (must be >= 1).
 */
internal fun nextConnectAction(
    kind: P2pFailureKind,
    attempt: Int,
    maxAttempts: Int
): ConnectRetryAction = when {
    kind == P2pFailureKind.UNSUPPORTED -> ConnectRetryAction.FAIL_FATAL
    attempt >= maxAttempts -> ConnectRetryAction.GIVE_UP
    kind == P2pFailureKind.BUSY -> ConnectRetryAction.RETRY_SOON
    kind == P2pFailureKind.NOT_FOUND -> ConnectRetryAction.REFRESH_PEERS_AND_RETRY
    else -> ConnectRetryAction.GIVE_UP
}

/** Result of checking whether an already-formed group can be reused for the tapped peer. */
internal enum class GroupReuseDecision {
    /** Positive evidence that the formed group belongs to the tapped receiver. */
    REUSE,
    /** The group is stale, belongs to another device, or cannot be verified. */
    RESET
}

/**
 * Conservative group reuse policy.
 *
 * An existing group is reused only when there is positive evidence that it
 * belongs to the tapped receiver: the Group Owner address matches the peer,
 * the peer is already a client of the group, or the peer name matches the
 * owner/network name. An unknown group (`owner`/name all null) is never reused:
 * guessing would send the TCP handshake to an unrelated receiver.
 */
internal fun decideGroupReuse(
    senderIsGroupOwner: Boolean,
    ownerAddress: String?,
    clientAddresses: Collection<String>?,
    networkName: String?,
    ownerName: String?,
    targetAddress: String,
    targetName: String
): GroupReuseDecision {
    if (senderIsGroupOwner) return GroupReuseDecision.RESET

    val targetAddr = targetAddress.trim()
    val owner = ownerAddress?.trim().orEmpty()

    if (targetAddr.isNotBlank()) {
        if (owner.isNotBlank() && owner.equals(targetAddr, ignoreCase = true)) {
            return GroupReuseDecision.REUSE
        }
        if (clientAddresses?.any { it.trim().equals(targetAddr, ignoreCase = true) } == true) {
            return GroupReuseDecision.REUSE
        }
    }

    val targetDevName = targetName.trim()
    if (targetDevName.isNotBlank()) {
        if (!ownerName.isNullOrBlank() && ownerName.trim().equals(targetDevName, ignoreCase = true)) {
            return GroupReuseDecision.REUSE
        }
        if (!networkName.isNullOrBlank() && networkName.contains(targetDevName, ignoreCase = true)) {
            return GroupReuseDecision.REUSE
        }
    }

    return GroupReuseDecision.RESET
}

/**
 * True when a previous connect() for [address] is still considered pending and a
 * second request would risk restarting the system invitation dialog.
 */
internal fun isConnectStillInFlight(
    inFlightAddress: String?,
    inFlightAt: Long,
    now: Long,
    address: String,
    graceMs: Long
): Boolean {
    if (inFlightAddress.isNullOrBlank() || inFlightAt <= 0L) return false
    if (!inFlightAddress.equals(address, ignoreCase = true)) return false
    if (now < inFlightAt) return false
    return now - inFlightAt < graceMs
}
