package com.webmini.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.TextView
import java.util.concurrent.atomic.AtomicReference

/** Sandboxed preview of a Mermaid diagram or an HTML snippet. */
class PreviewActivity : Activity() {

    private var previewWebView: WebView? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguage.wrap(base))
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppTheme)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_preview)

        findViewById<TextView>(R.id.preview_title).text =
            intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.preview_title_html)
        findViewById<Button>(R.id.preview_close).setOnClickListener { finish() }

        val html = pendingHtml.getAndSet(null) ?: intent.getStringExtra(EXTRA_HTML).orEmpty()

        val webView = findViewById<WebView>(R.id.preview_webview)
        previewWebView = webView
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            setSupportZoom(true)
            displayZoomControls = false
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    openInBrowser(url)
                    return true
                }
                return false
            }
        }
        webView.loadDataWithBaseURL(
            "https://localhost/",
            html,
            "text/html",
            "UTF-8",
            null,
        )
    }

    override fun onDestroy() {
        previewWebView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.removeAllViews()
            wv.destroy()
        }
        previewWebView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_HTML = "preview_html"
        const val EXTRA_TITLE = "preview_title"

        private val pendingHtml = AtomicReference<String?>(null)

        /** Launches preview without stuffing large HTML payloads into the Binder Intent transaction. */
        fun launch(context: Context, title: String, html: String) {
            pendingHtml.set(html)
            context.startActivity(
                Intent(context, PreviewActivity::class.java)
                    .putExtra(EXTRA_TITLE, title)
            )
        }
    }
}
