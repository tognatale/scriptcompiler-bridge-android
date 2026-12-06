package com.scriptcompiler.bridge.relay

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoWSD
import fi.iki.elonen.NanoWSD.WebSocket
import fi.iki.elonen.NanoWSD.WebSocketFrame
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.Response as UpstreamResponse

private const val MAX_BODY_BYTES = 16 * 1024
private const val MAX_PLAYLIST_BYTES = 8L * 1024 * 1024
private const val PLAYLIST_TYPE = "application/vnd.apple.mpegurl"
private const val FAILED_TEXT = "Could not load this video"
private const val ALLOW_METHODS = "DELETE, GET, HEAD, OPTIONS, PATCH, POST, PUT"
private val SAFE_TYPES = setOf(PLAYLIST_TYPE, "application/x-mpegurl", "video/mp2t", "application/octet-stream")
private val SAFE_HEADERS = mapOf(
    "Cache-Control" to "no-cache",
    "X-Content-Type-Options" to "nosniff",
    "Content-Security-Policy" to "sandbox; default-src 'none'",
)
private val REFRESH_CODES = setOf(403, 410)
private const val SOCKET_PATH = "/ws/tracking"
private const val PING_EVERY_MS = 3000L
private const val MAX_SOCKETS = 8
private const val MAX_FRAME_BYTES = 4096
private val ALLOWED_HOSTS = setOf("127.0.0.1", "localhost")
private val ALLOWED_ORIGIN = Regex(
    """^https?://(localhost|127\.0\.0\.1)(:\d+)?$|^https://(.*\.)?scriptcompiler\.com$|^https://(www\.)?funscripted\.com$""",
)

class RelayServer(
    resolver: Resolver,
    private val version: String,
    port: Int = DEFAULT_PORT,
    allowAddress: (InetAddress) -> Boolean = ::isPublicAddress,
) {
    private val registry = StreamRegistry(resolver)
    private val upstream = UpstreamClient(allowAddress)
    private val sockets = ConcurrentHashMap.newKeySet<WebSocket>()
    private val pinger = Executors.newSingleThreadScheduledExecutor()
    private val http = object : NanoWSD("127.0.0.1", port) {
        override fun serve(session: IHTTPSession): Response = when {
            !isWebsocketRequested(session) -> handle(session)
            session.headers["origin"] == null || !allowed(session.headers) -> json(403, "error" to "Forbidden")
            session.uri != SOCKET_PATH -> notFound()
            sockets.size >= MAX_SOCKETS -> json(503, "error" to "Busy")
            else -> super.serve(session)
        }

        override fun openWebSocket(handshake: IHTTPSession): WebSocket = IdleSocket(handshake)
        override fun useGzipWhenAccepted(r: Response) = false
    }

    private inner class IdleSocket(handshake: IHTTPSession) : WebSocket(
        object : IHTTPSession by handshake {
            private val guarded = FrameGuard(handshake.inputStream)
            override fun getInputStream(): InputStream = guarded
        }
    ) {
        override fun onOpen() {
            sockets.add(this)
        }

        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, initiatedByRemote: Boolean) {
            sockets.remove(this)
        }

        override fun onMessage(message: WebSocketFrame?) = Unit
        override fun onPong(pong: WebSocketFrame?) = Unit
        override fun onException(exception: IOException?) {
            sockets.remove(this)
        }
    }

    val listeningPort: Int get() = http.listeningPort
    val isAlive: Boolean get() = http.isAlive

    fun start() {
        http.start()
        pinger.scheduleWithFixedDelay({
            sockets.forEach { socket -> runCatching { socket.ping(ByteArray(0)) }.onFailure { sockets.remove(socket) } }
        }, PING_EVERY_MS, PING_EVERY_MS, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        pinger.shutdownNow()
        http.stop()
        upstream.close()
    }

    private fun allowed(headers: Map<String, String>): Boolean {
        val origin = headers["origin"]
        val host = headers["host"].orEmpty().trim().lowercase().substringBefore(':')
        return host in ALLOWED_HOSTS && (origin == null || ALLOWED_ORIGIN.matches(origin))
    }

    private fun handle(session: IHTTPSession): Response {
        val headers = session.headers
        val body = readBody(session)
        val origin = headers["origin"]
        val response = when {
            !allowed(headers) -> json(403, "error" to "Forbidden")
            origin == null -> route(session, body)
            else -> {
                val isPreflight = session.method == Method.OPTIONS && "access-control-request-method" in headers
                (if (isPreflight) preflight(headers) else route(session, body)).apply {
                    addHeader("Access-Control-Allow-Origin", origin)
                    addHeader("Access-Control-Allow-Credentials", "true")
                    addHeader("Vary", "Origin")
                    if ("access-control-request-private-network" in headers) {
                        addHeader("Access-Control-Allow-Private-Network", "true")
                    }
                }
            }
        }
        if (body == null) response.closeConnection(true)
        return response
    }

    private fun route(session: IHTTPSession, body: ByteArray?): Response {
        val path = session.uri
        val get = session.method == Method.GET
        return when {
            session.method == Method.POST && path == START_PATH -> startStream(body)
            get && path == "/health" -> json(
                200,
                "status" to "ok",
                "name" to "ScriptCompiler Bridge",
                "version" to version,
                "tracking" to false,
                "platform" to "android",
            )
            get && path == "/capabilities" -> json(
                200,
                "capabilities" to JSONArray(listOf("stream")),
                "version" to version,
                "tracking_ready" to false,
            )
            get && path.startsWith(STREAM_PREFIX) ->
                streamRoute(path.removePrefix(STREAM_PREFIX).split('/'), session.headers["range"])
            else -> notFound()
        }
    }

    private fun streamRoute(parts: List<String>, range: String?): Response {
        val index = parts.getOrNull(1)?.toIntOrNull()
        if (parts[0].isEmpty() || parts.size > 2 || (parts.size == 2 && index == null)) return notFound()
        val stream = registry.get(parts[0]) ?: return json(404, "error" to "Stream not found")
        if (index == null) return relay(stream, { stream.mediaUrl }, range, stream.isHls, refresh = true)
        val url = synchronized(stream.segments) { stream.segments.getOrNull(index) } ?: return empty(404)
        return relay(stream, { url }, range, playlist = false, refresh = false)
    }

    private fun startStream(body: ByteArray?): Response {
        val pageUrl = body?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)).opt("url") as? String }.getOrNull() }
            ?: return json(400, "error" to "Bad request")
        return try {
            val stream = registry.open(pageUrl.trim())
            probe(stream)
            json(200, "stream_url" to "http://127.0.0.1:$listeningPort$STREAM_PREFIX${stream.id}")
        } catch (e: UnsupportedSiteException) {
            json(400, "error" to "Unsupported site", "code" to "UNSUPPORTED_SITE")
        } catch (e: Exception) {
            json(502, "error" to FAILED_TEXT, "code" to "RESOLVE_FAILED")
        }
    }

    private fun openUpstream(stream: Stream, urlOf: () -> String, range: String?, refresh: Boolean): UpstreamResponse {
        try {
            return upstream.fetch(urlOf(), stream.headers, range)
        } catch (e: UpstreamStatus) {
            if (!refresh || e.code !in REFRESH_CODES) throw e
        }
        registry.refresh(stream)
        return upstream.fetch(urlOf(), stream.headers, range)
    }

    private fun probe(stream: Stream) {
        val hls = stream.isHls
        val response = openUpstream(stream, { stream.mediaUrl }, if (hls) null else "bytes=0-0", refresh = true)
        if (hls) readText(response) else response.close()
    }

    private fun relay(stream: Stream, urlOf: () -> String, range: String?, playlist: Boolean, refresh: Boolean): Response {
        val response = try {
            openUpstream(stream, urlOf, if (playlist) null else range, refresh)
        } catch (e: UpstreamStatus) {
            return if (e.code in 400..499 && e.code !in REFRESH_CODES) {
                media(e.code, e.headers, ByteArrayInputStream(ByteArray(0)), 0)
            } else {
                empty(502)
            }
        } catch (e: Exception) {
            return empty(502)
        }
        return try {
            if (playlist || isPlaylist(response)) {
                val text = readText(response)
                val rewritten = synchronized(stream.segments) {
                    rewritePlaylist(text, response.request.url, stream.segments, "$STREAM_PREFIX${stream.id}")
                }
                bytes(200, PLAYLIST_TYPE, rewritten.toByteArray()).apply {
                    SAFE_HEADERS.forEach { (name, value) -> addHeader(name, value) }
                }
            } else {
                val body = response.body!!
                val data = object : FilterInputStream(body.byteStream()) {
                    override fun close() = response.close()
                }
                media(response.code, response.headers, data, body.contentLength())
            }
        } catch (e: Exception) {
            response.close()
            empty(502)
        }
    }
}

private fun readBody(session: IHTTPSession): ByteArray? {
    val declared = session.headers["content-length"] ?: return ByteArray(0)
    val length = declared.toIntOrNull()?.takeIf { it in 0..MAX_BODY_BYTES } ?: return null
    return try {
        ByteArray(length).also { DataInputStream(session.inputStream).readFully(it) }
    } catch (e: IOException) {
        null
    }
}

private fun preflight(headers: Map<String, String>): Response {
    val allowed = headers["access-control-request-method"] in ALLOW_METHODS.split(", ")
    val response = bytes(
        if (allowed) 200 else 400,
        "text/plain; charset=utf-8",
        (if (allowed) "OK" else "Disallowed CORS method").toByteArray(),
    )
    response.addHeader("Access-Control-Allow-Methods", ALLOW_METHODS)
    response.addHeader("Access-Control-Max-Age", "600")
    headers["access-control-request-headers"]?.let { response.addHeader("Access-Control-Allow-Headers", it) }
    return response
}

private fun readText(response: UpstreamResponse): String = response.use {
    val source = it.body!!.source()
    if (source.request(MAX_PLAYLIST_BYTES + 1)) throw IOException("Playlist too large")
    source.buffer.readUtf8().removePrefix("﻿")
}

private fun isPlaylist(response: UpstreamResponse) =
    "mpegurl" in response.header("Content-Type").orEmpty().lowercase() ||
        response.request.url.encodedPath.endsWith(".m3u8")

private fun safeType(value: String?): String {
    val kind = value.orEmpty().substringBefore(';').trim().lowercase()
    val safe = kind.startsWith("video/") || kind.startsWith("audio/") || kind in SAFE_TYPES
    return if (safe) kind else "application/octet-stream"
}

private fun media(code: Int, upstreamHeaders: Headers, data: InputStream, length: Long): Response {
    val type = safeType(upstreamHeaders["Content-Type"])
    val response = if (length >= 0) {
        NanoHTTPD.newFixedLengthResponse(status(code), type, data, length)
    } else {
        NanoHTTPD.newChunkedResponse(status(code), type, data)
    }
    SAFE_HEADERS.forEach { (name, value) -> response.addHeader(name, value) }
    response.addHeader("Accept-Ranges", "bytes")
    upstreamHeaders["Content-Range"]?.takeIf { it.isNotEmpty() }?.let { response.addHeader("Content-Range", it) }
    return response
}

private fun status(code: Int): Response.IStatus = Response.Status.lookup(code) ?: object : Response.IStatus {
    override fun getDescription() = "$code Upstream"
    override fun getRequestStatus() = code
}

private fun bytes(code: Int, type: String?, data: ByteArray): Response =
    NanoHTTPD.newFixedLengthResponse(status(code), type, ByteArrayInputStream(data), data.size.toLong())

private fun json(code: Int, vararg fields: Pair<String, Any>) =
    bytes(code, "application/json", JSONObject(fields.toMap()).toString().toByteArray())

private fun empty(code: Int) = bytes(code, null, ByteArray(0))

private fun notFound() = json(404, "error" to "Not found")

internal class FrameGuard(input: InputStream) : FilterInputStream(input) {
    private var index = 0
    private var extra = 0
    private var mask = 0
    private var length = 0
    private var left = 0

    override fun read(): Int {
        val byte = super.read()
        if (byte < 0) return byte
        when {
            left > 0 -> left--
            index == 0 -> {
                if (byte and 0x80 == 0) throw IOException("Split frames are not allowed")
                index = 1
            }
            index == 1 -> {
                mask = if (byte and 0x80 != 0) 4 else 0
                length = byte and 0x7F
                if (length == 127) throw IOException("Frame too large")
                extra = if (length == 126) 2 else 0
                if (extra == 2) length = 0
                index = 2
                settle()
            }
            extra > 0 -> {
                length = (length shl 8) or byte
                extra--
                settle()
            }
            else -> {
                mask--
                settle()
            }
        }
        return byte
    }

    override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
        if (left == 0) {
            val byte = read()
            if (byte < 0) return byte
            buffer[offset] = byte.toByte()
            return 1
        }
        val got = super.read(buffer, offset, minOf(count, left))
        if (got > 0) left -= got
        return got
    }

    private fun settle() {
        if (extra > 0) return
        if (length > MAX_FRAME_BYTES) throw IOException("Frame too large")
        if (mask > 0) return
        left = length
        index = 0
    }
}
