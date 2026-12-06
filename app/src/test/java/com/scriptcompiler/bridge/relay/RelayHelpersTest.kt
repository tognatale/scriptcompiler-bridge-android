package com.scriptcompiler.bridge.relay

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress

internal const val MASTER = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\nlow/index.m3u8\n"
internal const val MEDIA = "#EXTM3U\n" +
    "#EXT-X-TARGETDURATION:10\n" +
    "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n" +
    "#EXTINF:10,\n" +
    "seg0.ts\n" +
    "#EXTINF:10,\n" +
    "seg1.ts\n" +
    "#EXT-X-ENDLIST\n"

class RelayHelpersTest {
    @Test
    fun rewritesMasterAndMediaPlaylists() {
        val segments = mutableListOf<String>()
        val master = rewritePlaylist(MASTER, "https://cdn.example/hls/master.m3u8".toHttpUrl(), segments, "/p")
        val media = rewritePlaylist(MEDIA, "https://cdn.example/hls/low/index.m3u8".toHttpUrl(), segments, "/p")
        assertEquals("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n/p/0\n", master)
        assertEquals(
            "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXT-X-KEY:METHOD=AES-128,URI=\"/p/1\"\n" +
                "#EXTINF:10,\n/p/2\n#EXTINF:10,\n/p/3\n#EXT-X-ENDLIST\n",
            media,
        )
        assertEquals(
            listOf(
                "https://cdn.example/hls/low/index.m3u8",
                "https://cdn.example/hls/low/key.bin",
                "https://cdn.example/hls/low/seg0.ts",
                "https://cdn.example/hls/low/seg1.ts",
            ),
            segments,
        )
        assertFalse((master + media).contains("cdn.example"))
    }

    @Test
    fun knownUrlsKeepTheirIndex() {
        val segments = mutableListOf<String>()
        val base = "https://cdn.example/hls/v.m3u8".toHttpUrl()
        rewritePlaylist("#EXTM3U\nseg0.ts\nseg1.ts\n", base, segments, "/p")
        assertEquals("#EXTM3U\n/p/1\n/p/2\n", rewritePlaylist("#EXTM3U\nseg1.ts\nseg2.ts\n", base, segments, "/p"))
        assertEquals(3, segments.size)
    }

    @Test
    fun segmentListIsCapped() {
        val segments = MutableList(20000) { "https://cdn.example/hls/$it.ts" }
        val out = rewritePlaylist(
            "#EXTM3U\n#EXTINF:10,\nnew.ts\n0.ts\n",
            "https://cdn.example/hls/v.m3u8".toHttpUrl(),
            segments,
            "/p",
        )
        assertEquals("#EXTM3U\n#EXTINF:10,\n/p/20000\n/p/0\n", out)
        assertEquals(MAX_SEGMENTS, segments.size)
    }

    @Test
    fun supportedPages() {
        for (url in listOf(
            "https://www.pornhub.com/view_video.php?viewkey=a",
            "https://de.pornhub.com/x",
            "https://xhamster.com/videos/a",
            "https://WWW.REDTUBE.COM/123",
        )) {
            assertTrue(url, isSupportedPage(url))
        }
        for (url in listOf(
            "http://www.pornhub.com/x",
            "https://pornhub.com.evil.example/x",
            "https://evil-pornhub.com/x",
            "https://127.0.0.1/x",
            "https://localhost/x",
            "not a url",
            "",
            "https://www.pornhub.com\\@evil.example/x",
            "https://user:pw@www.pornhub.com/x",
            "https://www.pornhub.com:8443/x",
            "https://www.pornhub.com/x y",
            "https://www.pornhub.com/x\n",
        )) {
            assertFalse(url, isSupportedPage(url))
        }
    }

    @Test
    fun publicAddresses() {
        for (ip in listOf(
            "8.8.8.8", "1.1.1.1", "100.128.0.1", "172.32.0.1", "192.0.3.1", "223.255.255.255",
            "2606:4700:4700::1111", "2a00:1450::1", "64:ff9b::808:808",
        )) {
            assertTrue(ip, isPublicAddress(InetAddress.getByName(ip)))
        }
    }

    @Test
    fun privateAddresses() {
        for (ip in listOf(
            "0.0.0.0", "0.1.2.3", "10.0.0.1", "100.64.0.1", "100.127.255.255", "127.0.0.1", "127.255.0.1",
            "169.254.169.254", "172.16.0.1", "172.31.255.255", "192.0.0.8", "192.0.2.1", "192.168.1.1",
            "198.18.0.1", "198.19.255.255", "198.51.100.1", "203.0.113.1", "224.0.0.1", "239.255.255.250",
            "240.0.0.1", "255.255.255.255",
            "::", "::1", "fc00::1", "fd12:3456::1", "fe80::1", "fec0::1", "ff02::1", "2001:db8::1", "100::1",
            "2001::1", "2002:a00:1::1", "::ffff:127.0.0.1", "::ffff:10.0.0.1", "64:ff9b::a00:1",
        )) {
            assertFalse(ip, isPublicAddress(InetAddress.getByName(ip)))
        }
    }

    @Test
    fun mappedIpv6IsCheckedAsIpv4() {
        val loopback = ByteArray(16).also { it[10] = -1; it[11] = -1; it[12] = 127; it[15] = 1 }
        val google = ByteArray(16).also { it[10] = -1; it[11] = -1; it[12] = 8; it[13] = 8; it[14] = 8; it[15] = 8 }
        assertFalse(isPublicAddress(Inet6Address.getByAddress(null, loopback, -1)))
        assertTrue(isPublicAddress(Inet6Address.getByAddress(null, google, -1)))
    }
}
