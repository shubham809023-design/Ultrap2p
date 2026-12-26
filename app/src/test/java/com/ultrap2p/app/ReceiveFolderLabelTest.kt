package com.ultrap2p.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ReceiveFolderLabelTest {

    @Test fun blankFolderDoesNotPretendDownloadsIsSelected() {
        val label = formatFolderLabel("")
        assertEquals("फ़ोल्डर नहीं चुना", label)
        assertFalse(label.contains("Downloads"))
    }

    @Test fun placeholderDoesNotPretendDownloadsIsSelected() {
        assertFalse(formatFolderLabel("फ़ोल्डर नहीं चुना").contains("Downloads"))
    }

    @Test fun savedUriShowsLastPathSegment() {
        assertEquals("Download", formatFolderLabel("primary:Download"))
    }

    @Test fun longLabelsAreShortened() {
        val label = formatFolderLabel("tree/primary:" + "a".repeat(40))
        assertEquals(20, label.length)
    }
}
