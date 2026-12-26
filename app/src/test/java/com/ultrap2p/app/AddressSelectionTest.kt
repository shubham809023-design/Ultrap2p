package com.ultrap2p.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class AddressSelectionTest {

    private fun candidate(interfaceName: String, address: String) =
        P2pAddressCandidate(interfaceName, InetAddress.getByName(address))

    @Test fun withoutGroupOwnerPrefersP2pNamedInterface() {
        val selected = WifiDirectAddress.selectP2pLocalAddress(
            listOf(
                candidate("wlan0", "192.168.1.50"),
                candidate("p2p0", "192.168.49.1")
            ),
            groupOwnerAddress = null
        )
        assertEquals("192.168.49.1", selected?.hostAddress)
    }

    @Test fun usesInterfaceOnGroupOwnerSubnet() {
        val selected = WifiDirectAddress.selectP2pLocalAddress(
            listOf(
                candidate("wlan0", "192.168.1.50"),
                candidate("wlan1", "192.168.49.10")
            ),
            groupOwnerAddress = InetAddress.getByName("192.168.49.1")
        )
        assertEquals("192.168.49.10", selected?.hostAddress)
    }

    @Test fun neverFallsBackToNormalWifiWhenGroupOwnerSubnetMismatches() {
        val selected = WifiDirectAddress.selectP2pLocalAddress(
            listOf(candidate("wlan0", "192.168.1.50")),
            groupOwnerAddress = InetAddress.getByName("192.168.49.1")
        )
        assertNull(selected)
    }

    @Test fun p2pNamedInterfaceStillWinsOnMismatch() {
        val selected = WifiDirectAddress.selectP2pLocalAddress(
            listOf(
                candidate("wlan0", "192.168.1.50"),
                candidate("p2p0", "172.16.5.2")
            ),
            groupOwnerAddress = InetAddress.getByName("192.168.49.1")
        )
        assertEquals("172.16.5.2", selected?.hostAddress)
    }

    @Test fun groupOwnerAddressItselfWins() {
        val selected = WifiDirectAddress.selectP2pLocalAddress(
            listOf(
                candidate("wlan0", "10.0.0.5"),
                candidate("p2p0", "192.168.49.1")
            ),
            groupOwnerAddress = InetAddress.getByName("192.168.49.1")
        )
        assertEquals("192.168.49.1", selected?.hostAddress)
    }

    @Test fun conventionalP2pSubnetIsLastResortWithoutGroupOwner() {
        val selected = WifiDirectAddress.selectP2pLocalAddress(
            listOf(
                candidate("wlan0", "192.168.1.50"),
                candidate("wlan9", "192.168.49.2")
            ),
            groupOwnerAddress = null
        )
        assertEquals("192.168.49.2", selected?.hostAddress)
    }

    @Test fun ordinaryWifiIsNotAcceptedWithoutGroupOwner() {
        val selected = WifiDirectAddress.selectP2pLocalAddress(
            listOf(candidate("wlan0", "192.168.1.50")),
            groupOwnerAddress = null
        )
        assertNull(selected)
    }

    @Test fun cellularLikeInterfacesAreExcluded() {
        val selected = WifiDirectAddress.selectP2pLocalAddress(
            listOf(candidate("rmnet0", "192.168.49.3")),
            groupOwnerAddress = InetAddress.getByName("192.168.49.1")
        )
        assertNull(selected)
    }
}
