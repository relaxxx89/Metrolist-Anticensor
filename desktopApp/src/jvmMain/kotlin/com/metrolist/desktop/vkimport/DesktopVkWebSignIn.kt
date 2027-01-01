package com.metrolist.desktop.vkimport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.ui.components.WebViewAvailabilityLoading
import com.metrolist.desktop.ui.components.WebViewUnavailableContent
import com.metrolist.desktop.ui.components.rememberLinuxWebKitAvailable
import com.metrolist.desktop.web.DesktopBrowser
import com.metrolist.desktop.web.rememberDesktopBrowser
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.import_provider_vk
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.try_again
import com.metrolist.shared.generated.resources.vk_web_error_browser
import com.metrolist.shared.generated.resources.vk_web_slow_load
import com.metrolist.shared.utils.OsUtil
import com.metrolist.shared.vkimport.VkCollection
import com.metrolist.shared.vkimport.VkWebPane
import com.metrolist.shared.vkimport.VkWebReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import java.net.URI

private const val VK_EVALUATE_TIMEOUT_MS = 10_000L
private const val VK_SLOW_LOAD_TIMEOUT_MS = 10_000L
private val VK_MUSIC_HOSTS = setOf("vk.com", "www.vk.com", "m.vk.com", "vk.ru", "www.vk.ru", "m.vk.ru")

@Composable
internal fun DesktopVkWebSignIn(
    onLoaded: (List<VkCollection>) -> Unit,
    onBack: () -> Unit,
) {
    val webKitAvailable = rememberLinuxWebKitAvailable(waylandHostSupported = true)
    when {
        webKitAvailable == null -> {
            WebViewAvailabilityLoading()
        }

        !webKitAvailable && !OsUtil.isWindows && !OsUtil.isMac -> {
            WebViewUnavailableContent(
                title = stringResource(Res.string.import_provider_vk),
                onDismissRequest = onBack,
            )
        }

        else -> {
            DesktopVkWebSignInContent(
                onLoaded = onLoaded,
                onBack = onBack,
            )
        }
    }
}

@Composable
private fun DesktopVkWebSignInContent(
    onLoaded: (List<VkCollection>) -> Unit,
    onBack: () -> Unit,
) {
    val signInUrl = VkWebReader.SIGN_IN_URL
    val browser =
        rememberDesktopBrowser(
            initialUrl = signInUrl,
            incognito = true,
            backgroundColor = MaterialTheme.colorScheme.surface,
            allowNavigation = VkWebReader::allowNavigation,
        )
    var lastRequestedUrl by remember(browser) { mutableStateOf(signInUrl) }
    val evaluate: suspend (String) -> String =
        remember(browser) {
            { script -> evaluateVkScript(browser, script) }
        }
    val openMusic: () -> Unit =
        remember(browser) {
            {
                lastRequestedUrl = VkWebReader.MUSIC_URL
                browser.loadUrl(VkWebReader.MUSIC_URL)
            }
        }
    val retry: () -> Unit =
        remember(browser) {
            { browser.loadUrl(lastRequestedUrl) }
        }
    val reloadSignIn: () -> Unit =
        remember(browser) {
            {
                lastRequestedUrl = signInUrl
                browser.loadUrl(signInUrl)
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
                DesktopVkBrowserLoadStatus(browser = browser, onRetry = retry)
                browser.Content(Modifier.fillMaxWidth().weight(1f))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DesktopVkBrowserLoadStatus(
    browser: DesktopBrowser,
    onRetry: () -> Unit,
) {
    var slowLoad by remember { mutableStateOf(false) }
    var retryAttempt by remember { mutableIntStateOf(0) }
    val failed = browser.loadFailed
    val pending = failed || browser.isLoading || browser.finishedUrl.isNullOrBlank()
    LaunchedEffect(pending, failed, retryAttempt) {
        slowLoad = false
        if (pending && !failed) {
            delay(VK_SLOW_LOAD_TIMEOUT_MS)
            slowLoad = true
        }
    }
    if (!pending) return
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (failed) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(Res.string.vk_web_error_browser),
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(onClick = {
                    slowLoad = false
                    retryAttempt++
                    onRetry()
                }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.try_again))
                }
            }
        } else if (slowLoad) {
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
                OutlinedButton(onClick = {
                    slowLoad = false
                    retryAttempt++
                    onRetry()
                }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.try_again))
                }
            }
            if (browser.isLoading) {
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

private suspend fun evaluateVkScript(
    browser: DesktopBrowser,
    script: String,
): String =
    withTimeoutOrNull(VK_EVALUATE_TIMEOUT_MS) {
        withContext(Dispatchers.Main) {
            // wry and WebKitGTK can keep reporting the last loaded URL after an SPA route change,
            // so allow the trusted VK host and let the script's own route guard reject other pages.
            if (browser.isLoading || browser.loadFailed || !isTrustedVkMusicHost(browser.currentUrl ?: browser.finishedUrl)) {
                ""
            } else {
                browser.evaluateJavaScript(script)
            }
        }
    }?.takeIf { it.isNotEmpty() } ?: ""

private fun isTrustedVkMusicHost(url: String?): Boolean {
    val uri = url?.let { runCatching { URI(it) }.getOrNull() } ?: return false
    if (uri.scheme?.equals("https", ignoreCase = true) != true || uri.userInfo != null) return false
    if (uri.port != -1 && uri.port != 443) return false
    val host = uri.host?.lowercase() ?: return false
    if (host !in VK_MUSIC_HOSTS) return false
    val path = uri.path?.lowercase().orEmpty()
    return !path.startsWith("/login") && !path.startsWith("/auth")
}
