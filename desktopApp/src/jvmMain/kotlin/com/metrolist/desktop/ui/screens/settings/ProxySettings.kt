package com.metrolist.desktop.ui.screens.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.metrolist.shared.constants.DesktopProxyType
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.fix3_proxy_https_unsupported
import com.metrolist.shared.generated.resources.fix3_proxy_socks_no_auth
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_enable
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_enable_desc
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_host
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_invalid
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_password
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_port
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_restart
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_restart_desc
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_title
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_type
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_type_http
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_type_https
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_type_socks5
import com.metrolist.shared.generated.resources.uncensor_desktop_proxy_username
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.settings.StorageSettingRow
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val offeredProxyTypes = listOf(DesktopProxyType.HTTP, DesktopProxyType.SOCKS5)

private fun DesktopProxyType.label(): StringResource =
    when (this) {
        DesktopProxyType.HTTP -> Res.string.uncensor_desktop_proxy_type_http
        DesktopProxyType.HTTPS -> Res.string.uncensor_desktop_proxy_type_https
        DesktopProxyType.SOCKS5 -> Res.string.uncensor_desktop_proxy_type_socks5
    }

@Composable
internal fun DesktopProxySettings(busy: Boolean) {
    val settings = Settings.shared
    val enabled = settings.desktopProxyEnabled
    val passwordState = rememberTextFieldState(initialText = settings.desktopProxyPassword)
    LaunchedEffect(passwordState) {
        snapshotFlow { passwordState.text.toString() }.collect { password ->
            settings.desktopProxyPassword = password
        }
    }
    DesktopStorageSection(stringResource(Res.string.uncensor_desktop_proxy_title), listOf("proxy", "network", "http", "socks")) {
        StorageSettingRow(
            title = stringResource(Res.string.uncensor_desktop_proxy_enable),
            subtitle = stringResource(Res.string.uncensor_desktop_proxy_enable_desc),
            isFirst = true,
            isLast = !enabled,
            checked = enabled,
            enabled = !busy,
            onClick = { settings.desktopProxyEnabled = !enabled },
            trailingContent = { Switch(enabled, onCheckedChange = null, enabled = !busy) },
        )
        if (!enabled) return@DesktopStorageSection
        val type = settings.desktopProxyType
        val currentIndex = offeredProxyTypes.indexOf(type)
        val nextType =
            if (currentIndex < 0) {
                offeredProxyTypes.first()
            } else {
                offeredProxyTypes[(currentIndex + 1) % offeredProxyTypes.size]
            }
        StorageSettingRow(
            title = stringResource(Res.string.uncensor_desktop_proxy_type),
            subtitle = stringResource(type.label()),
            enabled = !busy,
            onClick = { settings.desktopProxyType = nextType },
        )
        if (type == DesktopProxyType.HTTPS) {
            StorageSettingRow(
                title = stringResource(Res.string.fix3_proxy_https_unsupported),
                enabled = false,
            )
        }
        val host = settings.desktopProxyHost
        val portText = settings.desktopProxyPort
        val portValid = portText.trim().toIntOrNull()?.let { it in 1..65535 } == true
        if (host.isBlank() || !portValid) {
            StorageSettingRow(
                title = stringResource(Res.string.uncensor_desktop_proxy_invalid),
                enabled = false,
            )
        }
        OutlinedTextField(
            value = host,
            onValueChange = { settings.desktopProxyHost = it },
            label = { Text(stringResource(Res.string.uncensor_desktop_proxy_host)) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        OutlinedTextField(
            value = portText,
            onValueChange = { value -> settings.desktopProxyPort = value.filter(Char::isDigit).take(5) },
            label = { Text(stringResource(Res.string.uncensor_desktop_proxy_port)) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (type == DesktopProxyType.SOCKS5) {
            StorageSettingRow(
                title = stringResource(Res.string.fix3_proxy_socks_no_auth),
                enabled = false,
            )
        } else {
            OutlinedTextField(
                value = settings.desktopProxyUsername,
                onValueChange = { settings.desktopProxyUsername = it },
                label = { Text(stringResource(Res.string.uncensor_desktop_proxy_username)) },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            OutlinedSecureTextField(
                state = passwordState,
                label = { Text(stringResource(Res.string.uncensor_desktop_proxy_password)) },
                enabled = !busy,
                textObfuscationMode = TextObfuscationMode.Hidden,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        StorageSettingRow(
            title = stringResource(Res.string.uncensor_desktop_proxy_restart),
            subtitle = stringResource(Res.string.uncensor_desktop_proxy_restart_desc),
            isLast = true,
        )
    }
}
