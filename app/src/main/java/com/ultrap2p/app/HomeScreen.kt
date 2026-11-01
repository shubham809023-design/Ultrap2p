package com.ultrap2p.app

import kotlinx.coroutines.launch
import android.net.Uri
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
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
internal fun UltraP2PHome() {
    val appContext = LocalContext.current
    val connectionScope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<String?>(null) }
    var connectionMessage by remember { mutableStateOf("") }
    var activeTransfer by remember { mutableStateOf<TransferUiState?>(null) }
    var senderTransferJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var lastProgressBytes by remember { mutableStateOf(0L) }
    var lastProgressAt by remember { mutableStateOf(0L) }
    var currentSpeed by remember { mutableStateOf(0L) }
    var lastProgressFileIndex by remember { mutableStateOf(0) }
    var showDevices by remember { mutableStateOf(false) }
    var showReceive by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var receiverHost by remember { mutableStateOf("") }
    var receiverPort by remember { mutableStateOf("") }
    var sessionToken by remember { mutableStateOf("") }
    var senderLocalAddress by remember { mutableStateOf<java.net.InetAddress?>(null) }
    var sendFlow by remember { mutableStateOf(SendFlowState()) }
    var menuExpanded by remember { mutableStateOf(false) }
    val wifiPermissions = remember {
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    val wifiPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) showDevices = true
        else { connectionMessage = "Wi-Fi Direct permission नहीं मिली। Settings में अनुमति दें और फिर Retry करें।"; dialog = "Connection Result" }
    }
    fun openNearbyDevices() {
        val granted = wifiPermissions.all { ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED }
        if (granted) showDevices = true else wifiPermissionLauncher.launch(wifiPermissions)
    }

    var confirmExitDialog by remember { mutableStateOf(false) }
    val isTransferring = activeTransfer?.status == TransferUiStatus.TRANSFERRING ||
        activeTransfer?.status == TransferUiStatus.PREPARING ||
        activeTransfer?.status == TransferUiStatus.VERIFYING

    // Keep screen awake during active file transfers so Wi-Fi does not sleep/disconnect
    DisposableEffect(isTransferring) {
        val window = (appContext as? android.app.Activity)?.window
        if (isTransferring && window != null) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    suspend fun cleanupSenderP2p() {
        val cleanupManager = WifiDirectManager(appContext, { }, { }, { _, _ -> }, { })
        try {
            cleanupManager.register()
            if (cleanupManager.hasRequiredPermissions()) {
                try { cleanupManager.cancelPending() } catch (_: Exception) { }
                try { cleanupManager.removeGroup() } catch (_: Exception) { }
                try { cleanupManager.awaitGroupCleared(1500) } catch (_: Exception) { }
            }
        } finally {
            try { cleanupManager.unregister() } catch (_: Exception) { }
        }
    }

    fun disconnectSenderSession() {
        val host = receiverHost.trim()
        val port = receiverPort.toIntOrNull()
        val token = sessionToken
        val local = senderLocalAddress
        connectionScope.launch {
            if (host.isNotBlank() && port != null && token.isNotBlank() && local != null) {
                try { TcpTransport.setFilePickerActive(host, port, token, local, active = false) } catch (_: Exception) { }
            }
            try { cleanupSenderP2p() } catch (_: Exception) { }
            receiverHost = ""
            receiverPort = ""
            sessionToken = ""
            senderLocalAddress = null
            sendFlow = SendFlowState()
        }
    }

    // Handle Android system/gesture Back before the Activity closes.
    // Protect active transfers and dismiss top-most UI cleanly.
    BackHandler(
        enabled = isTransferring || confirmExitDialog || dialog != null || showDevices || showReceive || showDiagnostics ||
            (sendFlow.stage == SendFlowStage.CONNECTED)
    ) {
        when {
            confirmExitDialog -> {
                confirmExitDialog = false
            }
            isTransferring -> {
                confirmExitDialog = true
            }
            dialog != null -> {
                dialog = null
            }
            sendFlow.stage == SendFlowStage.CONNECTED -> {
                disconnectSenderSession()
            }
            showDiagnostics -> showDiagnostics = false
            showDevices -> showDevices = false
            showReceive -> showReceive = false
        }
    }


    fun startSending(filesToSend: List<Uri>) {
        val targetIp = receiverHost.trim()
        val targetPort = receiverPort.toIntOrNull()
        if (filesToSend.isEmpty()) return
        if (targetIp.isBlank() || targetPort == null || targetPort !in 1..65535 || sessionToken.isBlank()) {
            connectionMessage = "पहले Nearby Devices से Receiver से कनेक्ट करें।"
            dialog = "Connection Result"
            return
        }

        connectionMessage = "Transfer starting…"
        senderTransferJob = connectionScope.launch {
            sendFlow = SendFlowState(SendFlowStage.SENDING, "फ़ाइलें भेजी जा रही हैं…")
            activeTransfer = TransferUiState(
                mode = TransferMode.SEND,
                status = TransferUiStatus.PREPARING,
                fileName = "फ़ाइलें तैयार हो रही हैं…",
                fileCount = filesToSend.size,
                detail = "Receiver से कनेक्ट हो रहा है"
            )
            lastProgressBytes = 0L
            lastProgressAt = System.currentTimeMillis()
            currentSpeed = 0L
            lastProgressFileIndex = 0
            connectionMessage = try {
                val sendResult = TcpTransport.sendFilesSequentially(
                    resolver = appContext.contentResolver,
                    uris = filesToSend,
                    host = targetIp,
                    port = targetPort,
                    token = sessionToken,
                    localBindAddress = WifiDirectAddress.findP2pLocalAddress() ?: throw IllegalStateException("Wi-Fi Direct local IP नहीं मिला।"),
                    onStatus = { message ->
                        (appContext as? android.app.Activity)?.runOnUiThread {
                            connectionMessage = message
                        }
                    },
                    onProgress = { p ->
                        (appContext as? android.app.Activity)?.runOnUiThread {
                            val now = System.currentTimeMillis()
                            if (p.fileIndex != lastProgressFileIndex || lastProgressAt == 0L || p.transferredBytes < lastProgressBytes) {
                                lastProgressFileIndex = p.fileIndex
                                lastProgressBytes = p.transferredBytes
                                lastProgressAt = now
                                currentSpeed = 0L
                            } else {
                                val delta = p.transferredBytes - lastProgressBytes
                                val elapsed = now - lastProgressAt
                                if (elapsed >= 500L && delta >= 0L) {
                                    currentSpeed = delta * 1000L / elapsed.coerceAtLeast(1L)
                                    lastProgressBytes = p.transferredBytes
                                    lastProgressAt = now
                                } else if (delta < 0L) {
                                    lastProgressBytes = p.transferredBytes
                                    lastProgressAt = now
                                    currentSpeed = 0L
                                }
                            }
                            activeTransfer = TransferUiState(
                                mode = TransferMode.SEND,
                                status = when (p.status) {
                                    "COMPLETED" -> TransferUiStatus.COMPLETED
                                    "FAILED" -> TransferUiStatus.FAILED
                                    "VERIFYING" -> TransferUiStatus.VERIFYING
                                    "CANCELLED" -> TransferUiStatus.CANCELLED
                                    else -> TransferUiStatus.TRANSFERRING
                                },
                                fileName = p.fileName,
                                transferredBytes = p.transferredBytes,
                                totalBytes = p.totalBytes,
                                speedBytesPerSecond = currentSpeed,
                                fileIndex = p.fileIndex,
                                fileCount = p.fileCount,
                                detail = p.detail
                            )
                        }
                    }
                )
                // The complete queue has been acknowledged by the receiver; clean up
                // the sender-side P2P group immediately after successful completion.
                try { cleanupSenderP2p() } catch (_: Exception) { }
                sendResult
            } catch (e: kotlinx.coroutines.CancellationException) {
                activeTransfer = activeTransfer?.copy(
                    status = TransferUiStatus.CANCELLED,
                    detail = "ट्रांसफर रद्द किया गया"
                )
                throw e
            } catch (e: Exception) {
                sendFlow = SendFlowState(SendFlowStage.FAILED, "फ़ाइल भेजना विफल: ${e.message ?: e.javaClass.simpleName}", e.message)
                activeTransfer = activeTransfer?.copy(
                    status = TransferUiStatus.FAILED,
                    detail = "फ़ाइल भेजना विफल: ${e.message ?: e.javaClass.simpleName}"
                )
                "फ़ाइल भेजना विफल: ${e.message ?: e.javaClass.simpleName}"
            }
            if (activeTransfer?.status != TransferUiStatus.FAILED &&
                activeTransfer?.status != TransferUiStatus.CANCELLED) {
                sendFlow = SendFlowState(SendFlowStage.DONE, "फ़ाइल ट्रांसफर पूरा हुआ")
                activeTransfer = activeTransfer?.copy(
                    status = TransferUiStatus.COMPLETED,
                    detail = "भेजना पूरा हुआ"
                )
            }
            dialog = null
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val host = receiverHost.trim()
        val port = receiverPort.toIntOrNull()
        val token = sessionToken
        val local = senderLocalAddress
        connectionScope.launch {
            if (host.isNotBlank() && port != null && token.isNotBlank() && local != null) {
                try { TcpTransport.setFilePickerActive(host, port, token, local, active = false) } catch (_: Exception) { }
            }
            if (uris.isNotEmpty()) {
                startSending(uris)
            }
            // Picker cancellation is not an immediate disconnect. PREPARE_END
            // above resumes the receiver's 30-second idle countdown; the receiver
            // will remove the Wi-Fi Direct group if no transfer starts.
        }
    }

    fun connectSenderTarget(goHost: String, localBind: java.net.InetAddress, token: String) {
        receiverHost = goHost
        receiverPort = P2pSession.TRANSFER_PORT.toString()
        sessionToken = token
        senderLocalAddress = localBind
        sendFlow = SendFlowState(SendFlowStage.CONNECTED, "Receiver प्रमाणित है। अब फ़ाइलें चुनें।")
        connectionMessage = sendFlow.message
        // Keep the receiver's idle timer paused while the system picker is open.
        connectionScope.launch {
            try {
                TcpTransport.setFilePickerActive(
                    host = goHost,
                    port = P2pSession.TRANSFER_PORT,
                    token = token,
                    localBind = localBind,
                    active = true
                )
            } catch (_: Exception) { /* transfer remains usable; receiver has its idle safety timeout */ }
            filePickerLauncher.launch(arrayOf("*/*"))
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFFF8FAFF),
                        Color(0xFFEAF2FF),
                        Color(0xFFF4F3FF)
                    )
                )
            )
    ) {
        // Soft ambient light behind the glass panels
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .offset(x = 95.dp, y = 15.dp)
                .size(280.dp)
                .blur(55.dp)
                .background(Color(0x6675D8F4), CircleShape)
        )

        Box(
            Modifier
                .align(Alignment.BottomStart)
                .offset(x = (-95).dp, y = (-145).dp)
                .size(270.dp)
                .blur(55.dp)
                .background(Color(0x66A99BFF), CircleShape)
        )

        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = 125.dp, y = (-100).dp)
                .size(150.dp)
                .blur(45.dp)
                .background(Color(0x447CE6EF), CircleShape)
        )

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Settings removed. More menu stays for future features.
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                Box {
                    GlassIconButton(
                        icon = AppIcons.MoreVert,
                        description = "More options",
                        onClick = { menuExpanded = !menuExpanded }
                    )

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.width(205.dp),
                        shape = RoundedCornerShape(20.dp),
                        containerColor = Color(0xF2FFFFFF),
                        tonalElevation = 0.dp,
                        shadowElevation = 18.dp,
                        border = BorderStroke(1.dp, Color.White)
                    ) {
                        MenuEntry("Connect Device", AppIcons.Smartphone) {
                            menuExpanded = false
                            openNearbyDevices()
                        }
                        MenuEntry("Remote File Manager", AppIcons.FolderOpen) {
                            menuExpanded = false
                            dialog = "Remote File Manager"
                        }
                        MenuEntry("Send File", AppIcons.Send) { menuExpanded = false; openNearbyDevices() }
                        MenuEntry("Receive File", AppIcons.Download) { menuExpanded = false; showReceive = true }
                        MenuEntry("Connection Status", AppIcons.Smartphone) { menuExpanded = false; showDiagnostics = true }
                        MenuEntry("About UltraP2P", AppIcons.SwapHoriz) {
                            menuExpanded = false
                            dialog = "About UltraP2P"
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            // Translucent glass logo
            Box(
                Modifier
                    .size(94.dp)
                    .shadow(
                        20.dp,
                        RoundedCornerShape(32.dp),
                        ambientColor = Cyan,
                        spotColor = Violet
                    )
                    .background(
                        Brush.linearGradient(
                            listOf(
                                Color(0xCCFFFFFF),
                                Color(0x99AEEBFA),
                                Color(0x88C5B9FF)
                            )
                        ),
                        RoundedCornerShape(32.dp)
                    )
                    .border(
                        1.5.dp,
                        Brush.linearGradient(
                            listOf(Cyan, Color.White, Violet)
                        ),
                        RoundedCornerShape(32.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.SwapHoriz,
                    contentDescription = "UltraP2P logo",
                    tint = Color(0xFF438CCB),
                    modifier = Modifier.size(59.dp)
                )
            }

            Spacer(Modifier.height(18.dp))

            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = "UltraP2P",
                    fontSize = 36.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-1.5).sp,
                    color = Ink
                )
                Text(
                    text = "2.0",
                    modifier = Modifier.padding(start = 3.dp, top = 3.dp),
                    fontSize = 13.sp,
                    color = Ink
                )
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = "Fast & Easy File Sharing",
                fontSize = 17.sp,
                color = Ink,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(39.dp))

            TransferCard(
                icon = AppIcons.Send,
                title = "File Send",
                subtitle = "Nearby Devices से Receiver को खोजें",
                onClick = { openNearbyDevices() }
            )

            Spacer(Modifier.height(18.dp))

            TransferCard(
                icon = AppIcons.Download,
                title = "File Receive",
                subtitle = "कनेक्शन के इंतजार की स्क्रीन खोलें",
                onClick = { showReceive = true }
            )

            Spacer(Modifier.height(12.dp))
            androidx.compose.material3.Surface(
                modifier = Modifier.fillMaxWidth().height(48.dp).clickable { showDiagnostics = true },
                shape = RoundedCornerShape(16.dp),
                color = Color(0xDFFFFFFF),
                border = BorderStroke(1.dp, Color(0xFFCCD9EE))
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(AppIcons.Smartphone, contentDescription = null, tint = Color(0xFF3676C9), modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(9.dp))
                    Text("Live Connection Status", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            if (sendFlow.stage == SendFlowStage.CONNECTED && activeTransfer == null) {
                Spacer(Modifier.height(14.dp))
                androidx.compose.material3.Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xF2EAF4FF),
                    border = BorderStroke(1.5.dp, Color(0xFF86DDF2)),
                    shadowElevation = 8.dp
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).background(Color(0xFF159B62), CircleShape))
                            Spacer(Modifier.width(8.dp))
                            Text("Receiver से कनेक्टेड", fontWeight = FontWeight.Bold, color = Ink, fontSize = 15.sp)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "डिवाइस तैयार है। फ़ाइलें चुनने के लिए नीचे बटन दबाएँ या डिस्कनेक्ट करें।",
                            fontSize = 12.sp,
                            color = Muted
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            androidx.compose.material3.Button(
                                onClick = {
                                    val host = receiverHost.trim()
                                    val port = receiverPort.toIntOrNull()
                                    val token = sessionToken
                                    val local = senderLocalAddress
                                    if (host.isNotBlank() && port != null && token.isNotBlank() && local != null) {
                                        connectionScope.launch {
                                            try {
                                                TcpTransport.setFilePickerActive(host, port, token, local, active = true)
                                            } catch (_: Exception) { }
                                            filePickerLauncher.launch(arrayOf("*/*"))
                                        }
                                    } else {
                                        filePickerLauncher.launch(arrayOf("*/*"))
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                            ) {
                                Icon(AppIcons.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("फ़ाइलें चुनें", fontSize = 13.sp)
                            }
                            androidx.compose.material3.OutlinedButton(
                                onClick = { disconnectSenderSession() },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, Color(0xFFDC2626))
                            ) {
                                Text("डिस्कनेक्ट", color = Color(0xFFDC2626), fontSize = 13.sp)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            Row(
                Modifier.padding(bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Box(
                    Modifier.width(22.dp).height(1.dp)
                        .background(Color(0xFFB6C7DD))
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Wi-Fi Direct • TCP • SHA-256",
                    fontSize = 11.sp,
                    color = Muted,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier.width(22.dp).height(1.dp)
                        .background(Color(0xFFB6C7DD))
                )
            }
        }
    }

    if (showReceive) {
        UltraP2PReceiveScreen(onBack = { showReceive = false })
    }

    if (showDevices) {
        UltraP2PNearbyScreen(
            onBack = { showDevices = false },
            onConnectReady = { goHost, localBind, token ->
                connectSenderTarget(goHost, localBind, token)
            }
        )
    }

    if (showDiagnostics) {
        UltraP2PDiagnosticsScreen(onBack = { showDiagnostics = false })
    }

    dialog?.let { title ->
        val message = when (title) {
            "Share File" ->
                "File Send: Nearby Devices से Receiver को खोजकर सुरक्षित TCP Wi-Fi Direct से फ़ाइलें भेजें।"
            "Receive File" ->
                "File Receive: नया Wi-Fi Direct session बनाएँ और Sender से आने वाली फ़ाइलें प्राप्त करें।"
            "Connect Device" ->
                "Nearby Devices: दोनों फ़ोन में Wi-Fi चालू रखें और Nearby Devices से कनेक्ट करें।"
            "Remote File Manager" ->
                "UltraP2P Direct P2P:\n• सीधे डिवाइस-टू-डिवाइस हाई-स्पीड ट्रांसफर\n• Resumable Downloads (.ultrap2p_part)\n• SHA-256 डेटा अखंडता सुरक्षा"
            "Connection Result" -> connectionMessage
            "About UltraP2P" ->
                "UltraP2P 2.0 (v2.0.2)\n\n• Wi-Fi Direct P2P (बिना इंटरनेट)\n• Resumable File Transfers\n• End-to-End SHA-256 Verification\n• Modern Jetpack Compose UI"
            else ->
                "UltraP2P 2.0\nFast and easy device-to-device file sharing."
        }

        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(title, color = Ink) },
            text = {
                Text(message, color = Muted)
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (sendFlow.stage == SendFlowStage.FAILED) {
                        TextButton(onClick = { dialog = null; openNearbyDevices(); sendFlow = SendFlowState() }) { Text("Retry") }
                    }
                    TextButton(onClick = { dialog = null }) { Text("OK") }
                }
            },
            containerColor = Color(0xFFF7FAFF)
        )
    }

    if (confirmExitDialog) {
        AlertDialog(
            onDismissRequest = { confirmExitDialog = false },
            title = { Text("ट्रांसफर रद्द करें?", color = Ink, fontWeight = FontWeight.Bold) },
            text = { Text("फ़ाइल ट्रांसफर चल रहा है। क्या आप इसे रद्द करके वापस जाना चाहते हैं?", color = Ink) },
            confirmButton = {
                TextButton(onClick = {
                    confirmExitDialog = false
                    senderTransferJob?.cancel()
                    activeTransfer = activeTransfer?.copy(
                        status = TransferUiStatus.CANCELLED,
                        detail = "उपयोगकर्ता द्वारा रद्द किया गया"
                    )
                    AppScopes.cleanup.launch {
                        try { cleanupSenderP2p() } catch (_: Exception) { }
                    }
                }) {
                    Text("रद्द करें", color = Color(0xFFDC2626), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmExitDialog = false }) {
                    Text("जारी रखें", color = Ink)
                }
            },
            containerColor = Color(0xFFF7FAFF)
        )
    }

    activeTransfer?.let { transferState ->
        TransferProgressScreen(
            state = transferState,
            onCancel = {
                if (transferState.status == TransferUiStatus.COMPLETED ||
                    transferState.status == TransferUiStatus.FAILED ||
                    transferState.status == TransferUiStatus.CANCELLED) {
                    activeTransfer = null
                } else {
                    senderTransferJob?.cancel()
                    activeTransfer = transferState.copy(
                        status = TransferUiStatus.CANCELLED,
                        detail = "ट्रांसफर रद्द किया गया"
                    )
                }
            },
            onClose = {
                if (transferState.status == TransferUiStatus.COMPLETED ||
                    transferState.status == TransferUiStatus.FAILED ||
                    transferState.status == TransferUiStatus.CANCELLED) {
                    activeTransfer = null
                }
            }
        )
    }


}

