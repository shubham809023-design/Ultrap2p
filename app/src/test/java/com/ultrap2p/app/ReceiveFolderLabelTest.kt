package com.ultrap2p.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ReceiveFolderLabelTest {

    @Test fun fixedDownloadFolderLabelIsReturned() {
        assertEquals("Download/UltraP2P", formatFolderLabel())
    }
}
