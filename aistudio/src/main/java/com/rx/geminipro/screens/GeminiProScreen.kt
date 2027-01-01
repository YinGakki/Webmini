package com.rx.geminipro.screens

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.rx.geminipro.R
import com.rx.geminipro.components.AdditionalMenu
import com.rx.geminipro.components.GeminiWebViewer
import com.rx.geminipro.components.MenuItemData
import com.rx.geminipro.viewmodels.ClipboardContentType
import com.rx.geminipro.viewmodels.GeminiSideEffect
import com.rx.geminipro.viewmodels.GeminiUiEvent
import com.rx.geminipro.viewmodels.GeminiViewModel
import kotlinx.coroutines.delay

@Composable
fun GeminiProScreen(
    modifier: Modifier = Modifier,
    viewModel: GeminiViewModel = hiltViewModel(),
    onWebViewAttached: (WebView) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val clipboardManager = remember(context) {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }

    var webView by remember { mutableStateOf<WebView?>(null) }
    var showAdditionalMenu by remember { mutableStateOf(false) }
    var showDiagram by remember { mutableStateOf(false) }
    var showHtmlPreview by remember { mutableStateOf(false) }
    var clipboardText by remember { mutableStateOf("") }
    var pendingSaveText by remember { mutableStateOf<String?>(null) }
    var isHighlightingMenu by remember { mutableStateOf(false) }
    var tempCameraUri by remember { mutableStateOf<Uri?>(null) }
    var pendingWebPermission by remember { mutableStateOf<PermissionRequest?>(null) }

    val spoofHeaders = remember { mapOf("X-Requested-With" to "") }

    fun readCurrentClipboard(): String? = try {
        val clip = clipboardManager.primaryClip
        if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(context)?.toString()
        } else {
            null
        }
    } catch (_: Exception) {
        null
    }

    val isKeyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(isKeyboardVisible) {
        viewModel.onEvent(GeminiUiEvent.KeyboardVisibilityChanged(isKeyboardVisible))
    }

    // --- On-demand runtime permissions for WebView camera/mic requests ---
    val webPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val req = pendingWebPermission
        pendingWebPermission = null
        if (req != null) {
            val allGranted = results.values.all { it }
            if (allGranted) {
                runCatching { req.grant(req.resources) }
            } else {
                runCatching { req.deny() }
            }
        }
    }

    // --- File Picker Setup ---
    val filePathCallbackState = remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (filePathCallbackState.value == null) return@rememberLauncherForActivityResult

        val uris: Array<Uri> = if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            if (data?.data != null) {
                arrayOf(data.data!!)
            } else if (data?.clipData != null) {
                val clip = data.clipData!!
                List(clip.itemCount) { clip.getItemAt(it).uri }.toTypedArray()
            } else if (tempCameraUri != null) {
                arrayOf(tempCameraUri!!)
            } else {
                emptyArray()
            }
        } else {
            emptyArray()
        }

        filePathCallbackState.value?.onReceiveValue(uris)
        filePathCallbackState.value = null
        tempCameraUri = null
    }

    // --- Document Launcher for "Save to File" ---
    val documentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val textToSave = pendingSaveText
        pendingSaveText = null
        if (uri != null && textToSave != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(textToSave.toByteArray())
                }
                Toast.makeText(context, context.getString(R.string.ai_text_saved), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    context.getString(R.string.ai_save_failed, e.message ?: ""),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    // --- Side Effect Handler ---
    LaunchedEffect(Unit) {
        viewModel.sideEffectFlow.collect { effect ->
            when (effect) {
                is GeminiSideEffect.CloseActivity -> (context as? Activity)?.finish()
                is GeminiSideEffect.LaunchIntent -> runCatching { context.startActivity(effect.intent) }
                is GeminiSideEffect.ShowToast -> Toast.makeText(context, effect.message, Toast.LENGTH_SHORT).show()
                is GeminiSideEffect.LaunchSaveToFile -> {
                    val text = readCurrentClipboard()
                    if (text.isNullOrEmpty()) {
                        Toast.makeText(context, context.getString(R.string.ai_clipboard_empty), Toast.LENGTH_SHORT).show()
                    } else {
                        pendingSaveText = text
                        documentLauncher.launch("aistudio-note.txt")
                    }
                }
                is GeminiSideEffect.WebViewGoBack -> webView?.goBack()
                is GeminiSideEffect.WebViewReload -> webView?.reload()
                is GeminiSideEffect.WebViewGoForward -> webView?.goForward()
                is GeminiSideEffect.LoadUrl -> webView?.loadUrl(effect.url, spoofHeaders)
            }
        }
    }

    // --- Clipboard Monitor (cleaned up on dispose) ---
    DisposableEffect(clipboardManager) {
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            val text = readCurrentClipboard()
            if (!text.isNullOrEmpty()) {
                clipboardText = text
                viewModel.onClipboardTextChanged(text)
            }
        }
        clipboardManager.addPrimaryClipChangedListener(listener)
        onDispose {
            clipboardManager.removePrimaryClipChangedListener(listener)
        }
    }

    // --- Back Handler Logic ---
    BackHandler(enabled = uiState.canWebViewGoBack) {
        viewModel.onEvent(GeminiUiEvent.BackButtonPressed)
    }

    // --- Menu Highlight Animation Trigger ---
    LaunchedEffect(uiState.isMenuLeft) {
        isHighlightingMenu = true
        delay(2000)
        isHighlightingMenu = false
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        GeminiWebViewer(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding(),
            filePathCallbackState = filePathCallbackState,
            filePickerLauncher = filePickerLauncher,
            isVideoSelectionMode = uiState.isVideoSelectionMode,
            isAudioSelectionMode = uiState.isAudioSelectionMode,
            onWebViewCreated = { createdWebView ->
                webView = createdWebView
                onWebViewAttached(createdWebView)
            },
            onProgressChanged = { progress ->
                viewModel.onEvent(GeminiUiEvent.LoadingProgressChanged(progress))
            },
            onPageFinished = { wv, _ ->
                viewModel.onEvent(
                    GeminiUiEvent.WebViewNavigated(
                        canGoBack = wv.canGoBack(),
                        url = wv.url,
                    ),
                )
                viewModel.onEvent(GeminiUiEvent.ApplicationReady)
            },
            onCameraTmpFileCreated = { tempCameraUri = it },
            onWebPermissionRequest = { request ->
                val needed = mutableListOf<String>()
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in request.resources) {
                    needed += Manifest.permission.CAMERA
                }
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in request.resources) {
                    needed += Manifest.permission.RECORD_AUDIO
                }
                val missing = needed.filter {
                    ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing.isEmpty()) {
                    runCatching { request.grant(request.resources) }
                } else {
                    pendingWebPermission?.let { runCatching { it.deny() } }
                    pendingWebPermission = request
                    webPermissionLauncher.launch(missing.toTypedArray())
                }
            },
        )

        BrowserProgressBar(progress = uiState.loadingProgress)

        ReloadIndicator(isLoading = uiState.isReloading)

        VideoModeIndicator(
            isVideoVisible = uiState.isVideoSelectionMode,
            isAudioVisible = uiState.isAudioSelectionMode,
        )

        PreviewButtons(
            clipboardContentType = uiState.clipboardContentType,
            onShowDiagram = { showDiagram = true },
            onShowHtml = { showHtmlPreview = true },
        )

        if (!uiState.isKeyboardVisible) {
            MenuHandles(
                isMenuLeft = uiState.isMenuLeft,
                isHighlighting = isHighlightingMenu,
                onReload = { viewModel.onEvent(GeminiUiEvent.ReloadPageClicked) },
                onOpenMenu = { showAdditionalMenu = true },
            )
        }

        if (showAdditionalMenu) {
            AdditionalMenu(
                onClose = { showAdditionalMenu = false },
                items = rememberMenuItems(viewModel::onEvent, uiState.isMenuLeft),
            )
        }

        DiagramScreen(
            isDiagramVisible = showDiagram,
            clipboardText = clipboardText,
            onBack = { showDiagram = false },
            onClose = { showDiagram = false },
        )

        HtmlPreviewScreen(
            isHtmlPreviewVisible = showHtmlPreview,
            clipboardText = clipboardText,
            onBack = { showHtmlPreview = false },
            onClose = { showHtmlPreview = false },
        )
    }
}

@Composable
fun BoxScope.BrowserProgressBar(progress: Int) {
    val isVisible = progress in 1..99

    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(4.dp)
            .align(Alignment.TopCenter),
    ) {
        LinearProgressIndicator(
            progress = { progress / 100f },
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primary,
            trackColor = Color.Transparent,
        )
    }
}

@Composable
private fun BoxScope.VideoModeIndicator(
    isVideoVisible: Boolean,
    isAudioVisible: Boolean,
) {
    val isVisible = isVideoVisible || isAudioVisible
    val textRes = if (isAudioVisible) R.string.tap_and_hold_audio else R.string.tap_and_hold_video
    val bgColor = if (isAudioVisible) Color(0xFF4CAF50) else Color(0xFF2196F3)

    AnimatedVisibility(
        visible = isVisible,
        enter = slideInVertically() + fadeIn(),
        exit = slideOutVertically() + fadeOut(),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .statusBarsPadding(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(70.dp)
                .background(bgColor.copy(alpha = 0.85f))
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(textRes),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun BoxScope.PreviewButtons(
    clipboardContentType: ClipboardContentType,
    onShowDiagram: () -> Unit,
    onShowHtml: () -> Unit,
) {
    val isVisible = clipboardContentType != ClipboardContentType.NONE
    val buttonText = when (clipboardContentType) {
        ClipboardContentType.DIAGRAM -> stringResource(R.string.show_diagram)
        ClipboardContentType.HTML -> stringResource(R.string.preview_html)
        else -> ""
    }
    val onClick = when (clipboardContentType) {
        ClipboardContentType.DIAGRAM -> onShowDiagram
        ClipboardContentType.HTML -> onShowHtml
        else -> ({})
    }

    AnimatedVisibility(
        visible = isVisible,
        enter = slideInVertically(initialOffsetY = { it }),
        exit = slideOutVertically(targetOffsetY = { it }),
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .navigationBarsPadding(),
    ) {
        DialogButton(text = buttonText, onClick = onClick)
    }
}

@Composable
private fun BoxScope.MenuHandles(
    isMenuLeft: Boolean,
    isHighlighting: Boolean,
    onReload: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    Box(
        modifier = Modifier
            .statusBarsPadding()
            .padding(top = 8.dp)
            .align(Alignment.TopCenter)
            .width(80.dp)
            .height(48.dp)
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, dragAmount ->
                    if (dragAmount > 24f) {
                        onReload()
                        change.consume()
                    }
                }
            },
    )

    val animatedColor by animateColorAsState(
        targetValue = if (isHighlighting) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        },
        animationSpec = tween(durationMillis = 500),
        label = "menuHighlightColor",
    )
    val alignment = if (isMenuLeft) Alignment.CenterStart else Alignment.CenterEnd
    val shape = if (isMenuLeft) {
        RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
    } else {
        RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)
    }

    Box(
        modifier = Modifier
            .align(alignment)
            .width(26.dp)
            .height(56.dp)
            .clip(shape)
            .background(animatedColor)
            .clickable { onOpenMenu() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(
                id = if (isMenuLeft) R.drawable.outline_arrow_menu_open_24 else R.drawable.outline_arrow_menu_close_24,
            ),
            contentDescription = stringResource(R.string.menu_side),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun rememberMenuItems(onEvent: (GeminiUiEvent) -> Unit, isMenuLeft: Boolean): List<MenuItemData> {
    val backToGemini = stringResource(R.string.ai_back_to_gemini)
    val openSettings = stringResource(R.string.ai_menu_settings)
    val openDocs = stringResource(R.string.menu_open_docs)
    val caffeine = stringResource(R.string.menu_caffeine)
    val googleFlow = stringResource(R.string.menu_google_flow)
    val saveToFile = stringResource(R.string.menu_save_to_file)
    val downloadVideo = stringResource(R.string.menu_download_video)
    val downloadAudio = stringResource(R.string.menu_download_audio)
    val sharePage = stringResource(R.string.ai_menu_share_page)
    val copyLink = stringResource(R.string.ai_menu_copy_link)
    val reloadPage = stringResource(R.string.menu_reload_page)
    val goForward = stringResource(R.string.menu_go_forward)
    val menuSide = stringResource(R.string.menu_side)

    return remember(isMenuLeft) {
        listOf(
            MenuItemData(R.drawable.google_gemini_icon, backToGemini) { onEvent(GeminiUiEvent.BackToGeminiClicked) },
            MenuItemData(R.drawable.baseline_open_in_browser_24, openSettings) { onEvent(GeminiUiEvent.OpenSettingsClicked) },
            MenuItemData(R.drawable.google_docs, openDocs) { onEvent(GeminiUiEvent.OpenDocsClicked) },
            MenuItemData(R.drawable.coffee_cup, caffeine) { onEvent(GeminiUiEvent.KeepScreenOnToggled) },
            MenuItemData(R.drawable.google_flow_icon, googleFlow) { onEvent(GeminiUiEvent.OpenFlowClicked) },
            MenuItemData(R.drawable.note_text, saveToFile) { onEvent(GeminiUiEvent.SaveToFileClicked) },
            MenuItemData(R.drawable.baseline_save_alt_24, downloadVideo) { onEvent(GeminiUiEvent.ToggleVideoSelectionMode) },
            MenuItemData(R.drawable.baseline_save_alt_24, downloadAudio) { onEvent(GeminiUiEvent.ToggleAudioSelectionMode) },
            MenuItemData(R.drawable.baseline_share_24, sharePage) { onEvent(GeminiUiEvent.SharePageClicked) },
            MenuItemData(R.drawable.baseline_link_24, copyLink) { onEvent(GeminiUiEvent.CopyLinkClicked) },
            MenuItemData(R.drawable.baseline_replay_circle_filled_24, reloadPage) { onEvent(GeminiUiEvent.ReloadPageClicked) },
            MenuItemData(R.drawable.baseline_arrow_circle_right_24, goForward) { onEvent(GeminiUiEvent.GoForwardClicked) },
            MenuItemData(
                painterResId = if (isMenuLeft) R.drawable.outline_arrow_menu_close_24 else R.drawable.outline_arrow_menu_open_24,
                name = menuSide,
            ) { onEvent(GeminiUiEvent.MenuPositionChanged(!isMenuLeft)) },
        )
    }
}

@Composable
private fun DialogButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier.padding(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) {
        Text(text)
    }
}

@Composable
private fun BoxScope.ReloadIndicator(isLoading: Boolean) {
    AnimatedVisibility(
        visible = isLoading,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding(),
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Surface(
            modifier = Modifier.padding(top = 16.dp),
            shape = CircleShape,
            shadowElevation = 8.dp,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.padding(8.dp),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
