package com.ultrap2p.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2pConnectPolicyTest {

    @Test
    fun busyRetriesUntilBudgetExhausted() {
        assertEquals(ConnectRetryAction.RETRY_SOON, nextConnectAction(P2pFailureKind.BUSY, 1, 3))
        assertEquals(ConnectRetryAction.RETRY_SOON, nextConnectAction(P2pFailureKind.BUSY, 2, 3))
        assertEquals(ConnectRetryAction.GIVE_UP, nextConnectAction(P2pFailureKind.BUSY, 3, 3))
    }

    @Test
    fun notFoundRefreshesPeersThenRetries() {
        assertEquals(
            ConnectRetryAction.REFRESH_PEERS_AND_RETRY,
            nextConnectAction(P2pFailureKind.NOT_FOUND, 1, 3)
        )
    }

    @Test
    fun unsupportedFailsImmediately() {
        assertEquals(ConnectRetryAction.FAIL_FATAL, nextConnectAction(P2pFailureKind.UNSUPPORTED, 1, 3))
    }

    @Test
    fun unknownReasonDoesNotRetryForever() {
        assertEquals(ConnectRetryAction.GIVE_UP, nextConnectAction(P2pFailureKind.OTHER, 1, 3))
    }

    @Test
    fun senderOwnedGroupIsNeverReused() {
        assertEquals(
            GroupReuseDecision.RESET,
            decideGroupReuse(
                senderIsGroupOwner = true,
                ownerAddress = "192.168.49.1",
                clientAddresses = emptyList(),
                networkName = "DIRECT-x",
                ownerName = "Phone",
                targetAddress = "AA:BB",
                targetName = "Phone"
            )
        )
    }

    @Test
    fun reusesOnlyWithPositiveEvidence() {
        assertEquals(
            GroupReuseDecision.REUSE,
            decideGroupReuse(
                senderIsGroupOwner = false,
                ownerAddress = "AA:BB",
                clientAddresses = null,
                networkName = null,
                ownerName = null,
                targetAddress = "aa:bb",
                targetName = "Receiver"
            )
        )
        assertEquals(
            GroupReuseDecision.RESET,
            decideGroupReuse(
                senderIsGroupOwner = false,
                ownerAddress = null,
                clientAddresses = null,
                networkName = null,
                ownerName = null,
                targetAddress = "AA:BB",
                targetName = "Receiver"
            )
        )
    }

    @Test
    fun inFlightSuppressionHonoursGraceWindowAndPeer() {
        assertTrue(isConnectStillInFlight("aa:bb", 1_000L, 5_000L, "AA:BB", 10_000L))
        assertFalse(isConnectStillInFlight("aa:bb", 1_000L, 5_000L, "CC:DD", 10_000L))
        assertFalse(isConnectStillInFlight("aa:bb", 1_000L, 20_000L, "AA:BB", 10_000L))
        assertFalse(isConnectStillInFlight(null, 0L, 5_000L, "AA:BB", 10_000L))
    }
}
