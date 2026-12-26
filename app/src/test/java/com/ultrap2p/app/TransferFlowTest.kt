package com.ultrap2p.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class TransferFlowTest {

    @Test
    fun sendFlowStateTransitionsWorkCorrectly() {
        val initial = SendFlowState()
        assertEquals(SendFlowStage.SCANNING, initial.stage)
        assertEquals("Nearby Devices से कनेक्ट करके भेजें", initial.message)

        val joining = SendFlowState(SendFlowStage.JOINING_GROUP, "Joining...")
        assertEquals(SendFlowStage.JOINING_GROUP, joining.stage)

        val verifying = SendFlowState(SendFlowStage.VERIFYING, "Verifying token...")
        assertEquals(SendFlowStage.VERIFYING, verifying.stage)

        val connected = SendFlowState(SendFlowStage.CONNECTED, "Connected")
        assertEquals(SendFlowStage.CONNECTED, connected.stage)

        val sending = SendFlowState(SendFlowStage.SENDING, "Sending files...")
        assertEquals(SendFlowStage.SENDING, sending.stage)

        val done = SendFlowState(SendFlowStage.DONE, "Transfer completed")
        assertEquals(SendFlowStage.DONE, done.stage)

        val failed = SendFlowState(SendFlowStage.FAILED, "Connection failed", "Timeout")
        assertEquals(SendFlowStage.FAILED, failed.stage)
        assertEquals("Timeout", failed.error)
    }

    @Test
    fun transferPortMatchesServerDefault() {
        val server = TcpTransport.Server(sessionToken = "")
        val portField = TcpTransport.Server::class.java.getDeclaredField("port")
        portField.isAccessible = true
        assertEquals(P2pSession.TRANSFER_PORT, portField.getInt(server))
    }

    @Test
    fun tokensMatchHandlesCaseInsensitiveAndPadding() {
        val token = "0123456789abcdef0123456789abcdef"
        val upper = "0123456789ABCDEF0123456789ABCDEF"
        assertTrue(tokensMatch(token, upper))
        assertTrue(tokensMatch(upper, token))
        assertFalse(tokensMatch(token, "0123456789abcdef0123456789abcdeg"))
        assertFalse(tokensMatch(token, "short"))
        assertFalse(tokensMatch("", token))
    }

    @Test
    fun protocolHandlesUnicodeErrorResultMessages() {
        val hindiMsg = "Receiver ने फ़ाइल स्वीकार नहीं की।"
        val encoded = Protocol.encodeResult(success = false, message = hindiMsg)
        val decoded = Protocol.decodeResult(encoded)
        assertEquals(hindiMsg, decoded)

        val successEncoded = Protocol.encodeResult(success = true)
        val successDecoded = Protocol.decodeResult(successEncoded)
        assertEquals("", successDecoded)
    }

    @Test
    fun protocolControlFramesRoundTrip() {
        val controlTypes = listOf(
            Protocol.QUEUE_END,
            Protocol.PREPARE_START,
            Protocol.PREPARE_END,
            Protocol.READY
        )
        for (type in controlTypes) {
            val out = ByteArrayOutputStream()
            DataOutputStream(out).use { Protocol.writeFrame(it, type) }
            val input = DataInputStream(ByteArrayInputStream(out.toByteArray()))
            val header = Protocol.readHeader(input)
            assertEquals(type, header.type)
            assertEquals(0, header.size)
        }
    }

    @Test
    fun transferUiStatePropertiesWork() {
        val state = TransferUiState(
            mode = TransferMode.SEND,
            status = TransferUiStatus.TRANSFERRING,
            fileName = "movie.mp4",
            transferredBytes = 5242880L,
            totalBytes = 10485760L,
            speedBytesPerSecond = 2097152L,
            fileIndex = 1,
            fileCount = 2,
            detail = "Sending..."
        )
        assertEquals(TransferMode.SEND, state.mode)
        assertEquals(TransferUiStatus.TRANSFERRING, state.status)
        assertEquals("movie.mp4", state.fileName)
        assertEquals(5242880L, state.transferredBytes)
        assertEquals(10485760L, state.totalBytes)
        assertEquals(2097152L, state.speedBytesPerSecond)
        assertEquals(1, state.fileIndex)
        assertEquals(2, state.fileCount)
    }

    @Test
    fun isGroupUsableReusesWhenOwnerAddressMatches() {
        val usable = P2pSession.isGroupUsable(
            ownerAddress = "12:34:56:78:9A:BC",
            clientAddresses = emptyList(),
            networkName = "DIRECT-ab-UltraP2P",
            ownerName = "ReceiverPhone",
            targetAddress = "12:34:56:78:9A:BC",
            targetName = "ReceiverPhone"
        )
        assertTrue(usable)
    }

    @Test
    fun isGroupUsableReusesWhenClientAddressMatches() {
        val usable = P2pSession.isGroupUsable(
            ownerAddress = "FE:DC:BA:98:76:54",
            clientAddresses = listOf("12:34:56:78:9A:BC"),
            networkName = "DIRECT-ab-UltraP2P",
            ownerName = "OtherPhone",
            targetAddress = "12:34:56:78:9A:BC",
            targetName = "ReceiverPhone"
        )
        assertTrue(usable)
    }

    @Test
    fun isGroupUsableReusesWhenNameMatches() {
        val usable = P2pSession.isGroupUsable(
            ownerAddress = null,
            clientAddresses = emptyList(),
            networkName = "DIRECT-ReceiverPhone-UltraP2P",
            ownerName = "ReceiverPhone",
            targetAddress = "",
            targetName = "ReceiverPhone"
        )
        assertTrue(usable)
    }

    @Test
    fun isGroupUsableRejectsMismatchedOwner() {
        val usable = P2pSession.isGroupUsable(
            ownerAddress = "11:22:33:44:55:66",
            clientAddresses = emptyList(),
            networkName = "DIRECT-wrong-UltraP2P",
            ownerName = "WrongPhone",
            targetAddress = "AA:BB:CC:DD:EE:FF",
            targetName = "TargetPhone"
        )
        assertFalse(usable)
    }

    @Test
    fun isGroupUsableRejectsUnknownGroupWithoutPositiveEvidence() {
        val usable = P2pSession.isGroupUsable(
            ownerAddress = null,
            clientAddresses = emptyList(),
            networkName = null,
            ownerName = null,
            targetAddress = "AA:BB:CC:DD:EE:FF",
            targetName = "TargetPhone"
        )
        assertFalse(usable)
    }
}
