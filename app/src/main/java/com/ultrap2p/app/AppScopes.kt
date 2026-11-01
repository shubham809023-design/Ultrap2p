package com.ultrap2p.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * App-lifetime scopes for fire-and-forget work that must outlive a screen.
 *
 * Compose's rememberCoroutineScope() is cancelled during disposal, so launching
 * Wi-Fi Direct cleanup from onDispose on that scope could be cancelled before it
 * runs. These scopes survive configuration changes and screen exits.
 */
internal object AppScopes {
    val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
