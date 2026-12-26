package com.ultrap2p.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationOverlayTest {

    @Test
    fun openingOneOverlayReplacesThePreviousOne() {
        var nav = HomeNavigation()
        nav = nav.open(HomeOverlay.NEARBY)
        assertEquals(HomeOverlay.NEARBY, nav.overlay)
        nav = nav.open(HomeOverlay.RECEIVE)
        assertEquals(HomeOverlay.RECEIVE, nav.overlay)
        nav = nav.open(HomeOverlay.NEARBY)
        assertEquals(HomeOverlay.NEARBY, nav.overlay)
    }

    @Test
    fun closeAlwaysReturnsToHome() {
        val nav = HomeNavigation(HomeOverlay.RECEIVE).close()
        assertEquals(HomeOverlay.NONE, nav.overlay)
        assertFalse(nav.isOpen)
    }

    @Test
    fun noneIsNotReopened() {
        val nav = HomeNavigation(HomeOverlay.NEARBY).open(HomeOverlay.NONE)
        assertEquals(HomeOverlay.NEARBY, nav.overlay)
        assertTrue(nav.isOpen)
    }
}
