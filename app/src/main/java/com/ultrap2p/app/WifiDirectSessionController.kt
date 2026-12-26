package com.ultrap2p.app

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps track of the Wi-Fi Direct manager currently used by UltraP2P.
 *
 * This allows a global Reset action to operate on the real active session
 * instead of creating a separate temporary manager.
 *
 * Intentional Feature: Global Wi-Fi Direct Reset (Home Screen).
 * - Purpose: Allow the user to clear stuck/stale Wi-Fi Direct groups, pending
 *   connects, and peer discovery from HomeScreen without toggling system Wi-Fi.
 * - Expected behavior: Resetting stops discovery, cancels pending connects,
 *   removes any active P2P group, and leaves the manager idle.
 * - Implementation note (gap): Currently ReceiveScreen does not register its
 *   manager here and HomeScreen overlays are closed when Reset is tapped, so
 *   activeManager is null and this returns success=true without removing a
 *   leftover system group. Do not remove this feature; fix registration/fallback
 *   only when authorized.
 */
object WifiDirectSessionController {

    private val mutex = Mutex()

    @Volatile
    private var activeManager: WifiDirectManager? = null

    fun register(manager: WifiDirectManager) {
        activeManager = manager
    }

    fun unregister(manager: WifiDirectManager) {
        if (activeManager === manager) {
            activeManager = null
        }
    }

    suspend fun resetActiveSession(): WifiDirectResetResult {
        return mutex.withLock {
            val manager = activeManager

            if (manager == null) {
                WifiDirectResetResult(
                    success = true,
                    discoveryWasRunning = false,
                    groupWasPresent = false,
                    message = "कोई active UltraP2P Wi-Fi Direct session नहीं था।"
                )
            } else {
                try {
                    manager.resetWifiDirect()
                } finally {
                    unregister(manager)
                    try {
                        manager.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }
}
