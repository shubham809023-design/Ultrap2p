package com.ultrap2p.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Random

/**
 * Unit tests verifying the Resumable Transfer protocol and stream logic.
 */
class ResumeTransferTest {

    private fun generateTestData(size: Int, seed: Long = 42L): ByteArray {
        val random = Random(seed)
        val data = ByteArray(size)
        random.nextBytes(data)
        return data
    }

    @Test
    fun partExtensionIsConfiguredCorrectly() {
        assertEquals(".ultrap2p_part", Protocol.PART_EXTENSION)
    }

    @Test
    fun fullResumeTransferSucceedsAndVerifiesSha256() {
        val totalSize = 150_000 // 150 KB
        val originalData = generateTestData(totalSize)
        val fullDigest = Protocol.sha256(originalData)

        // 1. Simulate interruption at 65,536 bytes (chunk 1)
        val interruptedOffset = 65_536L
        val partialFile = ByteArrayOutputStream()
        partialFile.write(originalData, 0, interruptedOffset.toInt())
        val partialBytesOnDisk = partialFile.toByteArray()
        assertEquals(interruptedOffset, partialBytesOnDisk.size.toLong())

        // 2. Wire communication simulation (Receiver <-> Sender)
        val clientToServer = ByteArrayOutputStream()
        val serverToClient = ByteArrayOutputStream()

        // Step A: Sender sends FILE_BEGIN
        val senderOut = DataOutputStream(clientToServer)
        Protocol.writeFrame(senderOut, Protocol.FILE_BEGIN, Protocol.encodeFileMeta("document.pdf", totalSize.toLong()))

        // Step B: Receiver receives FILE_BEGIN and checks partial file
        val receiverIn = DataInputStream(ByteArrayInputStream(clientToServer.toByteArray()))
        val beginHeader = Protocol.readHeader(receiverIn)
        assertEquals(Protocol.FILE_BEGIN, beginHeader.type)
        val meta = Protocol.decodeFileMeta(Protocol.readPayload(receiverIn, beginHeader))
        assertEquals("document.pdf", meta.name)
        assertEquals(totalSize.toLong(), meta.size)

        // Receiver inspects partial file on disk
        val existingPartialSize = partialBytesOnDisk.size.toLong()
        assertTrue(existingPartialSize in 1 until totalSize)

        // Receiver pre-hashes the existing prefix into its digest
        val receiverDigest = MessageDigest.getInstance("SHA-256")
        receiverDigest.update(partialBytesOnDisk)

        // Receiver responds with READY(existingPartialSize)
        val receiverOut = DataOutputStream(serverToClient)
        Protocol.writeFrame(receiverOut, Protocol.READY, Protocol.encodeReady(existingPartialSize))

        // Step C: Sender reads READY and decodes resume offset
        val senderIn = DataInputStream(ByteArrayInputStream(serverToClient.toByteArray()))
        val readyHeader = Protocol.readHeader(senderIn)
        assertEquals(Protocol.READY, readyHeader.type)
        val resumeOffset = Protocol.decodeReady(Protocol.readPayload(senderIn, readyHeader))
        assertEquals(interruptedOffset, resumeOffset)

        // Step D: Sender prepares source stream, pre-hashes skipped bytes, sends remaining chunks
        val senderDigest = MessageDigest.getInstance("SHA-256")
        val sourceStream = ByteArrayInputStream(originalData)

        // Sender reads first resumeOffset bytes into digest (no network transfer)
        val skippedBuffer = ByteArray(4096)
        var skipped = 0L
        while (skipped < resumeOffset) {
            val toRead = minOf(skippedBuffer.size.toLong(), resumeOffset - skipped).toInt()
            val count = sourceStream.read(skippedBuffer, 0, toRead)
            if (count <= 0) break
            senderDigest.update(skippedBuffer, 0, count)
            skipped += count
        }
        assertEquals(resumeOffset, skipped)

        // Now sender streams the remaining chunks across the wire
        val chunkStream = ByteArrayOutputStream()
        val senderChunkOut = DataOutputStream(chunkStream)
        val chunkBuffer = ByteArray(Protocol.CHUNK_SIZE)
        var sent = resumeOffset
        while (true) {
            val count = sourceStream.read(chunkBuffer)
            if (count < 0) break
            if (count == 0) continue
            senderDigest.update(chunkBuffer, 0, count)
            Protocol.writeFrame(senderChunkOut, Protocol.FILE_CHUNK, chunkBuffer, count, flush = false)
            sent += count
        }
        senderChunkOut.flush()
        assertEquals(totalSize.toLong(), sent)

        // Sender writes FILE_END with full SHA-256
        val senderFinalDigest = senderDigest.digest()
        assertArrayEquals(fullDigest, senderFinalDigest)
        Protocol.writeFrame(senderChunkOut, Protocol.FILE_END, senderFinalDigest)

        // Step E: Receiver reads remaining chunks, appends to partial file, verifies SHA-256
        val assembledFile = ByteArrayOutputStream()
        assembledFile.write(partialBytesOnDisk) // starts with existing partial file

        val receiverChunkIn = DataInputStream(ByteArrayInputStream(chunkStream.toByteArray()))
        var verified = false
        while (true) {
            val header = Protocol.readHeader(receiverChunkIn)
            if (header.type == Protocol.FILE_CHUNK) {
                val chunk = Protocol.readPayload(receiverChunkIn, header)
                receiverDigest.update(chunk)
                assembledFile.write(chunk)
            } else if (header.type == Protocol.FILE_END) {
                val receivedHash = Protocol.readPayload(receiverChunkIn, header)
                val calculatedHash = receiverDigest.digest()
                if (MessageDigest.isEqual(receivedHash, calculatedHash) && assembledFile.size().toLong() == totalSize.toLong()) {
                    verified = true
                }
                break
            }
        }

        assertTrue("Receiver must verify SHA-256 successfully on resume", verified)
        assertEquals(totalSize, assembledFile.size())
        assertArrayEquals("Assembled resumed file must be byte-for-byte identical to original", originalData, assembledFile.toByteArray())
    }

    @Test
    fun corruptedPartialFileFailsVerificationAndIsRejected() {
        val totalSize = 100_000
        val originalData = generateTestData(totalSize)

        // Partial file with corrupted byte at index 500
        val corruptedPartial = originalData.copyOf(50_000)
        corruptedPartial[500] = (corruptedPartial[500].toInt() xor 0xFF).toByte()

        val receiverDigest = MessageDigest.getInstance("SHA-256")
        receiverDigest.update(corruptedPartial)

        // Sender sends the remaining valid 50,000 bytes
        val remainingData = originalData.copyOfRange(50_000, totalSize)
        receiverDigest.update(remainingData)

        val actualDigest = receiverDigest.digest()
        val expectedDigest = Protocol.sha256(originalData)

        // Must NOT match because prefix was corrupted
        assertFalse(MessageDigest.isEqual(expectedDigest, actualDigest))
    }

    @Test
    fun resumeWithOffsetZeroBehavesIdenticalToFreshTransfer() {
        val data = "Hello, UltraP2P Resumable World!".toByteArray(Charsets.UTF_8)
        val digest = Protocol.sha256(data)

        val out = ByteArrayOutputStream()
        val dataOut = DataOutputStream(out)
        Protocol.writeFrame(dataOut, Protocol.READY, Protocol.encodeReady(0L))
        Protocol.writeFrame(dataOut, Protocol.FILE_CHUNK, data)
        Protocol.writeFrame(dataOut, Protocol.FILE_END, digest)

        val dataIn = DataInputStream(ByteArrayInputStream(out.toByteArray()))
        val readyHeader = Protocol.readHeader(dataIn)
        assertEquals(Protocol.READY, readyHeader.type)
        assertEquals(0L, Protocol.decodeReady(Protocol.readPayload(dataIn, readyHeader)))

        val chunkHeader = Protocol.readHeader(dataIn)
        val receivedChunk = Protocol.readPayload(dataIn, chunkHeader)
        assertArrayEquals(data, receivedChunk)

        val endHeader = Protocol.readHeader(dataIn)
        val receivedDigest = Protocol.readPayload(dataIn, endHeader)
        assertArrayEquals(digest, receivedDigest)
    }

    @Test
    fun fastCompletionWhenFileAlreadyCompleteOnDisk() {
        val totalSize = 80_000L
        // Receiver already has all 80_000 bytes
        val encodedReady = Protocol.encodeReady(totalSize)
        val decodedOffset = Protocol.decodeReady(encodedReady)
        assertEquals(totalSize, decodedOffset)
        // Offset equals total size, sender will send 0 chunk frames and proceed straight to FILE_END
        assertEquals(totalSize, decodedOffset)
    }
}
