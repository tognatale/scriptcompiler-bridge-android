package com.scriptcompiler.bridge

import org.junit.Assert.assertEquals
import org.junit.Test

class StatsTest {
    @Test
    fun flagsFirstPingOfDayMonthAndEver() {
        assertEquals(PingFlags(1, 1, 1), pingFlags(null, "20261206"))
        assertEquals(PingFlags(0, 0, 0), pingFlags("20261206", "20261206"))
        assertEquals(PingFlags(1, 0, 0), pingFlags("20261205", "20261206"))
        assertEquals(PingFlags(1, 1, 0), pingFlags("20261130", "20261201"))
    }

    @Test
    fun namesOnlyKnownSites() {
        assertEquals("pornhub", siteOf("https://www.pornhub.com/view_video.php?viewkey=abc"))
        assertEquals("xhamster", siteOf("https://xhamster.com/videos/x"))
        assertEquals("", siteOf("https://notpornhub.com/x"))
        assertEquals("", siteOf("not a url"))
    }
}
