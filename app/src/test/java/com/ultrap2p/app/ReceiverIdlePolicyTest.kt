package com.ultrap2p.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverIdlePolicyTest {

    private fun shouldDisconnect(
        now: Long,
        ready: Boolean = true,
        authenticated: Boolean = true,
        lastActivity: Long = 0L,
        startedAt: Long = 0L,
        transferring: Boolean = false,
        selecting: Boolean = false
    ) = receiverShouldDisconnect(
        now = now,
        receiverReady = ready,
        hasAuthenticatedSender = authenticated,
        lastActivityAt = lastActivity,
        serverStartedAt = startedAt,
        transferInProgress = transferring,
        senderSelectingFiles = selecting
    )

    @Test fun preAuthGraceIsThreeMinutes() {
        assertFalse(shouldDisconnect(now = 179_999L, authenticated = false))
        assertTrue(shouldDisconnect(now = 180_000L, authenticated = false))
    }

    @Test fun authenticatedIdleTimeoutIsThirtySeconds() {
        assertFalse(shouldDisconnect(now = 29_999L))
        assertTrue(shouldDisconnect(now = 30_000L))
    }

    @Test fun activeTransferSuppressesTimeout() {
        assertFalse(shouldDisconnect(now = 120_000L, transferring = true))
    }

    @Test fun openSenderPickerSuppressesTimeout() {
        assertFalse(shouldDisconnect(now = 120_000L, selecting = true))
    }

    @Test fun inactiveReceiverNeverTimesOut() {
        assertFalse(shouldDisconnect(now = 999_999L, ready = false))
    }
}
