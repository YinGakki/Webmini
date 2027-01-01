package com.rx.geminipro.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.rx.geminipro.AiDownloadProxy
import com.rx.geminipro.BuildConfig
import com.rx.geminipro.R
import com.rx.geminipro.utils.network.BlobDownloaderInterface
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.Locale

private const val TAG = "WebViewManager"

class WebViewManager(
    private val context: Context,
    private val activity: WeakReference<ComponentActivity>,
) {
    var onShowFileChooser: (ValueCallback<Array<Uri>>, Intent) -> Unit = { _, _ -> }
    var onShowToast: (message: String) -> Unit = {}
    var onStartActivity: (intent: Intent) -> Unit = {}
    var onPageFinished: (view: WebView, url: String) -> Unit = { _, _ -> }
    var onPermissionRequest: (request: PermissionRequest) -> Unit = { it.deny() }
    var onCameraTmpFileCreated: (Uri) -> Unit = {}
    var onProgressChanged: (Int) -> Unit = {}

    private var lastUrl: String? = null
    private var lastFailedUrl: String? = null
    private val errorUrl = "file:///android_asset/webview_error.html"
    private val spoofHeaders = mapOf("X-Requested-With" to "")

    fun retryTargetUrl(fallback: String): String = lastFailedUrl ?: fallback

    private fun isAllowedInAppHost(host: String?): Boolean {
        val h = host?.lowercase(Locale.ROOT) ?: return false
        return h == "google.com" || h.endsWith(".google.com") ||
            h == "gstatic.com" || h.endsWith(".gstatic.com") ||
            h == "googleusercontent.com" || h.endsWith(".googleusercontent.com") ||
            h == "labs.google" || h.endsWith(".labs.google") ||
            h == "accounts.youtube.com" ||
            h.startsWith("accounts.google.")
    }

    val webViewClient: WebViewClient = object : WebViewClient() {
        @SuppressLint("QueryPermissionsNeeded")
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            return when {
                url.startsWith("http://") || url.startsWith("https://") -> {
                    val host = request.url.host
                    if (request.isForMainFrame && !isAllowedInAppHost(host)) {
                        handleExternalAppUrl(url)
                    } else {
                        false
                    }
                }
                url.startsWith("intent://") -> handleIntentUrl(url, view)
                url.startsWith("tel:") || url.startsWith("mailto:") || url.startsWith("sms:") || url.startsWith("market:") ->
                    handleExternalAppUrl(url)
                url.startsWith("file:") || url.startsWith("content:") -> true
                else -> false
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            if (url != errorUrl) {
                lastFailedUrl = null
            }
            CookieManager.getInstance().flush()

            val preventRevokeScript = """
            window.URL.revokeObjectURL = function(url) {
                console.log("GeminiPro: Blocked revocation of " + url);
            };
        """.trimIndent()

            view.evaluateJavascript(preventRevokeScript, null)
            onPageFinished.invoke(view, url)
        }

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            super.onReceivedError(view, request, error)
            if (request?.isForMainFrame == true) {
                val failingUrl = request.url.toString()
                if (failingUrl == errorUrl) return
                Log.e(TAG, "WebView Error: ${error?.errorCode} - ${error?.description} for $failingUrl")
                lastFailedUrl = failingUrl
                view?.loadUrl(errorUrl)
            }
        }
    }

    val webChromeClient: WebChromeClient = object : WebChromeClient() {
        private var customView: View? = null
        private var customViewCallback: CustomViewCallback? = null
        private var originalOrientation: Int = 0
        private var fullscreenContainer: FrameLayout? = null
        private var onBackPressedCallback: OnBackPressedCallback? = null

        override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
            if (BuildConfig.DEBUG && consoleMessage != null) {
                Log.d(
                    "WebViewConsole",
                    "[${consoleMessage.messageLevel()}] ${consoleMessage.message()} -- From line ${consoleMessage.lineNumber()} of ${consoleMessage.sourceId()}",
                )
            }
            return true
        }

        override fun onShowFileChooser(
            webView: WebView,
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams,
        ): Boolean {
            var photoUri: Uri? = null
            var captureIntent: Intent? = null

            try {
                val photoFile = File.createTempFile("gemini_cam_", ".jpg", context.cacheDir)
                photoUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    photoFile,
                )
                photoUri?.let { onCameraTmpFileCreated(it) }
                captureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                captureIntent.putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
            } catch (e: Exception) {
                Log.e(TAG, "Unable to create camera temp file", e)
            }

            val galleryIntent = fileChooserParams.createIntent()
            val chooserIntent = Intent(Intent.ACTION_CHOOSER)
            chooserIntent.putExtra(Intent.EXTRA_INTENT, galleryIntent)
            chooserIntent.putExtra(Intent.EXTRA_TITLE, context.getString(R.string.ai_upload_file))
            captureIntent?.let {
                chooserIntent.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(it))
            }

            onShowFileChooser(filePathCallback, chooserIntent)
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            onPermissionRequest.invoke(request)
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            val currentActivity = activity.get() ?: run {
                callback?.onCustomViewHidden()
                return
            }

            if (customView != null) {
                callback?.onCustomViewHidden()
                return
            }

            customView = view
            customViewCallback = callback
            originalOrientation = currentActivity.requestedOrientation

            val decorView = currentActivity.window.decorView as ViewGroup
            fullscreenContainer = FrameLayout(currentActivity).apply {
                setBackgroundColor(Color.BLACK)
                addView(customView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }

            decorView.addView(fullscreenContainer, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setFullscreen(enabled = true, activity = currentActivity)

            onBackPressedCallback = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { onHideCustomView() }
            }
            currentActivity.onBackPressedDispatcher.addCallback(currentActivity, onBackPressedCallback!!)
        }

        override fun onHideCustomView() {
            val currentActivity = activity.get() ?: return
            if (customView == null) return

            setFullscreen(enabled = false, activity = currentActivity)
            (fullscreenContainer?.parent as? ViewGroup)?.removeView(fullscreenContainer)

            fullscreenContainer = null
            customView = null
            customViewCallback?.onCustomViewHidden()

            onBackPressedCallback?.remove()
            onBackPressedCallback = null
        }

        private fun setFullscreen(enabled: Boolean, activity: Activity) {
            val window = activity.window
            val container = fullscreenContainer ?: return
            WindowInsetsControllerCompat(window, container).let { controller ->
                if (enabled) {
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else {
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
            }
        }

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            val currentUrl = view?.url
            onProgressChanged(newProgress)
            if ((newProgress == 100) && (currentUrl != null) && (currentUrl != lastUrl)) {
                lastUrl = currentUrl
                onPageFinished.invoke(view, currentUrl)
            }
        }
    }

    fun getDownloadListener(webView: WebView): DownloadListener {
        return DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            Log.d(TAG, "Download listener triggered for: $url")
            when {
                url.startsWith("blob:") -> {
                    val quotedUrl = org.json.JSONObject.quote(url)
                    val quotedMime = org.json.JSONObject.quote(mimeType ?: "")
                    val jsScript = """
                        (async function() {
                            function log(msg) { console.log("GeminiPro: " + msg); }
                            const targetUrl = $quotedUrl;
                            const fallbackMime = $quotedMime;
                            try {
                                const response = await fetch(targetUrl);
                                const blob = await response.blob();
                                const reader = new FileReader();
                                reader.onloadend = function() {
                                    if (reader.result && window.AndroidBlob) {
                                        AndroidBlob.processBlobData(reader.result, blob.type || fallbackMime);
                                    }
                                };
                                reader.readAsDataURL(blob);
                            } catch (err) {
                                try {
                                    var xhr = new XMLHttpRequest();
                                    xhr.open('GET', targetUrl, true);
                                    xhr.responseType = 'blob';
                                    xhr.onload = function() {
                                        if (this.status === 200) {
                                            const blob = this.response;
                                            const reader = new FileReader();
                                            reader.onloadend = function() {
                                                if (reader.result && window.AndroidBlob) {
                                                    AndroidBlob.processBlobData(reader.result, blob.type || fallbackMime);
                                                }
                                            };
                                            reader.readAsDataURL(blob);
                                        }
                                    };
                                    xhr.send();
                                } catch (e2) {
                                    log("Fallback failed: " + e2.message);
                                }
                            }
                        })();
                    """.trimIndent()

                    webView.evaluateJavascript(jsScript, null)
                }

                url.startsWith("data:") -> {
                    val cleanUrl = url.substringAfter("base64,")
                    val extractedMime = url.substringAfter("data:").substringBefore(";")
                    BlobDownloaderInterface(context).processBlobData(cleanUrl, extractedMime)
                }

                else -> handleStandardDownload(url, userAgent, contentDisposition, mimeType, webView.url)
            }
        }
    }

    private fun handleIntentUrl(url: String, webView: WebView): Boolean {
        try {
            val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.component = null
            intent.selector = null

            val fallbackUrl = intent.getStringExtra("browser_fallback_url")
            if (intent.resolveActivity(context.packageManager) != null) {
                onStartActivity(intent)
            } else if (fallbackUrl != null && (fallbackUrl.startsWith("http://") || fallbackUrl.startsWith("https://"))) {
                webView.loadUrl(fallbackUrl, spoofHeaders)
            } else {
                onShowToast(context.getString(R.string.ai_cannot_handle_link))
            }
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing intent URL: $url", e)
            onShowToast(context.getString(R.string.ai_error_handling_link))
            return false
        }
    }

    private fun handleExternalAppUrl(url: String): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri())
            onStartActivity(intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start activity for URL: $url", e)
            onShowToast(context.getString(R.string.ai_cannot_open_link))
            true
        }
    }

    private fun handleStandardDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String,
        pageUrl: String?,
    ) {
        val proxyPort = AiDownloadProxy.port
        val cookies = CookieManager.getInstance().getCookie(url)
        val referer = pageUrl?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: "https://aistudio.google.com/"
        Thread({
            var connection: HttpURLConnection? = null
            try {
                val proxy = if (proxyPort > 0) {
                    Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort))
                } else {
                    Proxy.NO_PROXY
                }
                connection = (URL(url).openConnection(proxy) as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", userAgent)
                    if (!cookies.isNullOrEmpty()) setRequestProperty("Cookie", cookies)
                    setRequestProperty("Referer", referer)
                    setRequestProperty("Accept", "*/*")
                    setRequestProperty("Accept-Encoding", "identity")
                }
                val code = connection.responseCode
                if (code !in 200..399) {
                    postToast(context.getString(R.string.ai_download_failed_http, code))
                    return@Thread
                }
                val finalDisposition = connection.getHeaderField("Content-Disposition") ?: contentDisposition
                val fileName = URLUtil.guessFileName(url, finalDisposition, mimeType)
                val resolvedMime = connection.contentType
                    ?.substringBefore(';')?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: mimeType.ifEmpty { "application/octet-stream" }

                if (resolvedMime.startsWith("text/html", ignoreCase = true) &&
                    !fileName.endsWith(".html", ignoreCase = true) &&
                    !fileName.endsWith(".htm", ignoreCase = true)
                ) {
                    postToast(context.getString(R.string.ai_download_failed_webpage))
                    return@Thread
                }

                connection.inputStream.use { input ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val resolver = context.contentResolver
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                            put(MediaStore.MediaColumns.MIME_TYPE, resolvedMime)
                            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: throw IOException("Could not create MediaStore entry")
                        try {
                            resolver.openOutputStream(uri)?.use { output -> input.copyTo(output) }
                                ?: throw IOException("Could not open output stream")
                            values.clear()
                            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                            resolver.update(uri, values, null, null)
                        } catch (e: Exception) {
                            resolver.delete(uri, null, null)
                            throw e
                        }
                    } else {
                        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not create Downloads directory")
                        val file = File(dir, fileName)
                        FileOutputStream(file).use { output -> input.copyTo(output) }
                        MediaScannerConnection.scanFile(
                            context,
                            arrayOf(file.absolutePath),
                            arrayOf(resolvedMime),
                            null,
                        )
                    }
                }
                postToast(context.getString(R.string.ai_saved_to_downloads, fileName))
            } catch (e: Exception) {
                Log.e(TAG, "Download failed for URL: $url", e)
                postToast(context.getString(R.string.ai_download_failed, e.message ?: ""))
            } finally {
                connection?.disconnect()
            }
        }, "aistudio-download").start()
    }

    private fun postToast(message: String) {
        Handler(Looper.getMainLooper()).post { onShowToast(message) }
    }
}
