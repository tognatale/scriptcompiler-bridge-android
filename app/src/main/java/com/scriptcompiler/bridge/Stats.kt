package com.scriptcompiler.bridge

import android.content.Context
import android.os.Build
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

internal data class PingFlags(val day: Int, val month: Int, val first: Int)

internal fun pingFlags(lastDay: String?, today: String) = PingFlags(
    day = if (lastDay != today) 1 else 0,
    month = if (lastDay?.take(6) != today.take(6)) 1 else 0,
    first = if (lastDay == null) 1 else 0,
)

private val SITES = listOf("pornhub", "eporner", "xvideos", "xhamster", "spankbang", "xnxx", "youporn", "redtube")

internal fun siteOf(pageUrl: String): String {
    val host = pageUrl.toHttpUrlOrNull()?.host ?: return ""
    return SITES.firstOrNull { host == "$it.com" || host.endsWith(".$it.com") }.orEmpty()
}

object Stats {
    private const val URL = "https://bridge.scriptcompiler.com/e"
    private const val KEY_DAY = "stats_day"
    private val JSON = "application/json".toMediaType()
    private val executor = Executors.newSingleThreadExecutor()

    fun open(context: Context) = send(context, "open", "")

    fun stream(context: Context, pageUrl: String, ok: Boolean) =
        send(context, if (ok) "stream_ok" else "stream_fail", siteOf(pageUrl))

    private fun send(context: Context, event: String, site: String) {
        val app = context.applicationContext
        executor.execute {
            runCatching {
                val prefs = app.getSharedPreferences("bridge", Context.MODE_PRIVATE)
                val today = SimpleDateFormat("yyyyMMdd", Locale.US)
                    .apply { timeZone = TimeZone.getTimeZone("UTC") }
                    .format(Date())
                val flags = pingFlags(prefs.getString(KEY_DAY, null), today)
                val body = JSONObject()
                    .put("e", event)
                    .put("p", "android")
                    .put("v", BuildConfig.VERSION_NAME)
                    .put("os", Build.VERSION.RELEASE.take(16))
                    .put("site", site)
                    .put("d", flags.day)
                    .put("m", flags.month)
                    .put("f", flags.first)
                    .toString()
                val request = Request.Builder().url(URL).post(body.toRequestBody(JSON)).build()
                News.http(app).newCall(request).execute().use {
                    if (it.isSuccessful) prefs.edit().putString(KEY_DAY, today).apply()
                }
            }
        }
    }
}
