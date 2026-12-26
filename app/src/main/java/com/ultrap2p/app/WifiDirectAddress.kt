package com.ultrap2p.app

import android.os.SystemClock
import kotlinx.coroutines.delay
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** A usable local IPv4 address together with the interface that owns it. */
internal data class P2pAddressCandidate(
    val interfaceName: String,
    val address: InetAddress
)

/**
 * Finds an IPv4 address exposed on a Wi-Fi Direct P2P interface.
 *
 * Android does not expose a public "give me the P2P interface" API, so
 * selection uses several ordered signals:
 *  1. the exact Group Owner address (authoritative when this device is GO),
 *  2. an address on the same /24 as the Group Owner (client case),
 *  3. P2P-looking interface names,
 *  4. the conventional 192.168.49.0/24 P2P subnet.
 *
 * Unrelated cellular/Ethernet interfaces and arbitrary private ranges are never
 * accepted, so ordinary Wi-Fi or mobile data cannot silently become the
 * transfer interface.
 */
object WifiDirectAddress {
    private const val DEFAULT_ADDRESS_TIMEOUT_MS = 8_000L
    private const val ADDRESS_POLL_INTERVAL_MS = 150L
    private const val P2P_SUBNET_PREFIX = "192.168.49."

    private val P2P_INTERFACE_HINTS = listOf("p2p", "wlan1", "ap0", "swlan", "softap")
    private val NON_P2P_INTERFACE_HINTS = listOf(
        "rmnet", "ccmni", "radio", "dummy", "tun", "tap", "ppp", "ipsec", "clat"
    )

    private fun usable(address: InetAddress): Boolean =
        address is Inet4Address &&
            !address.isLoopbackAddress &&
            !address.isLinkLocalAddress &&
            !address.isAnyLocalAddress &&
            !address.isMulticastAddress &&
            address.hostAddress != null

    private fun isP2pNamed(interfaceName: String): Boolean =
        P2P_INTERFACE_HINTS.any { interfaceName.contains(it, ignoreCase = true) }

    private fun isNonP2pNamed(interfaceName: String): Boolean =
        NON_P2P_INTERFACE_HINTS.any { interfaceName.contains(it, ignoreCase = true) }

    private fun sameIpv4Subnet(first: InetAddress, second: InetAddress): Boolean {
        val a = first.address
        val b = second.address
        if (a.size != 4 || b.size != 4) return false
        return a[0] == b[0] && a[1] == b[1] && a[2] == b[2]
    }

    private fun collectCandidates(): List<P2pAddressCandidate> {
        val result = mutableListOf<P2pAddressCandidate>()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
        while (interfaces.hasMoreElements()) {
            val network = interfaces.nextElement()
            try {
                if (!network.isUp || network.isLoopback) continue
                val name = network.name ?: ""
                val addresses = network.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (usable(address)) result.add(P2pAddressCandidate(name, address))
                }
            } catch (_: Exception) { }
        }
        return result
    }

    /**
     * Pure selection policy, kept separate from interface enumeration so the
     * device-dependent naming/subnet rules can be unit tested.
     */
    internal fun selectP2pLocalAddress(
        candidates: List<P2pAddressCandidate>,
        groupOwnerAddress: InetAddress?
    ): InetAddress? {
        val valid = candidates.filter {
            usable(it.address) && !isNonP2pNamed(it.interfaceName)
        }
        if (valid.isEmpty()) return null

        val owner = groupOwnerAddress?.takeIf { usable(it) }
        if (owner != null) {
            valid.firstOrNull { it.address == owner }?.let { return it.address }
            val sameSubnet = valid.filter { sameIpv4Subnet(it.address, owner) }
            sameSubnet.firstOrNull { isP2pNamed(it.interfaceName) }?.let { return it.address }
            sameSubnet.firstOrNull()?.let { return it.address }
            // A known Group Owner with no matching subnet means this is not the
            // P2P link; only an explicitly P2P-named interface is still trusted.
            return valid.firstOrNull { isP2pNamed(it.interfaceName) }?.address
        }

        valid.firstOrNull { isP2pNamed(it.interfaceName) }?.let { return it.address }
        valid.firstOrNull {
            it.address.hostAddress?.startsWith(P2P_SUBNET_PREFIX) == true
        }?.let { return it.address }
        return null
    }

    /**
     * @param groupOwnerAddress when known, restricts selection to the P2P link
     * used to reach that Group Owner.
     */
    fun findP2pLocalAddress(groupOwnerAddress: InetAddress? = null): InetAddress? {
        val candidates = try { collectCandidates() } catch (_: Exception) { emptyList() }
        return selectP2pLocalAddress(candidates, groupOwnerAddress)
    }

    /** True when [address] is still present on a local interface. */
    fun isLocalAddressPresent(address: InetAddress): Boolean = try {
        collectCandidates().any { it.address == address }
    } catch (_: Exception) {
        false
    }

    /** Polls the P2P interface until it has a usable IPv4 address or the timeout expires. */
    suspend fun awaitP2pLocalAddress(
        timeoutMs: Long = DEFAULT_ADDRESS_TIMEOUT_MS,
        groupOwnerAddress: InetAddress? = null
    ): InetAddress? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            findP2pLocalAddress(groupOwnerAddress)?.let { return it }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return null
            delay(minOf(ADDRESS_POLL_INTERVAL_MS, remaining))
        }
    }
}
