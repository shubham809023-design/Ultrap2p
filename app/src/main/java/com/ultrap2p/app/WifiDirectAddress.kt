package com.ultrap2p.app

import android.os.SystemClock
import kotlinx.coroutines.delay
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** Finds an IPv4 address exposed on a Wi-Fi Direct P2P interface only. */
object WifiDirectAddress {
    private const val DEFAULT_ADDRESS_TIMEOUT_MS = 8_000L
    private const val ADDRESS_POLL_INTERVAL_MS = 150L

    private fun usable(address: InetAddress): Boolean =
        address is Inet4Address && !address.isLoopbackAddress && !address.isLinkLocalAddress

    private fun allAddresses(): List<Pair<NetworkInterface, InetAddress>> {
        val result = mutableListOf<Pair<NetworkInterface, InetAddress>>()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
        while (interfaces.hasMoreElements()) {
            val network = interfaces.nextElement()
            try {
                if (!network.isUp || network.isLoopback) continue
                val addresses = network.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (usable(address)) result.add(network to address)
                }
            } catch (_: Exception) { }
        }
        return result
    }

    /** Returns null unless Android exposes a usable address on a P2P-named interface or P2P subnet. */
    fun findP2pLocalAddress(): InetAddress? {
        val found = try { allAddresses() } catch (_: Exception) { emptyList() }
        // 1. First priority: interface explicitly named "p2p"
        val p2pNamed = found.firstOrNull { it.first.name.contains("p2p", ignoreCase = true) }?.second
        if (p2pNamed != null) return p2pNamed
        // 2. Second priority: standard Android Wi-Fi Direct subnet (192.168.49.x)
        return found.firstOrNull { it.second.hostAddress?.startsWith("192.168.49.") == true }?.second
    }

    /** Polls the p2p interface until it has a usable IPv4 address or the timeout expires. */
    suspend fun awaitP2pLocalAddress(timeoutMs: Long = DEFAULT_ADDRESS_TIMEOUT_MS): InetAddress? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            findP2pLocalAddress()?.let { return it }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return null
            delay(minOf(ADDRESS_POLL_INTERVAL_MS, remaining))
        }
    }
}
