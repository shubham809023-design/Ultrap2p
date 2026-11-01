package com.ultrap2p.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun UltraP2PDiagnosticsScreen(onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val context = LocalContext.current
    var wifiState by remember { mutableStateOf("जाँच हो रही है…") }
    var permissionState by remember { mutableStateOf("जाँच हो रही है…") }
    var p2pState by remember { mutableStateOf("जाँच हो रही है…") }
    var p2pRadioState by remember { mutableStateOf("स्थिति broadcast की प्रतीक्षा") }
    var connectionState by remember { mutableStateOf("जाँच हो रही है…") }
    var roleState by remember { mutableStateOf("अज्ञात") }
    var groupOwnerIp by remember { mutableStateOf("उपलब्ध नहीं") }
    var updatedAt by remember { mutableStateOf("—") }
    val events = remember { mutableStateListOf<String>() }

    LaunchedEffect(Unit) {
        val app = context.applicationContext
        val wifiManager = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val p2pManager = app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        val channel = try { p2pManager?.initialize(app, Looper.getMainLooper(), null) } catch (_: Exception) { null }
        var lastWifi = ""
        var lastPermission = ""
        var lastConnection = ""
        var lastRole = ""
        var lastIp = ""
        var lastBroadcast = ""

        fun addEvent(message: String) {
            val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            events.add(0, "$stamp  $message")
            while (events.size > 60) events.removeAt(events.lastIndex)
        }
        fun permissionSummary(): String {
            val nearby = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(app, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
            val location = Build.VERSION.SDK_INT >= 33 || ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            return if (nearby && location) "मिली हुई" else "अनुमति नहीं मिली"
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                val message = when (action) {
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val enabled = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                        p2pRadioState = if (enabled) "चालू" else "बंद / उपलब्ध नहीं"
                        "Wi-Fi Direct ${if (enabled) "enabled" else "disabled"}"
                    }
                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> "Wi-Fi Direct connection state बदली"
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> "Wi-Fi Direct peer list बदली"
                    WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> "इस डिवाइस की P2P जानकारी बदली"
                    else -> return
                }
                if (message != lastBroadcast) { addEvent(message); lastBroadcast = message }
            }
        }
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        var registered = false
        try {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            else {
                @Suppress("DEPRECATION")
                app.registerReceiver(receiver, filter)
            }
            registered = true
        } catch (e: Exception) { addEvent("Broadcast listener शुरू नहीं हुआ: ${e.javaClass.simpleName}") }

        addEvent("Diagnostics शुरू हुआ; यह स्क्रीन केवल status पढ़ती है")
        try {
            while (true) {
                val newWifi = try { if (wifiManager.isWifiEnabled) "चालू" else "बंद" } catch (e: Exception) { "अज्ञात (${e.javaClass.simpleName})" }
                val newPermission = permissionSummary()
                if (newWifi != lastWifi) { addEvent("Wi-Fi: $newWifi"); lastWifi = newWifi }
                if (newPermission != lastPermission) { addEvent("Wi-Fi Direct permission: $newPermission"); lastPermission = newPermission }
                wifiState = newWifi
                permissionState = newPermission
                updatedAt = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

                if (p2pManager == null || channel == null) {
                    p2pState = "इस डिवाइस पर उपलब्ध नहीं"
                    p2pRadioState = "अज्ञात"
                    connectionState = "जाँचना संभव नहीं"
                } else if (newPermission != "मिली हुई") {
                    p2pState = "Permission आवश्यक"
                    connectionState = "Permission नहीं मिली"
                } else {
                    @SuppressLint("MissingPermission")
                    fun requestInfo() {
                        try {
                            p2pManager.requestConnectionInfo(channel) { info: WifiP2pInfo ->
                                val connected = info.groupFormed && info.groupOwnerAddress != null
                                val newConn = if (connected) "Connected (group formed)" else "कोई active P2P group नहीं"
                                val newRole = if (!connected) "—" else if (info.isGroupOwner) "इस फोन पर Group Owner" else "दूसरा फोन Group Owner"
                                val newIp = if (connected) info.groupOwnerAddress?.hostAddress ?: "IP नहीं मिला" else "उपलब्ध नहीं"
                                if (newConn != lastConnection) { addEvent("Connection: $newConn"); lastConnection = newConn }
                                if (newRole != lastRole) { addEvent("P2P भूमिका: $newRole"); lastRole = newRole }
                                if (newIp != lastIp) { if (connected) addEvent("Group Owner IP: $newIp"); lastIp = newIp }
                                connectionState = newConn
                                roleState = newRole
                                groupOwnerIp = newIp
                                p2pState = "API उपलब्ध"
                            }
                        } catch (e: Exception) {
                            p2pState = "जाँच विफल"
                            connectionState = "अज्ञात (${e.javaClass.simpleName})"
                        }
                    }
                    requestInfo()
                }
                delay(2500)
            }
        } finally {
            if (registered) try { app.unregisterReceiver(receiver) } catch (_: Exception) { }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF5F8FF))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Live Connection Status", fontSize = 23.sp, fontWeight = FontWeight.Bold, color = Color(0xFF17263F))
                Text("रियल-टाइम डिवाइस स्थिति", fontSize = 13.sp, color = Color(0xFF738198))
            }
            TextButton(onClick = onBack) { Text("वापस") }
        }
        Spacer(Modifier.height(10.dp))
        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            StatusInfoCard("Wi-Fi", wifiState)
            StatusInfoCard("Required permissions", permissionState)
            StatusInfoCard("Wi-Fi Direct API", p2pState)
            StatusInfoCard("Wi-Fi Direct Radio", p2pRadioState)
            StatusInfoCard("P2P Connection", connectionState)
            StatusInfoCard("Group Owner role", roleState)
            StatusInfoCard("Group Owner IP", groupOwnerIp)
            StatusInfoCard("Last refresh", updatedAt)
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text("Recent Events", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Color(0xFF17263F))
                    Spacer(Modifier.height(8.dp))
                    if (events.isEmpty()) Text("अभी कोई event नहीं", color = Color(0xFF738198), fontSize = 13.sp)
                    events.forEach { event -> Text("• $event", color = Color(0xFF33435B), fontSize = 12.sp, modifier = Modifier.padding(vertical = 3.dp)) }
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFEAF2FF)), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Text("नोट: यह panel Wi-Fi और Wi-Fi Direct की स्थिति पढ़ता है। TCP server/handshake की live स्थिति तभी दिख सकती है जब transfer code से diagnostic events जोड़े जाएँ।", modifier = Modifier.padding(13.dp), color = Color(0xFF33435B), fontSize = 12.sp)
            }
        }
        Text("Auto-refresh • हर 2.5 सेकंड • अपडेट: $updatedAt", fontSize = 11.sp, color = Color(0xFF738198), modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun StatusInfoCard(title: String, value: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
            Text(title, color = Color(0xFF738198), fontSize = 12.sp)
            Spacer(Modifier.height(3.dp))
            Text(value, color = Color(0xFF17263F), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
