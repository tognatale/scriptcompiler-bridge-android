package com.scriptcompiler.bridge

import android.content.Context
import android.util.Log
import com.scriptcompiler.bridge.relay.RESOLVE_TIMEOUT_MS
import com.scriptcompiler.bridge.relay.ResolvedMedia
import com.scriptcompiler.bridge.relay.Resolver
import com.scriptcompiler.bridge.relay.YTDLP_ARGS
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

private val executor = Executors.newCachedThreadPool()

class YtDlpResolver(context: Context) : Resolver {
    private val app = context.applicationContext as BridgeApp

    override fun resolve(pageUrl: String): ResolvedMedia {
        app.awaitYtDlp()
        val request = YoutubeDLRequest(pageUrl)
            .addOption("--dump-json")
            .addCommands(YTDLP_ARGS + "--")
        if (needsLegacyTls(pageUrl)) request.addOption("--legacy-server-connect")
        val processId = UUID.randomUUID().toString()
        val task = executor.submit<String> { YoutubeDL.execute(request, processId, null).out }
        val out = try {
            task.get(RESOLVE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            YoutubeDL.destroyProcessById(processId)
            task.cancel(true)
            throw IOException("yt-dlp timed out")
        } catch (e: ExecutionException) {
            if (BuildConfig.DEBUG) Log.w("Bridge", "yt-dlp failed: ${e.cause?.message}")
            throw IOException(e.cause?.message ?: "yt-dlp failed", e.cause)
        }
        return parseDumpJson(out)
    }
}

internal fun needsLegacyTls(pageUrl: String): Boolean {
    val host = pageUrl.toHttpUrlOrNull()?.host ?: return false
    return host == "pornhub.com" || host.endsWith(".pornhub.com")
}

internal fun parseDumpJson(out: String): ResolvedMedia {
    val json = JSONObject(out.trim().substringBefore('\n'))
    if (json.isNull("url")) throw IOException("yt-dlp returned no url")
    val headers = json.optJSONObject("http_headers")
        ?.let { h -> h.keys().asSequence().associateWith { h.getString(it) } }
        ?: emptyMap()
    return ResolvedMedia(json.getString("url"), headers, json.optString("protocol", ""))
}
