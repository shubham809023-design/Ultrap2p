package com.ultrap2p.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Real TCP loopback exercise of the wire protocol. This does not touch Android
 * SAF or Wi-Fi Direct, so it is not a substitute for a two-device transfer test;
 * it does prove that the framing handshake and the zero-byte file path work over
 * an actual socket.
 */
class TcpLoopbackProtocolTest {

    private data class Received(val token: String, val meta: Protocol.FileMeta, val digest: ByteArray)

    @Test
    fun handshakeAndZeroByteFileOverLoopback() {
        val received = CompletableFuture<Received>()
        ServerSocket(0).use { server ->
            val acceptor = thread(isDaemon = true) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = DataInputStream(socket.getInputStream())
                        val out = DataOutputStream(socket.getOutputStream())

                        val hello = Protocol.readHeader(input)
                        assertEquals(Protocol.HELLO, hello.type)
                        val token = String(Protocol.readPayload(input, hello), Charsets.US_ASCII)
                        Protocol.writeFrame(out, Protocol.HELLO_OK)

                        val begin = Protocol.readHeader(input)
                        assertEquals(Protocol.FILE_BEGIN, begin.type)
                        val meta = Protocol.decodeFileMeta(Protocol.readPayload(input, begin))
                        Protocol.writeFrame(out, Protocol.READY, Protocol.encodeReady(0L))

                        val end = Protocol.readHeader(input)
                        assertEquals(Protocol.FILE_END, end.type)
                        val digest = Protocol.readPayload(input, end)
                        Protocol.writeFrame(out, Protocol.FILE_RESULT, Protocol.encodeResult(true))

                        received.complete(Received(token, meta, digest))
                    }
                } catch (e: Throwable) {
                    received.completeExceptionally(e)
                }
            }

            Socket("127.0.0.1", server.localPort).use { client ->
                client.soTimeout = 5_000
                val out = DataOutputStream(client.getOutputStream())
                val input = DataInputStream(client.getInputStream())

                Protocol.writeFrame(out, Protocol.HELLO, "test-token".toByteArray(Charsets.US_ASCII))
                assertEquals(Protocol.HELLO_OK, Protocol.readHeader(input).type)

                Protocol.writeFrame(
                    out,
                    Protocol.FILE_BEGIN,
                    Protocol.encodeFileMeta("नमस्ते.txt", 0L, 1, 1)
                )
                val ready = Protocol.readHeader(input)
                assertEquals(Protocol.READY, ready.type)
                assertEquals(0L, Protocol.decodeReady(Protocol.readPayload(input, ready)))

                Protocol.writeFrame(out, Protocol.FILE_END, Protocol.sha256(ByteArray(0)))

                val result = Protocol.readHeader(input)
                assertEquals(Protocol.FILE_RESULT, result.type)
                assertArrayEquals(byteArrayOf(0), Protocol.readPayload(input, result))
            }

            val value = received.get(5, TimeUnit.SECONDS)
            acceptor.join(5_000)
            assertEquals("test-token", value.token)
            assertEquals("नमस्ते.txt", value.meta.name)
            assertEquals(0L, value.meta.size)
            assertArrayEquals(Protocol.sha256(ByteArray(0)), value.digest)
        }
    }

    @Test
    fun truncatedStreamIsRejected() {
        val failure = CompletableFuture<Throwable>()
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val input = DataInputStream(socket.getInputStream())
                        try {
                            Protocol.readHeader(input)
                            failure.complete(AssertionError("expected failure"))
                        } catch (e: EOFException) {
                            failure.complete(e)
                        }
                    }
                } catch (e: Throwable) {
                    failure.complete(e)
                }
            }
            Socket("127.0.0.1", server.localPort).use { client ->
                client.getOutputStream().write(byteArrayOf(0, 0, 0))
                client.shutdownOutput()
            }
            val error = failure.get(5, TimeUnit.SECONDS)
            org.junit.Assert.assertTrue(error is EOFException)
        }
    }
}
