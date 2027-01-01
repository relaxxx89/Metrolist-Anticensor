@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.android.vkimport

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.metrolist.android.BuildConfig
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.back
import com.metrolist.shared.generated.resources.import_provider_vk
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.login_webview_unavailable
import com.metrolist.shared.generated.resources.try_again
import com.metrolist.shared.generated.resources.vk_web_blocked_navigation
import com.metrolist.shared.generated.resources.vk_web_debug_status
import com.metrolist.shared.generated.resources.vk_web_error_browser
import com.metrolist.shared.generated.resources.vk_web_open_desktop
import com.metrolist.shared.generated.resources.vk_web_reset_view
import com.metrolist.shared.generated.resources.vk_web_slow_load
import com.metrolist.shared.ui.navigation.NavigationBackHandler
import com.metrolist.shared.utils.BlockScreenshots
import com.metrolist.shared.vkimport.VkCollection
import com.metrolist.shared.vkimport.VkWebPane
import com.metrolist.shared.vkimport.VkWebReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import java.net.URI
import kotlin.coroutines.resume

private const val VK_EVALUATE_TIMEOUT_MS = 10_000L
private const val VK_SLOW_LOAD_TIMEOUT_MS = 10_000L
private const val VK_DESKTOP_LANDING_URL = "https://vk.com/"
private const val VK_MAX_DIAGNOSTIC_URL_CHARS = 4096
private const val VK_DEBUG_NONE = "-"

// VK serves its desktop music markup to desktop user agents, which the shared row reader expects.
private const val VK_DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

private enum class VkEntry(
    val url: String,
    val desktop: Boolean,
) {
    SignIn(VkWebReader.SIGN_IN_URL, false),
    Music(VkWebReader.MUSIC_URL, true),
    Desktop(VK_DESKTOP_LANDING_URL, true),
}

private enum class VkBlockReason(
    val code: String,
) {
    Scheme("S"),
    Host("H"),
    InvalidUrl("U"),
}

private enum class VkDebugHost(
    val code: String,
) {
    VkCom("VC"),
    VkRu("VR"),
    Www("WWW"),
    Mobile("M"),
    Id("ID"),
    Login("LG"),
    Oauth("OA"),
}

private enum class VkPageEvent(
    val code: String,
) {
    Started("S"),
    Committed("C"),
    Finished("F"),
}

private sealed interface VkFailureKind {
    val code: String

    data class Http(
        val status: Int,
    ) : VkFailureKind {
        override val code: String = if (status in 100..599) "H$status" else "H?"
    }

    data object Transport : VkFailureKind {
        override val code: String = "T"
    }

    data object Renderer : VkFailureKind {
        override val code: String = "R"
    }
}

private data class VkDebugStatus(
    val host: VkDebugHost? = null,
    val event: VkPageEvent? = null,
    val blocked: VkBlockReason? = null,
    val failure: VkFailureKind? = null,
    val viewportHeight: Int = 0,
    val scrollY: Int = 0,
    val contentHeight: Int = 0,
)

private class VkWebSessionState {
    var entry by mutableStateOf(VkEntry.SignIn)
    var loading by mutableStateOf(true)
    var slowLoad by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var rendererGone by mutableStateOf(false)
    var blockedReason by mutableStateOf<VkBlockReason?>(null)
    var debugStatus by mutableStateOf(VkDebugStatus())
    var idAuth by mutableStateOf(false)
    var viewportPulse by mutableStateOf(false)
    var generation by mutableIntStateOf(0)
    var loadAttempt by mutableIntStateOf(0)
    var nativeUserAgent: String? = null
    var navigationGeneration: Long = 0L
    var awaitingNewPage: Boolean = false
    var activeController: VkWebViewController? = null
}

private fun vkBlockReason(raw: String?): VkBlockReason {
    if (raw.isNullOrBlank() || raw.length > VK_MAX_DIAGNOSTIC_URL_CHARS) return VkBlockReason.InvalidUrl
    val uri = runCatching { URI(raw) }.getOrNull() ?: return VkBlockReason.InvalidUrl
    val scheme = uri.scheme?.lowercase() ?: return VkBlockReason.InvalidUrl
    if (scheme != "https") return VkBlockReason.Scheme
    if (uri.rawUserInfo != null || (uri.port != -1 && uri.port != 443)) return VkBlockReason.InvalidUrl
    if (uri.host.isNullOrBlank()) return VkBlockReason.InvalidUrl
    return VkBlockReason.Host
}

private fun vkHostCategory(url: String?): VkDebugHost? {
    if (url == null || url.length > VK_MAX_DIAGNOSTIC_URL_CHARS) return null
    val host = runCatching { URI(url) }.getOrNull()?.host?.lowercase() ?: return null
    return when (host) {
        "vk.com" -> VkDebugHost.VkCom
        "vk.ru" -> VkDebugHost.VkRu
        "www.vk.com", "www.vk.ru" -> VkDebugHost.Www
        "m.vk.com", "m.vk.ru" -> VkDebugHost.Mobile
        "id.vk.com", "id.vk.ru" -> VkDebugHost.Id
        "login.vk.com", "login.vk.ru" -> VkDebugHost.Login
        "oauth.vk.com", "oauth.vk.ru" -> VkDebugHost.Oauth
        else -> null
    }
}

private class VkWebViewController(
    val view: WebView,
    private val state: VkWebSessionState,
) {
    var rendererGone: Boolean = false
        private set
    private var disposed: Boolean = false
    private var authScrollResetDone: Boolean = false
    private var authImeCloseChecked: Boolean = false

    init {
        view.configureVkWebView()
        view.webViewClient = VkWebViewClient(this)
        view.webChromeClient = WebChromeClient()
    }

    fun start() {
        state.nativeUserAgent = view.settings.userAgentString ?: WebSettings.getDefaultUserAgent(view.context)
        applyPresentation(state.entry.desktop)
        state.awaitingNewPage = false
        view.loadUrl(state.entry.url)
    }

    fun loadEntry(entry: VkEntry) {
        state.awaitingNewPage = true
        view.stopLoading()
        applyPresentation(entry.desktop)
        view.loadUrl(entry.url)
    }

    fun applyPresentation(desktop: Boolean) {
        view.settings.useWideViewPort = desktop
        view.settings.loadWithOverviewMode = desktop
        view.settings.userAgentString =
            if (desktop) {
                VK_DESKTOP_USER_AGENT
            } else {
                state.nativeUserAgent ?: WebSettings.getDefaultUserAgent(view.context)
            }
    }

    fun isActive(): Boolean = !rendererGone && !disposed && state.activeController === this

    private fun isStaleUrl(url: String?): Boolean = url != null && view.url != null && url != view.url

    private fun recordBlocked(url: String?) {
        val reason = vkBlockReason(url)
        state.blockedReason = reason
        state.debugStatus = state.debugStatus.copy(blocked = reason)
    }

    fun refreshDebugMetrics() {
        state.debugStatus =
            state.debugStatus.copy(
                viewportHeight = view.height.coerceAtLeast(0),
                scrollY = view.scrollY.coerceAtLeast(0),
                contentHeight = view.contentHeight.coerceAtLeast(0),
            )
    }

    private fun maybeResetAuthScroll() {
        if (!isActive() || !state.idAuth || authScrollResetDone) return
        if (view.scrollY != 0) {
            view.scrollTo(0, 0)
            authScrollResetDone = true
        }
        refreshDebugMetrics()
    }

    fun recheckAuthScrollAfterImeClose() {
        if (!isActive() || !state.idAuth || authImeCloseChecked) return
        authImeCloseChecked = true
        view.requestLayout()
        maybeResetAuthScroll()
    }

    fun resetAuthViewport() {
        if (!isActive()) return
        authScrollResetDone = true
        view.scrollTo(0, 0)
        view.requestLayout()
        view.invalidate()
        refreshDebugMetrics()
        view.post {
            if (!isActive()) return@post
            view.scrollTo(0, 0)
            view.requestLayout()
            refreshDebugMetrics()
        }
    }

    fun onPageStarted(url: String?) {
        if (!isActive()) return
        if (url == null || !VkWebReader.allowNavigation(url)) {
            view.stopLoading()
            recordBlocked(url)
            state.awaitingNewPage = false
            state.loading = false
            state.slowLoad = false
            return
        }
        state.awaitingNewPage = false
        state.navigationGeneration++
        state.loading = true
        state.slowLoad = false
        state.failed = false
        state.blockedReason = null
        val category = vkHostCategory(url)
        val wasIdAuth = state.idAuth
        state.idAuth = category == VkDebugHost.Id
        if (state.idAuth && !wasIdAuth) {
            authScrollResetDone = false
            authImeCloseChecked = false
        }
        state.debugStatus =
            state.debugStatus.copy(
                host = category ?: state.debugStatus.host,
                event = VkPageEvent.Started,
            )
        refreshDebugMetrics()
    }

    fun onPageCommitVisible(url: String?) {
        if (!isActive() || state.awaitingNewPage || isStaleUrl(url)) return
        val category = vkHostCategory(url ?: view.url)
        if (category != null) state.idAuth = category == VkDebugHost.Id
        state.debugStatus =
            state.debugStatus.copy(
                host = category ?: state.debugStatus.host,
                event = VkPageEvent.Committed,
            )
        refreshDebugMetrics()
        if (state.idAuth) {
            view.post {
                if (!isActive()) return@post
                maybeResetAuthScroll()
            }
        }
    }

    fun onPageFinished(url: String?) {
        if (!isActive() || state.awaitingNewPage || isStaleUrl(url)) return
        val category = vkHostCategory(url ?: view.url)
        if (category != null) state.idAuth = category == VkDebugHost.Id
        state.debugStatus =
            state.debugStatus.copy(
                host = category ?: state.debugStatus.host,
                event = VkPageEvent.Finished,
            )
        state.loading = false
        state.slowLoad = false
        refreshDebugMetrics()
        if (state.idAuth) {
            view.post {
                if (!isActive()) return@post
                maybeResetAuthScroll()
            }
        }
    }

    fun onBlockedNavigation(url: String?) {
        if (!isActive()) return
        recordBlocked(url)
    }

    fun onMainFrameError(
        url: String?,
        failure: VkFailureKind,
    ) {
        if (!isActive() || state.awaitingNewPage || isStaleUrl(url)) return
        state.debugStatus = state.debugStatus.copy(failure = failure)
        if (failure is VkFailureKind.Http && failure.status < 500) return
        state.navigationGeneration++
        state.loading = false
        state.slowLoad = false
        state.failed = true
    }

    fun onRendererGone() {
        if (!isActive()) return
        rendererGone = true
        state.debugStatus = state.debugStatus.copy(failure = VkFailureKind.Renderer)
        state.navigationGeneration++
        state.loading = false
        state.slowLoad = false
        state.failed = true
        state.awaitingNewPage = false
        state.rendererGone = true
        state.activeController = null
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        if (!rendererGone) {
            view.stopLoading()
            view.removeAllViews()
        }
        view.destroy()
    }
}

private class VkWebViewClient(
    private val controller: VkWebViewController,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        if (!request.isForMainFrame) return false
        if (!controller.isActive()) return true
        val url = request.url?.toString()
        if (url != null && VkWebReader.allowNavigation(url)) return false
        controller.onBlockedNavigation(url)
        return true
    }

    override fun onPageStarted(
        view: WebView,
        url: String?,
        favicon: Bitmap?,
    ) {
        controller.onPageStarted(url)
    }

    override fun onPageCommitVisible(
        view: WebView,
        url: String?,
    ) {
        controller.onPageCommitVisible(url)
    }

    override fun onPageFinished(
        view: WebView,
        url: String?,
    ) {
        controller.onPageFinished(url)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        if (!request.isForMainFrame) return
        controller.onMainFrameError(request.url?.toString(), VkFailureKind.Transport)
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse,
    ) {
        if (!request.isForMainFrame || errorResponse.statusCode < 400) return
        controller.onMainFrameError(request.url?.toString(), VkFailureKind.Http(errorResponse.statusCode))
    }

    override fun onRenderProcessGone(
        view: WebView,
        detail: RenderProcessGoneDetail,
    ): Boolean {
        controller.onRendererGone()
        return true
    }
}

@Composable
internal fun AndroidVkWebSignIn(
    onLoaded: (List<VkCollection>) -> Unit,
    onBack: () -> Unit,
) {
    BlockScreenshots()
    val state = remember { VkWebSessionState() }
    val controllers = remember { mutableMapOf<WebView, VkWebViewController>() }
    var webViewUnavailable by remember { mutableStateOf(false) }
    var imeWasVisible by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0

    if (webViewUnavailable) {
        VkWebUnavailableContent(onBack = onBack)
        return
    }

    fun loadEntry(entry: VkEntry) {
        state.entry = entry
        state.failed = false
        state.slowLoad = false
        state.loading = true
        state.blockedReason = null
        state.debugStatus = VkDebugStatus()
        state.idAuth = false
        state.loadAttempt++
        state.navigationGeneration++
        val controller = state.activeController
        if (state.rendererGone || controller == null || controller.rendererGone) {
            state.rendererGone = false
            state.awaitingNewPage = false
            state.activeController = null
            state.generation++
        } else {
            controller.loadEntry(entry)
        }
    }

    val evaluate: suspend (String) -> String =
        remember {
            { script ->
                val controller = state.activeController
                val view = controller?.view
                if (controller == null || view == null || !controller.isActive() || state.loading || state.failed) {
                    ""
                } else {
                    val generation = state.navigationGeneration
                    evaluateVkScript(
                        webView = view,
                        script = script,
                        isCurrent = {
                            controller.isActive() &&
                                state.activeController === controller &&
                                !state.loading &&
                                !state.failed &&
                                state.navigationGeneration == generation &&
                                VkWebReader.isMusicPage(view.url.orEmpty())
                        },
                    )
                }
            }
        }
    val openMusic: () -> Unit = remember { { loadEntry(VkEntry.Music) } }
    val reloadSignIn: () -> Unit = remember { { loadEntry(VkEntry.SignIn) } }
    val openDesktopVk: () -> Unit = remember { { loadEntry(VkEntry.Desktop) } }
    val retry: () -> Unit = remember { { loadEntry(state.entry) } }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                val controller = state.activeController
                if (controller != null && controller.isActive()) {
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> controller.view.onResume()
                        Lifecycle.Event.ON_PAUSE -> controller.view.onPause()
                        else -> Unit
                    }
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.loading, state.failed, state.rendererGone, state.loadAttempt) {
        state.slowLoad = false
        if (state.loading && !state.failed && !state.rendererGone) {
            delay(VK_SLOW_LOAD_TIMEOUT_MS)
            if (state.loading && !state.failed && !state.rendererGone) state.slowLoad = true
        }
    }

    LaunchedEffect(imeVisible, state.idAuth) {
        withFrameNanos { }
        val controller = state.activeController
        controller?.refreshDebugMetrics()
        if (!imeVisible && state.idAuth && imeWasVisible) {
            controller?.recheckAuthScrollAfterImeClose()
        }
        imeWasVisible = imeVisible
    }

    LaunchedEffect(state.viewportPulse) {
        if (state.viewportPulse) {
            withFrameNanos { }
            state.viewportPulse = false
            withFrameNanos { }
            state.activeController?.resetAuthViewport()
        }
    }

    VkWebPane(
        onLoaded = onLoaded,
        onBack = onBack,
        evaluate = evaluate,
        openMusic = openMusic,
        onReloadSignIn = reloadSignIn,
        hideBottomControls = state.idAuth,
        browser = { modifier ->
            Column(modifier) {
                if (BuildConfig.DEBUG) {
                    val debug = state.debugStatus
                    Text(
                        stringResource(
                            Res.string.vk_web_debug_status,
                            debug.viewportHeight,
                            debug.scrollY,
                            debug.contentHeight,
                            if (state.idAuth) 1 else 0,
                            debug.host?.code ?: VK_DEBUG_NONE,
                            debug.event?.code ?: VK_DEBUG_NONE,
                            debug.blocked?.code ?: VK_DEBUG_NONE,
                            debug.failure?.code ?: VK_DEBUG_NONE,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (state.blockedReason != null) {
                        Text(
                            stringResource(Res.string.vk_web_blocked_navigation),
                            modifier = Modifier.weight(1f).padding(start = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    if (state.idAuth) {
                        TextButton(
                            onClick = { state.viewportPulse = true },
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(stringResource(Res.string.vk_web_reset_view))
                        }
                    }
                    TextButton(
                        onClick = openDesktopVk,
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(Res.string.vk_web_open_desktop))
                    }
                }
                if (!state.failed && !state.rendererGone) {
                    VkAndroidLoadStatus(
                        loading = state.loading && !state.idAuth,
                        slowLoad = state.slowLoad,
                        onRetry = retry,
                    )
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    if (!state.rendererGone) {
                        key(state.generation) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize().padding(bottom = if (state.viewportPulse) 1.dp else 0.dp),
                                factory = { viewContext ->
                                    val view = runCatching { WebView(viewContext) }.getOrNull()
                                    if (view == null) {
                                        webViewUnavailable = true
                                        View(viewContext)
                                    } else {
                                        try {
                                            val controller = VkWebViewController(view, state)
                                            controllers[view] = controller
                                            state.activeController = controller
                                            controller.start()
                                            view
                                        } catch (error: Throwable) {
                                            controllers.remove(view)
                                            if (state.activeController?.view === view) state.activeController = null
                                            view.destroy()
                                            webViewUnavailable = true
                                            View(viewContext)
                                        }
                                    }
                                },
                                onRelease = { view ->
                                    if (view is WebView) {
                                        val controller = controllers.remove(view)
                                        controller?.dispose()
                                        if (state.activeController === controller) state.activeController = null
                                    }
                                },
                            )
                        }
                    }
                    if (state.failed) {
                        VkWebLoadError(onRetry = retry)
                    }
                }
            }
        },
    )
}

@Composable
private fun VkWebUnavailableContent(onBack: () -> Unit) {
    NavigationBackHandler(enabled = true, onBack = onBack)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(Res.string.import_provider_vk),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = stringResource(Res.string.login_webview_unavailable),
                modifier = Modifier.padding(top = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            Button(
                onClick = onBack,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Text(stringResource(Res.string.back))
            }
        }
    }
}

@Composable
private fun VkAndroidLoadStatus(
    loading: Boolean,
    slowLoad: Boolean,
    onRetry: () -> Unit,
) {
    if (!loading && !slowLoad) return
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (slowLoad) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(Res.string.vk_web_slow_load),
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = onRetry, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.try_again))
                }
            }
            if (loading) {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
        } else {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            Text(
                stringResource(Res.string.loading),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VkWebLoadError(onRetry: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(Res.string.vk_web_error_browser),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            Button(
                onClick = onRetry,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Text(stringResource(Res.string.try_again))
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun WebView.configureVkWebView() {
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        allowFileAccess = false
        allowContentAccess = false
        setSupportZoom(true)
        builtInZoomControls = true
        displayZoomControls = false
        setSupportMultipleWindows(false)
        cacheMode = WebSettings.LOAD_DEFAULT
    }
}

private suspend fun evaluateVkScript(
    webView: WebView,
    script: String,
    isCurrent: () -> Boolean,
): String =
    withTimeoutOrNull(VK_EVALUATE_TIMEOUT_MS) {
        withContext(Dispatchers.Main) {
            if (!isCurrent()) return@withContext ""
            suspendCancellableCoroutine { continuation ->
                try {
                    webView.evaluateJavascript(script) { raw ->
                        if (continuation.isActive) {
                            val result =
                                if (isCurrent()) {
                                    raw ?: "null"
                                } else {
                                    ""
                                }
                            continuation.resume(result)
                        }
                    }
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resume("")
                }
            }
        }
    } ?: ""
