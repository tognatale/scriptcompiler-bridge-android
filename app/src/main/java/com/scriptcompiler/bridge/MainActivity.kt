package com.scriptcompiler.bridge

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var sign: View
    private lateinit var mark: BridgeMarkView
    private lateinit var status: TextView
    private lateinit var detail: TextView
    private lateinit var toggle: Switch
    private lateinit var news: LinearLayout
    private lateinit var moreNews: LinearLayout
    private var shown: List<NewsItem>? = null
    private val listener: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        sign = findViewById(R.id.sign)
        mark = findViewById(R.id.mark)
        status = findViewById(R.id.status_text)
        detail = findViewById(R.id.status_detail)
        toggle = findViewById(R.id.toggle)
        news = findViewById(R.id.news)
        moreNews = findViewById(R.id.more_news)
        mark.laneColor = getColor(R.color.sign_on)
        findViewById<TextView>(R.id.title).text = SpannableString(getString(R.string.app_name)).apply {
            setSpan(ForegroundColorSpan(getColor(R.color.brand)), 0, BRAND_LETTERS, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        toggle.setOnClickListener {
            if (BridgeState.running) BridgeService.stop(this) else BridgeService.start(this)
        }
        findViewById<View>(R.id.about).setOnClickListener { startActivity(Intent(this, AboutActivity::class.java)) }
        findViewById<Button>(R.id.open_funscripted).setOnClickListener { open("https://funscripted.com") }
        findViewById<Button>(R.id.open_scriptcompiler).setOnClickListener { open("https://scriptcompiler.com") }

        if (savedInstanceState == null) {
            askNotificationsOrStart()
            Stats.open(this)
        }
    }

    override fun onStart() {
        super.onStart()
        BridgeState.addListener(listener)
        render()
    }

    override fun onResume() {
        super.onResume()
        renderNews()
        News.refresh(this, notify = false) { if (!isDestroyed) renderNews() }
    }

    override fun onStop() {
        BridgeState.removeListener(listener)
        mark.active = false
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
        val error = BridgeState.error.takeUnless { running }
        val ink = getColor(
            when {
                running -> R.color.sign_on_text
                error != null -> R.color.sign_error_text
                else -> R.color.text
            }
        )
        sign.setBackgroundResource(
            when {
                running -> R.drawable.sign_on
                error != null -> R.drawable.sign_error
                else -> R.drawable.sign_off
            }
        )
        status.setText(
            when {
                running -> R.string.status_on
                error != null -> R.string.status_blocked
                else -> R.string.status_off
            }
        )
        status.setTextColor(ink)
        detail.text = error ?: getString(if (running) R.string.detail_on else R.string.detail_off)
        detail.setTextColor(
            when {
                running -> getColor(R.color.sign_on_detail)
                error != null -> ink
                else -> getColor(R.color.text_secondary)
            }
        )
        toggle.isChecked = running
        toggle.isActivated = error != null
        mark.color = if (running || error != null) ink else getColor(R.color.text_muted)
        mark.active = running
    }

    private fun renderNews() {
        val items = News.cached(this)
        if (items == shown) return
        shown = items
        news.removeAllViews()
        moreNews.removeAllViews()
        items.forEachIndexed { index, item -> (if (index == 0) news else moreNews).addView(card(item)) }
    }

    private fun card(item: NewsItem): View {
        val card = layoutInflater.inflate(R.layout.item_news, news, false)
        card.clipToOutline = true
        val title = card.findViewById<TextView>(R.id.title)
        val image = card.findViewById<ImageView>(R.id.image)
        val close = card.findViewById<View>(R.id.close)
        title.text = item.title
        show(card.findViewById(R.id.subtitle), item.subtitle)
        show(card.findViewById(R.id.body), plainText(item.body))
        if (item.dismissible) {
            close.setOnClickListener { dismiss(item) }
            if (item.image == null) title.setPaddingRelative(0, 0, (36 * resources.displayMetrics.density).toInt(), 0)
        } else {
            close.visibility = View.GONE
        }
        item.image?.let { url ->
            image.contentDescription = item.imageAlt.ifEmpty { null }
            News.image(this, url) {
                if (!isDestroyed) {
                    image.setImageBitmap(it)
                    image.visibility = View.VISIBLE
                }
            }
        }
        val actions = card.findViewById<LinearLayout>(R.id.actions)
        item.actions.forEach { action ->
            val button = Button(this, null, 0, R.style.Widget_Bridge_Button)
            button.text = action.label
            if (action.style == "PRIMARY") button.setTextColor(getColor(R.color.background))
            button.setBackgroundResource(
                when (action.style) {
                    "PRIMARY" -> R.drawable.button_primary
                    "LINK" -> R.drawable.button_text
                    else -> R.drawable.button_secondary
                }
            )
            button.setOnClickListener { if (action.url == null) dismiss(item) else open(action.url) }
            actions.addView(
                button,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (52 * resources.displayMetrics.density).toInt())
                    .apply { topMargin = (10 * resources.displayMetrics.density).toInt() }
            )
        }
        return card
    }

    private fun show(view: TextView, text: String) {
        view.text = text
        view.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun dismiss(item: NewsItem) {
        News.dismiss(this, item.id)
        renderNews()
    }

    private fun open(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private companion object {
        const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"
        const val BRAND_LETTERS = 6
    }
}
