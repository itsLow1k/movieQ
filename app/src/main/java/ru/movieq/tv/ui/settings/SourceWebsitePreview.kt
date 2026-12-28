package ru.movieq.tv.ui.settings

import ru.movieq.tv.ui.common.phonePortrait
import ru.movieq.tv.ui.common.phoneScroll
import androidx.compose.ui.layout.onSizeChanged
import android.annotation.SuppressLint
import androidx.core.net.toUri
import android.graphics.Bitmap
import android.os.Build
import android.view.KeyEvent
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONTokener
import ru.movieq.tv.data.network.ExternalNetwork
import ru.movieq.tv.data.source.hdrezka.HdRezkaBrowserSession
import ru.movieq.tv.data.source.hdrezka.HdRezkaCredentials
import ru.movieq.tv.data.source.hdrezka.HdRezkaCredentialsStore
import ru.movieq.tv.data.source.hdrezka.HdRezkaSite
import ru.movieq.tv.data.source.hdrezka.hdRezkaLoginPrefillScript
import ru.movieq.tv.ui.common.SourceConnectionSpinner
import ru.movieq.tv.ui.common.TvActionButton
import ru.movieq.tv.ui.common.TvScreenLabel
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.tvDialogPanel
import ru.movieq.tv.ui.web.WebCursorController

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun SourceWebsitePreview(address: String, addresses: List<String>, onDismiss: (HttpUrl?) -> Unit) {
    val context = LocalContext.current
    val credentialsStore = remember(context) { HdRezkaCredentialsStore(context) }
    val cursor = remember(context) { WebCursorController(context) }
    var credentials by remember { mutableStateOf<HdRezkaCredentials?>(null) }
    var browser by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(address) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val startOrigin = remember(address) { HdRezkaSite.origin(address) }
    var redirectedOrigin by remember(address) { mutableStateOf<HttpUrl?>(null) }
    var prefillOrigin by remember(address) { mutableStateOf<HttpUrl?>(null) }
    val pageOrigin = HdRezkaSite.pageOrigin(currentUrl)
    val knownOrigin = pageOrigin != null && (pageOrigin == startOrigin || pageOrigin.toString() in addresses)
    val mirror = pageOrigin?.takeIf { it != startOrigin && (knownOrigin || it == redirectedOrigin) }
    val close = remember { FocusRequester() }
    var panelVisible by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        HdRezkaBrowserSession.beginVisibleBrowser()
        onDispose { HdRezkaBrowserSession.endVisibleBrowser() }
    }
    LaunchedEffect(credentialsStore) {
        try {
            credentials = withContext(Dispatchers.IO) { credentialsStore.load() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            credentials = HdRezkaCredentials()
            error = "Не удалось прочитать сохранённые данные входа."
        }
    }
    val finish: (HttpUrl?) -> Unit = { landingPage ->
        HdRezkaBrowserSession.flush()
        onDismiss(landingPage)
    }
    Dialog(onDismissRequest = {
        if (!panelVisible) panelVisible = true
        else browser?.let { if (it.canGoBack()) it.goBack() else finish(null) } ?: finish(null)
    }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val phone = phonePortrait()
        var panelHeight by remember { mutableStateOf(0) }
        val density = androidx.compose.ui.platform.LocalDensity.current
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        Box(Modifier.fillMaxSize().background(TvScreenColors.background).testTag("source-website-preview")) {
            AndroidView(
                factory = { context ->
                    val page = try {
                        object : WebView(context) {
                            private var pendingConfirm: KeyEvent? = null

                            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                                if (!panelVisible && (event.keyCode == KeyEvent.KEYCODE_BACK ||
                                        event.keyCode == KeyEvent.KEYCODE_MENU)) {
                                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                                        if (!cursor.returnToPanelOnBack()) panelVisible = true
                                    }
                                    return true
                                }
                                val handled = cursor.handleKey(event)
                                if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) {
                                    // WebView can activate the focused element on key down.
                                    // Wait for release so a mode switch never activates the page.
                                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                                        pendingConfirm = if (handled) null else KeyEvent(event)
                                        return true
                                    }
                                    if (event.action == KeyEvent.ACTION_UP) {
                                        val down = pendingConfirm
                                        pendingConfirm = null
                                        if (!handled && down?.downTime == event.downTime && down.keyCode == event.keyCode) {
                                            super.dispatchKeyEvent(down)
                                        }
                                    }
                                }
                                return handled || super.dispatchKeyEvent(event)
                            }
                        }
                    } catch (_: RuntimeException) {
                        loading = false
                        error = "Не удалось открыть сайт. Проверьте системный WebView."
                        return@AndroidView FrameLayout(context)
                    }
                    page.apply {
                        setBackgroundColor(android.graphics.Color.WHITE)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.setSupportMultipleWindows(false)
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                                if (view === browser) {
                                    cursor.detach(view)
                                    cursor.setPanelFocusProvider(null)
                                    browser = null
                                    (view.parent as? FrameLayout)?.removeView(view)
                                    view.destroy()
                                    android.widget.Toast.makeText(context, "WebView закрылся. Откройте сайт снова.",
                                        android.widget.Toast.LENGTH_LONG).show()
                                    onDismiss(null)
                                }
                                return true
                            }

                            @Suppress("OVERRIDE_DEPRECATION") // API 23
                            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                                url.toUri().scheme !in listOf("https", "http")

                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                if (request.url.scheme !in listOf("https", "http")) return true
                                if (request.isForMainFrame) {
                                    val from = HdRezkaSite.pageOrigin(currentUrl)
                                    val to = HdRezkaSite.pageOrigin(request.url.toString())
                                    if (from != to) {
                                        val redirect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && request.isRedirect
                                        redirectedOrigin = to.takeIf {
                                            (redirect || !request.hasGesture()) &&
                                                from != null && (from == startOrigin || from == redirectedOrigin)
                                        }
                                    }
                                }
                                return false
                            }

                            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                prefillOrigin = null
                                currentUrl = url
                                loading = true
                                error = null
                            }

                            override fun onPageFinished(view: WebView, url: String) {
                                if (view.url != url) return
                                currentUrl = url
                                loading = false
                            }

                            override fun onPageCommitVisible(view: WebView, url: String) {
                                if (view.url != url) return
                                currentUrl = url
                                loading = false
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                                if (request.isForMainFrame) {
                                    loading = false
                                    error = "Не удалось открыть сайт (${failure.errorCode}): ${failure.description}"
                                }
                            }
                        }
                    }.let { view ->
                        FrameLayout(context).apply {
                            isFocusable = false
                            addView(view, FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
                            ))
                            cursor.setPanelFocusProvider(object : WebCursorController.PanelFocusProvider {
                                override fun focusControlPanel(): Boolean {
                                    panelVisible = true
                                    return true
                                }

                                override fun focusWebContent(): Boolean = view.requestFocus()

                                override fun focusSiblingPanelButton(forward: Boolean) = Unit
                            })
                            cursor.attach(this, view)
                        }.also { browser = view }
                    }
                },
                modifier = Modifier.fillMaxSize()
                    .padding(bottom = if (phone && panelVisible) with(density) { panelHeight.toDp() } else 0.dp)
                    .testTag("source-website-webview"),
                onRelease = { host ->
                    val view = host.getChildAt(0) as? WebView ?: return@AndroidView
                    cursor.detach(view)
                    cursor.setPanelFocusProvider(null)
                    browser = null
                    view.stopLoading()
                    host.removeView(view)
                    view.destroy()
                }
            )
            if (panelVisible) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .then(if (phone) Modifier.onSizeChanged { panelHeight = it.height } else Modifier.padding(24.dp))
                        .tvDialogPanel()
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                        .testTag("source-website-controls")
                        .onPreviewKeyEvent {
                            if (it.key == Key.DirectionUp) {
                                if (it.type == KeyEventType.KeyUp && browser?.requestFocus() == true) {
                                    panelVisible = false
                                }
                                true
                            } else false
                        },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(Modifier.fillMaxWidth().phoneScroll(), horizontalArrangement = Arrangement.spacedBy(if (phone) 8.dp else 16.dp)) {
                        TvActionButton("Готово — проверить вход", (if (phone) Modifier else Modifier.weight(1f)).height(52.dp)
                            .focusRequester(close).testTag("source-website-close")) {
                            val page = browser?.url?.toHttpUrlOrNull()
                            val target = page?.let { HdRezkaSite.pageOrigin(it.toString()) }
                            when {
                                loading -> error = "Дождитесь загрузки страницы после входа."
                                target == null || target != pageOrigin || (!knownOrigin && target != mirror) -> finish(null)
                                else -> finish(page)
                            }
                        }
                        TvActionButton("Заполнить и войти", (if (phone) Modifier else Modifier.weight(1f)).height(52.dp).testTag("hdrezka-website-prefill")) {
                            val view = browser
                            val origin = pageOrigin?.takeIf { knownOrigin || it == mirror }
                            when {
                                prefillOrigin != null -> Unit
                                origin == null || view == null || !HdRezkaSite.isSameOrigin(origin, view.url.orEmpty()) ->
                                    error = "Откройте страницу входа HDRezka для заполнения."
                                else -> {
                                    error = "Ожидаем форму входа HDRezka…"
                                    prefillOrigin = origin
                                }
                            }
                        }
                        TvActionButton("Обновить", (if (phone) Modifier else Modifier.weight(1f)).height(52.dp)) {
                            browser?.let {
                                error = null
                                it.reload()
                            }
                        }
                        TvActionButton("Назад", (if (phone) Modifier else Modifier.weight(1f)).height(52.dp).testTag("source-website-back")) {
                            browser?.let { if (it.canGoBack()) it.goBack() else finish(null) }
                        }
                    }
                    val destination = if (mirror != null && !knownOrigin) {
                        "Проверьте адрес перед отправкой пароля: ${mirror.toString().removeSuffix("/")}"
                    } else currentUrl
                    TvScreenLabel(destination, 14, Color(AppColors.TEXT_SECONDARY), maxLines = 1, align = TextAlign.Center)
                    TvScreenLabel(error ?: if (loading) "Загружаем сайт…" else "Войдите на сайте. Если появится капча — сначала пройдите её.",
                        14, Color(AppColors.TEXT_SECONDARY), maxLines = 2, align = TextAlign.Center)
                    if (!phone) TvScreenLabel("↑ — скрыть кнопки и перейти к сайту · Назад — вернуть кнопки", 15,
                        Color(AppColors.TEXT_SECONDARY), align = TextAlign.Center)
                }
            } else {
                TvScreenLabel("Нажмите Назад, чтобы вернуть кнопки  ·  Удерживайте OK, чтобы переключить курсор", 14, Color(AppColors.TEXT_SECONDARY),
                    Modifier.align(Alignment.BottomCenter).padding(12.dp)
                        .tvDialogPanel()
                        .padding(horizontal = 12.dp, vertical = 6.dp))
            }
            if (loading) Box(Modifier.align(Alignment.TopCenter).padding(top = 24.dp)) { SourceConnectionSpinner() }
        }

        LaunchedEffect(prefillOrigin, browser) {
            val origin = prefillOrigin ?: return@LaunchedEffect
            val view = browser ?: return@LaunchedEffect
            val saved = snapshotFlow { credentials }.filterNotNull().first()
            if (browser !== view) return@LaunchedEffect
            if (saved.login.isBlank() || saved.password.isEmpty()) {
                error = "Сначала сохраните логин и пароль в настройках авторизации HDRezka."
                prefillOrigin = null
                return@LaunchedEffect
            }
            var popupOpened = false
            repeat(20) {
                if (browser !== view || prefillOrigin != origin || !HdRezkaSite.isSameOrigin(origin, view.url.orEmpty())) return@LaunchedEffect
                val script = hdRezkaLoginPrefillScript(origin.toString(), saved, openLoginPopup = !popupOpened)
                val result = suspendCancellableCoroutine { continuation ->
                    view.evaluateJavascript(script) { encoded ->
                        if (continuation.isActive) {
                            continuation.resume(runCatching { JSONTokener(encoded).nextValue() as? String }.getOrNull())
                        }
                    }
                }
                if (browser !== view || prefillOrigin != origin || !HdRezkaSite.isSameOrigin(origin, view.url.orEmpty())) return@LaunchedEffect
                when (result) {
                    "opening" -> popupOpened = true
                    "waiting", "missing-form", null -> Unit
                    else -> {
                        error = when (result) {
                            "submitted" -> null
                            "filled" -> "Данные заполнены. Нажмите кнопку входа на сайте."
                            else -> "Форма отправляет данные на другой домен. Заполнение отменено."
                        }
                        prefillOrigin = null
                        return@LaunchedEffect
                    }
                }
                delay(150)
            }
            error = "Откройте форму входа на сайте. Если появилась капча, сначала пройдите её."
            prefillOrigin = null
        }
        LaunchedEffect(browser) {
            val view = browser ?: return@LaunchedEffect
            try {
                ExternalNetwork.awaitWebViewProxy()
                if (browser === view) view.loadUrl(address)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                loading = false
                error = "Не удалось подключиться. Проверьте настройки сети."
            }
        }
        LaunchedEffect(windowFocused, panelVisible) {
            if (windowFocused && panelVisible) {
                inputMode.requestInputMode(InputMode.Keyboard)
                withFrameNanos { }
                close.requestFocus()
            }
        }
    }
}
