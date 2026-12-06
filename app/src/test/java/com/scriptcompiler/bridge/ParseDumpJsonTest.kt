package com.scriptcompiler.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ParseDumpJsonTest {
    @Test
    fun readsUrlHeadersAndProtocol() {
        val media = parseDumpJson(
            """{"url":"https://cdn.example/v.mp4","protocol":"https","http_headers":{"Referer":"https://site.example/","User-Agent":"UA"}}""" + "\n"
        )
        assertEquals("https://cdn.example/v.mp4", media.url)
        assertEquals("https", media.protocol)
        assertEquals(mapOf("Referer" to "https://site.example/", "User-Agent" to "UA"), media.headers)
    }

    @Test
    fun defaultsWhenOptionalFieldsMissing() {
        val media = parseDumpJson("""{"url":"https://cdn.example/v.m3u8"}""")
        assertEquals(emptyMap<String, String>(), media.headers)
        assertEquals("", media.protocol)
    }

    @Test
    fun throwsWithoutUrl() {
        assertThrows(IOException::class.java) { parseDumpJson("""{"protocol":"https"}""") }
    }

    @Test
    fun legacyTlsOnlyForPornhub() {
        assertEquals(true, needsLegacyTls("https://www.pornhub.com/view_video.php?viewkey=abc"))
        assertEquals(true, needsLegacyTls("https://pornhub.com/view_video.php?viewkey=abc"))
        assertEquals(false, needsLegacyTls("https://notpornhub.com/x"))
        assertEquals(false, needsLegacyTls("https://www.xhamster.com/videos/x"))
    }
}
