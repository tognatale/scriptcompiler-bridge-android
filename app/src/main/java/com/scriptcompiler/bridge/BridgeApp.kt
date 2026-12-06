package com.scriptcompiler.bridge

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import com.scriptcompiler.bridge.relay.RESOLVE_TIMEOUT_MS
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class BridgeApp : Application() {
    private val ytDlpReady = CountDownLatch(1)

    @Volatile
    private var ytDlpError: Exception? = null

    val prefs: SharedPreferences by lazy { getSharedPreferences("bridge", MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        thread(name = "ytdlp-init") {
            try {
                YoutubeDL.init(this)
            } catch (e: Exception) {
                Log.e(TAG, "yt-dlp init failed", e)
                ytDlpError = e
            }
            ytDlpReady.countDown()
        }
    }

    fun awaitYtDlp(timeoutMs: Long = RESOLVE_TIMEOUT_MS) {
        if (!ytDlpReady.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IOException("yt-dlp is still starting")
        ytDlpError?.let { throw IOException("yt-dlp failed to start", it) }
    }

    fun ytDlpVersion(): String {
        awaitYtDlp(INIT_WAIT_MS)
        return YoutubeDL.version(this)
            ?: YoutubeDL.execute(YoutubeDLRequest(emptyList<String>()).addOption("--version"), null, null).out.trim()
    }

    fun updateYtDlpIfDue() {
        if (System.currentTimeMillis() - prefs.getLong(KEY_LAST_UPDATE, 0) < UPDATE_EVERY_MS) return
        thread(name = "ytdlp-update") {
            runCatching {
                awaitYtDlp(INIT_WAIT_MS)
                YoutubeDL.updateYoutubeDL(this, YoutubeDL.UpdateChannel.STABLE)
                prefs.edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
            }.onFailure { Log.w(TAG, "yt-dlp update failed", it) }
        }
    }

    private companion object {
        const val TAG = "Bridge"
        const val KEY_LAST_UPDATE = "ytdlp_last_update"
        const val UPDATE_EVERY_MS = 24 * 60 * 60 * 1000L
        const val INIT_WAIT_MS = 10 * 60 * 1000L
    }
}
