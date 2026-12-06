package com.scriptcompiler.bridge

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import kotlin.concurrent.thread

class AboutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        if (intent.getBooleanExtra(EXTRA_LICENCES, false)) return showLicences()

        findViewById<TextView>(R.id.version).text = BuildConfig.VERSION_NAME
        findViewById<View>(R.id.licences).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java).putExtra(EXTRA_LICENCES, true))
        }
        val ytDlp = findViewById<TextView>(R.id.ytdlp)
        val app = application as BridgeApp
        thread(name = "ytdlp-version") {
            val version = runCatching { app.ytDlpVersion() }.getOrNull() ?: return@thread
            runOnUiThread { if (!isDestroyed) ytDlp.text = version }
        }
    }

    private fun showLicences() {
        findViewById<TextView>(R.id.title).setText(R.string.licences)
        findViewById<View>(R.id.rows).visibility = View.GONE
        val text = findViewById<TextView>(R.id.licence_text)
        text.text = runCatching { assets.open("licenses.txt").bufferedReader().use { it.readText() } }.getOrDefault("")
        text.visibility = View.VISIBLE
    }

    private companion object {
        const val EXTRA_LICENCES = "licences"
    }
}
