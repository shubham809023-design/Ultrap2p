package com.ultrap2p.app

import android.Manifest
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress

private val Ink = Color(0xFF17263F)
private val Muted = Color(0xFF738198)
private val Glass = Color(0xE6FFFFFF)
private val BaseBg = Color(0xFFF8FAFC)
private val CardBg = Color(0xFAFFFFFF)

// Home Screen Colors (For smooth transition)
private val HomeGlowBlue = Color(0x4D2563EB)
private val HomeGlowViolet = Color(0x4D7C3AED)

// Dynamic state colors for background
private val BlueGlow = Color(0x4D2563EB)
private val CyanGlow = Color(0x4D0EA5E9)
private val RedGlow = Color(0x4DEF4444)
private val OrangeGlow = Color(0x4DF97316)
private val YellowGlow = Color(0x4DEAB308)
private val AmberGlow = Color(0x4DF59E0B)
private val GreenGlow = Color(0x4D10B981)
private val EmeraldGlow = Color(0x4D059669)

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
    var connectionCommitted by remember { mutableStateOf(false) }
    var connectionInProgress by remember { mutableStateOf(false) }
    var permissionGranted by remember { mutableStateOf(false) }
    var lifecycleResumed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val wifiDirectManager = remember(context) {
        WifiDirectManager(
            context,
            onStatus = { raw ->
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

    var lastDiscoveryAt by remember { mutableStateOf(0L) }
    val startDiscovery: () -> Unit = {
        if (connectionInProgress) {
            ConnectionDiagnostics.logWarning("discovery", "Refresh ignored: connection in progress")
        } else {
            val now = SystemClock.elapsedRealtime()
            if (now - lastDiscoveryAt >= 2000L) {
                lastDiscoveryAt = now
                wifiDirectManager.discoverPeers()
                wifiDirectManager.requestPeers()
            }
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
        permissionGranted = granted && wifiDirectManager.hasRequiredPermissions()
        if (permissionGranted) {
            wifiStatus = "आसपास के डिवाइस खोजे जा रहे हैं…"
        } else {
            wifiStatus = "Nearby Devices के लिए Wi-Fi Direct अनुमति दें"
        }
    }

    val triggerRefresh: () -> Unit = {
        if (wifiDirectManager.hasRequiredPermissions()) {
            permissionGranted = true
            nearbyDevices = emptyList()
            wifiConnected = false
            wifiStatus = "दोबारा खोज रहे हैं…"
            startDiscovery()
        } else {
            permissionGranted = false
            wifiPermissionLauncher.launch(wifiPermissions)
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    lifecycleResumed = true
                    if (wifiDirectManager.hasRequiredPermissions()) {
                        permissionGranted = true
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE,
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    lifecycleResumed = false
                    wifiDirectManager.stopPeerDiscovery()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        lifecycleResumed =
            lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(wifiDirectManager) {
        WifiDirectSessionController.register(wifiDirectManager)
        wifiDirectManager.register()
        onDispose {
            WifiDirectSessionController.unregister(wifiDirectManager)
            wifiDirectManager.stopPeerDiscovery()
            wifiDirectManager.unregister()
            AppScopes.cleanup.launch {
                if (!connectionCommitted) {
                    try { wifiDirectManager.cancelPending() } catch (_: Exception) { }
                }
                try { wifiDirectManager.close() } catch (_: Exception) { }
            }
        }
    }

    LaunchedEffect(wifiPermissionRequested) {
        permissionGranted = wifiDirectManager.hasRequiredPermissions()
        if (!permissionGranted && !wifiPermissionRequested) {
            wifiPermissionRequested = true
            wifiPermissionLauncher.launch(wifiPermissions)
        }
    }

    LaunchedEffect(lifecycleResumed, permissionGranted, wifiDirectManager) {
        if (!lifecycleResumed || !permissionGranted) return@LaunchedEffect
        var consecutiveFailures = 0
        while (isActive) {
            if (connectionInProgress) {
                delay(1_000L)
                continue
            }
            if (!wifiDirectManager.hasRequiredPermissions()) {
                permissionGranted = false
                break
            }
            val result = CompletableDeferred<Int?>()
            wifiDirectManager.discoverPeers { reason ->
                if (!result.isCompleted) result.complete(reason)
            }
            val reason: Int? = withTimeoutOrNull(6_000L) { result.await() }
            wifiDirectManager.requestPeers()
            val waitMs = when {
                reason == null -> {
                    consecutiveFailures = 0
                    // Keep discovery responsive without repeatedly hammering
                    // the Wi-Fi Direct service.
                    5_000L
                }
                reason == WifiP2pManager.BUSY -> {
                    consecutiveFailures++
                    minOf(2_000L * consecutiveFailures, 10_000L)
                }
                else -> {
                    consecutiveFailures++
                    minOf(3_000L * consecutiveFailures, 30_000L)
                }
            }
            delay(waitMs)
        }
    }

    val connectToDevice: (WifiP2pDevice) -> Unit = { device ->
        if (connectJob?.isActive == true) {
            wifiStatus = "कनेक्शन पहले से चल रहा है — एक बार रुककर पुन: प्रयास करें"
        } else if (device.status != WifiP2pDevice.AVAILABLE) {
            wifiStatus = "डिवाइस अभी उपलब्ध नहीं है; Refresh करके फिर कोशिश करें"
        } else if (!wifiDirectManager.isSystemLocationEnabled()) {
            wifiStatus = "Location सेवा बंद है — Location चालू करें"
        } else {
            wifiConnected = false
            connectingAddress = device.deviceAddress
            connectionInProgress = true
            wifiStatus = "${device.deviceName.ifBlank { "Device" }} से कनेक्ट हो रहे हैं…"
            ConnectionDiagnostics.logStage(
                1,
                "Peer selected",
                "name=${device.deviceName} address=${device.deviceAddress} status=${device.status}"
            )
            connectJob = scope.launch {
                try {
                    val target = P2pSession.connectSenderSession(
                        wifiDirectManager,
                        device
                    ) { _, stageMessage -> wifiStatus = stageMessage }
                    connectingAddress = null
                    wifiConnected = true
                    connectionCommitted = true
                    wifiStatus = "कनेक्शन प्रमाणित — अब फ़ाइलें चुनें"
                    onConnectReady(target.goHost, target.localBind, target.sessionToken)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    connectingAddress = null
                    wifiConnected = false
                    val base = e.message ?: "अज्ञात त्रुटि"
                    wifiStatus = if (base.contains("कनेक्शन नहीं बना") || base.contains("IP नहीं")) {
                        "$base — Receiver पर Receive स्क्रीन खुली होनी चाहिए"
                    } else {
                        "कनेक्शन विफल: $base — दोबारा टैप करें"
                    }
                } finally {
                    connectionInProgress = false
                    connectingAddress = null
                }
            }
        }
    }

    val panelState = nearbyPanelState(wifiStatus, nearbyDevices.isNotEmpty(), connectingAddress)
    val scanning = panelState == NearbyPanelState.SEARCHING || panelState == NearbyPanelState.INITIALIZING

    // --- SMOOTH COLOR TRANSITION FIX ---
    // Start with Home Screen colors to avoid the "jhatka" when entering the screen
    var targetGlowColors by remember { mutableStateOf(Pair(HomeGlowBlue, HomeGlowViolet)) }

    // Smoothly update colors when state changes (with 1.5s animation duration)
    LaunchedEffect(panelState) {
        targetGlowColors = when (panelState) {
            NearbyPanelState.FOUND -> Pair(YellowGlow, AmberGlow)
            NearbyPanelState.CONNECTING, NearbyPanelState.CONNECTED -> Pair(GreenGlow, EmeraldGlow)
            NearbyPanelState.NO_DEVICES, NearbyPanelState.DISCOVERY_FAILED, NearbyPanelState.WIFI_OFF, NearbyPanelState.PERMISSION_REQUIRED -> Pair(RedGlow, OrangeGlow)
            else -> Pair(BlueGlow, CyanGlow)
        }
    }
    
    val activeGlow1 by animateColorAsState(
        targetValue = targetGlowColors.first, 
        animationSpec = tween(durationMillis = 1500, easing = FastOutSlowInEasing), 
        label = "Glow1"
    )
    val activeGlow2 by animateColorAsState(
        targetValue = targetGlowColors.second, 
        animationSpec = tween(durationMillis = 1500, easing = FastOutSlowInEasing), 
        label = "Glow2"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "BackgroundGlows")
    
    val glow1XState = infiniteTransition.animateFloat(
        initialValue = 1.1f, targetValue = 0.7f,
        animationSpec = infiniteRepeatable(tween(4000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow1X"
    )
    val glow1YState = infiniteTransition.animateFloat(
        initialValue = -0.1f, targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(5000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow1Y"
    )
    val glow2XState = infiniteTransition.animateFloat(
        initialValue = -0.2f, targetValue = 0.4f,
        animationSpec = infiniteRepeatable(tween(5500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow2X"
    )
    val glow2YState = infiniteTransition.animateFloat(
        initialValue = 1.1f, targetValue = 0.6f,
        animationSpec = infiniteRepeatable(tween(4500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Glow2Y"
    )

    val spinState = infiniteTransition.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "refreshSpin"
    )
    
    val pulseState = infiniteTransition.animateFloat(
        initialValue = 1f, targetValue = 1.05f,
        animationSpec = infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "heroPulse"
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(BaseBg)
            .drawBehind {
                val w = size.width
                val h = size.height
                
                val g1X = glow1XState.value
                val g1Y = glow1YState.value
                val g2X = glow2XState.value
                val g2Y = glow2YState.value

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(activeGlow1, Color.Transparent),
                        center = Offset(w * g1X, h * g1Y),
                        radius = w * 1.2f
                    ),
                    radius = w * 1.2f,
                    center = Offset(w * g1X, h * g1Y)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(activeGlow2, Color.Transparent),
                        center = Offset(w * g2X, h * g2Y),
                        radius = w * 1.5f
                    ),
                    radius = w * 1.5f,
                    center = Offset(w * g2X, h * g2Y)
                )
            }
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // ---- Top Bar ----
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
                        imageVector = AppIcons.ArrowForwardIos,
                        contentDescription = "Back",
                        tint = Ink,
                        modifier = Modifier.size(18.dp).rotate(180f)
                    )
                }

                Box(
                    Modifier
                        .size(44.dp)
                        .shadow(8.dp, CircleShape, ambientColor = Color(0x1A000000), spotColor = Color(0x1A000000))
                        .background(Glass, CircleShape)
                        .border(1.dp, Color(0xFFFFFFFF), CircleShape)
                        .clip(CircleShape)
                        .clickable(onClick = triggerRefresh),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AppIcons.Refresh,
                        contentDescription = "Refresh",
                        tint = if (scanning) activeGlow1.copy(alpha=1f) else Ink,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer { 
                                rotationZ = if (scanning) spinState.value else 0f 
                            }
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            // ---- Hero Icon ----
            Box(
                Modifier.height(140.dp).fillMaxWidth(), 
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .size(88.dp)
                        .graphicsLayer {
                            val scale = if (scanning || connectingAddress != null) pulseState.value else 1f
                            scaleX = scale
                            scaleY = scale
                        }
                        .shadow(
                            elevation = 20.dp,
                            shape = RoundedCornerShape(30.dp),
                            ambientColor = activeGlow1,
                            spotColor = activeGlow2
                        )
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFFFFFFFF), Color(0xFFE0F2FE), Color(0xFFEDE9FE))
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
                        imageVector = AppIcons.Wifi,
                        contentDescription = "Nearby devices",
                        tint = Ink,
                        modifier = Modifier.size(48.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // ---- Typography ----
            Text(
                text = "Nearby Devices",
                fontSize = 32.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-1.2).sp,
                color = Ink
            )

            Spacer(Modifier.height(8.dp))

            Box(Modifier.height(40.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    text = friendlyWifiStatus(wifiStatus),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = Muted,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.height(20.dp))

            // ---- Device List / Empty State ----
            val cardShape = RoundedCornerShape(22.dp)

            if (nearbyDevices.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    nearbyDevices.forEach { device ->
                        val isConnecting = connectingAddress == device.deviceAddress
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .shadow(
                                    elevation = 12.dp,
                                    shape = cardShape,
                                    ambientColor = activeGlow1.copy(alpha = 0.4f),
                                    spotColor = activeGlow2.copy(alpha = 0.2f)
                                )
                                .background(CardBg, cardShape)
                                .border(1.dp, Color(0xFFFFFFFF), cardShape)
                                .clip(cardShape)
                                .clickable(enabled = !isConnecting) { connectToDevice(device) }
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(50.dp)
                                    .background(
                                        Brush.linearGradient(listOf(activeGlow1.copy(alpha = 1f), activeGlow2.copy(alpha = 1f))),
                                        RoundedCornerShape(16.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = AppIcons.Smartphone,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }

                            Spacer(Modifier.width(16.dp))

                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = device.deviceName.ifBlank { "Unknown Device" },
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = if (isConnecting) "कनेक्ट हो रहे हैं…" else "टैप करके फ़ाइलें भेजें",
                                    fontSize = 13.sp,
                                    color = if (isConnecting) activeGlow1.copy(alpha = 1f) else Muted
                                )
                            }

                            Spacer(Modifier.width(8.dp))

                            if (isConnecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.5.dp,
                                    color = activeGlow1.copy(alpha = 1f)
                                )
                            } else {
                                Icon(
                                    imageVector = AppIcons.ArrowForwardIos,
                                    contentDescription = null,
                                    tint = Muted.copy(alpha = 0.5f),
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .shadow(
                            elevation = 12.dp,
                            shape = cardShape,
                            ambientColor = activeGlow1.copy(alpha = 0.4f),
                            spotColor = activeGlow2.copy(alpha = 0.2f)
                        )
                        .background(CardBg, cardShape)
                        .border(1.dp, Color(0xFFFFFFFF), cardShape)
                        .clip(cardShape)
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(50.dp)
                            .background(
                                Brush.linearGradient(listOf(activeGlow1.copy(alpha = 1f), activeGlow2.copy(alpha = 1f))),
                                RoundedCornerShape(16.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = AppIcons.Search,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Spacer(Modifier.width(16.dp))

                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (scanning) "खोज जारी है…" else "कोई डिवाइस नहीं मिला",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Ink
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (scanning) "दोनों फ़ोन पास में रखें" else "दूसरे फ़ोन में 'Receive' खोलें",
                            fontSize = 13.sp,
                            color = Muted
                        )
                    }

                    Spacer(Modifier.width(8.dp))

                    Box(
                        Modifier
                            .size(36.dp)
                            .background(Color(0x0D000000), CircleShape)
                            .clip(CircleShape)
                            .clickable(onClick = triggerRefresh),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = AppIcons.Refresh,
                            contentDescription = "Retry",
                            tint = Ink,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // ---- Status Pill ----
            val shape = RoundedCornerShape(16.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .background(Color(0xCCFFFFFF), shape)
                    .border(1.dp, Color(0xFFFFFFFF), shape)
                    .clip(shape),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(if (wifiConnected) Color(0xFF10B981) else activeGlow1.copy(alpha=1f), CircleShape)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = if (wifiConnected) "Wi-Fi Direct Connected" else "Wi-Fi Direct Active • Searching",
                        color = Ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Spacer(Modifier.height(32.dp))

            // ---- Footer ----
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
}

// ─── State calculation helpers (Untouched) ───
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

    return when {
        s.contains("permissions required") -> NearbyPanelState.PERMISSION_REQUIRED
        s.contains("disabled") -> NearbyPanelState.WIFI_OFF
        s.contains("discovery busy", ignoreCase = true) -> NearbyPanelState.SEARCHING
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

internal fun friendlyWifiStatus(raw: String): String {
    val r = raw.trim()
    if (r.isEmpty()) return "आसपास के डिवाइस खोजे जा रहे हैं…"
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
        r.contains("discovery busy", ignoreCase = true) -> "खोज जारी है…"
        r.contains("discovery failed", ignoreCase = true) -> "डिवाइस खोजना विफल — रिफ्रेश दबाएं"
        r.contains("Connection request submitted", ignoreCase = true) -> "कनेक्शन अनुरोध भेजा गया…"
        r.contains("Connection failed", ignoreCase = true) -> "कनेक्शन विफल — दोबारा कोशिश करें"
        r.contains("this phone is Group Owner", ignoreCase = true) -> "कनेक्शन तैयार — फाइल भेज सकते हैं"
        r.contains("remote phone is Group Owner", ignoreCase = true) -> "कनेक्शन तैयार है"
        r.contains("group connected", ignoreCase = true) -> "कनेक्शन तैयार है"
        r.contains("disconnected", ignoreCase = true) -> "Wi-Fi Direct कनेक्शन बंद हो गया"
        r.contains("disabled", ignoreCase = true) -> "Wi-Fi बंद है — Wi-Fi चालू करें"
        r.contains("enabled", ignoreCase = true) -> "Wi-Fi Direct तैयार है"
        r.contains("permissions required", ignoreCase = true) -> "Nearby Devices के लिए अनुमति दें"
        r.contains("manager ready", ignoreCase = true) -> "Wi-Fi Direct तैयार हो रहा है…"
        r.contains("information updated", ignoreCase = true) -> "आसपास के डिवाइस खोजे जा रहे हैं…"
        else -> "स्थिति: तैयार"
    }
}

internal fun deviceStatusLabel(status: Int): String = when (status) {
    WifiP2pDevice.AVAILABLE -> "available"
    WifiP2pDevice.INVITED -> "invited"
    WifiP2pDevice.CONNECTED -> "connected"
    WifiP2pDevice.FAILED -> "failed"
    WifiP2pDevice.UNAVAILABLE -> "unavailable"
    else -> "unknown"
}
