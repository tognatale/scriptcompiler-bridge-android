package com.scriptcompiler.bridge.relay

import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private val DATA = ByteArray(1 shl 20) { it.toByte() }
private const val PAGE = "https://www.pornhub.com/view_video.php?viewkey=a"
private const val OTHER_PAGE = "https://www.pornhub.com/view_video.php?viewkey=b"
private const val FUNSCRIPTED = "https://funscripted.com"

class RelayServerTest {
    private val upstream = MockWebServer()
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
    private val resolved = CopyOnWriteArrayList<String>()
    private var relay: RelayServer? = null

    private class Reply(val code: Int, val headers: Headers, val body: ByteArray) {
        val text get() = String(body)
        val json get() = JSONObject(text)
    }

    @Before
    fun setUp() {
        upstream.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        relay?.stop()
        upstream.shutdown()
    }

    private fun url(path: String) = "http://127.0.0.1:${upstream.port}$path"

    private fun startRelay(
        allowAddress: (InetAddress) -> Boolean = { true },
        resolve: (String) -> ResolvedMedia,
    ): RelayServer {
        val server = RelayServer({ page -> resolved.add(page); resolve(page) }, "9.9.9", 0, allowAddress)
        server.start()
        relay = server
        return server
    }

    private fun serve(handler: (RecordedRequest) -> MockResponse) {
        upstream.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = handler(request)
        }
    }

    private fun send(
        target: String,
        headers: Map<String, String> = emptyMap(),
        method: String = "GET",
        body: String? = null,
    ): Reply {
        val full = if (target.startsWith("http")) target else "http://127.0.0.1:${relay!!.listeningPort}$target"
        val request = Request.Builder().url(full).method(method, body?.toRequestBody("application/json".toMediaType()))
        headers.forEach { (name, value) -> request.header(name, value) }
        client.newCall(request.build()).execute().use { return Reply(it.code, it.headers, it.body!!.bytes()) }
    }

    private fun start(page: String = PAGE, headers: Map<String, String> = emptyMap()) =
        send(START_PATH, headers, "POST", JSONObject(mapOf("url" to page)).toString())

    private fun media(request: RecordedRequest, type: String = "video/mp4"): MockResponse {
        val range = request.getHeader("Range")
            ?: return MockResponse().setHeader("Content-Type", type).setBody(Buffer().write(DATA))
        val (first, last) = range.removePrefix("bytes=").split("-")
        val start = first.toInt()
        if (start >= DATA.size) {
            return MockResponse().setResponseCode(416)
                .setHeader("Content-Range", "bytes */${DATA.size}")
                .setHeader("Content-Type", "text/html")
        }
        val end = if (last.isEmpty()) DATA.size - 1 else last.toInt()
        return MockResponse().setResponseCode(206)
            .setHeader("Content-Type", type)
            .setHeader("Content-Range", "bytes $start-$end/${DATA.size}")
            .setBody(Buffer().write(DATA, start, end - start + 1))
    }

    private fun playlist(text: String) =
        MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody(text)

    @Test
    fun healthAndCapabilities() {
        startRelay { error("unused") }
        val health = send("/health")
        assertEquals(200, health.code)
        assertEquals("application/json", health.headers["Content-Type"])
        assertEquals("ok", health.json.getString("status"))
        assertEquals("ScriptCompiler Bridge", health.json.getString("name"))
        assertEquals("9.9.9", health.json.getString("version"))
        assertFalse(health.json.getBoolean("tracking"))
        assertEquals("android", health.json.getString("platform"))
        val caps = send("/capabilities").json
        assertEquals(1, caps.getJSONArray("capabilities").length())
        assertEquals("stream", caps.getJSONArray("capabilities").getString(0))
        assertEquals("9.9.9", caps.getString("version"))
        assertFalse(caps.getBoolean("tracking_ready"))
    }

    @Test
    fun allowedOriginsGetCorsHeaders() {
        startRelay { error("unused") }
        val plain = send("/health")
        assertEquals(200, plain.code)
        assertNull(plain.headers["Access-Control-Allow-Origin"])
        for (origin in listOf(
            "https://scriptcompiler.com", "https://app.scriptcompiler.com", "http://localhost:5173",
            "http://127.0.0.1:3000", "https://funscripted.com", "https://www.funscripted.com",
        )) {
            val reply = send("/health", mapOf("Origin" to origin))
            assertEquals(origin, 200, reply.code)
            assertEquals(origin, reply.headers["Access-Control-Allow-Origin"])
            assertEquals("true", reply.headers["Access-Control-Allow-Credentials"])
            assertEquals("Origin", reply.headers["Vary"])
        }
    }

    @Test
    fun otherOriginsAreForbidden() {
        startRelay { error("unused") }
        for (origin in listOf(
            "https://evil.example.com", "https://scriptcompiler.com.evil.example.com", "https://evilscriptcompiler.com",
            "http://scriptcompiler.com", "null", "https://funscripted.com.evil.example",
        )) {
            val reply = send("/health", mapOf("Origin" to origin))
            assertEquals(origin, 403, reply.code)
            assertEquals("Forbidden", reply.json.getString("error"))
            assertNull(reply.headers["Access-Control-Allow-Origin"])
        }
        val blocked = send(START_PATH, mapOf("Origin" to "https://evil.example.com"), "POST", """{"url":"$PAGE"}""")
        assertEquals(403, blocked.code)
        assertTrue(resolved.isEmpty())
    }

    @Test
    fun hostHeaderIsChecked() {
        startRelay { error("unused") }
        for (host in listOf("127.0.0.1:9876", "localhost:9876", "LOCALHOST", "127.0.0.1")) {
            assertEquals(host, 200, send("/health", mapOf("Host" to host)).code)
        }
        for (host in listOf("evil.example.com:9876", "evil.example.com", "192.168.1.20:9876", "[::1]:9876")) {
            val reply = send("/health", mapOf("Host" to host))
            assertEquals(host, 403, reply.code)
            assertEquals("Forbidden", reply.json.getString("error"))
        }
    }

    @Test
    fun preflightAndPrivateNetwork() {
        startRelay { error("unused") }
        val preflight = send(
            START_PATH,
            mapOf(
                "Origin" to FUNSCRIPTED,
                "Access-Control-Request-Method" to "POST",
                "Access-Control-Request-Headers" to "content-type",
                "Access-Control-Request-Private-Network" to "true",
            ),
            "OPTIONS",
        )
        assertEquals(200, preflight.code)
        assertEquals("OK", preflight.text)
        assertEquals(FUNSCRIPTED, preflight.headers["Access-Control-Allow-Origin"])
        assertEquals("true", preflight.headers["Access-Control-Allow-Credentials"])
        assertEquals("true", preflight.headers["Access-Control-Allow-Private-Network"])
        assertEquals("DELETE, GET, HEAD, OPTIONS, PATCH, POST, PUT", preflight.headers["Access-Control-Allow-Methods"])
        assertEquals("content-type", preflight.headers["Access-Control-Allow-Headers"])
        assertEquals("600", preflight.headers["Access-Control-Max-Age"])
        assertTrue(resolved.isEmpty())

        val normal = send("/health", mapOf("Origin" to FUNSCRIPTED, "Access-Control-Request-Private-Network" to "true"))
        assertEquals("true", normal.headers["Access-Control-Allow-Private-Network"])
        val noOrigin = send("/health", mapOf("Access-Control-Request-Private-Network" to "true"))
        assertNull(noOrigin.headers["Access-Control-Allow-Private-Network"])
    }

    @Test
    fun unknownPathsAreNotFound() {
        startRelay { error("unused") }
        for (path in listOf("/ws/tracking", "/settings", "/videos/relay/", "/videos/relay/a/b/c", "/health/x")) {
            val reply = send(path, mapOf("Origin" to "https://scriptcompiler.com"))
            assertEquals(path, 404, reply.code)
            assertEquals("Not found", reply.json.getString("error"))
        }
        assertEquals(404, send("/health", method = "POST", body = "{}").code)
    }

    @Test
    fun startRejectsUnsupportedSite() {
        startRelay { error("unused") }
        val reply = start("https://evil.example/x", mapOf("Origin" to FUNSCRIPTED))
        assertEquals(400, reply.code)
        assertEquals("Unsupported site", reply.json.getString("error"))
        assertEquals("UNSUPPORTED_SITE", reply.json.getString("code"))
        assertEquals(FUNSCRIPTED, reply.headers["Access-Control-Allow-Origin"])
        assertTrue(resolved.isEmpty())
    }

    @Test
    fun startRejectsBadBody() {
        startRelay { error("unused") }
        for (body in listOf("", "not json", "{}", """{"url":5}""", "[]")) {
            val reply = send(START_PATH, method = "POST", body = body)
            assertEquals(body, 400, reply.code)
            assertEquals("Bad request", reply.json.getString("error"))
        }
        assertTrue(resolved.isEmpty())
    }

    @Test
    fun resolverFailureIs502() {
        startRelay { throw IllegalStateException("/Users/someone/bin/yt-dlp failed") }
        val reply = start()
        assertEquals(502, reply.code)
        assertEquals("Could not load this video", reply.json.getString("error"))
        assertEquals("RESOLVE_FAILED", reply.json.getString("code"))
        assertFalse(reply.text.contains("Users"))
    }

    @Test
    fun probeFailureIs502() {
        serve { MockResponse().setResponseCode(500) }
        startRelay { ResolvedMedia(url("/v.mp4"), emptyMap(), "https") }
        val reply = start()
        assertEquals(502, reply.code)
        assertEquals("RESOLVE_FAILED", reply.json.getString("code"))
        assertEquals(1, resolved.size)
    }

    @Test
    fun probeRefusedTwiceRefreshesOnce() {
        serve { MockResponse().setResponseCode(403) }
        startRelay { ResolvedMedia(url("/v.mp4"), emptyMap(), "https") }
        val reply = start()
        assertEquals(502, reply.code)
        assertEquals("RESOLVE_FAILED", reply.json.getString("code"))
        assertEquals(2, resolved.size)
        assertEquals(2, upstream.requestCount)
    }

    @Test
    fun startThenRelayRange() {
        serve { media(it, "text/html; charset=utf-8") }
        val server = startRelay { ResolvedMedia(url("/v.mp4"), mapOf("User-Agent" to "UA"), "https") }
        val started = start(headers = mapOf("Origin" to FUNSCRIPTED))
        assertEquals(200, started.code)
        assertEquals(FUNSCRIPTED, started.headers["Access-Control-Allow-Origin"])
        val streamUrl = started.json.getString("stream_url")
        val expected = Regex("""http://127\.0\.0\.1:${server.listeningPort}/videos/relay/[A-Za-z0-9_-]{16}""")
        assertTrue(streamUrl, expected.matches(streamUrl))

        val reply = send(streamUrl, mapOf("Range" to "bytes=100-199", "Origin" to FUNSCRIPTED))
        assertEquals(206, reply.code)
        assertEquals("bytes 100-199/${DATA.size}", reply.headers["Content-Range"])
        assertEquals("100", reply.headers["Content-Length"])
        assertArrayEquals(DATA.copyOfRange(100, 200), reply.body)
        assertEquals("application/octet-stream", reply.headers["Content-Type"])
        assertEquals("no-cache", reply.headers["Cache-Control"])
        assertEquals("nosniff", reply.headers["X-Content-Type-Options"])
        assertEquals("sandbox; default-src 'none'", reply.headers["Content-Security-Policy"])
        assertEquals("bytes", reply.headers["Accept-Ranges"])
        assertEquals(FUNSCRIPTED, reply.headers["Access-Control-Allow-Origin"])

        val probe = upstream.takeRequest()
        assertEquals("bytes=0-0", probe.getHeader("Range"))
        assertEquals("identity", probe.getHeader("Accept-Encoding"))
        val relayed = upstream.takeRequest()
        assertEquals("bytes=100-199", relayed.getHeader("Range"))
        assertEquals("identity", relayed.getHeader("Accept-Encoding"))
        assertEquals("UA", relayed.getHeader("User-Agent"))
        assertEquals(1, resolved.size)
    }

    @Test
    fun rangePastEndPasses416() {
        serve { media(it) }
        startRelay { ResolvedMedia(url("/v.mp4"), emptyMap(), "https") }
        val streamUrl = start().json.getString("stream_url")
        val reply = send(streamUrl, mapOf("Range" to "bytes=52428800-"))
        assertEquals(416, reply.code)
        assertEquals("bytes */${DATA.size}", reply.headers["Content-Range"])
        assertEquals("application/octet-stream", reply.headers["Content-Type"])
        assertEquals("nosniff", reply.headers["X-Content-Type-Options"])
        assertEquals(0, reply.body.size)
        assertEquals(1, resolved.size)
    }

    @Test
    fun relayRefreshesOnceOn403() {
        val oldServed = AtomicInteger()
        serve { request ->
            if (request.path == "/old.mp4" && oldServed.getAndIncrement() > 0) MockResponse().setResponseCode(403) else media(request)
        }
        val urls = listOf(url("/old.mp4"), url("/new.mp4"))
        startRelay { ResolvedMedia(urls[resolved.size - 1], emptyMap(), "https") }
        val streamUrl = start().json.getString("stream_url")
        val reply = send(streamUrl, mapOf("Range" to "bytes=0-99"))
        assertEquals(206, reply.code)
        assertArrayEquals(DATA.copyOfRange(0, 100), reply.body)
        assertEquals(2, resolved.size)
        assertEquals(listOf("/old.mp4", "/old.mp4", "/new.mp4"), List(upstream.requestCount) { upstream.takeRequest().path })
    }

    @Test
    fun segmentRefusalDoesNotRefresh() {
        serve { request ->
            if (request.path == "/hls/v.m3u8") playlist("#EXTM3U\n#EXTINF:10,\nseg0.ts\n") else MockResponse().setResponseCode(403)
        }
        startRelay { ResolvedMedia(url("/hls/v.m3u8"), emptyMap(), "m3u8_native") }
        val streamUrl = start().json.getString("stream_url")
        assertEquals(200, send(streamUrl).code)
        assertEquals(502, send("$streamUrl/0").code)
        assertEquals(1, resolved.size)
        assertEquals(3, upstream.requestCount)
    }

    @Test
    fun unknownStreamIsNotFound() {
        startRelay { error("unused") }
        for (path in listOf("/videos/relay/nope", "/videos/relay/nope/0", "/videos/relay/start")) {
            val reply = send(path)
            assertEquals(path, 404, reply.code)
            assertEquals("Stream not found", reply.json.getString("error"))
        }
    }

    @Test
    fun hlsPlaylistsAreRewrittenAndSegmentsRelayed() {
        serve { request ->
            when (request.path) {
                "/hls/master.m3u8?expire=4102444800" -> playlist(MASTER)
                "/hls/low/index.m3u8" -> MockResponse().setHeader("Content-Type", "text/plain").setBody(MEDIA)
                "/hls/low/seg0.ts" -> media(request, "video/MP2T")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val server = startRelay { ResolvedMedia(url("/hls/master.m3u8?expire=4102444800"), emptyMap(), "m3u8_native") }
        val streamUrl = start().json.getString("stream_url")
        val prefix = streamUrl.removePrefix("http://127.0.0.1:${server.listeningPort}")

        val master = send(streamUrl, mapOf("Range" to "bytes=0-9"))
        assertEquals(200, master.code)
        assertEquals("application/vnd.apple.mpegurl", master.headers["Content-Type"])
        assertEquals("nosniff", master.headers["X-Content-Type-Options"])
        assertEquals("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n$prefix/0\n", master.text)

        val media = send("$streamUrl/0")
        assertEquals(200, media.code)
        assertEquals(
            "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXT-X-KEY:METHOD=AES-128,URI=\"$prefix/1\"\n" +
                "#EXTINF:10,\n$prefix/2\n#EXTINF:10,\n$prefix/3\n#EXT-X-ENDLIST\n",
            media.text,
        )
        assertFalse((master.text + media.text).contains(":${upstream.port}"))

        val segment = send("$streamUrl/2", mapOf("Range" to "bytes=0-9"))
        assertEquals(206, segment.code)
        assertEquals("video/mp2t", segment.headers["Content-Type"])
        assertArrayEquals(DATA.copyOfRange(0, 10), segment.body)

        val missing = send("$streamUrl/99")
        assertEquals(404, missing.code)
        assertEquals(0, missing.body.size)

        val recorded = List(upstream.requestCount) { upstream.takeRequest() }
        assertEquals(4, recorded.size)
        assertNull(recorded[1].getHeader("Range"))
        assertEquals("bytes=0-9", recorded[3].getHeader("Range"))
        assertEquals(1, resolved.size)
    }

    @Test
    fun concurrentStartsResolveOnce() {
        serve { media(it) }
        startRelay {
            Thread.sleep(500)
            ResolvedMedia(url("/v.mp4"), emptyMap(), "https")
        }
        val urls = CopyOnWriteArrayList<String>()
        List(2) { thread { urls.add(start().json.getString("stream_url")) } }.forEach { it.join() }
        assertEquals(1, resolved.size)
        assertEquals(2, urls.size)
        assertEquals(urls[0], urls[1])
    }

    @Test
    fun freshStreamsAreReusedAndExpiredOnesRefreshed() {
        serve { media(it) }
        startRelay { page -> ResolvedMedia(url(if (page == PAGE) "/v.mp4?expire=1" else "/v.mp4"), emptyMap(), "https") }
        val expired = start(PAGE).json.getString("stream_url")
        assertEquals(expired, start(PAGE).json.getString("stream_url"))
        assertEquals(2, resolved.count { it == PAGE })
        val fresh = start(OTHER_PAGE).json.getString("stream_url")
        assertEquals(fresh, start(OTHER_PAGE).json.getString("stream_url"))
        assertEquals(1, resolved.count { it == OTHER_PAGE })
    }

    @Test
    fun defaultRefererIsThePageOrigin() {
        serve { media(it) }
        startRelay { page ->
            val headers = if ("redtube" in page) mapOf("User-Agent" to "UA") else mapOf("referer" to "https://www.pornhub.com/own")
            ResolvedMedia(url("/v.mp4"), headers, "https")
        }
        assertEquals(200, start("https://www.redtube.com/123456").code)
        assertEquals("https://www.redtube.com/", upstream.takeRequest().getHeader("Referer"))
        assertEquals(200, start(PAGE).code)
        assertEquals("https://www.pornhub.com/own", upstream.takeRequest().getHeader("Referer"))
    }

    @Test
    fun privateUpstreamIsRefused() {
        serve { media(it) }
        startRelay(::isPublicAddress) { page ->
            ResolvedMedia(if (page == PAGE) "http://localhost:${upstream.port}/v.mp4" else url("/v.mp4"), emptyMap(), "https")
        }
        assertEquals(502, start(PAGE).code)
        assertEquals(502, start(OTHER_PAGE).code)
        assertEquals(0, upstream.requestCount)
    }

    @Test
    fun startFailsWhenPortIsTaken() {
        val first = startRelay { error("unused") }
        assertTrue(first.isAlive)
        val second = RelayServer({ error("unused") }, "9.9.9", first.listeningPort)
        assertThrows(IOException::class.java) { second.start() }
        first.stop()
        assertFalse(first.isAlive)
    }

    private fun socket(
        server: RelayServer,
        origin: String?,
        path: String = "/ws/tracking",
        send: String? = null,
    ): Pair<CountDownLatch, CountDownLatch> {
        val opened = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val request = Request.Builder().url("ws://127.0.0.1:${server.listeningPort}$path")
            .apply { if (origin != null) header("Origin", origin) }
            .build()
        client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.countDown()
                if (send != null) webSocket.send(send)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = ended.countDown()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = ended.countDown()
        })
        return opened to ended
    }

    @Test
    fun socketOpensForScriptCompilerAndStaysOpen() {
        val server = startRelay { throw IOException("unused") }
        val (opened, ended) = socket(server, "https://scriptcompiler.com")
        assertTrue(opened.await(5, TimeUnit.SECONDS))
        assertFalse(ended.await(7, TimeUnit.SECONDS))
    }

    @Test
    fun socketRefusesOtherOriginsAndPaths() {
        val server = startRelay { throw IOException("unused") }
        val (evilOpened, evilEnded) = socket(server, "https://evil.example")
        assertTrue(evilEnded.await(5, TimeUnit.SECONDS))
        assertEquals(1L, evilOpened.count)
        val (pathOpened, pathEnded) = socket(server, "https://scriptcompiler.com", "/ws/other")
        assertTrue(pathEnded.await(5, TimeUnit.SECONDS))
        assertEquals(1L, pathOpened.count)
        val (bareOpened, bareEnded) = socket(server, null)
        assertTrue(bareEnded.await(5, TimeUnit.SECONDS))
        assertEquals(1L, bareOpened.count)
    }

    @Test
    fun socketTakesSmallMessagesAndDropsLargeOnes() {
        val server = startRelay { throw IOException("unused") }
        val (smallOpened, smallEnded) = socket(server, "https://scriptcompiler.com", send = "x".repeat(2000))
        assertTrue(smallOpened.await(5, TimeUnit.SECONDS))
        assertFalse(smallEnded.await(4, TimeUnit.SECONDS))
        val (largeOpened, largeEnded) = socket(server, "https://scriptcompiler.com", send = "x".repeat(5000))
        assertTrue(largeOpened.await(5, TimeUnit.SECONDS))
        assertTrue(largeEnded.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun socketCountIsCapped() {
        val server = startRelay { throw IOException("unused") }
        val open = (1..8).map { socket(server, "https://scriptcompiler.com") }
        open.forEach { assertTrue(it.first.await(5, TimeUnit.SECONDS)) }
        val (extraOpened, extraEnded) = socket(server, "https://scriptcompiler.com")
        assertTrue(extraEnded.await(5, TimeUnit.SECONDS))
        assertEquals(1L, extraOpened.count)
    }
}
