package com.ultrap2p.app

import kotlinx.coroutines.launch
import android.net.Uri
import android.net.wifi.p2p.WifiP2pConfig
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.security.SecureRandom
import android.content.Intent
import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = androidx.compose.ui.graphics.Color(0xFF17263F)
private val Muted = androidx.compose.ui.graphics.Color(0xFF738198)
private val Cyan = androidx.compose.ui.graphics.Color(0xFF86DDF2)
private val Violet = androidx.compose.ui.graphics.Color(0xFFB9A8FF)
private val Glass = androidx.compose.ui.graphics.Color(0xAFFFFFFF)

@Composable
internal fun UltraP2PReceiveScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var serverRunning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Server stopped") }
    var activeReceiveTransfer by remember { mutableStateOf<TransferUiState?>(null) }
    var receiveLastBytes by remember { mutableStateOf(0L) }
    var receiveLastAt by remember { mutableStateOf(0L) }
    var receiveSpeed by remember { mutableStateOf(0L) }
    var receiveCurrentFile by remember { mutableStateOf("") }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val receiveProgressHandler: (TransferProgressData) -> Unit = { p ->
        mainHandler.post {
            // Ignore a late failure event after the user has explicitly cancelled.
            if (activeReceiveTransfer?.status == TransferUiStatus.CANCELLED && p.status == "FAILED") {
                return@post
            }
            val now = System.currentTimeMillis()
            val newFile = p.fileName != receiveCurrentFile
            if (newFile || receiveLastAt == 0L || p.transferredBytes < receiveLastBytes) {
                receiveCurrentFile = p.fileName
                receiveLastBytes = p.transferredBytes
                receiveLastAt = now
                receiveSpeed = 0L
            } else {
                val delta = p.transferredBytes - receiveLastBytes
                val elapsed = now - receiveLastAt
                if (p.status == "TRANSFERRING" && elapsed >= 500L && delta >= 0L) {
                    receiveSpeed = delta * 1000L / elapsed.coerceAtLeast(1L)
                    receiveLastBytes = p.transferredBytes
                    receiveLastAt = now
                }
            }
            activeReceiveTransfer = TransferUiState(
                mode = TransferMode.RECEIVE,
                status = when (p.status) {
                    "PREPARING" -> TransferUiStatus.PREPARING
                    "COMPLETED" -> TransferUiStatus.COMPLETED
                    "FAILED" -> TransferUiStatus.FAILED
                    "VERIFYING" -> TransferUiStatus.VERIFYING
                    "CANCELLED" -> TransferUiStatus.CANCELLED
                    else -> TransferUiStatus.TRANSFERRING
                },
                fileName = p.fileName,
                transferredBytes = p.transferredBytes,
                totalBytes = p.totalBytes,
                speedBytesPerSecond = receiveSpeed,
                fileIndex = p.fileIndex,
                fileCount = p.fileCount,
                detail = p.detail
            )
        }
    }
    val isReceiving = activeReceiveTransfer?.status == TransferUiStatus.TRANSFERRING ||
        activeReceiveTransfer?.status == TransferUiStatus.PREPARING ||
        activeReceiveTransfer?.status == TransferUiStatus.VERIFYING

    // Keep screen awake during active receiving so Wi-Fi does not sleep/disconnect
    DisposableEffect(isReceiving) {
        val window = (context as? android.app.Activity)?.window
        if (isReceiving && window != null) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    var p2pAddressLabel by remember { mutableStateOf("Wi-Fi Direct group तैयार हो रहा है…") }
    var groupName by remember { mutableStateOf("") }
    var receiverReady by remember { mutableStateOf(false) }
    var serverJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val server = remember { TcpTransport.Server(45821, "") }  // QR-free mode: blank token

    var confirmExitDialog by remember { mutableStateOf(false) }

    // Intercept Back button to prevent accidental disconnection or loss of file transfers
    BackHandler(enabled = true) {
        if (isReceiving || serverRunning || receiverReady) {
            confirmExitDialog = true
        } else {
            onBack()
        }
    }
    val p2pManager = remember {
        WifiDirectManager(context, { msg -> status = msg }, { }, { _, _ -> }, { receiverReady = false })
    }
    val p2pPermissions = remember {
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) scope.launch { startReceiverSession(context, p2pManager, server, { groupName = it }, { p2pAddressLabel = it }, { msg -> status = msg; if (msg.startsWith("Listening on port")) serverRunning = true }, { ready -> receiverReady = ready }, { job -> serverJob = job }, receiveProgressHandler) }
        else status = "Wi-Fi Direct permission नहीं मिली। Settings में अनुमति दें और फिर स्क्रीन दोबारा खोलें।"
    }
    var destinationLabel by remember { mutableStateOf("फ़ोल्डर नहीं चुना") }
    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                server.setDestination(context.contentResolver, uri)
                context.getSharedPreferences("ultrap2p", android.content.Context.MODE_PRIVATE)
                    .edit().putString("receive_tree_uri", uri.toString()).apply()
                destinationLabel = uri.lastPathSegment ?: "फ़ोल्डर चुना गया"
                status = "Receive folder selected"
            } catch (e: Exception) {
                status = "Folder error: ${e.message ?: "permission failed"}"
            }
        }
    }

    LaunchedEffect(Unit) {
        val saved = context.getSharedPreferences("ultrap2p", android.content.Context.MODE_PRIVATE)
            .getString("receive_tree_uri", null)
        if (saved != null) try {
            val uri = Uri.parse(saved); server.setDestination(context.contentResolver, uri)
            destinationLabel = uri.lastPathSegment ?: "फ़ोल्डर चुना गया"
        } catch (_: Exception) { }
        p2pManager.register()
        val granted = p2pPermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        if (granted) startReceiverSession(context, p2pManager, server, { groupName = it }, { p2pAddressLabel = it }, { msg -> status = msg; if (msg.startsWith("Listening on port")) serverRunning = true }, { ready -> receiverReady = ready }, { job -> serverJob = job }, receiveProgressHandler)
        else permissionLauncher.launch(p2pPermissions)
    }

    // Auto-clean the Wi-Fi Direct group when it has been idle for 30 seconds.
    // Authenticated HELLO updates lastActivityAt, giving the sender time to open
    // its file picker; actual transfer activity refreshes the same timestamp.
    LaunchedEffect(receiverReady) {
        if (!receiverReady) return@LaunchedEffect
        while (receiverReady) {
            kotlinx.coroutines.delay(500L)
            val idleFor = System.currentTimeMillis() - server.lastActivityAt
            val queueFinished = server.queueCompleted
            if (queueFinished || (idleFor >= 30_000L && !server.transferInProgress && !server.isSenderSelectingFiles())) {
                val finishedNormally = queueFinished
                status = if (finishedNormally) {
                    "सभी फ़ाइलें सफलतापूर्वक ट्रांसफर हुईं; Wi-Fi Direct बंद हो रहा है…"
                } else {
                    "30 सेकंड तक कोई ट्रांसफर नहीं हुआ; Wi-Fi Direct बंद हो रहा है…"
                }
                server.stop()
                serverJob?.cancel()
                try { p2pManager.cancelPending() } catch (_: Exception) { }
                try { p2pManager.removeGroup() } catch (_: Exception) { }
                try { p2pManager.awaitGroupCleared(1500) } catch (_: Exception) { }
                try { p2pManager.unregister() } catch (_: Exception) { }
                serverRunning = false
                receiverReady = false
                status = if (finishedNormally) "ट्रांसफर पूरा; Wi-Fi Direct डिस्कनेक्ट हो गया।" else "Idle timeout; Wi-Fi Direct डिस्कनेक्ट हो गया।"
                break
            }
        }
    }

    DisposableEffect(server) {
        onDispose {
            val wasRunning = serverRunning
            try { server.cancelCurrentTransfer() } catch (_: Exception) { }
            server.stop()
            serverJob?.cancel()
            try { p2pManager.unregister() } catch (_: Exception) { }
            AppScopes.cleanup.launch {
                try { p2pManager.cancelPending() } catch (_: Exception) { }
                try { p2pManager.removeGroup() } catch (_: Exception) { }
                try { p2pManager.awaitGroupCleared(1500) } catch (_: Exception) { }
            }
            if (wasRunning) {
                showServerToast(
                    context, "Server Off",
                    android.graphics.Color.rgb(220, 38, 38)
                )
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFFF5F8FF), Color(0xFFEAF2FF), Color(0xFFF7F4FF))))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onBack) { Text("← Back", color = Ink) }
            androidx.compose.material3.OutlinedButton(
                onClick = { folderPicker.launch(null) },
                modifier = Modifier.widthIn(max = 220.dp),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = AppIcons.FolderOpen,
                    contentDescription = "Choose receive folder",
                    modifier = Modifier.size(17.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = destinationLabel,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.height(28.dp))
        Box(
            Modifier.size(82.dp).clip(RoundedCornerShape(27.dp))
                .background(Color(0x22DFF5FF))
                .border(1.dp, Brush.linearGradient(listOf(Cyan, Violet)), RoundedCornerShape(27.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(AppIcons.Download, contentDescription = "Receive", tint = Color(0xFF3676C9), modifier = Modifier.size(43.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text("Receive File", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(8.dp))
        Text("दोनों फ़ोन में Wi-Fi चालू रखें। Sender Nearby Devices से जुड़ सकता है।", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))

        // Ready-to-Receive hero: rone rings bound to actual session state.
        ReceiveReadyHero(
            ready = serverRunning && receiverReady,
            statusText = when {
                !receiverReady -> "Wi-Fi Direct तैयार हो रहा है…"
                else -> "Connection का इंतजार हो रहा है…"
            }
        )
        Spacer(Modifier.height(24.dp))
        ReceiveInfoCard(label = "Wi-Fi Direct Group", value = if (receiverReady) groupName else p2pAddressLabel, icon = AppIcons.Smartphone)
        Spacer(Modifier.height(11.dp))
        ReceiveInfoCard(label = "TCP Port", value = "45821", icon = AppIcons.SwapHoriz)
        Spacer(Modifier.height(20.dp))
        Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .background(if (serverRunning) Color(0x222DE0A0) else Color(0x22A3B2CC))
                .border(1.dp, if (serverRunning) Color(0x667DEBD8) else Color(0x558A9AB5), RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(10.dp).background(if (serverRunning) Color(0xFF159B62) else Muted, CircleShape))
            Spacer(Modifier.width(10.dp))
            Text(status, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        if (!receiverReady) {
            Spacer(Modifier.height(8.dp))
            androidx.compose.material3.Button(
                onClick = {
                    scope.launch {
                        startReceiverSession(
                            context, p2pManager, server,
                            { groupName = it }, { p2pAddressLabel = it },
                            { msg -> status = msg; if (msg.startsWith("Listening on port")) serverRunning = true },
                            { ready -> receiverReady = ready },
                            { job -> serverJob = job },
                            receiveProgressHandler
                        )
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
            ) {
                Icon(AppIcons.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("नया रिसीव सेशन शुरू करें", fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("Sequential TCP transfer • 64 KB chunks • SHA-256 verification", color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
    }

    if (confirmExitDialog) {
        AlertDialog(
            onDismissRequest = { confirmExitDialog = false },
            title = {
                Text(
                    if (isReceiving) "ट्रांसफर रद्द करें?" else "रिसीवर बंद करें?",
                    color = Ink,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    if (isReceiving) "फ़ाइल प्राप्त हो रही है। क्या आप इसे रद्द करना चाहते हैं?"
                    else "Wi-Fi Direct कनेक्शन बंद करके वापस जाना चाहते हैं?",
                    color = Ink
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmExitDialog = false
                    if (isReceiving) {
                        server.cancelCurrentTransfer()
                        activeReceiveTransfer = activeReceiveTransfer?.copy(
                            status = TransferUiStatus.CANCELLED,
                            detail = "रिसीव ट्रांसफर रद्द किया गया"
                        )
                    }
                    onBack()
                }) {
                    Text("बाहर जाएँ", color = Color(0xFFDC2626), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmExitDialog = false }) {
                    Text("स्क्रीन पर रहें", color = Ink)
                }
            },
            containerColor = Color(0xFFF7FAFF)
        )
    }

    activeReceiveTransfer?.let { transferState ->
        TransferProgressScreen(
            state = transferState,
            onCancel = {
                server.cancelCurrentTransfer()
                activeReceiveTransfer = transferState.copy(
                    status = TransferUiStatus.CANCELLED,
                    detail = "रिसीव ट्रांसफर रद्द किया गया"
                )
            },
            onClose = {
                if (transferState.status == TransferUiStatus.COMPLETED ||
                    transferState.status == TransferUiStatus.FAILED ||
                    transferState.status == TransferUiStatus.CANCELLED) {
                    activeReceiveTransfer = null
                }
            }
        )
    }

}

private suspend fun startReceiverSession(
    context: android.content.Context,
    manager: WifiDirectManager,
    server: TcpTransport.Server,
    setGroupName: (String) -> Unit,
    setAddress: (String) -> Unit,
    setStatus: (String) -> Unit,
    setReady: (Boolean) -> Unit,
    setServerJob: (kotlinx.coroutines.Job) -> Unit,
    onProgress: (TransferProgressData) -> Unit
) {
    try {
        setReady(false); setStatus("पुराना Wi-Fi Direct group हटाया जा रहा है…")
        try { manager.resetGroup() } catch (_: Exception) { }
        kotlinx.coroutines.delay(400)
        val suffix = (1..2).map { "ABCDEFGHIJKLMNOPQRSTUVWXYZ"[java.security.SecureRandom().nextInt(26)] }.joinToString("")
        val name = "DIRECT-$suffix-UltraP2P"
        val key = newGroupKey()
        // Let Android choose a supported band; forcing 5 GHz can fail on some phones.
        val config = WifiP2pConfig.Builder().setNetworkName(name).setPassphrase(key).build()
        setStatus("Wi-Fi Direct group बनाया जा रहा है…")
        try {
            manager.createGroup(config)
        } catch (e: Exception) {
            try { manager.resetGroup() } catch (_: Exception) { }
            kotlinx.coroutines.delay(600)
            manager.createGroup(config)
        }
        // createGroup() only acknowledges the request; wait for the actual group state.
        val formedGroup = manager.awaitGroupReady(name)
        if (!formedGroup.isGroupOwner) throw IllegalStateException("Receiver group owner नहीं बना। Retry करें।")
        if (formedGroup.networkName != name) throw IllegalStateException("बना हुआ Wi-Fi Direct group अपेक्षित group से मेल नहीं खाता। Retry करें।")
        setGroupName(name)
        val p2pAddress = WifiDirectAddress.awaitP2pLocalAddress()
            ?: throw IllegalStateException("Wi-Fi Direct interface का IP नहीं मिला। Wi-Fi Direct group हटाकर Retry करें।")
        setAddress(p2pAddress.hostAddress ?: "P2P IP")
        setStatus("Wi-Fi Direct तैयार; TCP server शुरू हो रहा है…")
        setServerJob(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            try {
                server.start(
                    onStatus = { message ->
                        Handler(Looper.getMainLooper()).post {
                            setStatus(message)
                            if (message.startsWith("Listening on port")) setReady(true)
                        }
                    },
                    onProgress = onProgress,
                    bindAddress = p2pAddress
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                setReady(false)
                setStatus("TCP server शुरू नहीं हुआ: ${e.message ?: "unknown error"}")
            }
        })
    } catch (e: Exception) {
        setReady(false); setStatus("Receiver तैयार नहीं हुआ: ${e.message ?: "Wi-Fi Direct error"}. Retry करें।")
    }
}

@Composable
internal fun ReceiveInfoCard(
    label: String,
    value: String,
    icon: ImageVector
) {
    val context = LocalContext.current
    val canCopy = value != "Not available yet" && value != "Not started"

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0x28FFFFFF))
            .border(
                1.5.dp,
                Brush.linearGradient(
                    listOf(
                        Cyan.copy(alpha = 0.95f),
                        Violet.copy(alpha = 0.95f)
                    )
                ),
                RoundedCornerShape(24.dp)
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0x337CCFFF))
                    .border(1.dp, Color(0x887B9FE8), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color(0xFF174F9C),
                    modifier = Modifier.size(27.dp)
                )
            }

            Spacer(Modifier.width(13.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    label,
                    color = Color(0xFF435777),
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    value,
                    color = Color(0xFF101D36),
                    fontSize = if (value.length > 14) 15.sp else 20.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Color(0x227BA9F5))
                    .border(
                        1.dp,
                        Color(0xAA718FC8),
                        RoundedCornerShape(13.dp)
                    )
                    .clickable(enabled = canCopy) {
                        val clipboard = context.getSystemService(
                            android.content.Context.CLIPBOARD_SERVICE
                        ) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(
                            android.content.ClipData.newPlainText(label, value)
                        )
                        android.widget.Toast.makeText(
                            context,
                            "$label copied",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.ContentCopy,
                    contentDescription = "Copy $label",
                    tint = if (canCopy) {
                        Color(0xFF234F9D)
                    } else {
                        Color(0xFF71809A)
                    },
                    modifier = Modifier.size(21.dp)
                )
            }
        }
    }
}


/**
 * QR-free "Ready to Receive" hero replacing the QR bitmap card.
 * Rings animate only while the receiver is waiting — pure draw-phase work
 * (no infinite heavy recomposition, battery-light, no fake progress).
 */
@Composable
private fun ReceiveReadyHero(
    ready: Boolean,
    statusText: String
) {
    val waiting = !ready
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center) {
            if (waiting) {
                val transition = rememberInfiniteTransition(label = "receiveRings")
                repeat(3) { index ->
                    val phase by transition.animateFloat(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(
                                durationMillis = 3000,
                                easing = LinearEasing,
                                delayMillis = 0
                            ),
                            repeatMode = RepeatMode.Restart,
                            initialStartOffset = StartOffset(index * 1000 / 3)
                        ),
                        label = "receiveRing$index"
                    )
                    Canvas(Modifier.size(168.dp)) {
                        drawCircle(
                            color = Color(0xFF159B62),
                            radius = size.minDimension / 2f * (0.5f + 0.5f * phase),
                            alpha = 0.5f * (1f - phase),
                            style = Stroke(width = 3f)
                        )
                    }
                }
            }
            Box(
                Modifier.size(148.dp)
                    .clip(CircleShape)
                    .background(if (ready) Color(0x33159B62) else Color(0x22DFF5FF))
                    .border(
                        1.5.dp,
                        if (ready) Brush.linearGradient(listOf(Color(0xFF159B62), Color(0xFF7DEBD8)))
                        else Brush.linearGradient(listOf(Cyan, Violet)),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        AppIcons.Download,
                        contentDescription = "Receiver ready",
                        tint = if (ready) Color(0xFF159B62) else Color(0xFF3676C9),
                        modifier = Modifier.size(46.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (ready) "● Wi-Fi Direct Ready" else "Wi-Fi Direct तैयार हो रहा…",
                        color = if (ready) Color(0xFF159B62) else Muted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(statusText, color = Muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(
            "Nearby devices आपको खोज सकते हैं — Sender भेजने के लिए आपके device पर टैप करे।",
            color = Muted, fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center
        )
    }
}
