package com.ultrap2p.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Ink        = Color(0xFF17263F)
private val Muted      = Color(0xFF738198)
private val Glass      = Color(0xE6FFFFFF)
private val BaseBg     = Color(0xFFF8FAFC)
private val Success    = Color(0xFF10B981)
private val ActionBlue = Color(0xFF2563EB)
private val Danger     = Color(0xFFDC2626)

internal fun formatFolderLabel(raw: String): String {
    val clean = if (raw.contains(":")) raw.substringAfterLast(":") else raw
    return when {
        clean.isBlank() || clean == "फ़ोल्डर नहीं चुना" -> "फ़ोल्डर नहीं चुना"
        clean.length > 22 -> clean.takeLast(20)
        else -> clean
    }
}

private fun canAccessTreeUri(context: android.content.Context, uri: Uri): Boolean = try {
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(
        uri, DocumentsContract.getTreeDocumentId(uri)
    )
    context.contentResolver.query(
        children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null
    )?.use { true } ?: false
} catch (_: Exception) { false }

private fun hasPersistedTreePermission(context: android.content.Context, uri: Uri): Boolean =
    try {
        context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
    } catch (_: Exception) { false }

@Composable
private fun InfoCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    subtitleColor: Color = Muted,
    accentStart: Color,
    accentEnd: Color,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit
) {
    val shape = remember { RoundedCornerShape(24.dp) }
    Row(
        Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 12.dp,
                shape = shape,
                ambientColor = accentStart.copy(alpha = 0.20f),
                spotColor = accentEnd.copy(alpha = 0.15f)
            )
            .background(Color(0xF5FFFFFF), shape)
            .border(1.dp, Color(0xFFFFFFFF), shape)
            .clip(shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(54.dp)
                .background(
                    Brush.linearGradient(listOf(accentStart, accentEnd)),
                    RoundedCornerShape(18.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle, fontSize = 12.sp, color = subtitleColor,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(6.dp))
        trailing()
    }
}

@Composable
internal fun UltraP2PReceiveScreen(
    onBack: () -> Unit,
    sharedModifier: Modifier = Modifier
) {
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
    val server = remember { TcpTransport.Server(P2pSession.TRANSFER_PORT, "") }

    var confirmExitDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = true) {
        if (isReceiving || serverRunning || receiverReady) confirmExitDialog = true else onBack()
    }

    val p2pManager = remember {
        WifiDirectManager(
            context,
            onStatus = { msg -> status = msg },
            onPeers = { },
            onConnected = { goAddress, isGroupOwner ->
                ConnectionDiagnostics.logEvent(
                    "receiver",
                    "onConnected goAddress=${goAddress.hostAddress} isGroupOwner=$isGroupOwner receiverReady=$receiverReady"
                )
                status = if (isGroupOwner) {
                    "Sender जुड़ गया; transfer की प्रतीक्षा की जा रही है…"
                } else "Wi-Fi Direct client connected"
            },
            onDisconnected = {
                ConnectionDiagnostics.logWarning(
                    "receiver",
                    "onDisconnected receiverReady=$receiverReady serverRunning=$serverRunning"
                )
                if (receiverReady) {
                    receiverReady = false
                    serverRunning = false
                    try { server.stop() } catch (_: Exception) { }
                    serverJob?.cancel()
                    status = "Wi-Fi Direct कनेक्शन बंद हो गया; नया रिसीव सेशन शुरू करें।"
                }
            }
        )
    }

    var isStartingSession by remember { mutableStateOf(false) }

    fun launchReceiverSession() {
        if (isStartingSession || receiverReady) return
        isStartingSession = true
        scope.launch {
            try {
                startReceiverSession(
                    context, p2pManager, server,
                    { groupName = it }, { p2pAddressLabel = it },
                    { msg ->
                        status = msg
                        if (msg.startsWith("Listening on port")) serverRunning = true
                        else if (msg.startsWith("TCP server")) serverRunning = false
                    },
                    { ready -> receiverReady = ready },
                    { job -> serverJob = job },
                    receiveProgressHandler
                )
            } finally { isStartingSession = false }
        }
    }
    val p2pPermissions = remember {
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) launchReceiverSession()
        else status = "Wi-Fi Direct permission नहीं मिली। Settings में अनुमति दें और फिर स्क्रीन दोबारा खोलें।"
    }

    var destinationLabel by remember { mutableStateOf("फ़ोल्डर नहीं चुना") }
    var destinationValid by remember { mutableStateOf(false) }

    fun applyDestination(uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            if (!canAccessTreeUri(context, uri)) {
                throw IllegalStateException("चुना गया फ़ोल्डर उपलब्ध नहीं है")
            }
            server.setDestination(context.contentResolver, uri)
            context.getSharedPreferences("ultrap2p", android.content.Context.MODE_PRIVATE)
                .edit().putString("receive_tree_uri", uri.toString()).apply()
            destinationLabel = uri.lastPathSegment ?: "फ़ोल्डर चुना गया"
            destinationValid = true
            status = "Receive folder selected"
            if (!receiverReady && !isStartingSession &&
                p2pPermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
            ) {
                launchReceiverSession()
            }
        } catch (e: Exception) {
            server.clearDestination()
            destinationValid = false
            destinationLabel = "फ़ोल्डर नहीं चुना"
            status = "Folder error: ${e.message ?: "permission failed"} — दोबारा फ़ोल्डर चुनें"
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) applyDestination(uri) }

    LaunchedEffect(Unit) {
        val saved = context.getSharedPreferences("ultrap2p", android.content.Context.MODE_PRIVATE)
            .getString("receive_tree_uri", null)
        if (saved != null) {
            val restored = Uri.parse(saved)
            if (hasPersistedTreePermission(context, restored) && canAccessTreeUri(context, restored)) {
                server.setDestination(context.contentResolver, restored)
                destinationLabel = restored.lastPathSegment ?: "फ़ोल्डर चुना गया"
                destinationValid = true
            } else {
                destinationValid = false
                destinationLabel = "फ़ोल्डर नहीं चुना"
                status = "पुराने Receive Folder की अनुमति समाप्त हो गई; दोबारा फ़ोल्डर चुनें।"
            }
        }
        p2pManager.register()
        val granted = p2pPermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        if (granted) launchReceiverSession() else permissionLauncher.launch(p2pPermissions)
    }

    /*
     * Intentional Feature: Receiver Idle Watchdog (3m Pre-Auth / 30s Post-Auth).
     * - Purpose: Automatically stop the TCP server and tear down the Wi-Fi Direct
     *   group when no sender connects within 3 minutes (180,000 ms) or when an
     *   authenticated sender is idle for 30 seconds (30,000 ms) with no active
     *   transfer or open sender file picker.
     * - Preservation: Never shorten these timeouts; they protect battery and
     *   prevent stuck P2P groups while allowing multi-batch transfers.
     */
    LaunchedEffect(receiverReady) {
        if (!receiverReady) return@LaunchedEffect
        while (receiverReady) {
            delay(500L)
            val now = System.currentTimeMillis()
            val shouldTimeout = receiverShouldDisconnect(
                now = now,
                receiverReady = receiverReady,
                hasAuthenticatedSender = server.hasAuthenticatedSender,
                lastActivityAt = server.lastActivityAt,
                serverStartedAt = server.serverStartedAt,
                transferInProgress = server.transferInProgress,
                senderSelectingFiles = server.isSenderSelectingFiles(now)
            )
            if (shouldTimeout) {
                status = if (server.hasAuthenticatedSender) {
                    "30 सेकंड तक कोई नया ट्रांसफर नहीं हुआ; Wi-Fi Direct बंद हो रहा है…"
                } else "3 मिनट तक कोई डिवाइस कनेक्ट नहीं हुआ; Wi-Fi Direct बंद हो रहा है…"
                server.stop(); serverJob?.cancel()
                try { p2pManager.cancelPending() } catch (_: Exception) { }
                try { p2pManager.removeGroup() } catch (_: Exception) { }
                try { p2pManager.awaitGroupCleared(1500) } catch (_: Exception) { }
                try { p2pManager.unregister() } catch (_: Exception) { }
                serverRunning = false; receiverReady = false
                status = "Timeout; Wi-Fi Direct डिस्कनेक्ट हो गया।"
                break
            }
        }
    }

    /*
     * Intentional Feature: Receiver Coroutine & Group Cleanup Lifecycle.
     * - Purpose: Leaving ReceiveScreen stops the TCP server, cancels active
     *   client/server coroutines, unregisters broadcasts, and removes the Wi-Fi
     *   Direct group on AppScopes.cleanup so cleanup outlives screen disposal.
     * - Note: startReceiverSession() may reuse an existing GO group if the user
     *   re-enters before async removal finishes (documented race; do not alter
     *   synchronization without explicit approval).
     */
    DisposableEffect(server) {
        onDispose {
            val wasRunning = serverRunning
            try { server.cancelCurrentTransfer() } catch (_: Exception) { }
            server.stop(); serverJob?.cancel()
            try { p2pManager.unregister() } catch (_: Exception) { }
            AppScopes.cleanup.launch {
                try { p2pManager.cancelPending() } catch (_: Exception) { }
                try { p2pManager.removeGroup() } catch (_: Exception) { }
                try { p2pManager.awaitGroupCleared(1500) } catch (_: Exception) { }
                try { p2pManager.close() } catch (_: Exception) { }
            }
            if (wasRunning) {
                showServerToast(context, "Server Off", android.graphics.Color.rgb(220, 38, 38))
            }
        }
    }

    Box(
        sharedModifier
            .fillMaxSize()
            .background(BaseBg)
    ) {
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset(x = 100.dp, y = (-50).dp)
                .size(340.dp)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0x4D2563EB), Color(0x117C3AED), Color.Transparent)
                    ),
                    CircleShape
                )
        )
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .offset(x = (-80).dp, y = 60.dp)
                .size(340.dp)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0x4D7C3AED), Color(0x1186DDF2), Color.Transparent)
                    ),
                    CircleShape
                )
        )

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    Modifier
                        .size(44.dp)
                        .shadow(8.dp, CircleShape, ambientColor = Color(0x1A000000), spotColor = Color(0x1A000000))
                        .background(Glass, CircleShape)
                        .border(1.dp, Color(0xFFFFFFFF), CircleShape)
                        .clip(CircleShape)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        AppIcons.ArrowForwardIos, "Back",
                        tint = Ink,
                        modifier = Modifier.size(16.dp).rotate(180f)
                    )
                }
                Box(
                    Modifier
                        .size(44.dp)
                        .shadow(8.dp, CircleShape, ambientColor = Color(0x1A000000), spotColor = Color(0x1A000000))
                        .background(Glass, CircleShape)
                        .border(1.dp, Color(0xFFFFFFFF), CircleShape)
                        .clip(CircleShape)
                        .clickable { folderPicker.launch(null) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        AppIcons.FolderOpen, "Choose receive folder",
                        tint = ActionBlue,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            val heroBg = remember(receiverReady) {
                if (receiverReady) Brush.linearGradient(
                    listOf(Color(0xFFFFFFFF), Color(0xFFD1FAE5), Color(0xFFA7F3D0))
                ) else Brush.linearGradient(
                    listOf(Color(0xFFFFFFFF), Color(0xFFE0F2FE), Color(0xFFEDE9FE))
                )
            }
            val heroBorder = remember(receiverReady) {
                if (receiverReady) Brush.linearGradient(
                    listOf(Color.White, Color(0xFF10B981), Color(0xFF7DEBD8))
                ) else Brush.linearGradient(
                    listOf(Color.White, Color(0x80FFFFFF))
                )
            }
            val heroGlowColor = remember(receiverReady) {
                if (receiverReady) Color(0xFF10B981) else Color(0xFF2563EB)
            }
            val heroIconTint = remember(receiverReady) {
                if (receiverReady) Success else ActionBlue
            }

            Box(contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(150.dp)
                        .background(
                            Brush.radialGradient(
                                listOf(heroGlowColor.copy(alpha = 0.25f), Color.Transparent)
                            ),
                            CircleShape
                        )
                )
                Box(
                    Modifier
                        .size(88.dp)
                        .shadow(
                            elevation = 20.dp,
                            shape = RoundedCornerShape(30.dp),
                            ambientColor = heroGlowColor.copy(alpha = 0.3f),
                            spotColor = heroGlowColor.copy(alpha = 0.3f)
                        )
                        .background(heroBg, RoundedCornerShape(30.dp))
                        .border(1.5.dp, heroBorder, RoundedCornerShape(30.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        AppIcons.Download, "Receive icon",
                        tint = heroIconTint,
                        modifier = Modifier.size(48.dp)
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            Text(
                "File Receive",
                fontSize = 34.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-1.4).sp,
                color = Ink
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (receiverReady) "Ready to Receive Files" else "Setting Up Receiver…",
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = Muted,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (receiverReady)
                    "Sender के फ़ोन में Nearby Devices से यह डिवाइस चुनें (यदि 'Invitation' दिखे तो Accept करें)"
                else "कृपया प्रतीक्षा करें, Wi-Fi Direct समूह बनाया जा रहा है…",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = Muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp)
            )

            Spacer(Modifier.height(24.dp))

            val displayGroup = if (receiverReady) groupName else p2pAddressLabel
            InfoCard(
                icon = AppIcons.Smartphone,
                title = "Device Name",
                subtitle = displayGroup.ifBlank { "…" },
                subtitleColor = Color(0xFF174F9C),
                accentStart = Color(0xFF5AC8FA),
                accentEnd = Color(0xFF2563EB),
                onClick = if (receiverReady) {
                    {
                        val clipboard = context.getSystemService(
                            android.content.Context.CLIPBOARD_SERVICE
                        ) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(
                            android.content.ClipData.newPlainText("Device Name", displayGroup)
                        )
                        android.widget.Toast.makeText(
                            context, "Device Name copied", android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                } else null
            ) {
                Icon(AppIcons.ContentCopy, "Copy", tint = Muted, modifier = Modifier.size(18.dp))
            }

            Spacer(Modifier.height(13.dp))

            InfoCard(
                icon = AppIcons.FolderOpen,
                title = "Save Location",
                subtitle = formatFolderLabel(destinationLabel),
                subtitleColor = if (destinationValid) Muted else Danger,
                accentStart = Color(0xFFA78BFA),
                accentEnd = Color(0xFF7C3AED),
                onClick = { folderPicker.launch(null) }
            ) {
                Icon(AppIcons.ArrowForwardIos, "Change folder", tint = Muted, modifier = Modifier.size(14.dp))
            }

            Spacer(Modifier.height(16.dp))

            val active = serverRunning && receiverReady
            val dotColor = when {
                active -> Success
                !destinationValid -> Danger
                else -> ActionBlue
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xDFFFFFFF),
                    border = BorderStroke(1.dp, Color(0xFFCCD9EE))
                ) {
                    Row(
                        Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(9.dp).background(dotColor, CircleShape))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (active) "Listening on port ${P2pSession.TRANSFER_PORT} • Ready"
                            else status,
                            color = Ink,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (!receiverReady) {
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier
                            .size(50.dp)
                            .shadow(
                                10.dp, RoundedCornerShape(16.dp),
                                ambientColor = Color(0x1A000000), spotColor = Color(0x1A000000)
                            )
                            .background(
                                Brush.linearGradient(listOf(Color(0xFFA78BFA), Color(0xFF7C3AED))),
                                RoundedCornerShape(16.dp)
                            )
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { launchReceiverSession() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            AppIcons.Refresh, "Restart receiver",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(28.dp))

            Row(
                Modifier.padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Box(Modifier.width(20.dp).height(1.dp).background(Color(0xFFCBD5E1)))
                Spacer(Modifier.width(9.dp))
                Text(
                    "Wi-Fi Direct • TCP • SHA-256",
                    fontSize = 11.sp,
                    color = Muted,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.width(9.dp))
                Box(Modifier.width(20.dp).height(1.dp).background(Color(0xFFCBD5E1)))
            }
        }
    }

    if (confirmExitDialog) {
        AlertDialog(
            onDismissRequest = { confirmExitDialog = false },
            title = {
                Text(
                    if (isReceiving) "ट्रांसफर रद्द करें?" else "रिसीवर बंद करें?",
                    color = Ink, fontWeight = FontWeight.Bold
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
                }) { Text("बाहर जाएँ", color = Danger, fontWeight = FontWeight.Bold) }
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
                    transferState.status == TransferUiStatus.CANCELLED
                ) activeReceiveTransfer = null
            }
        )
    }
}

/**
 * Intentional Architecture: Receiver Session & Server Lifecycle.
 * - Starts when ReceiveScreen has a valid SAF destination folder and Wi-Fi Direct
 *   permissions (plus system Location on Android 10-12).
 * - Creates/reuses a Receiver-owned Wi-Fi Direct group, resolves the P2P IPv4
 *   address, and starts TcpTransport.Server on port 45821.
 * - Stops on user Back/exit, 3m/30s idle timeout, or Wi-Fi Direct disconnect.
 */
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
        setReady(false)
        if (!server.hasDestination()) {
            setStatus("पहले Receive Folder चुनें, फिर रिसीव सेशन शुरू करें।")
            return
        }
        manager.register()
        if (!manager.isSystemLocationEnabled()) {
            setStatus("Location सेवा बंद है — Android 10–12 में Wi-Fi Direct के लिए Location चालू करें।")
            return
        }
        try { server.stop() } catch (_: Exception) { }
        val existingGroup = manager.getCurrentGroupInfo()
        val formedGroup = if (existingGroup != null && existingGroup.isGroupOwner) {
            setStatus("मौजूदा Wi-Fi Direct group का उपयोग हो रहा है…")
            existingGroup
        } else {
            setStatus("Wi-Fi Direct group बनाया जा रहा है…")
            manager.createGroup()
            manager.awaitGroupReady()
        }
        if (!formedGroup.isGroupOwner) throw IllegalStateException("Receiver group owner नहीं बना। Retry करें।")
        setGroupName(formedGroup.networkName ?: "UltraP2P-Receiver")
        val groupOwnerAddress = try {
            manager.awaitConnectionReady(5_000L).groupOwnerAddress
        } catch (_: Exception) {
            manager.getCurrentConnectionInfo()?.groupOwnerAddress
        }
        val p2pAddress = withContext(Dispatchers.IO) {
            var resolved = WifiDirectAddress.awaitP2pLocalAddress(
                timeoutMs = 5_000L, groupOwnerAddress = groupOwnerAddress
            )
            if (resolved == null) {
                delay(500L)
                resolved = WifiDirectAddress.awaitP2pLocalAddress(
                    timeoutMs = 5_000L, groupOwnerAddress = groupOwnerAddress
                )
            }
            resolved
        } ?: throw IllegalStateException(
            "Wi-Fi Direct interface का IP नहीं मिला। Wi-Fi Direct group हटाकर Retry करें।"
        )
        setAddress(p2pAddress.hostAddress ?: "P2P IP")
        setStatus("Wi-Fi Direct तैयार; TCP server शुरू हो रहा है…")
        setServerJob(CoroutineScope(Dispatchers.Main).launch {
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
    } catch (e: kotlinx.coroutines.CancellationException) {
        setReady(false); throw e
    } catch (e: Exception) {
        setReady(false)
        setStatus("Receiver तैयार नहीं हुआ: ${e.message ?: "Wi-Fi Direct error"}. Retry करें।")
    }
}
