package com.ultrap2p.app

enum class SendFlowStage { SCANNING, JOINING_GROUP, VERIFYING, CONNECTED, SENDING, DONE, FAILED }
data class SendFlowState(val stage: SendFlowStage = SendFlowStage.SCANNING, val message: String = "Nearby Devices से कनेक्ट करके भेजें", val error: String? = null)
