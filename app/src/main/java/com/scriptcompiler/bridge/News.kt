package com.scriptcompiler.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.util.LruCache
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class NewsAction(val label: String, val url: String?, val style: String)

data class NewsItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val body: String,
    val image: String?,
    val imageAlt: String,
    val dismissible: Boolean,
    val actions: List<NewsAction>,
)

private val MAX_VERSION = Regex("""maxVersion:(\d+)""")

private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)

private fun JSONObject.items(name: String): List<JSONObject> {
    val array = optJSONArray(name) ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        .sortedBy { it.optInt("displayOrder") }
}

internal fun parseNews(json: String, versionCode: Int): List<NewsItem> {
    val array = JSONArray(json)
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull { item ->
        val id = item.text("id")
        val title = item.text("title")
        val actions = item.items("actions")
        val hidden = actions.any { action ->
            action.text("actionType") == "CUSTOM" &&
                MAX_VERSION.matchEntire(action.text("actionValue"))?.let { versionCode > it.groupValues[1].toInt() } == true
        }
        if (id.isEmpty() || title.isEmpty() || hidden) return@mapNotNull null
        val image = item.items("media").firstOrNull {
            it.text("mediaType") == "IMAGE" && it.text("url").startsWith("https://")
        }
        NewsItem(
            id = id,
            title = title,
            subtitle = item.text("subtitle"),
            body = item.text("body"),
            image = image?.text("url"),
            imageAlt = image?.text("altText").orEmpty(),
            dismissible = item.optBoolean("dismissible", true),
            actions = actions.mapNotNull { action ->
                val label = action.text("label")
                val value = action.text("actionValue")
                when {
                    label.isEmpty() -> null
                    action.text("actionType") == "DISMISS" -> NewsAction(label, null, action.text("style"))
                    action.text("actionType") == "URL" && value.startsWith("https://") ->
                        NewsAction(label, value, action.text("style"))
                    else -> null
                }
            }.distinctBy { it.url },
        )
    }
}

internal fun plainText(html: String): String = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString().trim()

object News {
    const val APP_ID = "e370162d-56e1-4a13-8b30-3ddebd7a6a20"
    private const val FEED = "https://appserver.telemacy.com/api/v1/announcements?appId=$APP_ID"
    private const val CHANNEL = "news"
    private const val KEY_JSON = "news_json"
    private const val KEY_AT = "news_at"
    private const val KEY_SEEN = "news_seen"
    private const val KEY_DISMISSED = "news_dismissed"
    private const val KEY_PRIMED = "news_primed"
    private const val MIN_AGE_MS = 30 * 60 * 1000L
    private const val MAX_FEED_BYTES = 512 * 1024L
    private const val MAX_IMAGE_BYTES = 6L * 1024 * 1024
    private const val MAX_IMAGE_WIDTH = 1440

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val bitmaps = LruCache<String, Bitmap>(4)

    @Volatile
    private var client: OkHttpClient? = null

    fun http(context: Context): OkHttpClient = client ?: synchronized(this) {
        client ?: OkHttpClient.Builder()
            .cache(Cache(File(context.applicationContext.cacheDir, "http"), 20L * 1024 * 1024))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
            .also { client = it }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    fun cached(context: Context): List<NewsItem> {
        val prefs = prefs(context)
        val json = prefs.getString(KEY_JSON, null) ?: return emptyList()
        val dismissed = prefs.getStringSet(KEY_DISMISSED, emptySet()).orEmpty()
        return runCatching { parseNews(json, BuildConfig.VERSION_CODE) }.getOrDefault(emptyList())
            .filter { it.id !in dismissed }
    }

    fun dismiss(context: Context, id: String) {
        val prefs = prefs(context)
        prefs.edit().putStringSet(KEY_DISMISSED, prefs.getStringSet(KEY_DISMISSED, emptySet()).orEmpty() + id).apply()
    }

    fun refresh(context: Context, notify: Boolean, onDone: (() -> Unit)? = null) {
        val app = context.applicationContext
        val prefs = prefs(app)
        if (System.currentTimeMillis() - prefs.getLong(KEY_AT, 0) < MIN_AGE_MS) return
        executor.execute {
            runCatching {
                val json = http(app).newCall(Request.Builder().url(FEED).build()).execute().use { response ->
                    if (response.isSuccessful) response.peekBody(MAX_FEED_BYTES).string() else null
                } ?: return@execute
                val items = parseNews(json, BuildConfig.VERSION_CODE)
                val ids = items.map { it.id }.toSet()
                val seen = prefs.getStringSet(KEY_SEEN, emptySet()).orEmpty()
                val dismissed = prefs.getStringSet(KEY_DISMISSED, emptySet()).orEmpty() intersect ids
                if (notify && prefs.getBoolean(KEY_PRIMED, false)) {
                    items.filter { it.id !in seen && it.id !in dismissed }.forEach { show(app, it) }
                }
                prefs.edit()
                    .putString(KEY_JSON, json)
                    .putLong(KEY_AT, System.currentTimeMillis())
                    .putStringSet(KEY_SEEN, ids)
                    .putStringSet(KEY_DISMISSED, dismissed)
                    .putBoolean(KEY_PRIMED, true)
                    .apply()
                if (onDone != null) main.post { onDone() }
            }
        }
    }

    fun image(context: Context, url: String, onReady: (Bitmap) -> Unit) {
        bitmaps.get(url)?.let { return onReady(it) }
        val app = context.applicationContext
        executor.execute {
            runCatching {
                val bytes = http(app).newCall(Request.Builder().url(url).build()).execute().use { response ->
                    val body = response.body
                    if (!response.isSuccessful || body == null || body.contentLength() > MAX_IMAGE_BYTES) return@execute
                    val source = body.source()
                    if (source.request(MAX_IMAGE_BYTES + 1)) return@execute
                    source.readByteArray()
                }
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                options.inSampleSize = (options.outWidth / MAX_IMAGE_WIDTH).coerceAtLeast(1)
                options.inJustDecodeBounds = false
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@execute
                bitmaps.put(url, bitmap)
                main.post { onReady(bitmap) }
            }
        }
    }

    private fun show(context: Context, item: NewsItem) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.channel_news), NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(context, CHANNEL)
        } else {
            Notification.Builder(context).setPriority(Notification.PRIORITY_LOW)
        }
        val open = PendingIntent.getActivity(
            context, 2,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            CHANNEL, item.id.hashCode(),
            builder.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(item.title)
                .setContentText(item.subtitle.ifEmpty { plainText(item.body) })
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_SECRET)
                .build()
        )
    }
}
