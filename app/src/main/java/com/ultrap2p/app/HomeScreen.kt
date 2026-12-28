package com.ultrap2p.app

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import android.net.Uri
import android.os.Build
import android.Manifest
import android.content.Intent
import android.net.wifi.WifiManager
import android.provider.Settings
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ─── Animation Imports ──────────────────────────────────────────────────────
import androidx.compose.animation.core.*

// ─── Palette ──────────────────────────────────────────────────────────────
private val Ink      = Color(0xFF17263F)
private val Muted    = Color(0xFF738198)
private val Glass    = Color(0xE6FFFFFF)

// Premium Background Colors
private val BaseBg    = Color(0xFFF8FAFC) // Very clean slate white
private val GlowBlue  = Color(0x4D2563EB) // Tailwind Blue-600
private val GlowViolet= Color(0x4D7C3AED) // Tailwind Violet-600
private val GlowCyan  = Color(0x4086DDF2) // Tailwind Cyan

/**
 * Represents the action requested by the user while Wi-Fi is unavailable.
 * Kept at file level because Kotlin enum classes cannot be declared locally
 * inside a Composable function.
 */
private enum class PendingWifiAction {
    SEND,
    RECEIVE
}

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
    var navigation by remember { mutableStateOf(HomeNavigation()) }
    var receiverHost by remember { mutableStateOf("") }
    var receiverPort by remember { mutableStateOf("") }
    var sessionToken by remember { mutableStateOf("") }
    var senderLocalAddress by remember { mutableStateOf<java.net.InetAddress?>(null) }
    var pickerSignalJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var pickerEpoch by remember { mutableStateOf(0L) }
    var activePickerLaunchEpoch by remember { mutableStateOf<Long?>(null) }
    var sendFlow by remember { mutableStateOf(SendFlowState()) }
    var lastSentFiles by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var menuExpanded by remember { mutableStateOf(false) }
    var resettingWifi by remember { mutableStateOf(false) }

    fun clearSenderConnectionState() {
        pickerEpoch += 1
        activePickerLaunchEpoch = null
        receiverHost = ""
        receiverPort = ""
        sessionToken = ""
        senderLocalAddress = null
        sendFlow = SendFlowState()
        lastSentFiles = emptyList()
    }

    /*
     * Step 3 — Wi-Fi readiness gate.
     *
     * Android 10+ does not allow a normal app to silently force Wi-Fi on.
     * Instead, when Wi-Fi is off we remember the requested UltraP2P action,
     * show Android's official Wi-Fi Panel, and resume that action as soon as
     * Wi-Fi becomes enabled.
     */
    var pendingWifiAction by remember { mutableStateOf<PendingWifiAction?>(null) }

    val wifiManager = remember(appContext) {
        appContext.applicationContext
            .getSystemService(android.content.Context.WIFI_SERVICE) as WifiManager
    }

    fun isWifiEnabled(): Boolean = wifiManager.isWifiEnabled

    val wifiPermissions = remember {
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    val wifiPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            navigation = navigation.open(HomeOverlay.NEARBY)
        } else {
            connectionMessage =
                "Wi-Fi Direct permission नहीं मिली। Settings में अनुमति दें और फिर Retry करें।"
            dialog = "Connection Result"
        }
    }

    /*
     * Opens Android's official Wi-Fi control panel.
     *
     * The pending action is intentionally kept while the panel is visible.
     * A Wi-Fi state receiver below resumes the action immediately after Wi-Fi
     * becomes enabled. If the user closes the panel without enabling Wi-Fi,
     * the pending action is cleared so an old click cannot run later.
     */
    val wifiPanelLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (!isWifiEnabled()) {
            pendingWifiAction = null
        }
    }

    fun openNearbyDevices() {
        val granted = wifiPermissions.all {
            ContextCompat.checkSelfPermission(appContext, it) ==
                PackageManager.PERMISSION_GRANTED
        }

        if (granted) {
            navigation = navigation.open(HomeOverlay.NEARBY)
        } else {
            wifiPermissionLauncher.launch(wifiPermissions)
        }
    }

    fun continueWifiAction(action: PendingWifiAction) {
        when (action) {
            PendingWifiAction.SEND -> openNearbyDevices()
            PendingWifiAction.RECEIVE ->
                navigation = navigation.open(HomeOverlay.RECEIVE)
        }
    }

    fun requestWifiReady(action: PendingWifiAction) {
        // Wi-Fi is already available: never add an unnecessary delay.
        if (isWifiEnabled()) {
            pendingWifiAction = null
            continueWifiAction(action)
            return
        }

        // Remember exactly what the user originally requested.
        pendingWifiAction = action

        connectionMessage =
            "Wi-Fi बंद है। Android Wi-Fi panel में Wi-Fi ON करें। " +
            "ON होते ही UltraP2P आपका चुना हुआ काम आगे शुरू करेगा।"

        wifiPanelLauncher.launch(
            Intent(Settings.Panel.ACTION_WIFI)
        )
    }

    /*
     * This receiver is what makes the feature a real auto-resume system.
     *
     * The Settings Panel callback alone only runs after the panel closes.
     * By listening to WIFI_STATE_CHANGED_ACTION, UltraP2P can resume the
     * pending Send/Receive action as soon as Android reports Wi-Fi enabled.
     */
    DisposableEffect(appContext) {
        val wifiStateReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(
                context: android.content.Context?,
                intent: Intent?
            ) {
                if (intent?.action != WifiManager.WIFI_STATE_CHANGED_ACTION) return

                val state = intent.getIntExtra(
                    WifiManager.EXTRA_WIFI_STATE,
                    WifiManager.WIFI_STATE_UNKNOWN
                )

                if (state == WifiManager.WIFI_STATE_ENABLED) {
                    val action = pendingWifiAction ?: return
                    pendingWifiAction = null
                    continueWifiAction(action)
                }
            }
        }

        val filter = android.content.IntentFilter(
            WifiManager.WIFI_STATE_CHANGED_ACTION
        )

        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(
                wifiStateReceiver,
                filter,
                android.content.Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(wifiStateReceiver, filter)
        }

        onDispose {
            try {
                appContext.unregisterReceiver(wifiStateReceiver)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    fun startWifiReset() {
        if (resettingWifi) return

        // Close the active Nearby screen first so its discovery loop is cancelled
        // before the Wi-Fi Direct manager is reset and closed.
        if (navigation.isOpen) {
            navigation = navigation.close()
        }

        val transferJobToStop = senderTransferJob
        val hadActiveTransfer = transferJobToStop?.isActive == true || activeTransfer != null ||
            sendFlow.stage == SendFlowStage.SENDING

        resettingWifi = true
        connectionMessage = "Resetting Wi-Fi Direct…"
        connectionScope.launch {
            try {
                try {
                    transferJobToStop?.cancelAndJoin()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    if (senderTransferJob === transferJobToStop) {
                        senderTransferJob = null
                    }
                }
                if (hadActiveTransfer) {
                    activeTransfer = null
                }
                val result: WifiDirectResetResult = try {
                    WifiDirectSessionController.resetActiveSession(appContext)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    WifiDirectResetResult(
                        success = false,
                        discoveryWasRunning = false,
                        groupWasPresent = false,
                        message = "Wi-Fi Direct reset पूरा नहीं हो सका: ${e.message ?: e.javaClass.simpleName}"
                    )
                }
                if (result.success) {
                    clearSenderConnectionState()
                } else if (hadActiveTransfer && sendFlow.stage == SendFlowStage.SENDING) {
                    val localAlive = senderLocalAddress?.let { local ->
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            WifiDirectAddress.isLocalAddressPresent(local)
                        }
                    } == true
                    sendFlow = if (localAlive && receiverHost.isNotBlank() &&
                        receiverPort.isNotBlank() && sessionToken.isNotBlank()
                    ) {
                        SendFlowState(SendFlowStage.CONNECTED, "ट्रांसफर रद्द किया गया")
                    } else {
                        SendFlowState()
                    }
                }
                connectionMessage = if (result.success) {
                    "Wi-Fi Direct reset complete\n\n" +
                        (if (result.groupWasPresent) "• पुराना Wi-Fi Direct group हटा दिया गया\n" else "• कोई active Wi-Fi Direct group नहीं था\n") +
                        "• Discovery बंद कर दी गई\n" +
                        "• Pending connection रद्द कर दिया गया\n\n" +
                        "अब Nearby Devices से नया कनेक्शन शुरू करें।"
                } else {
                    result.message
                }
                dialog = "Connection Result"
            } finally {
                if (hadActiveTransfer && sendFlow.stage == SendFlowStage.SENDING) {
                    sendFlow = SendFlowState()
                }
                if (connectionMessage == "Resetting Wi-Fi Direct…") {
                    connectionMessage = ""
                }
                resettingWifi = false
            }
        }
    }

    val wifiResetPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) startWifiReset()
        else {
            connectionMessage = "Wi-Fi Direct permission नहीं मिली। Settings में अनुमति देकर फिर Reset करें।"
            dialog = "Connection Result"
        }
    }

    fun requestWifiReset() {
        if (resettingWifi) return
        val granted = wifiPermissions.all { ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED }
        if (granted) startWifiReset() else wifiResetPermissionLauncher.launch(wifiPermissions)
    }

    var confirmExitDialog by remember { mutableStateOf(false) }
    val isTransferring = activeTransfer?.status == TransferUiStatus.TRANSFERRING ||
        activeTransfer?.status == TransferUiStatus.PREPARING ||
        activeTransfer?.status == TransferUiStatus.VERIFYING

    DisposableEffect(isTransferring) {
        val window = (appContext as? android.app.Activity)?.window
        if (isTransferring && window != null) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /*
     * Intentional Feature: Sender-side Wi-Fi Direct Cleanup & Session Lifecycle.
     * - Purpose: Clean up pending P2P connects and remove the Wi-Fi Direct group
     *   when the sender session ends (manual disconnect, Back in CONNECTED state,
     *   or exit confirmation during transfer).
     * - Preservation: ConnectedPanel, manual disconnect, and multi-batch flow
     *   must remain intact. Note: picker cancellation intentionally keeps
     *   ConnectedPanel open (product decision pending if immediate disconnect is
     *   desired); DONE/FAILED/TransferProgressScreen.onCancel currently omit
     *   calling cleanupSenderP2p() (documented gap, do not alter until approved).
     */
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
            try { cleanupManager.close() } catch (_: Exception) { }
        }
    }

    fun disconnectSenderSession() {
        val host = receiverHost.trim()
        val port = receiverPort.toIntOrNull()
        val token = sessionToken
        val local = senderLocalAddress
        val pendingPickerSignal = pickerSignalJob
        clearSenderConnectionState()
        AppScopes.cleanup.launch {
            try { pendingPickerSignal?.join() } catch (_: Exception) { }
            if (host.isNotBlank() && port != null && token.isNotBlank() && local != null) {
                try { TcpTransport.setFilePickerActive(host, port, token, local, active = false) } catch (_: Exception) { }
            }
            try { cleanupSenderP2p() } catch (_: Exception) { }
        }
    }

    LaunchedEffect(sendFlow.stage, senderLocalAddress, activeTransfer) {
        if ((sendFlow.stage == SendFlowStage.CONNECTED || sendFlow.stage == SendFlowStage.DONE) &&
            activeTransfer == null && senderLocalAddress != null
        ) {
            val local = senderLocalAddress ?: return@LaunchedEffect
            while (true) {
                kotlinx.coroutines.delay(2_000L)
                val present = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    WifiDirectAddress.isLocalAddressPresent(local)
                }
                if (!present) {
                    clearSenderConnectionState()
                    AppScopes.cleanup.launch {
                        try { cleanupSenderP2p() } catch (_: Exception) { }
                    }
                    connectionMessage = "Receiver डिस्कनेक्ट हो गया; नया कनेक्शन शुरू करें।"
                    dialog = "Connection Result"
                    break
                }
            }
        }
    }

    BackHandler(
        enabled = isTransferring || confirmExitDialog || dialog != null || navigation.isOpen ||
            (sendFlow.stage == SendFlowStage.CONNECTED || sendFlow.stage == SendFlowStage.DONE) ||
            (activeTransfer?.status == TransferUiStatus.FAILED || activeTransfer?.status == TransferUiStatus.COMPLETED || activeTransfer?.status == TransferUiStatus.CANCELLED)
    ) {
        when {
            confirmExitDialog -> confirmExitDialog = false
            isTransferring -> confirmExitDialog = true
            activeTransfer?.status == TransferUiStatus.FAILED -> {
                clearSenderConnectionState()
                AppScopes.cleanup.launch { try { cleanupSenderP2p() } catch (_: Exception) { } }
                activeTransfer = null
            }
            activeTransfer?.status == TransferUiStatus.COMPLETED || activeTransfer?.status == TransferUiStatus.CANCELLED -> activeTransfer = null
            dialog != null -> dialog = null
            navigation.isOpen -> navigation = navigation.close()
            sendFlow.stage == SendFlowStage.CONNECTED || sendFlow.stage == SendFlowStage.DONE -> disconnectSenderSession()
        }
    }

    fun startSending(filesToSend: List<Uri>) {
        val targetIp = receiverHost.trim()
        val targetPort = receiverPort.toIntOrNull()
        val token = sessionToken
        val localBind = senderLocalAddress
        if (filesToSend.isEmpty()) return
        lastSentFiles = filesToSend
        if (targetIp.isBlank() || targetPort == null || targetPort !in 1..65535 || token.isBlank() || localBind == null) {
            activeTransfer = null
            clearSenderConnectionState()
            connectionMessage = "पहले Nearby Devices से Receiver से कनेक्ट करें।"
            dialog = "Connection Result"
            return
        }
        if (!WifiDirectAddress.isLocalAddressPresent(localBind)) {
            activeTransfer = null
            clearSenderConnectionState()
            AppScopes.cleanup.launch {
                try { cleanupSenderP2p() } catch (_: Exception) { }
            }
            connectionMessage = "Wi-Fi Direct इंटरफ़ेस बदल गया; दोबारा कनेक्ट करें।"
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
            var sendFailed = false
            connectionMessage = try {
                val sendResult = TcpTransport.sendFilesSequentially(
                    resolver = appContext.contentResolver,
                    uris = filesToSend,
                    host = targetIp,
                    port = targetPort,
                    token = token,
                    localBindAddress = localBind,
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
                sendResult
            } catch (e: kotlinx.coroutines.CancellationException) {
                activeTransfer = activeTransfer?.copy(
                    status = TransferUiStatus.CANCELLED,
                    detail = "ट्रांसफर रद्द किया गया"
                )
                throw e
            } catch (e: Exception) {
                sendFailed = true
                sendFlow = SendFlowState(SendFlowStage.FAILED, "फ़ाइल भेजना विफल: ${e.message ?: e.javaClass.simpleName}", e.message)
                activeTransfer = activeTransfer?.copy(
                    status = TransferUiStatus.FAILED,
                    detail = "फ़ाइल भेजना विफल: ${e.message ?: e.javaClass.simpleName}"
                )
                "फ़ाइल भेजना विफल: ${e.message ?: e.javaClass.simpleName}"
            }
            if (!sendFailed) {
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
    }

    /*
     * Intentional Feature: Multi-Batch & Picker Signal Lifecycle.
     * - Purpose: Notify receiver via PREPARE_START/PREPARE_END when the system
     *   file picker is open so the 30s receiver idle timer is paused while the
     *   user browses files. On empty selection (picker cancel), ConnectedPanel
     *   currently stays open so the user can retry or disconnect manually.
     */
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val launchedEpoch = activePickerLaunchEpoch
        activePickerLaunchEpoch = null
        val prevJob = pickerSignalJob
        pickerSignalJob = connectionScope.launch {
            if (launchedEpoch == null || launchedEpoch != pickerEpoch) return@launch
            try { prevJob?.join() } catch (_: Exception) { }
            if (launchedEpoch != pickerEpoch) return@launch
            val host = receiverHost.trim()
            val port = receiverPort.toIntOrNull()
            val token = sessionToken
            val local = senderLocalAddress
            if (host.isNotBlank() && port != null && token.isNotBlank() && local != null) {
                try { TcpTransport.setFilePickerActive(host, port, token, local, active = false) } catch (_: Exception) { }
            }
            if (launchedEpoch != pickerEpoch) return@launch
            if (uris.isNotEmpty()) {
                startSending(uris)
            }
        }
    }

    fun openFilePicker() {
        val host = receiverHost.trim()
        val port = receiverPort.toIntOrNull()
        val token = sessionToken
        val local = senderLocalAddress
        if (host.isBlank() || port == null || token.isBlank() || local == null ||
            !WifiDirectAddress.isLocalAddressPresent(local)
        ) {
            connectionMessage = "पहले Nearby Devices से Receiver से कनेक्ट करें।"
            dialog = "Connection Result"
            return
        }
        pickerEpoch += 1
        val epoch = pickerEpoch
        val prevJob = pickerSignalJob
        pickerSignalJob = connectionScope.launch {
            try { prevJob?.join() } catch (_: Exception) { }
            if (epoch != pickerEpoch) return@launch
            try {
                TcpTransport.setFilePickerActive(host, port, token, local, active = true)
            } catch (e: Exception) {
                if (epoch == pickerEpoch) {
                    connectionMessage = "Receiver को picker signal नहीं भेजा जा सका: ${e.message ?: "connection error"}"
                    dialog = "Connection Result"
                }
                return@launch
            }
            if (epoch != pickerEpoch) return@launch
            ConnectionDiagnostics.logStage(13, "File Picker launcher invoked")
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    activePickerLaunchEpoch = epoch
                    filePickerLauncher.launch(arrayOf("*/*"))
                }
            } catch (e: Exception) {
                activePickerLaunchEpoch = null
                try { TcpTransport.setFilePickerActive(host, port, token, local, active = false) } catch (_: Exception) { }
                if (epoch == pickerEpoch) {
                    connectionMessage = "File picker नहीं खुला: ${e.message ?: "unknown error"}"
                    dialog = "Connection Result"
                }
            }
        }
    }

    fun connectSenderTarget(goHost: String, localBind: java.net.InetAddress, token: String) {
        receiverHost = goHost
        receiverPort = P2pSession.TRANSFER_PORT.toString()
        sessionToken = token
        senderLocalAddress = localBind
        sendFlow = SendFlowState(SendFlowStage.CONNECTED, "Receiver प्रमाणित है। अब फ़ाइलें चुनें।")
        connectionMessage = sendFlow.message
        ConnectionDiagnostics.logStage(12, "File Picker launch requested", "FILE PICKER LAUNCH REQUESTED | Target: $goHost")
        openFilePicker()
    }

    // ─── ANIMATED MESH BACKGROUND ──────────────────────────────────────────
    val infiniteTransition = rememberInfiniteTransition(label = "BackgroundGlows")

    // Top Right Blue Glow Animation
    val glow1X by infiniteTransition.animateFloat(
        initialValue = 1.1f, targetValue = 0.7f,
        animationSpec = infiniteRepeatable(tween(7000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow1X"
    )
    val glow1Y by infiniteTransition.animateFloat(
        initialValue = -0.1f, targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(9000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow1Y"
    )

    // Bottom Left Violet Glow Animation
    val glow2X by infiniteTransition.animateFloat(
        initialValue = -0.2f, targetValue = 0.4f,
        animationSpec = infiniteRepeatable(tween(10000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow2X"
    )
    val glow2Y by infiniteTransition.animateFloat(
        initialValue = 1.1f, targetValue = 0.6f,
        animationSpec = infiniteRepeatable(tween(8000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow2Y"
    )

    // Center Cyan Glow Animation (Breathes in the middle)
    val glow3X by infiniteTransition.animateFloat(
        initialValue = 0.2f, targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(12000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow3X"
    )
    val glow3Y by infiniteTransition.animateFloat(
        initialValue = 0.3f, targetValue = 0.7f,
        animationSpec = infiniteRepeatable(tween(10000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow3Y"
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(BaseBg)
            .drawBehind {
                val w = size.width
                val h = size.height

                // Animated Top Right Glow (Blue)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(GlowBlue, Color.Transparent),
                        center = Offset(w * glow1X, h * glow1Y),
                        radius = w * 1.2f
                    ),
                    radius = w * 1.2f,
                    center = Offset(w * glow1X, h * glow1Y)
                )
                
                // Animated Bottom Left Glow (Violet)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(GlowViolet, Color.Transparent),
                        center = Offset(w * glow2X, h * glow2Y),
                        radius = w * 1.5f
                    ),
                    radius = w * 1.5f,
                    center = Offset(w * glow2X, h * glow2Y)
                )

                // Animated Floating Glow (Cyan) - gives the mesh dynamic feel
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(GlowCyan, Color.Transparent),
                        center = Offset(w * glow3X, h * glow3Y),
                        radius = w * 0.9f
                    ),
                    radius = w * 0.9f,
                    center = Offset(w * glow3X, h * glow3Y)
                )
            }
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // ── Top bar ─────────────────────────────────────────────────────
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ResetWifiButton(
                    resetting = resettingWifi,
                    enabled = !isTransferring && sendFlow.stage != SendFlowStage.CONNECTED,
                    onClick = { requestWifiReset() }
                )

                Box {
                    GlassCircleButton(
                        icon = AppIcons.MoreVert,
                        description = "More options",
                        onClick = { menuExpanded = !menuExpanded }
                    )
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.width(210.dp),
                        shape = RoundedCornerShape(20.dp),
                        containerColor = Color(0xF5FFFFFF),
                        tonalElevation = 0.dp,
                        shadowElevation = 20.dp,
                        border = BorderStroke(1.dp, Color.White)
                    ) {
                        DropdownMenuItem(
                            text = { Text("About UltraP2P", color = Ink, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    AppIcons.SwapHoriz,
                                    contentDescription = null,
                                    tint = Color(0xFF3676C9)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                dialog = "About UltraP2P"
                            }
                        )
                    }
                }
            }

            if (resettingWifi) {
                Spacer(Modifier.height(8.dp))
                Text("Resetting Wi-Fi Direct…", fontSize = 12.sp, color = Muted)
            }

            Spacer(Modifier.height(22.dp))

            // ── Hero ────────────────────────────────────────────────────────
            Box(
                Modifier
                    .size(88.dp)
                    .shadow(
                        24.dp,
                        RoundedCornerShape(30.dp),
                        ambientColor = Color(0x4D2563EB),
                        spotColor = Color(0x4D7C3AED)
                    )
                    .background(
                        Brush.linearGradient(
                            listOf(
                                Color(0xFFFFFFFF),
                                Color(0xFFE0F2FE),
                                Color(0xFFEDE9FE)
                            )
                        ),
                        RoundedCornerShape(30.dp)
                    )
                    .border(
                        1.5.dp,
                        Brush.linearGradient(listOf(Color.White, Color(0x80FFFFFF))),
                        RoundedCornerShape(30.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.SwapHoriz,
                    contentDescription = "UltraP2P logo",
                    tint = Color(0xFF2563EB),
                    modifier = Modifier.size(52.dp)
                )
            }

            Spacer(Modifier.height(16.dp))

            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = "UltraP2P",
                    fontSize = 34.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-1.4).sp,
                    color = Ink
                )
                Text(
                    text = "2.0",
                    modifier = Modifier.padding(start = 3.dp, top = 3.dp),
                    fontSize = 12.sp,
                    color = Ink
                )
            }

            Spacer(Modifier.height(6.dp))

            Text(
                text = "Fast & Easy File Sharing",
                fontSize = 15.sp,
                color = Muted,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(28.dp))

            // ── Connected state card ────────────────────────────────────────
            if ((sendFlow.stage == SendFlowStage.CONNECTED || sendFlow.stage == SendFlowStage.DONE) &&
                activeTransfer == null) {
                ConnectedPanel(
                    onPickFiles = { openFilePicker() },
                    onDisconnect = { disconnectSenderSession() }
                )
                Spacer(Modifier.height(14.dp))
            }

            // ── Primary actions ─────────────────────────────────────────────
            ActionTile(
                icon = AppIcons.Send,
                title = "File Send",
                subtitle = "Nearby Devices से Receiver को खोजें",
                accentStart = Color(0xFF5AC8FA),
                accentEnd = Color(0xFF2563EB),
                onClick = { requestWifiReady(PendingWifiAction.SEND) }
            )

            Spacer(Modifier.height(13.dp))

            ActionTile(
                icon = AppIcons.Download,
                title = "File Receive",
                subtitle = "कनेक्शन के इंतजार की स्क्रीन खोलें",
                accentStart = Color(0xFFA78BFA),
                accentEnd = Color(0xFF7C3AED),
                onClick = { requestWifiReady(PendingWifiAction.RECEIVE) }
            )

            Spacer(Modifier.weight(1f))

            // ── Footer ──────────────────────────────────────────────────────
            Row(
                Modifier.padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Box(Modifier.width(20.dp).height(1.dp).background(Color(0xFFCBD5E1)))
                Spacer(Modifier.width(9.dp))
                Text(
                    text = "Wi-Fi Direct • TCP • SHA-256",
                    fontSize = 11.sp,
                    color = Muted,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.width(9.dp))
                Box(Modifier.width(20.dp).height(1.dp).background(Color(0xFFCBD5E1)))
            }
        }
    }

    // ─── Overlays ───────────────────────────────────────────────────────────
    when (navigation.overlay) {
        HomeOverlay.RECEIVE -> {
            UltraP2PReceiveScreen(onBack = { navigation = navigation.close() })
        }
        HomeOverlay.NEARBY -> {
            UltraP2PNearbyScreen(
                onBack = { navigation = navigation.close() },
                onConnectReady = { goHost, localBind, token ->
                    navigation = navigation.close()
                    connectSenderTarget(goHost, localBind, token)
                }
            )
        }
        HomeOverlay.NONE -> Unit
    }

    // ─── Info dialog ────────────────────────────────────────────────────────
    dialog?.let { title ->
        val message = when (title) {
            "Connection Result" -> connectionMessage
            "About UltraP2P" ->
                "UltraP2P 2.0 (v2.0.4)\n\n• Wi-Fi Direct P2P (बिना इंटरनेट)\n• Resumable File Transfers\n• End-to-End SHA-256 Verification\n• Modern Jetpack Compose UI"
            else ->
                "UltraP2P 2.0\nFast and easy device-to-device file sharing."
        }

        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(title, color = Ink) },
            text = { Text(message, color = Muted) },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (sendFlow.stage == SendFlowStage.FAILED) {
                        TextButton(onClick = {
                            dialog = null
                            openNearbyDevices()
                            sendFlow = SendFlowState()
                        }) { Text("Retry") }
                    }
                    TextButton(onClick = { dialog = null }) { Text("OK") }
                }
            },
            containerColor = Color(0xFFF7FAFF)
        )
    }

    // ─── Exit confirmation ──────────────────────────────────────────────────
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
                    clearSenderConnectionState()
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

    // ─── Transfer progress overlay ──────────────────────────────────────────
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
                    clearSenderConnectionState()
                    AppScopes.cleanup.launch {
                        try { cleanupSenderP2p() } catch (_: Exception) { }
                    }
                }
            },
            onClose = {
                if (transferState.status == TransferUiStatus.FAILED) {
                    clearSenderConnectionState()
                    AppScopes.cleanup.launch {
                        try { cleanupSenderP2p() } catch (_: Exception) { }
                    }
                }
                if (transferState.status == TransferUiStatus.COMPLETED ||
                    transferState.status == TransferUiStatus.FAILED ||
                    transferState.status == TransferUiStatus.CANCELLED) {
                    activeTransfer = null
                }
            },
            onRetry = if (lastSentFiles.isNotEmpty()) {
                { startSending(lastSentFiles) }
            } else null
        )
    }
}

// ─── UI components ──────────────────────────────────────────────────────────

@Composable
private fun GlassCircleButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .size(44.dp)
            .shadow(8.dp, CircleShape, ambientColor = Color(0x1A000000), spotColor = Color(0x1A000000))
            .background(Glass, CircleShape)
            .border(1.dp, Color(0xFFFFFFFF), CircleShape)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = Ink,
            modifier = Modifier.size(21.dp)
        )
    }
}

@Composable
private fun ActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentStart: Color,
    accentEnd: Color,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .shadow(
                16.dp,
                shape,
                ambientColor = accentStart.copy(alpha = 0.25f),
                spotColor = accentEnd.copy(alpha = 0.2f)
            )
            .background(Color(0xF5FFFFFF), shape)
            .border(1.dp, Color(0xFFFFFFFF), shape)
            .clip(shape)
            .clickable(onClick = onClick)
            .padding(15.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(54.dp)
                    .background(
                        Brush.linearGradient(listOf(accentStart, accentEnd)),
                        RoundedCornerShape(18.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = Ink
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = Muted
                )
            }
            Text(
                text = "›",
                fontSize = 26.sp,
                color = Muted,
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }
}

@Composable
private fun ConnectedPanel(
    onPickFiles: () -> Unit,
    onDisconnect: () -> Unit
) {
    Box(
        Modifier
            .fillMaxWidth()
            .shadow(
                16.dp,
                RoundedCornerShape(22.dp),
                ambientColor = Color(0x302563EB),
                spotColor = Color(0x3010B981)
            )
            .background(
                Brush.linearGradient(
                    listOf(Color(0xF2FFFFFF), Color(0xF2F8FAFC))
                ),
                RoundedCornerShape(22.dp)
            )
            .border(
                1.5.dp,
                Brush.linearGradient(listOf(Color(0x4D2563EB), Color(0x4D10B981))),
                RoundedCornerShape(22.dp)
            )
            .padding(16.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(Color(0xFF10B981), CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Receiver से कनेक्टेड",
                    fontWeight = FontWeight.Bold,
                    color = Ink,
                    fontSize = 15.sp
                )
            }
            Spacer(Modifier.height(5.dp))
            Text(
                text = "डिवाइस तैयार है। फ़ाइलें चुनने के लिए नीचे बटन दबाएँ या डिस्कनेक्ट करें।",
                fontSize = 12.sp,
                color = Muted
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onPickFiles,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                ) {
                    Icon(
                        AppIcons.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("फ़ाइलें चुनें", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onDisconnect,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(13.dp),
                    border = BorderStroke(1.dp, Color(0xFFDC2626))
                ) {
                    Text("डिस्कनेक्ट", color = Color(0xFFDC2626), fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun ResetWifiButton(
    resetting: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .size(44.dp)
            .shadow(8.dp, CircleShape, ambientColor = Color(0x1A000000), spotColor = Color(0x1A000000))
            .background(Glass, CircleShape)
            .border(1.dp, Color(0xFFFFFFFF), CircleShape)
            .clip(CircleShape)
            .clickable(enabled = enabled && !resetting, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (resetting) {
            CircularProgressIndicator(
                modifier = Modifier.size(21.dp),
                strokeWidth = 2.dp,
                color = Color(0xFF2563EB)
            )
        } else {
            Icon(
                imageVector = AppIcons.Refresh,
                contentDescription = "Wi-Fi Direct reset / recovery",
                tint = if (enabled) Ink else Muted,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}
