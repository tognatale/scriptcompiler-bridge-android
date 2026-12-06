package com.scriptcompiler.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.scriptcompiler.bridge.relay.RelayServer
import com.scriptcompiler.bridge.relay.Resolver
import java.io.IOException

class BridgeService : Service() {
    private var server: RelayServer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val newsCheck = object : Runnable {
        override fun run() {
            News.refresh(this@BridgeService, notify = true)
            handler.postDelayed(this, NEWS_EVERY_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            remember(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startInForeground()
        } catch (e: IllegalStateException) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (server == null) {
            val ytDlp = YtDlpResolver(this)
            val resolver = Resolver { pageUrl ->
                runCatching { ytDlp.resolve(pageUrl) }
                    .also { Stats.stream(this, pageUrl, it.isSuccess) }
                    .getOrThrow()
            }
            val relay = RelayServer(resolver, BuildConfig.VERSION_NAME)
            try {
                relay.start()
            } catch (e: IOException) {
                BridgeState.set(false, getString(R.string.error_port))
                stopSelf()
                return START_NOT_STICKY
            }
            server = relay
            BridgeState.set(true)
            remember(this, true)
            (application as BridgeApp).updateYtDlpIfDue()
            handler.post(newsCheck)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(newsCheck)
        server?.let {
            it.stop()
            server = null
            BridgeState.set(false)
        }
        super.onDestroy()
    }

    private fun startInForeground() {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, BridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = builder
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(null as Icon?, getString(R.string.turn_off), stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_ENABLED = "enabled"
        private const val CHANNEL_ID = "bridge"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.scriptcompiler.bridge.STOP"
        private const val NEWS_EVERY_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context) {
            val intent = Intent(context, BridgeService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop(context: Context) {
            remember(context, false)
            context.stopService(Intent(context, BridgeService::class.java))
        }

        private fun remember(context: Context, enabled: Boolean) {
            context.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
        }
    }
}
