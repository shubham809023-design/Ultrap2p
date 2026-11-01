package com.ultrap2p.app

import org.junit.Assert.assertEquals
import org.junit.Test

class FormattingTest {

    @Test fun formatsSizes() {
        assertEquals("0 B", formatTransferSize(0))
        assertEquals("1 B", formatTransferSize(1))
        assertEquals("1023 B", formatTransferSize(1023))
        assertEquals("1.0 KB", formatTransferSize(1024))
        assertEquals("1.5 KB", formatTransferSize(1536))
        assertEquals("1.0 MB", formatTransferSize(1024L * 1024L))
        assertEquals("Unknown", formatTransferSize(-1))
    }

    @Test fun formatsRates() {
        assertEquals("— MB/s", formatTransferRate(0))
        assertEquals("— MB/s", formatTransferRate(-5))
        assertEquals("1.0 MB/s", formatTransferRate(1024L * 1024L))
        assertEquals("1.5 MB/s", formatTransferRate(1024L * 1024L * 3 / 2))
    }

    @Test fun formatsDurations() {
        assertEquals("Calculating…", formatTransferDuration(-1))
        assertEquals("0s", formatTransferDuration(0))
        assertEquals("59s", formatTransferDuration(59))
        assertEquals("1m 0s", formatTransferDuration(60))
        assertEquals("1m 30s", formatTransferDuration(90))
        assertEquals("1h 0m", formatTransferDuration(3600))
        assertEquals("1h 1m", formatTransferDuration(3661))
    }
}
