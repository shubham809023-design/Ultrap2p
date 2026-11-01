package com.ultrap2p.app

import android.Manifest
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.InetAddress

private val Ink = Color(0xFF17263F)
private val Muted = Color(0xFF738198)
private val Cyan = Color(0xFF86DDF2)
private val Violet = Color(0xFFB9A8FF)
private val Glass = Color(0xAFFFFFFF)
private val AccentBlue = Color(0xFF3676C9)

/**
 * Nearby Devices screen — the primary connection surface of the QR-free flow.
 *
 * Replaces the old camera/QR scanner with the same top-bar, glass panels and
 * Hindi status language. Flow: discover → tap device → Wi-Fi Direct connect →
 * automatic session handshake → ready (file picker is opened by the parent).
 */
@Composable
internal fun UltraP2PNearbyScreen(
    onBack: () -> Unit,
    onConnectReady: (goHost: String, localBind: InetAddress, sessionToken: String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    var wifiPermissionRequested by remember { mutableStateOf(false) }
    var wifiStatus by remember { mutableStateOf("आसपास के डिवाइस खोजे जा रहे हैं…") }
    var nearbyDevices by remember { mutableStateOf<List<WifiP2pDevice>>(emptyList()) }
    var connectingAddress by remember { mutableStateOf<String?>(null) }
    var wifiConnected by remember { mutableStateOf(false) }
    var connectJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    val wifiDirectManager = remember(context) {
        WifiDirectManager(
            context,
            onStatus = { raw ->
                // A failed connect attempt must not leave the row stuck in
                // "connecting"; clear the pending target the moment it reports.
                if (raw.contains("Connection failed")) {
                    connectingAddress = null
                    wifiConnected = false
                }
                wifiStatus = raw
            },
            onPeers = { peers ->
                nearbyDevices = peers
                    .distinctBy { it.deviceAddress.lowercase() }
                    .sortedBy { it.deviceName.lowercase() }
            },
            onConnected = { _, isGroupOwner ->
                connectingAddress = null
                wifiConnected = true
                wifiStatus = if (isGroupOwner) "Wi-Fi Direct group connected" else "Wi-Fi Direct connection तैयार है"
            },
            onDisconnected = {
                connectingAddress = null
                wifiConnected = false
            }
        )
    }

    // Discovery start is debounced: first composition, ON_RESUME playback, and
    // permission grant can all fire within milliseconds of each other.
    var lastDiscoveryAt by remember { mutableStateOf(0L) }
    val startDiscovery = { forceRestart: Boolean ->
        val now = SystemClock.elapsedRealtime()
        if (forceRestart || now - lastDiscoveryAt >= 2000L) {
            lastDiscoveryAt = now
            wifiDirectManager.discoverPeers()
            wifiDirectManager.requestPeers()
        }
    }

    val wifiPermissions = remember {
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    val wifiPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result.values.all { it }
        if (granted) {
            wifiStatus = "आसपास के डिवाइस खोजे जा रहे हैं…"
            startDiscovery(true)
        } else {
            wifiStatus = "Nearby Devices के लिए Wi-Fi Direct अनुमति दें"
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    if (wifiDirectManager.hasRequiredPermissions()) {
                        startDiscovery(false)
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE,
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    wifiDirectManager.stopPeerDiscovery()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(wifiDirectManager) {
        wifiDirectManager.register()
        onDispose {
            // Any connect attempt still in progress is cancelled screen-locally;
            // formed groups are kept (system-level), matching the send flow.
            AppScopes.cleanup.launch {
                try { wifiDirectManager.cancelPending() } catch (_: Exception) { }
            }
            wifiDirectManager.stopPeerDiscovery()
            wifiDirectManager.unregister()
        }
    }

    // Permission dialog के बाद discovery को दोबारा trigger करना जरूरी है।
    LaunchedEffect(wifiPermissionRequested, wifiDirectManager.hasRequiredPermissions()) {
        if (wifiDirectManager.hasRequiredPermissions()) {
            startDiscovery(false)
        } else if (!wifiPermissionRequested) {
            wifiPermissionRequested = true
            wifiPermissionLauncher.launch(wifiPermissions)
        }
    }

    val connectToDevice: (WifiP2pDevice) -> Unit = { device ->
        if (connectJob?.isActive == true) {
            wifiStatus = "कनेक्शन पहले से चल रहा है — एक बार रुककर पुन: प्रयास करें"
        } else {
            wifiConnected = false
            connectingAddress = device.deviceAddress
            wifiStatus = "${device.deviceName.ifBlank { "Device" }} से कनेक्ट हो रहे हैं…"
            connectJob = scope.launch {
                try {
                    val target = P2pSession.connectSenderSession(
                        wifiDirectManager,
                        device
                    ) { _, stageMessage -> wifiStatus = stageMessage }
                    connectingAddress = null
                    wifiConnected = true
                    wifiStatus = "कनेक्शन प्रमाणित — अब फ़ाइलें चुनें"
                    onConnectReady(target.goHost, target.localBind, target.sessionToken)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    connectingAddress = null
                    wifiConnected = false
                    val base = e.message ?: "अनजान त्रुटि"
                    wifiStatus = if (base.contains("कनेक्शन नहीं बना") || base.contains("IP नहीं")) {
                        "$base — Receiver पर Receive स्क्रीन खुली होनी चाहिए"
                    } else {
                        "कनेक्शन विफल: $base — दोबारा टैप करें"
                    }
                }
            }
        }
    }

    val panelState = nearbyPanelState(wifiStatus, nearbyDevices.isNotEmpty(), connectingAddress)

    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFFF8FAFF), Color(0xFFEAF2FF), Color(0xFFF4F3FF)))
        )
    ) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onBack,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp)
                ) {
                    Text("‹ Back", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "ULTRAP2P", color = Ink, fontWeight = FontWeight.Bold,
                    fontSize = 16.sp, letterSpacing = 2.5.sp
                )
                Spacer(Modifier.width(40.dp))
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "Nearby Devices",
                fontSize = 27.sp, fontWeight = FontWeight.ExtraBold, color = Ink,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "आस-पास के UltraP2P devices खोजे जा रहे हैं",
                fontSize = 13.sp, color = Muted, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))

            DiscoveryHero(
                state = panelState,
                status = friendlyWifiStatus(wifiStatus)
            )

            Spacer(Modifier.height(20.dp))

            NearbyDevicesPanel(nearbyDevices, wifiStatus, connectingAddress,
                onRefresh = {
                    if (wifiDirectManager.hasRequiredPermissions()) {
                        nearbyDevices = emptyList()
                        wifiConnected = false
                        wifiStatus = "दोबारा खोज रहे हैं…"
                        // Force restart: refresh must always re-run actual discovery.
                        startDiscovery(true)
                    } else wifiPermissionLauncher.launch(wifiPermissions)
                },
                onConnect = connectToDevice
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "Single tap connection • Wi-Fi Direct • SHA-256 verified transfer",
                color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * Camera-free discovery hero: expanding rings bound to real panel state —
 * animated while searching/connecting (draw-phase only, battery-light),
 * static green when connected, muted icon otherwise.
 */
@Composable
private fun DiscoveryHero(state: NearbyPanelState, status: String) {
    val searching = state == NearbyPanelState.SEARCHING ||
        state == NearbyPanelState.INITIALIZING
    val connecting = state == NearbyPanelState.CONNECTING
    val connected = state == NearbyPanelState.CONNECTED

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center) {
            if (searching || connecting) {
                val transition = rememberInfiniteTransition(label = "discoverRings")
                val rings = 3
                repeat(rings) { index ->
                    val phase by transition.animateFloat(
                        initialValue = 0f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 3000, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                            initialStartOffset = androidx.compose.animation.core.StartOffset(index * 1000 / rings)
                        ),
                        label = "ringPhase$index"
                    )
                    Canvas(Modifier.size(96.dp).alpha(1f - phase)) {
                        drawCircle(
                            color = AccentBlue,
                            radius = size.minDimension / 2f * (0.45f + 0.55f * phase),
                            alpha = 0.55f * (1f - phase),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5f)
                        )
                    }
                }
            }
            Box(
                Modifier.size(96.dp)
                    .clip(CircleShape)
                    .background(if (connected) Color(0x33159B62) else Color(0x22DFF5FF))
                    .border(
                        1.dp,
                        if (connected) Brush.linearGradient(listOf(Color(0xFF159B62), Color(0xFF7DEBD8)))
                        else Brush.linearGradient(listOf(Cyan, Violet)),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (connecting) AppIcons.Search else AppIcons.Wifi,
                    contentDescription = "Nearby devices status",
                    tint = if (connected) Color(0xFF159B62) else AccentBlue,
                    modifier = Modifier.size(42.dp)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            status,
            color = if (connected) Color(0xFF159B62) else Muted,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Real UI states for the Nearby Devices panel, derived from the raw system
 * status + current peer list + pending connect target. Every state is bound to
 * an actual event; the panel never shows a hardcoded fake state.
 */
internal enum class NearbyPanelState {
    INITIALIZING, SEARCHING, FOUND, NO_DEVICES, CONNECTING, CONNECTED,
    WIFI_OFF, PERMISSION_REQUIRED, DISCOVERY_FAILED
}

internal fun nearbyPanelState(
    rawStatus: String,
    hasPeers: Boolean,
    connectingAddress: String?
): NearbyPanelState {
    val s = rawStatus.trim()
    val isDevanagari = s.any { it.code in 0x0900..0x097F }

    if (isDevanagari) return when {
        s.contains("अनुमति") -> NearbyPanelState.PERMISSION_REQUIRED
        s.contains("पहले से चल रहा") || s.contains("कनेक्ट हो रहे") || connectingAddress != null ->
            NearbyPanelState.CONNECTING
        s.contains("जुड़े Wi-Fi Direct group", ignoreCase = true) -> NearbyPanelState.CONNECTING
        s.contains("connection तैयार") || s.contains("कनेक्शन तैयार") ||
            s.contains("प्रमाणित") || s.contains("भेज सकते हैं") -> NearbyPanelState.CONNECTED
        s.contains("Wi-Fi Direct तैयार") || s.contains("तैयार हो रहा") -> NearbyPanelState.INITIALIZING
        s.contains("Wi-Fi बंद है") -> NearbyPanelState.WIFI_OFF
        s.contains("विफल") -> NearbyPanelState.DISCOVERY_FAILED
        s.contains("बंद हो गया") -> NearbyPanelState.NO_DEVICES
        s.contains("नहीं मिला") && !hasPeers -> NearbyPanelState.NO_DEVICES
        s.contains("मिले") || s.contains("मिला") -> NearbyPanelState.FOUND
        hasPeers -> NearbyPanelState.FOUND
        else -> NearbyPanelState.SEARCHING
    }

    // System/manager English status strings.
    return when {
        s.contains("permissions required") -> NearbyPanelState.PERMISSION_REQUIRED
        s.contains("disabled") -> NearbyPanelState.WIFI_OFF
        s.contains("discovery failed", ignoreCase = true) ->
            NearbyPanelState.DISCOVERY_FAILED
        s.contains("this phone is Group Owner") ||
            s.contains("remote phone is Group Owner") ||
            s.contains("group connected") ||
            s.contains("Connected:") -> NearbyPanelState.CONNECTED
        connectingAddress != null ||
            s.contains("Connecting to") ||
            s.contains("Connection request submitted") -> NearbyPanelState.CONNECTING
        hasPeers -> NearbyPanelState.FOUND
        s.contains("Found 0") -> NearbyPanelState.NO_DEVICES
        s.contains("discovery started", ignoreCase = true) -> NearbyPanelState.SEARCHING
        s.contains("manager ready", ignoreCase = true) ||
            s.contains("enabled", ignoreCase = true) -> NearbyPanelState.INITIALIZING
        s.contains("information updated", ignoreCase = true) -> NearbyPanelState.SEARCHING
        s.contains("disconnected") -> NearbyPanelState.NO_DEVICES
        else -> NearbyPanelState.SEARCHING
    }
}

/**
 * Translates raw WifiP2pManager/system status messages into concise user-friendly
 * Hindi text. Messages that are already user-facing Hindi pass through unchanged.
 * Anything unrecognized is shown as "Unknown" instead of a guess.
 */
internal fun friendlyWifiStatus(raw: String): String {
    val r = raw.trim()
    if (r.isEmpty()) return "आसपास के डिवाइस खोजे जा रहे हैं…"
    // Already a friendly (Devanagari) message from this screen's own code.
    if (r.any { it.code in 0x0900..0x097F }) return r
    Regex("^Found (\\d+) Wi-Fi Direct device").find(r)?.let { m ->
        val n = m.groupValues[1].toIntOrNull()
        if (n != null) return when {
            n == 0 -> "कोई डिवाइस नहीं मिला — दोनों फोन में Wi-Fi चालू रखें"
            n == 1 -> "1 डिवाइस मिला"
            else -> "$n डिवाइस मिले"
        }
    }
    Regex("^Connecting to (.+?)\\.\\.\\.$").find(r)?.let { m ->
        return "${m.groupValues[1]} से कनेक्ट हो रहे हैं…"
    }
    return when {
        r.contains("Connecting to ") -> "कनेक्ट हो रहे हैं…"
        r.contains("discovery started", ignoreCase = true) -> "आसपास के डिवाइस खोजे जा रहे हैं…"
        r.contains("discovery failed", ignoreCase = true) -> "डिवाइस खोजना विफल — रिफ्रेश दबाएं"
        r.contains("Connection request submitted", ignoreCase = true) -> "कनेक्शन अनुरोध भेजा गया…"
        r.contains("Connection failed", ignoreCase = true) -> "कनेक्शन विफल — दोबारा कोशिश करें"
        r.contains("this phone is Group Owner", ignoreCase = true) -> "कनेक्शन तैयार — फाइल भेज सकते हैं"
        r.contains("remote phone is Group Owner", ignoreCase = true) -> "कनेक्शन तैयार है"
        r.contains("group connected", ignoreCase = true) -> "कनेक्शन तैयार है"
        r.contains("disconnected", ignoreCase = true) -> "Wi-Fi Direct कनेक्शन बंद हो गया — दोनों फोन पर Wi-Fi चालू रखें"
        r.contains("disabled", ignoreCase = true) -> "Wi-Fi बंद है — दोनों फोन में Wi-Fi चालू करें"
        r.contains("enabled", ignoreCase = true) -> "Wi-Fi Direct तैयार है"
        r.contains("permissions required", ignoreCase = true) -> "Nearby Devices के लिए अनुमति दें"
        r.contains("manager ready", ignoreCase = true) -> "Wi-Fi Direct तैयार हो रहा है…"
        r.contains("information updated", ignoreCase = true) -> "आसपास के डिवाइस खोजे जा रहे हैं…"
        else -> "स्थिति: Unknown"
    }
}

@Composable
private fun NearbyDevicesPanel(devices: List<WifiP2pDevice>, status: String, connectingAddress: String?, onRefresh: () -> Unit, onConnect: (WifiP2pDevice) -> Unit) {
    // Header shows one concise live status; the body shows only the relevant
    // empty state / hint / device list — never a repeat of the same message.
    val displayStatus = friendlyWifiStatus(status)
    val state = nearbyPanelState(
        rawStatus = status,
        hasPeers = devices.isNotEmpty(),
        connectingAddress = connectingAddress
    )
    val scanning = state == NearbyPanelState.SEARCHING ||
        state == NearbyPanelState.INITIALIZING

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = Glass,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.75f)),
        shadowElevation = 2.dp
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            // ---- Header: icon badge + title + status + refresh ----
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp)
                        .clip(CircleShape)
                        .background(Color(0x337CCFFF))
                        .border(1.dp, Color(0x667B9FE8), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AppIcons.Wifi,
                        contentDescription = "Nearby devices",
                        tint = Color(0xFF174F9C),
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Nearby Devices", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
                    Spacer(Modifier.height(1.dp))
                    Text(
                        displayStatus, fontSize = 12.sp, color = Muted,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 15.sp
                    )
                }
                Spacer(Modifier.width(6.dp))
                IconButton(onClick = onRefresh, modifier = Modifier.size(40.dp)) {
                    if (scanning) {
                        val spin = rememberInfiniteTransition(label = "discoverSpin")
                        val angle by spin.animateFloat(
                            initialValue = 0f,
                            targetValue = 360f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(durationMillis = 1200, easing = LinearEasing)
                            ),
                            label = "discoverAngle"
                        )
                        Icon(
                            imageVector = AppIcons.Refresh,
                            contentDescription = "Searching",
                            tint = AccentBlue,
                            modifier = Modifier.size(20.dp).rotate(angle)
                        )
                    } else {
                        Icon(
                            imageVector = AppIcons.Refresh,
                            contentDescription = "Refresh devices",
                            tint = AccentBlue,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            when (state) {
                NearbyPanelState.CONNECTED -> ConnectedState()

                NearbyPanelState.CONNECTING ->
                    if (devices.isEmpty()) ScanningState(null)
                    else DeviceList(devices, connectingAddress, onConnect)

                NearbyPanelState.FOUND -> DeviceList(devices, connectingAddress, onConnect)

                NearbyPanelState.PERMISSION_REQUIRED ->
                    PanelHintState("अनुमति देने के लिए रिफ्रेश दबाएँ")

                NearbyPanelState.WIFI_OFF ->
                    PanelHintState("Wi-Fi चालू करके रिफ्रेश दबाएँ")

                NearbyPanelState.DISCOVERY_FAILED -> PanelHintState(
                    if (displayStatus.contains("कनेक्शन विफल"))
                        "डिवाइस पर टैप करके दोबारा कोशिश करें"
                    else "दोबारा खोजने के लिए रिफ्रेश दबाएँ"
                )

                NearbyPanelState.NO_DEVICES -> PanelHintState(
                    if (displayStatus.contains("नहीं मिला"))
                        "दोनों डिवाइस पर Receive mode खोलें"
                    else null
                )

                NearbyPanelState.SEARCHING, NearbyPanelState.INITIALIZING ->
                    ScanningState("दोनों फोन में Wi-Fi चालू रखें")
            }
        }
    }
}

/** Compact centered empty/hint state on the panel's own glass surface — no extra box. */
@Composable
private fun PanelHintState(hint: String?) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(46.dp)
                .clip(CircleShape)
                .background(Color(0xFFF0F3FA))
                .border(1.dp, Color(0x33A9B7D0), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = AppIcons.Wifi,
                contentDescription = null,
                tint = Color(0xFF9AA9C3),
                modifier = Modifier.size(26.dp)
            )
        }
        if (hint != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                hint,
                color = Muted, fontSize = 12.sp, lineHeight = 15.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** Compact centered scanning indicator; text comes only from the header status. */
@Composable
private fun ScanningState(hint: String?) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val spin = rememberInfiniteTransition(label = "scanDot")
        val angle by spin.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1400, easing = LinearEasing)
            ),
            label = "scanDotAngle"
        )
        Box(Modifier.height(34.dp), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = AppIcons.Search,
                contentDescription = null,
                tint = AccentBlue,
                modifier = Modifier.size(30.dp).rotate(-angle)
            )
        }
        if (hint != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                hint,
                color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center
            )
        }
    }
}

/** Group formed; the parent screen now owns the file picker hand-off. */
@Composable
private fun ConnectedState() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(46.dp)
                .clip(CircleShape)
                .background(Color(0xFFE7F5EE))
                .border(1.dp, Color(0x4D31A56E), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = AppIcons.Wifi,
                contentDescription = "Connected",
                tint = Color(0xFF1E9E64),
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "कनेक्शन प्रमाणित — फ़ाइलें चुनें",
            color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun DeviceList(devices: List<WifiP2pDevice>, connectingAddress: String?, onConnect: (WifiP2pDevice) -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(max = 248.dp).verticalScroll(rememberScrollState())
    ) {
        devices.forEach { device ->
            DeviceRow(device, connectingAddress == device.deviceAddress) { onConnect(device) }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun DeviceRow(device: WifiP2pDevice, connecting: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (connecting) Color(0xFFE4EDFF) else Color(0xFFF3F6FC))
            .border(
                1.dp,
                if (connecting) Color(0x663676C9) else Color(0x1F9AAFC7),
                RoundedCornerShape(16.dp)
            )
            .clickable(enabled = !connecting, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (connecting) Color(0xFFCFDCFF) else Color(0xFFE2EBFF)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = AppIcons.Smartphone,
                contentDescription = null,
                tint = AccentBlue,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                device.deviceName.ifBlank { "Unknown Device" },
                color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(1.dp))
            Text(
                if (connecting) "कनेक्ट हो रहे हैं…" else "Ready to connect",
                color = Muted, fontSize = 11.sp
            )
        }
        if (connecting) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.5.dp,
                color = AccentBlue
            )
        } else {
            Icon(
                imageVector = AppIcons.ArrowForwardIos,
                contentDescription = "Connect",
                tint = AccentBlue,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
