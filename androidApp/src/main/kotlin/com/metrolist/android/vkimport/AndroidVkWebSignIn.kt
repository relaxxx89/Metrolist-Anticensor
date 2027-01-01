@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.android.vkimport

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Insets
import android.graphics.Rect
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.isVisible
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
import com.metrolist.shared.generated.resources.vk_web_debug_native_id
import com.metrolist.shared.generated.resources.vk_web_debug_native_title
import com.metrolist.shared.generated.resources.vk_web_debug_open_id
import com.metrolist.shared.generated.resources.vk_web_debug_status
import com.metrolist.shared.generated.resources.vk_web_error_browser
import com.metrolist.shared.generated.resources.vk_web_open_desktop
import com.metrolist.shared.generated.resources.vk_web_sign_in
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
private const val VK_ID_ENTRY_URL = "https://id.vk.com/"
private const val VK_MAX_DIAGNOSTIC_URL_CHARS = 4096
private const val VK_DEBUG_NONE = "-"
private const val VK_DEBUG_ERROR_COUNT_CAP = 9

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
    IdEntry(VK_ID_ENTRY_URL, false),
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
    Login("LOGIN"),
    Oauth("OAUTH"),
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
    val hardwareAccelerated: Boolean = false,
    val frameVisibility: Int = 0,
    val globalVisibleHeight: Int = 0,
    val subTransportErrors: Int = 0,
    val subHttpErrors: Int = 0,
    val jsErrors: Int = 0,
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

private class VkWebView(
    context: Context,
) : WebView(context) {
    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return super.onApplyWindowInsets(insets)
        return super.onApplyWindowInsets(stripHandledInsets(insets))
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun stripHandledInsets(insets: WindowInsets): WindowInsets {
        // WebView M139+ applies IME and M144+ system bars to its visual viewport itself.
        // Compose already applies those insets to this view, so zero them here to avoid ghost padding.
        val handledTypes =
            WindowInsets.Type.ime() or
                WindowInsets.Type.systemBars() or
                WindowInsets.Type.displayCutout()
        val builder = WindowInsets.Builder(insets)
        builder.setInsets(handledTypes, Insets.NONE)
        builder.setVisible(handledTypes, false)
        return builder.build()
    }
}

private class VkWebViewController(
    val view: WebView,
    private val state: VkWebSessionState,
    private val countConsoleErrors: Boolean = true,
    private val onRendererGoneCallback: (() -> Unit)? = null,
) {
    var rendererGone: Boolean = false
        private set
    private var disposed: Boolean = false

    init {
        view.configureVkWebView()
        view.webViewClient = VkWebViewClient(this)
        view.webChromeClient = VkWebChromeClient(this, countConsoleErrors)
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

    private fun nextDebugErrorCount(value: Int): Int = (value + 1).coerceAtMost(VK_DEBUG_ERROR_COUNT_CAP)

    fun onSubresourceTransportError() {
        if (!BuildConfig.DEBUG || !isActive()) return
        state.debugStatus =
            state.debugStatus.copy(
                subTransportErrors = nextDebugErrorCount(state.debugStatus.subTransportErrors),
            )
    }

    fun onSubresourceHttpError() {
        if (!BuildConfig.DEBUG || !isActive()) return
        state.debugStatus =
            state.debugStatus.copy(
                subHttpErrors = nextDebugErrorCount(state.debugStatus.subHttpErrors),
            )
    }

    fun onJsError() {
        if (!BuildConfig.DEBUG || !isActive()) return
        state.debugStatus =
            state.debugStatus.copy(
                jsErrors = nextDebugErrorCount(state.debugStatus.jsErrors),
            )
    }

    fun refreshDebugMetrics() {
        val visibility =
            (if (view.isAttachedToWindow) 1 else 0) or
                (if (view.isShown) 2 else 0) or
                (if (view.windowVisibility == View.VISIBLE) 4 else 0) or
                (if (view.isVisible) 8 else 0) or
                (if (view.hasWindowFocus()) 16 else 0)
        val globalVisibleHeight =
            if (BuildConfig.DEBUG) {
                val visibleRect = Rect()
                if (view.getGlobalVisibleRect(visibleRect)) visibleRect.height().coerceAtLeast(0) else 0
            } else {
                0
            }
        state.debugStatus =
            state.debugStatus.copy(
                viewportHeight = view.height.coerceAtLeast(0),
                scrollY = view.scrollY.coerceAtLeast(0),
                contentHeight = view.contentHeight.coerceAtLeast(0),
                hardwareAccelerated = view.isHardwareAccelerated,
                frameVisibility = visibility,
                globalVisibleHeight = globalVisibleHeight,
            )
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
        state.idAuth = category == VkDebugHost.Id
        state.debugStatus =
            state.debugStatus.copy(
                host = category ?: state.debugStatus.host,
                event = VkPageEvent.Started,
                subTransportErrors = 0,
                subHttpErrors = 0,
                jsErrors = 0,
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
                event =
                    if (state.debugStatus.event == VkPageEvent.Finished) {
                        VkPageEvent.Finished
                    } else {
                        VkPageEvent.Committed
                    },
            )
        refreshDebugMetrics()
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
        onRendererGoneCallback?.invoke()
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

private class VkWebChromeClient(
    private val controller: VkWebViewController,
    private val countConsoleErrors: Boolean,
) : WebChromeClient() {
    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
        if (countConsoleErrors && consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
            controller.onJsError()
        }
        return super.onConsoleMessage(consoleMessage)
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
        if (!request.isForMainFrame) {
            controller.onSubresourceTransportError()
            return
        }
        controller.onMainFrameError(request.url?.toString(), VkFailureKind.Transport)
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse,
    ) {
        if (!request.isForMainFrame) {
            controller.onSubresourceHttpError()
            return
        }
        if (errorResponse.statusCode < 400) return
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

private class VkNativeIdDialogSlot {
    var host: VkNativeIdDialogHost? = null
}

private class VkNativeIdDialogHost(
    context: Context,
    private val lifecycle: Lifecycle,
    private val backLabel: String,
    private val titleLabel: String,
    private val mobileSignInLabel: String,
    private val onClosed: () -> Unit,
) {
    private val dialog = Dialog(context)
    private val state = VkWebSessionState().apply { entry = VkEntry.IdEntry }
    private var controller: VkWebViewController? = null
    private var webView: WebView? = null
    private var layoutListener: View.OnLayoutChangeListener? = null
    private var lifecycleAdded = false
    private var started = false
    private var disposed = false

    private val lifecycleObserver =
        LifecycleEventObserver { _, event ->
            if (disposed) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_RESUME -> webView?.onResume()
                Lifecycle.Event.ON_PAUSE -> webView?.onPause()
                Lifecycle.Event.ON_DESTROY -> dispose()
                else -> Unit
            }
        }

    fun show(): Boolean {
        if (disposed) return false
        val window = dialog.window
        if (window == null) {
            dispose()
            return false
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if ((window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) == 0) {
            dispose()
            return false
        }
        val context = dialog.context
        val density = context.resources.displayMetrics.density

        fun dp(value: Int): Int = (value * density).toInt()

        val root =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
        val toolbar =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(2), dp(4), dp(2))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
        val backButton =
            Button(context).apply {
                text = backLabel
                minHeight = 0
                minimumHeight = 0
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setOnClickListener { dialog.dismiss() }
            }
        val titleView =
            TextView(context).apply {
                text = titleLabel
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(4), 0, dp(4), 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
        val mobileButton =
            Button(context).apply {
                text = mobileSignInLabel
                minHeight = 0
                minimumHeight = 0
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setOnClickListener {
                    if (disposed) return@setOnClickListener
                    state.entry = VkEntry.SignIn
                    if (started) controller?.loadEntry(VkEntry.SignIn)
                }
            }
        toolbar.addView(backButton)
        toolbar.addView(titleView)
        toolbar.addView(mobileButton)

        val view = WebView(context)
        view.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        webView = view
        val activeController =
            VkWebViewController(
                view = view,
                state = state,
                countConsoleErrors = false,
                onRendererGoneCallback = { dialog.dismiss() },
            )
        controller = activeController
        state.activeController = activeController
        root.addView(toolbar)
        root.addView(view)
        dialog.setContentView(root)
        dialog.setOnDismissListener { dispose() }
        lifecycle.addObserver(lifecycleObserver)
        lifecycleAdded = true
        val listener =
            View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (!disposed && !started) {
                    val activeView = webView
                    if (activeView != null && activeView.isAttachedToWindow && activeView.width > 0 && activeView.height > 0) {
                        started = true
                        layoutListener?.let(activeView::removeOnLayoutChangeListener)
                        layoutListener = null
                        controller?.start()
                    }
                }
            }
        layoutListener = listener
        view.addOnLayoutChangeListener(listener)
        return try {
            dialog.show()
            if (!dialog.isShowing) {
                dispose()
                false
            } else {
                true
            }
        } catch (_: RuntimeException) {
            dispose()
            false
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        started = false
        val view = webView
        webView = null
        val listener = layoutListener
        layoutListener = null
        if (view != null && listener != null) view.removeOnLayoutChangeListener(listener)
        if (lifecycleAdded) {
            lifecycle.removeObserver(lifecycleObserver)
            lifecycleAdded = false
        }
        state.activeController = null
        val activeController = controller
        controller = null
        dialog.setOnDismissListener(null)
        if (view != null) {
            (view.parent as? ViewGroup)?.removeView(view)
        }
        activeController?.dispose()
        if (dialog.isShowing) dialog.dismiss()
        onClosed()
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
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val nativeDialogSlot = remember { VkNativeIdDialogSlot() }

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
    val openIdEntry: () -> Unit = remember { { loadEntry(VkEntry.IdEntry) } }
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

    DisposableEffect(Unit) {
        onDispose {
            nativeDialogSlot.host?.dispose()
            nativeDialogSlot.host = null
        }
    }

    LaunchedEffect(state.loading, state.failed, state.rendererGone, state.loadAttempt) {
        state.slowLoad = false
        if (state.loading && !state.failed && !state.rendererGone) {
            delay(VK_SLOW_LOAD_TIMEOUT_MS)
            if (state.loading && !state.failed && !state.rendererGone) state.slowLoad = true
        }
    }

    VkWebPane(
        onLoaded = onLoaded,
        onBack = onBack,
        evaluate = evaluate,
        openMusic = openMusic,
        onReloadSignIn = reloadSignIn,
        browser = { modifier ->
            Column(modifier) {
                if (BuildConfig.DEBUG) {
                    val debug = state.debugStatus
                    val backLabel = stringResource(Res.string.back)
                    val nativeTitleLabel = stringResource(Res.string.vk_web_debug_native_title)
                    val mobileSignInLabel = stringResource(Res.string.vk_web_sign_in)
                    Text(
                        stringResource(
                            Res.string.vk_web_debug_status,
                            debug.viewportHeight,
                            debug.scrollY,
                            debug.contentHeight,
                            debug.globalVisibleHeight,
                            if (state.idAuth) 1 else 0,
                            if (debug.hardwareAccelerated) 1 else 0,
                            debug.frameVisibility,
                            debug.host?.code ?: VK_DEBUG_NONE,
                            debug.event?.code ?: VK_DEBUG_NONE,
                            debug.blocked?.code ?: VK_DEBUG_NONE,
                            debug.failure?.code ?: VK_DEBUG_NONE,
                            debug.subTransportErrors,
                            debug.subHttpErrors,
                            debug.jsErrors,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TextButton(
                            onClick = {
                                nativeDialogSlot.host?.dispose()
                                nativeDialogSlot.host = null
                                val host =
                                    VkNativeIdDialogHost(
                                        context = context,
                                        lifecycle = lifecycleOwner.lifecycle,
                                        backLabel = backLabel,
                                        titleLabel = nativeTitleLabel,
                                        mobileSignInLabel = mobileSignInLabel,
                                        onClosed = { nativeDialogSlot.host = null },
                                    )
                                nativeDialogSlot.host = host
                                if (!host.show() && nativeDialogSlot.host === host) {
                                    nativeDialogSlot.host = null
                                }
                            },
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(stringResource(Res.string.vk_web_debug_native_id))
                        }
                        TextButton(
                            onClick = openIdEntry,
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(stringResource(Res.string.vk_web_debug_open_id))
                        }
                    }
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
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = openDesktopVk,
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(Res.string.vk_web_open_desktop))
                    }
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    if (!state.rendererGone) {
                        key(state.generation) {
                            AndroidView(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .onGloballyPositioned {
                                            if (BuildConfig.DEBUG) state.activeController?.refreshDebugMetrics()
                                        },
                                factory = { viewContext ->
                                    val view = runCatching { VkWebView(viewContext) }.getOrNull()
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
                    if (!state.failed && !state.rendererGone) {
                        VkAndroidLoadStatus(
                            loading = state.loading,
                            slowLoad = state.slowLoad,
                            onRetry = retry,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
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
    modifier: Modifier = Modifier,
) {
    if (!loading && !slowLoad) return
    Surface(modifier = modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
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
