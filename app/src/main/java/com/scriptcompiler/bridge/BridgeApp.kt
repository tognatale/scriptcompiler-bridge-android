package com.scriptcompiler.bridge

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.scriptcompiler.bridge.relay.RESOLVE_TIMEOUT_MS
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal const val PYTHON_STACK_BYTES = 8L * 1024 * 1024

internal fun ytDlpModule(): PyObject = Python.getInstance().getModule("bridge_ytdlp")

class BridgeApp : Application() {
    private val ytDlpReady = CountDownLatch(1)

    @Volatile
    private var ytDlpError: Exception? = null

    val prefs: SharedPreferences by lazy { getSharedPreferences("bridge", MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        Thread(null, {
            try {
                val update = File(filesDir, UPDATE_FILE)
                File(filesDir, "$UPDATE_FILE.new").renameTo(update)
                Python.start(AndroidPlatform(this))
                ytDlpModule().callAttr("load", update.path)
            } catch (e: Exception) {
                Log.e(TAG, "yt-dlp init failed", e)
                ytDlpError = e
            }
            ytDlpReady.countDown()
        }, "ytdlp-init", PYTHON_STACK_BYTES).start()
    }

    fun awaitYtDlp(timeoutMs: Long = RESOLVE_TIMEOUT_MS) {
        if (!ytDlpReady.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IOException("yt-dlp is still starting")
        ytDlpError?.let { throw IOException("yt-dlp failed to start", it) }
    }

    fun ytDlpVersion(): String {
        awaitYtDlp(INIT_WAIT_MS)
        return ytDlpModule().callAttr("version").toString()
    }

    fun updateYtDlpIfDue() {
        if (System.currentTimeMillis() - prefs.getLong(KEY_LAST_UPDATE, 0) < UPDATE_EVERY_MS) return
        thread(name = "ytdlp-update") {
            runCatching {
                val tmp = File(filesDir, "$UPDATE_FILE.tmp")
                val client = OkHttpClient.Builder().followSslRedirects(false).build()
                client.newCall(Request.Builder().url(UPDATE_URL).build()).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val source = response.body!!.source()
                    if (source.request(MAX_UPDATE_BYTES + 1)) throw IOException("yt-dlp update too large")
                    tmp.outputStream().use { source.inputStream().copyTo(it) }
                }
                if (!tmp.renameTo(File(filesDir, "$UPDATE_FILE.new"))) throw IOException("rename failed")
                prefs.edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
            }.onFailure { Log.w(TAG, "yt-dlp update failed", it) }
        }
    }

    private companion object {
        const val TAG = "Bridge"
        const val KEY_LAST_UPDATE = "ytdlp_last_update"
        const val UPDATE_EVERY_MS = 24 * 60 * 60 * 1000L
        const val INIT_WAIT_MS = 10 * 60 * 1000L
        const val UPDATE_FILE = "yt-dlp"
        const val UPDATE_URL = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp"
        const val MAX_UPDATE_BYTES = 20L * 1024 * 1024
    }
}
