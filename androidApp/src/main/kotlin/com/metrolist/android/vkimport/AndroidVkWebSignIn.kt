package com.metrolist.android.vkimport

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.back
import com.metrolist.shared.generated.resources.import_provider_vk
import com.metrolist.shared.generated.resources.login_webview_unavailable
import com.metrolist.shared.ui.navigation.NavigationBackHandler
import com.metrolist.shared.utils.BlockScreenshots
import com.metrolist.shared.vkimport.VkCollection
import com.metrolist.shared.vkimport.VkWebPane
import com.metrolist.shared.vkimport.VkWebReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import kotlin.coroutines.resume

private const val VK_EVALUATE_TIMEOUT_MS = 10_000L

// VK serves its desktop music markup to desktop user agents, which the shared row reader expects.
private const val VK_DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

@Composable
internal fun AndroidVkWebSignIn(
    onLoaded: (List<VkCollection>) -> Unit,
    onBack: () -> Unit,
) {
    BlockScreenshots()
    var webView by remember { mutableStateOf<WebView?>(null) }
    var webViewUnavailable by remember { mutableStateOf(false) }
    if (webViewUnavailable) {
        VkWebUnavailableContent(onBack = onBack)
        return
    }
    val evaluate: suspend (String) -> String =
        remember {
            { script ->
                val view = webView
                if (view == null) "" else evaluateVkScript(view, script)
            }
        }
    val openMusic: () -> Unit = remember { { webView?.loadUrl(VkWebReader.MUSIC_URL) } }

    VkWebPane(
        onLoaded = onLoaded,
        onBack = onBack,
        evaluate = evaluate,
        openMusic = openMusic,
        browser = { modifier ->
            AndroidView(
                modifier = modifier,
                factory = { viewContext ->
                    val view = runCatching { createVkWebView(viewContext) }.getOrNull()
                    if (view == null) {
                        webViewUnavailable = true
                        View(viewContext)
                    } else {
                        webView = view
                        view
                    }
                },
                onRelease = { view ->
                    if (view is WebView) {
                        view.disposeVkWebView()
                        if (webView === view) webView = null
                    }
                },
            )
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

@SuppressLint("SetJavaScriptEnabled")
private fun createVkWebView(context: Context): WebView {
    val view = WebView(context)
    try {
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = VK_DESKTOP_USER_AGENT
        }
        view.webViewClient =
            object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    if (!request.isForMainFrame) return false
                    return !VkWebReader.allowNavigation(request.url.toString())
                }

                override fun onPageStarted(
                    view: WebView,
                    url: String?,
                    favicon: Bitmap?,
                ) {
                    if (url != null && !VkWebReader.allowNavigation(url)) {
                        view.stopLoading()
                    }
                }
            }
        view.webChromeClient = WebChromeClient()
        view.loadUrl(VkWebReader.MUSIC_URL)
    } catch (error: Throwable) {
        view.disposeVkWebView()
        throw error
    }
    return view
}

private suspend fun evaluateVkScript(
    webView: WebView,
    script: String,
): String =
    withTimeoutOrNull(VK_EVALUATE_TIMEOUT_MS) {
        withContext(Dispatchers.Main) {
            if (!VkWebReader.isMusicPage(webView.url.orEmpty())) return@withContext ""
            suspendCancellableCoroutine { continuation ->
                webView.evaluateJavascript(script) { raw ->
                    if (continuation.isActive) continuation.resume(raw ?: "null")
                }
            }
        }
    } ?: ""

private fun WebView.disposeVkWebView() {
    stopLoading()
    removeAllViews()
    destroy()
}
