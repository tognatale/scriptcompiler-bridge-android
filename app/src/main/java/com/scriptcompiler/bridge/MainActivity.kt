package com.scriptcompiler.bridge

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var dot: View
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private val listener: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        dot = findViewById(R.id.status_dot)
        status = findViewById(R.id.status_text)
        toggle = findViewById(R.id.toggle)
        toggle.setOnClickListener {
            if (BridgeState.running) BridgeService.stop(this) else BridgeService.start(this)
        }
        findViewById<Button>(R.id.open_funscripted).setOnClickListener { open("https://funscripted.com") }
        findViewById<Button>(R.id.open_scriptcompiler).setOnClickListener { open("https://scriptcompiler.com") }

        if (savedInstanceState == null) askNotificationsOrStart()
        showYtDlpVersion()
    }

    override fun onStart() {
        super.onStart()
        BridgeState.addListener(listener)
        render()
    }

    override fun onStop() {
        BridgeState.removeListener(listener)
        super.onStop()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        BridgeService.start(this)
    }

    private fun askNotificationsOrStart() {
        val prefs = (application as BridgeApp).prefs
        if (Build.VERSION.SDK_INT >= 33 &&
            !prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false) &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean(KEY_ASKED_NOTIFICATIONS, true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        } else {
            BridgeService.start(this)
        }
    }

    private fun render() {
        val running = BridgeState.running
        val error = BridgeState.error
        dot.visibility = if (running) View.VISIBLE else View.GONE
        status.text = when {
            running -> getString(R.string.status_on)
            error != null -> error
            else -> getString(R.string.status_off)
        }
        status.setTextColor(getColor(if (!running && error != null) R.color.error else R.color.text))
        toggle.setText(if (running) R.string.turn_off else R.string.turn_on)
        toggle.setBackgroundResource(if (running) R.drawable.button_secondary else R.drawable.button_primary)
    }

    private fun showYtDlpVersion() {
        val footer = findViewById<TextView>(R.id.footer)
        val app = application as BridgeApp
        thread(name = "ytdlp-version") {
            val version = runCatching { app.ytDlpVersion() }.getOrNull() ?: return@thread
            runOnUiThread { if (!isDestroyed) footer.text = getString(R.string.ytdlp_version, version) }
        }
    }

    private fun open(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private companion object {
        const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"
    }
}
