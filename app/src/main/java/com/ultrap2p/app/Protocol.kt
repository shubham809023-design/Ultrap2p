package com.ultrap2p.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Pure-JVM implementation of the UltraP2P wire protocol.
 *
 * This object intentionally has no Android dependencies so the framing, file
 * metadata and result codecs can be exercised by fast unit tests. [TcpTransport]
 * delegates to it for the actual sockets.
 */
internal object Protocol {
    const val VERSION = 2

    const val HELLO = 8
    const val HELLO_OK = 9
    const val QUEUE_END = 10
    const val PREPARE_START = 11
    const val PREPARE_END = 12

    const val FILE_BEGIN = 3
    const val READY = 4
    const val FILE_CHUNK = 5
    const val FILE_END = 6
    const val FILE_RESULT = 7

    // Performance-tuned file transfer frame size.
    // 256 KiB reduces per-frame overhead while keeping memory use reasonable.
    const val CHUNK_SIZE = 256 * 1024
    const val MAX_FRAME = CHUNK_SIZE + 2
    const val MAX_NAME_BYTES = 1024
    const val DIGEST_BYTES = 32
    const val PART_EXTENSION = ".ultrap2p_part"
    const val MAX_RESULT_BYTES = 900

    private const val HEADER_SIZE = 6
    private val EMPTY = ByteArray(0)

    data class Header(val type: Int, val size: Int)

    /** Writes one frame: 6-byte header in a single write, then payload, then flush. */
    fun writeFrame(
        out: DataOutputStream,
        type: Int,
        payload: ByteArray = EMPTY,
        length: Int = payload.size,
        flush: Boolean = true
    ) {
        require(length in 0..(MAX_FRAME - 2)) { "Frame too large" }
        val header = ByteBuffer.allocate(HEADER_SIZE)
            .putInt(length + 2)
            .put(VERSION.toByte())
            .put(type.toByte())
            .array()
        out.write(header)
        if (length > 0) out.write(payload, 0, length)
        if (flush) out.flush()
    }

    fun readHeader(input: DataInputStream): Header {
        val length = input.readInt()
        if (length !in 2..MAX_FRAME) throw IllegalStateException("Invalid frame length: $length")
        val version = input.readUnsignedByte()
        val type = input.readUnsignedByte()
        if (version != VERSION) throw IllegalStateException("Unsupported protocol version: $version")
        return Header(type, length - 2)
    }

    fun readPayload(input: DataInputStream, header: Header): ByteArray {
        if (header.size !in 0..(MAX_FRAME - 2)) throw IllegalStateException("Invalid payload size")
        return ByteArray(header.size).also { input.readFully(it) }
    }

    data class FileMeta(
        val name: String,
        val size: Long,
        val fileIndex: Int = 1,
        val fileCount: Int = 1,
        val contentTag: String = ""
    )

    fun encodeFileMeta(
        name: String,
        size: Long,
        fileIndex: Int = 1,
        fileCount: Int = 1,
        contentTag: String = ""
    ): ByteArray {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        require(nameBytes.size in 1..MAX_NAME_BYTES) { "फ़ाइल का नाम बहुत लंबा है।" }
        require(fileIndex >= 1) { "fileIndex >= 1 होना चाहिए" }
        require(fileCount >= 1) { "fileCount >= 1 होना चाहिए" }
        require(fileIndex <= fileCount) { "fileIndex fileCount से बड़ा नहीं हो सकता" }
        val tagBytes = contentTag.toByteArray(Charsets.US_ASCII)
        require(tagBytes.size <= 64) { "Content tag बहुत लंबा है।" }
        return ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { data ->
                data.writeInt(nameBytes.size)
                data.write(nameBytes)
                data.writeLong(size)
                data.writeInt(fileIndex)
                data.writeInt(fileCount)
                if (tagBytes.isNotEmpty()) {
                    data.writeInt(tagBytes.size)
                    data.write(tagBytes)
                }
            }
            bytes.toByteArray()
        }
    }

    fun decodeFileMeta(meta: ByteArray): FileMeta {
        if (meta.size < 12) throw IllegalStateException("Invalid file metadata")
        val data = DataInputStream(ByteArrayInputStream(meta))
        val nameLength = data.readInt()
        if (nameLength !in 1..MAX_NAME_BYTES || nameLength > meta.size - 12) {
            throw IllegalStateException("Invalid filename")
        }
        val nameBytes = ByteArray(nameLength).also { data.readFully(it) }
        val size = data.readLong()
        if (size < -1L) throw IllegalStateException("Invalid file size")
        var fileIndex = 1
        var fileCount = 1
        var contentTag = ""
        if (data.available() >= 8) {
            fileIndex = data.readInt()
            fileCount = data.readInt()
            if (fileIndex < 1 || fileCount < 1 || fileIndex > fileCount) {
                throw IllegalStateException("Invalid file index/count")
            }
            if (data.available() >= 4) {
                val tagLength = data.readInt()
                if (tagLength !in 1..64 || tagLength > data.available()) {
                    throw IllegalStateException("Invalid file content tag")
                }
                val tagBytes = ByteArray(tagLength).also { data.readFully(it) }
                contentTag = String(tagBytes, Charsets.US_ASCII)
            }
        }
        return FileMeta(nameBytes.toString(Charsets.UTF_8), size, fileIndex, fileCount, contentTag)
    }

    /** Result payload: first byte 0 = success, 1 = failure (remaining bytes = UTF-8 message). */
    fun encodeResult(success: Boolean, message: String? = null): ByteArray =
        if (success) byteArrayOf(0)
        else byteArrayOf(1) + truncateUtf8(message ?: "", MAX_RESULT_BYTES)

    /**
     * Truncates at a UTF-8 character boundary. Cutting the raw byte array at an
     * arbitrary index can split a multi-byte character, and the receiver then
     * renders a replacement glyph / mojibake error message.
     */
    private fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return bytes
        var end = maxBytes
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.copyOf(end)
    }

    fun decodeResult(payload: ByteArray): String {
        if (payload.isEmpty()) throw IllegalStateException("Receiver verification response नहीं मिला।")
        if (payload[0].toInt() == 0) return ""
        return if (payload.size > 1) {
            String(payload, 1, payload.size - 1, Charsets.UTF_8)
        } else {
            "Receiver ने transfer अस्वीकार कर दिया।"
        }
    }

    /**
     * READY payload encoding for resumable transfers.
     * An 8-byte Big-Endian Long representing the byte offset from which the sender should resume.
     * If offset is 0, payload is 8 zero bytes.
     */
    fun encodeReady(offset: Long = 0L): ByteArray {
        require(offset >= 0L) { "Offset negative नहीं हो सकता ($offset)" }
        return ByteBuffer.allocate(8).putLong(offset).array()
    }

    /**
     * Decodes the resume offset from a READY frame payload.
     * If payload is empty (legacy v2 protocol), returns 0L for full backwards compatibility.
     */
    fun decodeReady(payload: ByteArray): Long {
        if (payload.isEmpty()) return 0L
        if (payload.size != 8) throw IllegalStateException("Invalid READY frame payload size: ${payload.size}")
        val offset = ByteBuffer.wrap(payload).long
        if (offset < 0L) throw IllegalStateException("Invalid resume offset: $offset")
        return offset
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
}
