package kr.forgewar.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout

/** The resource table of the web site with this app's session. The site stays the only place that draws it. */
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
internal class TableView(private val host: Activity, private val login: () -> Unit) : FrameLayout(host) {
    private val web = WebView(host)
    private var loaded = ""
    private var failed = false
    private val trouble = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(Ui.dp(host, 24f), 0, Ui.dp(host, 24f), 0)
        val card = Ui.card(host)
        card.addView(Ui.text(host, "재화표를 불러오지 못했습니다", 18f).apply { gravity = Gravity.CENTER }, Ui.row())
        card.addView(Ui.button(host, "다시 시도") { open() }, Ui.row(top = Ui.dp(host, 12f)))
        addView(card, Ui.row())
        visibility = View.GONE
    }

    /** Runs on a WebView thread. Other sites never open in this view, so only our page can call it. */
    private inner class Bridge {
        private val app = host.applicationContext
        @JavascriptInterface fun token(): String = runCatching { GuildSession.ensure(app) }.getOrDefault("")
        @JavascriptInterface fun expired(token: String) = GuildSession.expire(app, token)
        @JavascriptInterface fun key(): String = Resources.key(app)
        @JavascriptInterface fun name(): String = Resources.name(app)
        @JavascriptInterface fun saveName(name: String) = Resources.saveName(app, name)
        @JavascriptInterface fun login() { host.runOnUiThread { this@TableView.login() } }
    }

    init {
        setBackgroundColor(Ui.TEAL)
        web.setBackgroundColor(Ui.TEAL)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            textZoom = 100
        }
        web.addJavascriptInterface(Bridge(), "ForgeApp")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.toString().startsWith(GuildSession.base(host) + "/")) return false
                if (request.url.scheme == "https") runCatching { host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(request.url.toString()))) }
                return true
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail()
            }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: android.webkit.WebResourceResponse) {
                if (request.isForMainFrame) fail()
            }
        }
        val full = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(web, full)
        addView(trouble, full)
    }

    private fun fail() {
        failed = true
        trouble.visibility = View.VISIBLE
        web.visibility = View.INVISIBLE
    }

    private fun open() {
        failed = false
        trouble.visibility = View.GONE
        web.visibility = View.VISIBLE
        loaded = GuildSession.base(host)
        web.loadUrl("$loaded/resources")
    }

    /** Refreshes the rows, or opens the page when the server changed or the last try failed. */
    fun reload() {
        if (failed || loaded != GuildSession.base(host)) open()
        else web.evaluateJavascript("window.reloadTable&&reloadTable()", null)
    }

    fun onPause() = web.onPause()
    fun onResume() = web.onResume()
    fun destroy() {
        removeView(web)
        web.destroy()
    }
}
