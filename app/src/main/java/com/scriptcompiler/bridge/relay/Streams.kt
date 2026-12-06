package com.scriptcompiler.bridge.relay

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Semaphore

internal const val START_PATH = "/videos/relay/start"
internal const val STREAM_PREFIX = "/videos/relay/"
internal const val MAX_SEGMENTS = 20000
private const val MAX_STREAMS = 50
private const val MAX_RESOLVES = 2
private const val ID_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

internal val VIDEO_SITES = listOf(
    "pornhub.com", "eporner.com", "xvideos.com", "xhamster.com",
    "spankbang.com", "xnxx.com", "youporn.com", "redtube.com",
)

private val URI_ATTR = Regex("URI=\"([^\"]*)\"")
private val random = SecureRandom()

internal fun supportedPage(url: String): String? {
    if (url.any { it <= ' ' || it == '\\' || it == '\u007f' }) return null
    val parsed = url.toHttpUrlOrNull() ?: return null
    val ok = parsed.scheme == "https" && parsed.port == 443 && parsed.username.isEmpty() && parsed.password.isEmpty() &&
        VIDEO_SITES.any { parsed.host == it || parsed.host.endsWith(".$it") }
    return if (ok) parsed.toString() else null
}

internal fun isSupportedPage(url: String) = supportedPage(url) != null

internal class Stream(val id: String, val pageUrl: String) {
    @Volatile var mediaUrl = ""
    @Volatile var headers: Map<String, String> = emptyMap()
    @Volatile var isHls = false
    @Volatile var expiresAt = 0L
    val segments = ArrayList<String>()
}

internal class UnsupportedSiteException : Exception("UNSUPPORTED_SITE")

internal class StreamRegistry(private val resolver: Resolver) {
    private val streams = LinkedHashMap<String, Stream>()
    private val pending = ConcurrentHashMap<String, CompletableFuture<Stream>>()
    private val resolveSlots = Semaphore(MAX_RESOLVES, true)

    fun get(id: String): Stream? = synchronized(streams) { streams[id] }

    fun open(rawUrl: String): Stream {
        val pageUrl = supportedPage(rawUrl) ?: throw UnsupportedSiteException()
        val existing = synchronized(streams) { streams.values.firstOrNull { it.pageUrl == pageUrl } }
        if (existing != null && System.currentTimeMillis() < existing.expiresAt) return existing
        val mine = CompletableFuture<Stream>()
        val running = pending.putIfAbsent(pageUrl, mine)
        if (running != null) {
            try {
                return running.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
        val result = runCatching { start(pageUrl, existing) }
        result.onSuccess { mine.complete(it) }.onFailure { mine.completeExceptionally(it) }
        pending.remove(pageUrl, mine)
        return result.getOrThrow()
    }

    fun refresh(stream: Stream): Stream {
        resolveSlots.acquire()
        val media = try {
            resolver.resolve(stream.pageUrl)
        } finally {
            resolveSlots.release()
        }
        if (media.url.isEmpty()) throw IOException("No playable format found")
        val headers = media.headers.toMutableMap()
        if (headers.keys.none { it.equals("referer", ignoreCase = true) }) {
            headers["Referer"] = "https://${stream.pageUrl.toHttpUrl().host}/"
        }
        stream.headers = headers
        stream.mediaUrl = media.url
        stream.isHls = "m3u8" in media.protocol
        stream.expiresAt = expiresAt(media.url)
        return stream
    }

    private fun start(pageUrl: String, existing: Stream?): Stream {
        if (existing != null) return refresh(existing)
        val stream = refresh(Stream(String(CharArray(16) { ID_CHARS[random.nextInt(ID_CHARS.length)] }), pageUrl))
        synchronized(streams) {
            streams[stream.id] = stream
            while (streams.size > MAX_STREAMS) streams.remove(streams.keys.first())
        }
        return stream
    }
}

private fun expiresAt(mediaUrl: String): Long =
    mediaUrl.toHttpUrlOrNull()?.queryParameter("expire")?.toDoubleOrNull()?.let { (it * 1000).toLong() - 60_000 }
        ?: (System.currentTimeMillis() + 3_540_000)

internal fun rewritePlaylist(text: String, baseUrl: HttpUrl, segments: MutableList<String>, localPrefix: String): String {
    val known = segments.withIndex().associateTo(HashMap()) { it.value to it.index }

    fun local(uri: String): String {
        val url = baseUrl.resolve(uri.trim())?.toString() ?: uri.trim()
        if (url !in known && segments.size < MAX_SEGMENTS) {
            known[url] = segments.size
            segments.add(url)
        }
        return "$localPrefix/${known[url] ?: MAX_SEGMENTS}"
    }

    val lines = text.lines().let { if (it.last().isEmpty()) it.dropLast(1) else it }
    return lines.joinToString("\n", postfix = "\n") { line ->
        when {
            line.startsWith("#") -> URI_ATTR.replace(line) { "URI=\"${local(it.groupValues[1])}\"" }
            line.isNotBlank() -> local(line)
            else -> line
        }
    }
}
