package com.ultrap2p.app

enum class SendFlowStage { SCANNING, JOINING_GROUP, VERIFYING, CONNECTED, SENDING, DONE, FAILED }
data class SendFlowState(val stage: SendFlowStage = SendFlowStage.SCANNING, val message: String = "Nearby Devices से कनेक्ट करके भेजें", val error: String? = null)

/**
 * Exactly one full-screen overlay can be open at a time. Using a single enum
 * avoids the previous boolean set where two screens could be composed on top of
 * each other (and Back could close the wrong one).
 */
internal enum class HomeOverlay { NONE, NEARBY, RECEIVE }

internal data class HomeNavigation(val overlay: HomeOverlay = HomeOverlay.NONE) {
    fun open(target: HomeOverlay): HomeNavigation =
        if (target == HomeOverlay.NONE) this else copy(overlay = target)

    fun close(): HomeNavigation = copy(overlay = HomeOverlay.NONE)

    val isOpen: Boolean get() = overlay != HomeOverlay.NONE
}

