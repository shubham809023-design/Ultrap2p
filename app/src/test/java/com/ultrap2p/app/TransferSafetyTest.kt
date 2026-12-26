package com.ultrap2p.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class TransferSafetyTest {

    @Test
    fun fileMetaRoundTripsZeroByteAndUnicodeNames() {
        val meta = Protocol.FileMeta("नमस्ते.txt", 0L, 1, 1)
        val decoded = Protocol.decodeFileMeta(
            Protocol.encodeFileMeta(meta.name, meta.size, meta.fileIndex, meta.fileCount)
        )
        assertEquals(meta, decoded)
    }

    @Test
    fun fileMetaRejectsOutOfRangeIndex() {
        assertThrows(IllegalArgumentException::class.java) {
            Protocol.encodeFileMeta("a.txt", 1L, fileIndex = 0, fileCount = 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Protocol.encodeFileMeta("a.txt", 1L, fileIndex = 3, fileCount = 2)
        }
    }

    @Test
    fun corruptFileMetaIsRejected() {
        val good = Protocol.encodeFileMeta("a.txt", 1L, 1, 1)
        val broken = good.copyOf()
        broken[0] = 0x7F.toByte()
        assertThrows(IllegalStateException::class.java) { Protocol.decodeFileMeta(broken) }
    }

    @Test
    fun resultMessageIsTruncatedAtUtf8CharacterBoundary() {
        val message = "फ".repeat(400) // 3 bytes each => 1200 bytes
        val payload = Protocol.encodeResult(success = false, message = message)
        assertTrue(payload.size <= Protocol.MAX_RESULT_BYTES + 1)
        val decoded = String(payload, 1, payload.size - 1, StandardCharsets.UTF_8)
        assertTrue(decoded.all { it == 'फ' })
        assertTrue(decoded.isNotEmpty())
    }

    @Test
    fun uniqueDisplayNameAddsNumericSuffix() {
        assertEquals("a.txt", uniqueDisplayName("a.txt", emptySet()))
        assertEquals("a (1).txt", uniqueDisplayName("a.txt", setOf("a.txt")))
        assertEquals("a (3).txt", uniqueDisplayName("a.txt", setOf("a.txt", "a (1).txt", "a (2).txt")))
        assertEquals("noext (1)", uniqueDisplayName("noext", setOf("noext")))
    }

    @Test
    fun sanitizeStillStripsPaths() {
        assertEquals("evil.txt", sanitizeFileName("../../evil.txt"))
    }

    @Test
    fun sha256OfEmptyChunkMatchesKnownDigest() {
        val hex = Protocol.sha256(ByteArray(0)).joinToString("") { "%02x".format(it) }
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            hex
        )
    }
}
