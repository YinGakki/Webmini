package com.rx.geminipro

import android.content.Context
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.rx.geminipro.screens.GeminiProScreen
import com.rx.geminipro.ui.theme.GeminiProTheme
import com.rx.geminipro.viewmodels.GeminiViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AiLanguage.wrap(base))
    }

    private val geminiViewModel: GeminiViewModel by viewModels()
    private var activeWebView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            GeminiProTheme {
                GeminiProApp(
                    viewModel = geminiViewModel,
                    onWebViewAttached = { activeWebView = it },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activeWebView?.onResume()
    }

    override fun onPause() {
        super.onPause()
        activeWebView?.onPause()
        runCatching { CookieManager.getInstance().flush() }
    }

    override fun onDestroy() {
        activeWebView?.let { wv ->
            runCatching {
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.removeAllViews()
                wv.destroy()
            }
        }
        activeWebView = null
        super.onDestroy()
    }
}

@Composable
private fun GeminiProApp(
    viewModel: GeminiViewModel,
    onWebViewAttached: (WebView) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsState()

    val window = (LocalActivity.current)?.window
    LaunchedEffect(uiState.isKeepScreenOn) {
        if (window != null) {
            if (uiState.isKeepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    GeminiProScreen(onWebViewAttached = onWebViewAttached)
}
