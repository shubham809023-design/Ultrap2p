package com.ultrap2p.app

internal const val RECEIVER_POST_AUTH_IDLE_TIMEOUT_MS = 30_000L
internal const val RECEIVER_PRE_AUTH_GRACE_MS = 180_000L

/**
 * Pure receiver shutdown policy.
 *
 * Intentional Features & Timeout Rules (DO NOT shorten or remove without approval):
 * - Pre-auth receiver timeout: 180,000 ms (3 minutes) when no sender has
 *   authenticated yet, giving the user time to select the receiver on the sender.
 * - Post-auth idle timeout: 30,000 ms (30 seconds) after authenticated activity.
 * - Multi-Batch Grace after QUEUE_END: QUEUE_END deliberately does not trigger
 *   immediate shutdown; a completed queue refreshes the 30s post-auth idle
 *   countdown so the sender can select another batch.
 * - Suppression: Active transfers (`transferInProgress`) and an open sender
 *   file picker (`senderSelectingFiles`) always suppress the idle timeout.
 * - Related: ReceiveScreen.kt (idle watchdog loop), TcpTransport.Server.
 */
internal fun receiverShouldDisconnect(
    now: Long,
    receiverReady: Boolean,
    hasAuthenticatedSender: Boolean,
    lastActivityAt: Long,
    serverStartedAt: Long,
    transferInProgress: Boolean,
    senderSelectingFiles: Boolean
): Boolean {
    if (!receiverReady) return false
    if (!hasAuthenticatedSender) {
        return now - serverStartedAt >= RECEIVER_PRE_AUTH_GRACE_MS
    }
    if (transferInProgress || senderSelectingFiles) return false
    return now - lastActivityAt >= RECEIVER_POST_AUTH_IDLE_TIMEOUT_MS
}
