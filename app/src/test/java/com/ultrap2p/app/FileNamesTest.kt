package com.ultrap2p.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {

    @Test fun keepsPlainNames() {
        assertEquals("photo.jpg", sanitizeFileName("photo.jpg"))
        assertEquals("My Document.pdf", sanitizeFileName("My Document.pdf"))
    }

    @Test fun stripsPathSeparators() {
        assertEquals("c.txt", sanitizeFileName("a/b/c.txt"))
        assertEquals("c.txt", sanitizeFileName("a\\b\\c.txt"))
        assertEquals("c.txt", sanitizeFileName("../../c.txt"))
    }

    @Test fun removesControlCharacters() {
        assertEquals("badname.txt", sanitizeFileName("bad\u0000name.txt"))
        assertEquals("line.txt", sanitizeFileName("line\n.txt"))
    }

    @Test fun fallsBackForBlankOrDotNames() {
        assertEquals("received_file", sanitizeFileName(""))
        assertEquals("received_file", sanitizeFileName("   "))
        assertEquals("received_file", sanitizeFileName("."))
        assertEquals("received_file", sanitizeFileName(".."))
        assertEquals("received_file", sanitizeFileName("/"))
        assertEquals("received_file", sanitizeFileName("..."))
    }

    @Test fun trimsLeadingDotsAndTrailingSpaces() {
        assertEquals("evil", sanitizeFileName("evil."))
        assertEquals("hidden", sanitizeFileName("  .hidden  "))
    }

    @Test fun truncatesLongNamesButPreservesExtension() {
        val long = "a".repeat(300) + ".jpg"
        val cleaned = sanitizeFileName(long)
        assertTrue(cleaned.length <= 200)
        assertTrue(cleaned.endsWith(".jpg"))
        assertEquals(200, cleaned.length)
    }

    @Test fun truncatesLongNamesWithoutExtension() {
        val cleaned = sanitizeFileName("b".repeat(300))
        assertEquals(200, cleaned.length)
    }
}
