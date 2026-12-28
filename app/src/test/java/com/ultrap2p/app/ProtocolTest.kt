package com.ultrap2p.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.nio.ByteBuffer

class ProtocolTest {

    private fun headerBytes(payload: Int, version: Int = Protocol.VERSION, type: Int): ByteArray =
        ByteBuffer.allocate(6)
            .putInt(payload + 2)
            .put(version.toByte())
            .put(type.toByte())
            .array()

    private fun readHeaderFrom(bytes: ByteArray): Protocol.Header =
        Protocol.readHeader(DataInputStream(ByteArrayInputStream(bytes)))

    @Test fun frameRoundTripsForAllTypesAndSizes() {
        val types = listOf(
            Protocol.HELLO, Protocol.HELLO_OK, Protocol.FILE_BEGIN, Protocol.READY,
            Protocol.FILE_CHUNK, Protocol.FILE_END, Protocol.FILE_RESULT,
            Protocol.QUEUE_END, Protocol.PREPARE_START, Protocol.PREPARE_END
        )
        val sizes = listOf(0, 1, 100, Protocol.CHUNK_SIZE)
        for (type in types) for (size in sizes) {
            val payload = ByteArray(size) { (it and 0xff).toByte() }
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { Protocol.writeFrame(it, type, payload) }

            val input = DataInputStream(ByteArrayInputStream(buffer.toByteArray()))
            val header = Protocol.readHeader(input)
            assertEquals(type, header.type)
            assertEquals(size, header.size)
            assertArrayEquals(payload, Protocol.readPayload(input, header))
        }
    }

    @Test fun writeFrameRejectsOversizedPayload() {
        val out = DataOutputStream(ByteArrayOutputStream())
        assertThrows(IllegalArgumentException::class.java) {
            Protocol.writeFrame(out, Protocol.FILE_CHUNK, ByteArray(Protocol.MAX_FRAME - 1))
        }
    }

    @Test fun readHeaderRejectsTooShortOrTooLongLengths() {
        val tooShort = ByteBuffer.allocate(6).putInt(1).put(1.toByte()).put(8.toByte()).array()
        assertThrows(IllegalStateException::class.java) { readHeaderFrom(tooShort) }

        val tooLong = ByteBuffer.allocate(6).putInt(Protocol.MAX_FRAME + 1).put(1.toByte()).put(8.toByte()).array()
        assertThrows(IllegalStateException::class.java) { readHeaderFrom(tooLong) }
    }

    @Test fun readHeaderRejectsUnsupportedVersion() {
        val bytes = headerBytes(payload = 0, version = Protocol.VERSION + 1, type = Protocol.HELLO)
        assertThrows(IllegalStateException::class.java) { readHeaderFrom(bytes) }
    }

    @Test fun readPayloadFailsOnTruncatedStream() {
        val input = DataInputStream(ByteArrayInputStream(ByteArray(3)))
        val header = Protocol.Header(Protocol.FILE_CHUNK, 10)
        assertThrows(EOFException::class.java) { Protocol.readPayload(input, header) }
    }

    @Test fun fileMetaRoundTripsUnicodeAndSizes() {
        val cases = listOf(
            "photo.jpg" to 0L,
            "फोटो 1.jpg" to 123_456_789L,
            "no-size.bin" to -1L
        )
        for ((name, size) in cases) {
            val decoded = Protocol.decodeFileMeta(Protocol.encodeFileMeta(name, size))
            assertEquals(name, decoded.name)
            assertEquals(size, decoded.size)
        }
    }

    @Test fun encodeFileMetaRejectsEmptyAndOversizedNames() {
        assertThrows(IllegalArgumentException::class.java) { Protocol.encodeFileMeta("", 0L) }
        assertThrows(IllegalArgumentException::class.java) {
            Protocol.encodeFileMeta("a".repeat(Protocol.MAX_NAME_BYTES + 1), 0L)
        }
    }

    @Test fun decodeFileMetaRejectsShortMetadata() {
        assertThrows(IllegalStateException::class.java) { Protocol.decodeFileMeta(ByteArray(5)) }
    }

    @Test fun decodeFileMetaRejectsBadNameLength() {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeInt(2000)
            it.writeLong(0L)
        }
        assertThrows(IllegalStateException::class.java) { Protocol.decodeFileMeta(buffer.toByteArray()) }
    }

    @Test fun decodeFileMetaRejectsNegativeSize() {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeInt(1)
            it.write(byteArrayOf('a'.code.toByte()))
            it.writeLong(-2L)
        }
        assertThrows(IllegalStateException::class.java) { Protocol.decodeFileMeta(buffer.toByteArray()) }
    }

    @Test fun resultPayloadRoundTrips() {
        assertEquals("", Protocol.decodeResult(Protocol.encodeResult(true)))
        assertEquals("boom", Protocol.decodeResult(Protocol.encodeResult(false, "boom")))
        assertEquals(
            "Receiver ने transfer अस्वीकार कर दिया।",
            Protocol.decodeResult(Protocol.encodeResult(false))
        )
    }

    @Test fun decodeResultRejectsEmptyPayload() {
        assertThrows(IllegalStateException::class.java) { Protocol.decodeResult(ByteArray(0)) }
    }

    @Test fun resultMessageIsTruncatedTo900Bytes() {
        val payload = Protocol.encodeResult(false, "x".repeat(5000))
        assertTrue(payload.size <= 901)
    }

    @Test fun sha256MatchesKnownVector() {
        val hex = Protocol.sha256("abc".toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex)
    }

    @Test fun readyFrameRoundTripsResumeOffsets() {
        val testOffsets = listOf(0L, 1L, 1024L, 65536L, 104857600L, 5368709120L)
        for (offset in testOffsets) {
            val encoded = Protocol.encodeReady(offset)
            assertEquals(8, encoded.size)
            val decoded = Protocol.decodeReady(encoded)
            assertEquals(offset, decoded)
        }
    }

    @Test fun readyFrameBackwardsCompatibilityWithEmptyPayload() {
        // Older v2 receiver sends empty payload READY
        val emptyPayload = ByteArray(0)
        val decoded = Protocol.decodeReady(emptyPayload)
        assertEquals(0L, decoded)
    }

    @Test fun readyFrameRejectsNegativeOffsetAndInvalidPayloadSize() {
        assertThrows(IllegalArgumentException::class.java) { Protocol.encodeReady(-1L) }
        assertThrows(IllegalArgumentException::class.java) { Protocol.encodeReady(-100L) }
        assertThrows(IllegalStateException::class.java) { Protocol.decodeReady(ByteArray(4)) }
        assertThrows(IllegalStateException::class.java) { Protocol.decodeReady(ByteArray(10)) }

        val negativePayload = ByteBuffer.allocate(8).putLong(-5L).array()
        assertThrows(IllegalStateException::class.java) { Protocol.decodeReady(negativePayload) }
    }

    @Test fun fileMetaRoundTripsOptionalContentTagAndBackwardsCompat() {
        val tagged = Protocol.encodeFileMeta("video.mp4", 4096L, 1, 2, "0123456789abcdef")
        val decodedTagged = Protocol.decodeFileMeta(tagged)
        assertEquals("video.mp4", decodedTagged.name)
        assertEquals(4096L, decodedTagged.size)
        assertEquals(1, decodedTagged.fileIndex)
        assertEquals(2, decodedTagged.fileCount)
        assertEquals("0123456789abcdef", decodedTagged.contentTag)

        val legacy = Protocol.encodeFileMeta("video.mp4", 4096L, 1, 2)
        val decodedLegacy = Protocol.decodeFileMeta(legacy)
        assertEquals("", decodedLegacy.contentTag)
    }
}
