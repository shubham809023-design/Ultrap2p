package com.ultrap2p.app

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class TransferProgressData(
    val mode: String,
    val status: String,
    val fileName: String,
    val transferredBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val fileIndex: Int = 1,
    val fileCount: Int = 1,
    val detail: String = ""
)

internal fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

private typealias Header = Protocol.Header

object TcpTransport {
    private const val VERSION = Protocol.VERSION
    private const val HELLO = Protocol.HELLO
    private const val HELLO_OK = Protocol.HELLO_OK
    private const val QUEUE_END = Protocol.QUEUE_END
    private const val PREPARE_START = Protocol.PREPARE_START
    private const val PREPARE_END = Protocol.PREPARE_END
    private const val FILE_BEGIN = Protocol.FILE_BEGIN
    private const val READY = Protocol.READY
    private const val FILE_CHUNK = Protocol.FILE_CHUNK
    private const val FILE_END = Protocol.FILE_END
    private const val FILE_RESULT = Protocol.FILE_RESULT
    private const val MAX_FRAME = Protocol.MAX_FRAME
    private const val CHUNK_SIZE = Protocol.CHUNK_SIZE
    private const val TIMEOUT_MS = 15000
    private const val IDLE_TIMEOUT_MS = 30000L
    // Local hashing/SAF finalization is not network inactivity. These bounded
    // windows prevent the sender from declaring failure while the receiver is
    // still verifying a large resume prefix or copying a finalized document.
    private const val READY_TIMEOUT_MS = 300_000
    private const val FINALIZE_TIMEOUT_MS = 300_000
    private const val STREAM_IDLE_TIMEOUT_MS = 120_000L
    private const val FAILURE_DRAIN_TIMEOUT_MS = 5_000

    // Performance tuning
    // Performance-tuned buffers for high-throughput Wi-Fi Direct transfers.
    private const val SOCKET_BUFFER = 1024 * 1024     // kernel send/receive buffer
    private const val STREAM_BUFFER = 256 * 1024      // user-space socket stream buffer
    private const val FILE_WRITE_BUFFER = 512 * 1024  // receiver-side SAF write buffer
    private const val UI_UPDATE_INTERVAL_MS = 150L    // throttle for onStatus/onProgress
    private const val PART_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L
    private const val CONTENT_TAG_SAMPLE_BYTES = 64 * 1024

    private fun tuneSocket(socket: Socket) {
        try { socket.tcpNoDelay = true } catch (_: Exception) { }
        try { socket.keepAlive = true } catch (_: Exception) { }
    }

    private fun wrapOut(socket: Socket) =
        DataOutputStream(BufferedOutputStream(socket.getOutputStream(), STREAM_BUFFER))

    private fun wrapIn(socket: Socket) =
        DataInputStream(BufferedInputStream(socket.getInputStream(), STREAM_BUFFER))

    /** Writes one frame: 6-byte header in a single write, then payload slice, then flush. */
    private fun writeFrame(
        out: DataOutputStream,
        type: Int,
        payload: ByteArray = byteArrayOf(),
        length: Int = payload.size,
        flush: Boolean = true
    ) = Protocol.writeFrame(out, type, payload, length, flush)

    private fun readHeader(input: DataInputStream): Header = Protocol.readHeader(input)

    private fun readPayload(input: DataInputStream, header: Header): ByteArray =
        Protocol.readPayload(input, header)

    private fun fileResultMessage(input: DataInputStream, header: Header): String {
        if (header.type != FILE_RESULT || header.size < 1) {
            throw IllegalStateException("Receiver verification response नहीं मिला।")
        }
        return Protocol.decodeResult(readPayload(input, header))
    }

    private fun writeTransferFrame(
        out: DataOutputStream,
        input: DataInputStream,
        type: Int,
        payload: ByteArray = byteArrayOf(),
        length: Int = payload.size,
        flush: Boolean = true
    ) {
        try {
            writeFrame(out, type, payload, length, flush)
        } catch (e: IOException) {
            // Receiver may already have sent FILE_RESULT before the socket write failed.
            val remoteError = try {
                val header = readHeader(input)
                if (header.type == FILE_RESULT && header.size >= 1) fileResultMessage(input, header).ifBlank { null }
                else null
            } catch (_: Exception) { null }
            if (!remoteError.isNullOrBlank()) {
                throw IllegalStateException(remoteError, e)
            }
            throw e
        }
    }

    suspend fun handshake(
        host: String,
        port: Int,
        token: String,
        localBind: InetAddress,
        timeoutMs: Int = TIMEOUT_MS
    ): Boolean = withContext(Dispatchers.IO) {
        require(host.isNotBlank()) { "Receiver का P2P पता नहीं मिला।" }
        require(port in 1..65535) { "Port गलत है।" }
        require(token.matches(Regex("[0-9a-fA-F]{32,}"))) { "Session token गलत है।" }
        Socket().use { socket ->
            tuneSocket(socket)
            socket.bind(InetSocketAddress(localBind, 0))
            socket.connect(InetSocketAddress(host.trim(), port), timeoutMs)
            socket.soTimeout = timeoutMs
            val out = wrapOut(socket); val input = wrapIn(socket)
            writeFrame(out, HELLO, token.toByteArray(Charsets.US_ASCII))
            val response = readHeader(input)
            if (response.type != HELLO_OK || response.size != 0) throw SecurityException("Receiver ने session token अस्वीकार किया।")
            true
        }
    }

    /** Notify the receiver that the system file picker is open/closed. Each notification
     * uses a short authenticated control connection, so it never holds the server accept loop. */
    suspend fun setFilePickerActive(
        host: String,
        port: Int,
        token: String,
        localBind: InetAddress,
        active: Boolean
    ) = withContext(Dispatchers.IO) {
        val frameType = if (active) PREPARE_START else PREPARE_END
        Socket().use { socket ->
            tuneSocket(socket)
            socket.bind(InetSocketAddress(localBind, 0))
            socket.connect(InetSocketAddress(host.trim(), port), TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            val out = wrapOut(socket)
            val input = wrapIn(socket)
            writeFrame(out, HELLO, token.toByteArray(Charsets.US_ASCII))
            val response = readHeader(input)
            if (response.type != HELLO_OK || response.size != 0) {
                throw SecurityException("Receiver ने preparation signal स्वीकार नहीं किया।")
            }
            writeFrame(out, frameType)
        }
    }

    suspend fun sendFilesSequentially(
        resolver: ContentResolver, uris: List<Uri>, host: String, port: Int,
        onStatus: (String) -> Unit,
        onProgress: (TransferProgressData) -> Unit = {},
        token: String, localBindAddress: InetAddress
    ): String = withContext(Dispatchers.IO) {
        require(uris.isNotEmpty()) { "कोई फ़ाइल चुनी नहीं गई।" }
        require(host.isNotBlank()) { "IP address खाली है।" }
        require(port in 1..65535) { "Port गलत है।" }
        Socket().use { socket ->
            // Buffer sizes must be set BEFORE connect to take full effect.
            try { socket.sendBufferSize = SOCKET_BUFFER } catch (_: Exception) { }
            try { socket.receiveBufferSize = SOCKET_BUFFER } catch (_: Exception) { }
            tuneSocket(socket)
            socket.bind(InetSocketAddress(localBindAddress, 0))
            socket.connect(InetSocketAddress(host.trim(), port), TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            val lastActivity = AtomicLong(monotonicNowMs())
            val idleLimit = AtomicLong(IDLE_TIMEOUT_MS)
            // Blocking socket reads do not automatically stop when the calling
            // coroutine is cancelled. Keep the Job reference and close the socket
            // promptly on cancellation as well as on an inactivity timeout.
            val transferContext = currentCoroutineContext()
            val watchdog = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "UltraP2P-transfer-watchdog").apply { isDaemon = true }
            }
            val watchdogTask = watchdog.scheduleAtFixedRate({
                if (!transferContext.isActive ||
                    monotonicNowMs() - lastActivity.get() > idleLimit.get()
                ) {
                    try { socket.close() } catch (_: Exception) { }
                }
            }, 250, 250, TimeUnit.MILLISECONDS)
            try {
                val out = wrapOut(socket)
                val input = wrapIn(socket)
                writeFrame(out, HELLO, token.toByteArray(Charsets.US_ASCII))
                lastActivity.set(monotonicNowMs())
                val helloResponse = readHeader(input)
                if (helloResponse.type != HELLO_OK || helloResponse.size != 0) throw SecurityException("Receiver ने session token अस्वीकार किया।")
                val buffer = ByteArray(CHUNK_SIZE) // reused for every chunk
                var completed = 0
                for ((index, uri) in uris.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val name = sanitizeFileName(queryName(resolver, uri) ?: "file_${index + 1}")
                    val size = querySize(resolver, uri)
                    onProgress(TransferProgressData(
                        mode = "SEND", status = "TRANSFERRING", fileName = name,
                        transferredBytes = 0L, totalBytes = size,
                        fileIndex = index + 1, fileCount = uris.size,
                        detail = "भेजने की तैयारी…"
                    ))

                    // The receiver may hash a large existing partial file before it
                    // can answer READY. Treat that as local preparation, not a dead
                    // network link, but keep both the socket and watchdog bounded.
                    idleLimit.set(READY_TIMEOUT_MS.toLong())
                    try { socket.soTimeout = READY_TIMEOUT_MS } catch (_: Exception) { }
                    val contentTag = computeContentTag(resolver, uri)
                    val meta = Protocol.encodeFileMeta(name, size, index + 1, uris.size, contentTag)
                    writeFrame(out, FILE_BEGIN, meta)
                    lastActivity.set(monotonicNowMs())
                    val ready = readHeader(input)
                    lastActivity.set(monotonicNowMs())
                    if (ready.type == FILE_RESULT) {
                        val message = fileResultMessage(input, ready)
                        throw IllegalStateException(message.ifBlank { "Receiver ने फ़ाइल स्वीकार नहीं की।" })
                    }
                    if (ready.type != READY) throw IllegalStateException("Receiver ने फ़ाइल स्वीकार नहीं की।")
                    val readyPayload = if (ready.size > 0) readPayload(input, ready) else ByteArray(0)
                    val resumeOffset = Protocol.decodeReady(readyPayload)
                    if (size >= 0L && resumeOffset > size) {
                        throw IllegalStateException("Receiver resume offset file size से अधिक है ($resumeOffset > $size)")
                    }

                    // Streaming phase: a stalled provider can legitimately pause
                    // writes for longer than the old 30s watchdog.
                    idleLimit.set(STREAM_IDLE_TIMEOUT_MS)
                    try { socket.soTimeout = TIMEOUT_MS } catch (_: Exception) { }

                    val digest = MessageDigest.getInstance("SHA-256")
                    var sent = resumeOffset
                    var lastUi = 0L
                    val source = resolver.openInputStream(uri) ?: throw IllegalStateException("फ़ाइल नहीं खुली: $name")
                    source.use { stream ->
                        if (resumeOffset > 0L) {
                            onProgress(TransferProgressData(
                                mode = "SEND", status = "TRANSFERRING", fileName = name,
                                transferredBytes = resumeOffset, totalBytes = size,
                                fileIndex = index + 1, fileCount = uris.size,
                                detail = "Resume: ${formatTransferSize(resumeOffset)} पहले से सुरक्षित"
                            ))
                            // Read already-transferred prefix into digest so the final SHA-256 verifies the entire file
                            var skipped = 0L
                            while (skipped < resumeOffset) {
                                currentCoroutineContext().ensureActive()
                                val toRead = minOf(buffer.size.toLong(), resumeOffset - skipped).toInt()
                                val count = stream.read(buffer, 0, toRead)
                                if (count < 0) break
                                if (count == 0) continue
                                digest.update(buffer, 0, count)
                                skipped += count
                                lastActivity.set(monotonicNowMs())
                            }
                            if (skipped != resumeOffset) {
                                throw IllegalStateException("फ़ाइल में बदलाव हुआ; resume विफल ($skipped != $resumeOffset)")
                            }
                        }

                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = stream.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            digest.update(buffer, 0, count)
                            writeTransferFrame(out, input, FILE_CHUNK, buffer, count, flush = false)
                            sent += count
                            val now = monotonicNowMs()
                            lastActivity.set(now)
                            if (now - lastUi >= UI_UPDATE_INTERVAL_MS) {
                                lastUi = now
                                onStatus("भेज रहे हैं (${index + 1}/${uris.size}): $name — $sent bytes")
                                onProgress(TransferProgressData(
                                    mode = "SEND", status = "TRANSFERRING", fileName = name,
                                    transferredBytes = sent, totalBytes = size,
                                    fileIndex = index + 1, fileCount = uris.size
                                ))
                            }
                        }
                    }

                    // Finalization can include SHA-256 verification, SAF rename,
                    // or a full fallback copy on the receiver. Wait long enough,
                    // but never without a bound.
                    idleLimit.set(FINALIZE_TIMEOUT_MS.toLong())
                    try { socket.soTimeout = FINALIZE_TIMEOUT_MS } catch (_: Exception) { }
                    writeTransferFrame(out, input, FILE_END, digest.digest())
                    lastActivity.set(monotonicNowMs())
                    onProgress(TransferProgressData(
                        mode = "SEND", status = "VERIFYING", fileName = name,
                        transferredBytes = if (size >= 0L) size else sent,
                        totalBytes = size, fileIndex = index + 1, fileCount = uris.size,
                        detail = "SHA-256 verification…"
                    ))
                    val rh = readHeader(input)
                    lastActivity.set(monotonicNowMs())
                    val resultMessage = fileResultMessage(input, rh)
                    if (resultMessage.isNotBlank()) throw IllegalStateException(resultMessage)
                    completed++
                    onProgress(TransferProgressData(
                        mode = "SEND", status = "COMPLETED", fileName = name,
                        transferredBytes = if (size >= 0L) size else sent,
                        totalBytes = size, fileIndex = index + 1, fileCount = uris.size,
                        detail = "SHA-256 verified"
                    ))
                    onStatus("सफल: $name (SHA-256 verified)")
                }
                // Explicitly signal that the entire selected queue succeeded. The receiver
                // must not infer queue completion from EOF because failures also close sockets.
                idleLimit.set(IDLE_TIMEOUT_MS)
                try { socket.soTimeout = TIMEOUT_MS } catch (_: Exception) { }
                writeFrame(out, QUEUE_END)
                "Transfer complete: $completed/${uris.size} files; SHA-256 verified."
            } finally {
                watchdogTask.cancel(true)
                watchdog.shutdownNow()
            }
        }
    }

    private fun computeContentTag(resolver: ContentResolver, uri: Uri): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            var remaining = CONTENT_TAG_SAMPLE_BYTES
            resolver.openInputStream(uri)?.use { stream ->
                while (remaining > 0) {
                    val n = stream.read(buf, 0, minOf(buf.size, remaining))
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                    remaining -= n
                }
            } ?: return ""
            digest.digest().take(8).joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun queryName(resolver: ContentResolver, uri: Uri): String? {
        var c: Cursor? = null
        try {
            c = resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0)
        } catch (_: Exception) {
        } finally { c?.close() }

        // Some providers expose only the OpenableColumns contract.
        return try {
            c = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (c != null && c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        } catch (_: Exception) { null } finally { c?.close() }
    }

    private fun querySize(resolver: ContentResolver, uri: Uri): Long {
        var c: Cursor? = null
        try {
            c = resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        } catch (_: Exception) {
        } finally { c?.close() }

        return try {
            c = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            if (c != null && c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } catch (_: Exception) { -1L } finally { c?.close() }
    }

    class Server(private val port: Int = 45821, @Volatile var sessionToken: String) {
        private val lifecycleLock = Any()
        @Volatile private var serverSocket: ServerSocket? = null
        @Volatile private var activeClient: Socket? = null
        @Volatile private var stopped: Boolean = false
        /** Timestamp of the last authenticated sender activity, used by the receiver idle timeout. */
        @Volatile var lastActivityAt: Long = monotonicNowMs()
            private set
        @Volatile var serverStartedAt: Long = monotonicNowMs()
            private set
        @Volatile var hasAuthenticatedSender: Boolean = false
            private set
        /** True after at least one successful file and the sender closes its queue connection. */
        @Volatile var queueCompleted: Boolean = false
            private set
        @Volatile var transferInProgress: Boolean = false
            private set
        @Volatile var senderSelectingFiles: Boolean = false
            private set
        @Volatile private var senderSelectingSince: Long = 0L
        /**
         * Intentional Feature: Bounded Picker-Open Suppression (10-minute safety cap).
         * - Purpose: Keep the 30s idle timer paused while the sender's file picker
         *   is open, but cap at 10 minutes so a lost PREPARE_END cannot leak the
         *   receiver group indefinitely.
         */
        fun isSenderSelectingFiles(now: Long = monotonicNowMs()): Boolean =
            senderSelectingFiles && senderSelectingSince > 0L && now - senderSelectingSince < 10 * 60_000L

        private fun pruneStalePartFiles(tempDir: File, nowWallMs: Long = System.currentTimeMillis()) {
            val files = tempDir.listFiles() ?: return
            for (file in files) {
                if (!file.isFile || !file.name.endsWith(Protocol.PART_EXTENSION)) continue
                val modified = file.lastModified()
                if (modified > 0L && nowWallMs - modified > PART_RETENTION_MS) {
                    try { file.delete() } catch (_: Exception) { }
                }
            }
        }

        private fun tempReceiveDirectory(context: Context): File {
            val base = context.getExternalFilesDir(null)
                ?: throw IllegalStateException("App-private storage उपलब्ध नहीं।")
            val dir = File(base, "UltraP2P")
            if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
                throw IllegalStateException("Temp फ़ोल्डर नहीं बन सका।")
            }
            return dir
        }

        private fun queryCompletedDownloadNames(resolver: ContentResolver): Set<String> {
            val names = HashSet<String>()
            var c: Cursor? = null
            try {
                c = resolver.query(
                    DOWNLOADS_COLLECTION,
                    arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                    "(${MediaStore.Downloads.RELATIVE_PATH}=? OR ${MediaStore.Downloads.RELATIVE_PATH}=?) AND ${MediaStore.Downloads.IS_PENDING}=0",
                    arrayOf(RELATIVE_PATH, RELATIVE_PATH_NO_SLASH),
                    null
                )
                while (c != null && c.moveToNext()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) names.add(name)
                }
            } catch (_: Exception) {
            } finally {
                c?.close()
            }
            return names
        }

        suspend fun start(
            onStatus: (String) -> Unit,
            onProgress: (TransferProgressData) -> Unit = {},
            bindAddress: InetAddress,
            context: Context
        ) = withContext(Dispatchers.IO) {
            val serverContext = currentCoroutineContext()
            val cancellationWatcher = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "UltraP2P-server-cancel-watchdog").apply { isDaemon = true }
            }
            val cancellationTask = cancellationWatcher.scheduleAtFixedRate({
                if (!serverContext.isActive) {
                    // accept() and readHeader() are blocking calls. Closing both
                    // sockets is what actually releases the IO worker on cancel.
                    try { activeClient?.close() } catch (_: Exception) { }
                    try { serverSocket?.close() } catch (_: Exception) { }
                }
            }, 250, 250, TimeUnit.MILLISECONDS)
            try {
            // Never leak a second listener on the same Server instance (e.g. Retry
            // tapped while a previous start is still active). Restart must go
            // through stop() first, which closes the existing socket.
            val staleSocket: ServerSocket? = synchronized(lifecycleLock) {
                if (serverSocket != null && !stopped) {
                    onStatus("Listening on port $port")
                    return@withContext
                }
                val previous = serverSocket
                serverSocket = null
                stopped = false
                sessionToken = ""
                hasAuthenticatedSender = false
                queueCompleted = false
                senderSelectingFiles = false
                senderSelectingSince = 0L
                transferInProgress = false
                serverStartedAt = monotonicNowMs()
                lastActivityAt = serverStartedAt
                previous
            }
            try { staleSocket?.close() } catch (_: Exception) { }
            try { pruneStalePartFiles(tempReceiveDirectory(context)) } catch (_: Exception) { }
            ServerSocket().use { server ->
                server.reuseAddress = true
                // Must be set before bind; accepted sockets inherit it.
                try { server.receiveBufferSize = SOCKET_BUFFER } catch (_: Exception) { }
                server.bind(InetSocketAddress(bindAddress, port))
                val acceptedListener = synchronized(lifecycleLock) {
                    if (stopped) {
                        false
                    } else {
                        serverSocket = server
                        true
                    }
                }
                if (!acceptedListener) {
                    return@withContext
                }
                onStatus("Listening on port $port")
                try {
                    while (!stopped && currentCoroutineContext().isActive) {
                        try {
                            server.accept().use { client ->
                                if (stopped) return@use
                                activeClient = client
                                try {
                                    tuneSocket(client)
                                    try { client.sendBufferSize = SOCKET_BUFFER } catch (_: Exception) { }
                                    client.soTimeout = TIMEOUT_MS
                                    handleClient(client, context, onStatus, onProgress)
                                } finally {
                                    if (activeClient === client) activeClient = null
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: SocketException) {
                            if (!stopped && currentCoroutineContext().isActive) throw e
                        } catch (e: Exception) {
                            if (!stopped) onStatus("Client error: ${e.message ?: "unknown error"}")
                        }
                    }
                } finally {
                    // Only clear state if this call still owns the listener.
                    synchronized(lifecycleLock) {
                        if (serverSocket === server) {
                            serverSocket = null
                            stopped = true
                        }
                    }
                }
            }
            } finally {
                cancellationTask.cancel(true)
                cancellationWatcher.shutdownNow()
            }
        }

        /**
         * UltraP2P is intentionally single-client per transfer queue.
         * Connections are admitted sequentially; simultaneous multi-sender is not supported.
         */
        private fun handleClient(
            client: Socket,
            context: Context,
            onStatus: (String) -> Unit,
            onProgress: (TransferProgressData) -> Unit
        ) {
            val input = wrapIn(client)
            val out = wrapOut(client)
            val hello = try { readHeader(input) } catch (_: EOFException) { return }
            if (hello.type != HELLO || hello.size !in 32..128) throw SecurityException("पहले HELLO authentication ज़रूरी है।")
            val receivedToken = String(readPayload(input, hello), Charsets.US_ASCII).trim()
            if (receivedToken.isBlank()) throw SecurityException("खाली session token अमान्य है।")

            // In QR-free Wi-Fi Direct mode, the connecting peer was admitted into the
            // private P2P group. Bind the session token for the active transfer,
            // but allow a fresh token once the receiver is idle so a reconnected
            // sender does not need to restart the whole receiver session.
            if (sessionToken.isBlank()) {
                sessionToken = receivedToken
            } else if (!tokensMatch(sessionToken, receivedToken)) {
                val now = monotonicNowMs()
                if (senderSelectingFiles && !isSenderSelectingFiles(now)) {
                    senderSelectingFiles = false
                    senderSelectingSince = 0L
                }
                val receiverIdle = !transferInProgress && !isSenderSelectingFiles(now)
                if (receiverIdle) {
                    sessionToken = receivedToken
                } else {
                    throw SecurityException("Session token गलत या रद्द हो चुका है।")
                }
            }
            hasAuthenticatedSender = true
            // A new authenticated connection starts a new queue window; QUEUE_END
            // must not leave this flag set across batches.
            queueCompleted = false
            lastActivityAt = monotonicNowMs() // sender authenticated; it may now be selecting files
            writeFrame(out, HELLO_OK)
            while (true) {
                val h = try { readHeader(input) } catch (_: EOFException) { return }
                when (h.type) {
                    QUEUE_END -> {
                        if (h.size != 0) throw IllegalStateException("Invalid queue-end frame")
                        queueCompleted = true
                        senderSelectingFiles = false
                        lastActivityAt = monotonicNowMs()
                        return
                    }
                    PREPARE_START -> {
                        if (h.size != 0) throw IllegalStateException("Invalid preparation frame")
                        senderSelectingFiles = true
                        senderSelectingSince = monotonicNowMs()
                        lastActivityAt = senderSelectingSince
                        return
                    }
                    PREPARE_END -> {
                        if (h.size != 0) throw IllegalStateException("Invalid preparation frame")
                        senderSelectingFiles = false
                        senderSelectingSince = 0L
                        lastActivityAt = monotonicNowMs()
                        return
                    }
                    FILE_BEGIN -> {
                        senderSelectingFiles = false
                        senderSelectingSince = 0L
                        lastActivityAt = monotonicNowMs()
                        transferInProgress = true
                        try {
                            receiveFile(client, context, input, out, h, onStatus) { progress ->
                                if (progress.status == "TRANSFERRING" || progress.status == "VERIFYING") {
                                    lastActivityAt = monotonicNowMs()
                                }
                                onProgress(progress)
                            }
                        } finally {
                            transferInProgress = false
                            lastActivityAt = monotonicNowMs()
                        }
                    }
                    else -> throw IllegalStateException("Authentication के बाद unsupported frame: ${h.type}")
                }
            }
        }

        private fun receiveFile(
            client: Socket,
            context: Context,
            input: DataInputStream,
            out: DataOutputStream,
            h: Header,
            onStatus: (String) -> Unit,
            onProgress: (TransferProgressData) -> Unit
        ) {
            var safeName = "received_file"
            var expectedSize = -1L
            var fileIndex = 1
            var fileCount = 1
            var receivedBytes = 0L
            var partFile: File? = null
            var verified = false
            var readySent = false
            var failureResponseSent = false
            var discardPartial = false

            try {
                val meta = readPayload(input, h)
                val tempDir = tempReceiveDirectory(context)
                val fileMeta = Protocol.decodeFileMeta(meta)
                expectedSize = fileMeta.size
                safeName = sanitizeFileName(fileMeta.name)
                fileIndex = fileMeta.fileIndex
                fileCount = fileMeta.fileCount
                // Strict file identity: include expected size and optional content tag
                // (first 64 KiB SHA-256 prefix) to avoid colliding same-name/same-size files.
                val safeTag = fileMeta.contentTag
                    .filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
                    .lowercase()
                    .take(16)
                val sizeSpecificPartName = when {
                    expectedSize > 0L && safeTag.isNotEmpty() -> "$safeName.$expectedSize.$safeTag${Protocol.PART_EXTENSION}"
                    expectedSize > 0L -> "$safeName.$expectedSize${Protocol.PART_EXTENSION}"
                    else -> "$safeName${Protocol.PART_EXTENSION}"
                }
                val legacyPartName = "$safeName${Protocol.PART_EXTENSION}"

                onProgress(TransferProgressData(
                    mode = "RECEIVE", status = "TRANSFERRING", fileName = safeName,
                    transferredBytes = 0L, totalBytes = expectedSize,
                    fileIndex = fileIndex, fileCount = fileCount, detail = "फ़ाइल प्राप्त करने की तैयारी…"
                ))

                // Check for existing partial file in app-private temp dir to resume.
                // Tagged transfers never fall back to an untagged legacy part file.
                val existingPart = findExistingPartFile(tempDir, sizeSpecificPartName)
                    ?: (if (safeTag.isEmpty() && expectedSize > 0L) findExistingPartFile(tempDir, legacyPartName) else null)
                val digest = MessageDigest.getInstance("SHA-256")
                var resumeOffset = 0L
                var appendMode = false

                if (existingPart != null && expectedSize > 0L && existingPart.length() > 0L && existingPart.length() <= expectedSize) {
                    val existingSize = existingPart.length()
                    var preRead = 0L
                    var prefixValid = false
                    try {
                        FileInputStream(existingPart).use { inStream ->
                            val buf = ByteArray(CHUNK_SIZE)
                            while (preRead < existingSize) {
                                val toRead = minOf(buf.size.toLong(), existingSize - preRead).toInt()
                                val count = inStream.read(buf, 0, toRead)
                                if (count <= 0) break
                                digest.update(buf, 0, count)
                                preRead += count
                                lastActivityAt = monotonicNowMs()
                            }
                        }
                        if (preRead == existingSize) prefixValid = true
                    } catch (_: Exception) {
                        prefixValid = false
                    }

                    if (prefixValid) {
                        resumeOffset = existingSize
                        partFile = existingPart
                        receivedBytes = resumeOffset
                        appendMode = true
                        onProgress(TransferProgressData(
                            mode = "RECEIVE", status = "TRANSFERRING", fileName = safeName,
                            transferredBytes = resumeOffset, totalBytes = expectedSize,
                            fileIndex = fileIndex, fileCount = fileCount,
                            detail = "Resume: ${formatTransferSize(resumeOffset)} पहले से सुरक्षित"
                        ))
                    } else {
                        digest.reset()
                        try { existingPart.delete() } catch (_: Exception) { }
                    }
                }

                if (partFile == null) {
                    partFile = File(tempDir, sizeSpecificPartName)
                    appendMode = false
                }

                val targetPart = partFile
                val raw = FileOutputStream(targetPart, appendMode)
                var expectedHash: ByteArray? = null

                BufferedOutputStream(raw, FILE_WRITE_BUFFER).use { output ->
                    // READY with resume offset to sender
                    writeFrame(out, READY, Protocol.encodeReady(resumeOffset))
                    readySent = true
                    if (resumeOffset > 0L) {
                        // The sender has to read and hash its own prefix before the
                        // first new chunk arrives. That is local work, not a dead
                        // link; keep the first-chunk window aligned with the
                        // sender's READY phase, then return to normal idle rules.
                        try { client.soTimeout = 300_000 } catch (_: Exception) { }
                    } else {
                        try { client.soTimeout = STREAM_IDLE_TIMEOUT_MS.toInt() } catch (_: Exception) { }
                    }
                    val chunkBuf = ByteArray(CHUNK_SIZE) // reused for every chunk
                    var total = resumeOffset
                    var lastUi = 0L
                    var firstChunkReceived = false
                    while (true) {
                        val next = readHeader(input)
                        when (next.type) {
                            FILE_CHUNK -> {
                                if (!firstChunkReceived) {
                                    firstChunkReceived = true
                                    try {
                                        client.soTimeout = STREAM_IDLE_TIMEOUT_MS.toInt()
                                    } catch (_: Exception) { }
                                }
                                if (next.size !in 1..CHUNK_SIZE) {
                                    discardPartial = true
                                    throw IllegalStateException("Invalid chunk size")
                                }
                                input.readFully(chunkBuf, 0, next.size)
                                output.write(chunkBuf, 0, next.size)
                                digest.update(chunkBuf, 0, next.size)
                                total += next.size
                                receivedBytes = total
                                if (expectedSize >= 0 && total > expectedSize) {
                                    discardPartial = true
                                    throw IllegalStateException("File size mismatch")
                                }
                                val now = monotonicNowMs()
                                if (now - lastUi >= UI_UPDATE_INTERVAL_MS) {
                                    lastUi = now
                                    onStatus("रिसीव हो रही है: $safeName — $total bytes")
                                    onProgress(TransferProgressData(
                                        mode = "RECEIVE", status = "TRANSFERRING", fileName = safeName,
                                        transferredBytes = total, totalBytes = expectedSize,
                                        fileIndex = fileIndex, fileCount = fileCount
                                    ))
                                }
                            }
                            FILE_END -> {
                                val hash = readPayload(input, next)
                                onProgress(TransferProgressData(
                                    mode = "RECEIVE", status = "VERIFYING", fileName = safeName,
                                    transferredBytes = total, totalBytes = expectedSize,
                                    fileIndex = fileIndex, fileCount = fileCount,
                                    detail = "SHA-256 verification…"
                                ))
                                if (hash.size != Protocol.DIGEST_BYTES || !MessageDigest.isEqual(hash, digest.digest())) {
                                    discardPartial = true
                                    throw IllegalStateException("SHA-256 verification failed")
                                }
                                if (expectedSize >= 0 && total != expectedSize) {
                                    discardPartial = true
                                    throw IllegalStateException("File size mismatch")
                                }
                                expectedHash = hash
                                verified = true
                                break
                            }
                            else -> {
                                discardPartial = true
                                throw IllegalStateException("Unexpected transfer frame: ${next.type}")
                            }
                        }
                    }
                    output.flush()
                } // use{} flushes and closes the temp file before publishing to MediaStore

                val savedSize = targetPart.length()
                if (expectedSize >= 0L && savedSize != expectedSize) {
                    discardPartial = true
                    throw IllegalStateException("फ़ाइल सुरक्षित करने में विफल: साइज़ मेल नहीं खाती ($savedSize != $expectedSize)")
                }

                // Publish verified temp file to MediaStore.Downloads (Download/UltraP2P/)
                val resolver = context.contentResolver
                val existingNames = queryCompletedDownloadNames(resolver)
                val finalSafeName = uniqueDisplayName(safeName, existingNames)
                val ext = finalSafeName.substringAfterLast('.', "").lowercase()
                val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, finalSafeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, RELATIVE_PATH)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val publishedUri = resolver.insert(DOWNLOADS_COLLECTION, values)
                    ?: throw IllegalStateException("Download/UltraP2P में फ़ाइल नहीं बन सकी।")
                try {
                    val outStream = resolver.openOutputStream(publishedUri)
                        ?: throw IllegalStateException("Download/UltraP2P फ़ाइल खुल नहीं सकी।")
                    outStream.use { outS ->
                        FileInputStream(targetPart).use { inS ->
                            inS.copyTo(outS)
                            outS.flush()
                        }
                    }
                    val finishValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    val updated = resolver.update(publishedUri, finishValues, null, null)
                    if (updated <= 0) {
                        throw IllegalStateException("MediaStore फ़ाइल publish नहीं हुई।")
                    }
                    val verifyStream = resolver.openInputStream(publishedUri)
                        ?: throw IllegalStateException("Published फ़ाइल जाँच के लिए नहीं खुली।")
                    val publishedDigest = MessageDigest.getInstance("SHA-256")
                    var publishedBytes = 0L
                    verifyStream.use { verifyIn ->
                        val verifyBuf = ByteArray(64 * 1024)
                        while (true) {
                            val n = verifyIn.read(verifyBuf)
                            if (n <= 0) break
                            publishedDigest.update(verifyBuf, 0, n)
                            publishedBytes += n
                        }
                    }
                    if (expectedSize >= 0L && publishedBytes != expectedSize) {
                        throw IllegalStateException("Published फ़ाइल साइज़ मेल नहीं खाती ($publishedBytes != $expectedSize)")
                    }
                    expectedHash?.let { targetHash ->
                        if (!MessageDigest.isEqual(targetHash, publishedDigest.digest())) {
                            throw IllegalStateException("Published फ़ाइल का SHA-256 मेल नहीं खाया।")
                        }
                    }
                } catch (e: Exception) {
                    try { resolver.delete(publishedUri, null, null) } catch (_: Exception) { }
                    throw IllegalStateException("फ़ाइल को Download/UltraP2P में सेव करने में विफल: ${e.message ?: "unknown error"}", e)
                }
                try { targetPart.delete() } catch (_: Exception) { }

                writeFrame(out, FILE_RESULT, Protocol.encodeResult(success = true))
                onProgress(TransferProgressData(
                    mode = "RECEIVE", status = "COMPLETED", fileName = safeName,
                    transferredBytes = if (expectedSize >= 0L) expectedSize else receivedBytes,
                    totalBytes = expectedSize, fileIndex = fileIndex, fileCount = fileCount,
                    detail = "SHA-256 verified"
                ))
                onStatus("Received and verified: $safeName")
            } catch (e: CancellationException) {
                // Server stop / coroutine cancellation must not be reported as a
                // protocol failure, and must not block in the drain loop.
                throw e
            } catch (e: Exception) {
                val errorMessage = e.message ?: e.javaClass.simpleName.ifBlank { "receive failed" }
                if (discardPartial) {
                    try { partFile?.delete() } catch (_: Exception) {}
                }
                onProgress(TransferProgressData(
                    mode = "RECEIVE", status = "FAILED", fileName = safeName,
                    transferredBytes = receivedBytes, totalBytes = expectedSize,
                    fileIndex = fileIndex, fileCount = fileCount, detail = "Transfer failed: $errorMessage"
                ))
                onStatus("Receive failed: $errorMessage")
                try {
                    writeFrame(out, FILE_RESULT, Protocol.encodeResult(success = false, message = errorMessage))
                    failureResponseSent = true
                } catch (_: Exception) { }

                // Before READY, sender is waiting for the first response and will not send chunks.
                // After READY, half-close our output and drain the sender's remaining frames/raw bytes
                // until it observes FILE_RESULT and closes, preventing an avoidable TCP RST.
                if (readySent && failureResponseSent) {
                    try { client.shutdownOutput() } catch (_: Exception) { }
                    // Never let a peer that keeps the socket open stall this thread.
                    try { client.soTimeout = FAILURE_DRAIN_TIMEOUT_MS } catch (_: Exception) { }
                    try {
                        val drainBuffer = ByteArray(8192)
                        while (input.read(drainBuffer) >= 0) { /* drain remaining sender bytes */ }
                    } catch (_: Exception) { }
                }
                throw e
            } finally {
                if (!verified && discardPartial) {
                    // Delete only damaged data (SHA/size/frame errors). A network
                    // interruption or timeout keeps .ultrap2p_part for resume.
                    try { partFile?.delete() } catch (_: Exception) {}
                }
            }
        }

        private fun findExistingPartFile(dir: File, targetName: String): File? {
            val candidate = File(dir, targetName)
            return if (candidate.isFile) candidate else null
        }

        /** Abort only the currently connected sender while keeping the listening server alive. */
        fun cancelCurrentTransfer() {
            try { activeClient?.close() } catch (_: Exception) { }
        }

        fun stop() {
            val clientToClose: Socket?
            val serverToClose: ServerSocket?
            synchronized(lifecycleLock) {
                stopped = true
                sessionToken = ""
                hasAuthenticatedSender = false
                clientToClose = activeClient
                serverToClose = serverSocket
            }
            try { clientToClose?.close() } catch (_: Exception) { }
            try { serverToClose?.close() } catch (_: Exception) { }
        }

        private companion object {
            val DOWNLOADS_COLLECTION: Uri
                get() = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            const val RELATIVE_PATH = "Download/UltraP2P/"
            const val RELATIVE_PATH_NO_SLASH = "Download/UltraP2P"
        }
    }
}
