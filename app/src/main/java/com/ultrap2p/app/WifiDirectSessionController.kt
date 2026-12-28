package com.ultrap2p.app

import android.content.Context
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
 * - Implementation note: ReceiveScreen registers its manager here, and when
 *   activeManager is null the fallbackContext path creates a temporary manager
 *   to remove a leftover system group. Do not remove this feature.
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

    suspend fun resetActiveSession(fallbackContext: Context? = null): WifiDirectResetResult {
        return mutex.withLock {
            val manager = activeManager

            if (manager == null) {
                if (fallbackContext == null) {
                    WifiDirectResetResult(
                        success = true,
                        discoveryWasRunning = false,
                        groupWasPresent = false,
                        message = "कोई active UltraP2P Wi-Fi Direct session नहीं था।"
                    )
                } else {
                    val tempManager = WifiDirectManager(
                        fallbackContext.applicationContext,
                        { }, { }, { _, _ -> }, { }
                    )
                    try {
                        tempManager.register()
                        tempManager.resetWifiDirect()
                    } finally {
                        try {
                            tempManager.close()
                        } catch (_: Exception) {
                        }
                    }
                }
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
