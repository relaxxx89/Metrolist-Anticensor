package com.metrolist.desktop.utils

import com.metrolist.desktop.utils.WaylandScale.LibC
import com.metrolist.shared.network.desktopNetworkProxy
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal const val LINUX_WEBKIT_SONAME = "libwebkit2gtk-4.1.so.0"
internal const val LINUX_JAVASCRIPTCORE_SONAME = "libjavascriptcoregtk-4.1.so.0"

// WebKit constructors can start native threads; keep their code mapped for the process lifetime.
private val linuxWebKitLibraries = ConcurrentHashMap<String, NativeLibrary>()

internal fun configureLinuxWebKitRenderer(
    osName: String = System.getProperty("os.name"),
    setEnvironment: (String, String, Int) -> Int = { name, value, overwrite ->
        Native.load("c", LibC::class.java).setenv(name, value, overwrite)
    },
) {
    if (!osName.lowercase().contains("linux")) return
    check(setEnvironment("WEBKIT_DMABUF_RENDERER_FORCE_SHM", "1", 0) == 0) {
        "Failed to configure WebKitGTK shared-memory buffer transport"
    }
}

/** Local hosts and private ranges that bypass the built-in proxy, matching the shared desktop proxy policy. */
internal val linuxWebViewLocalProxyExceptions: List<String> =
    listOf(
        "localhost",
        "ip6-localhost",
        "ip6-loopback",
        ".localhost",
        ".local",
        "0.0.0.0/8",
        "10.0.0.0/8",
        "100.64.0.0/10",
        "127.0.0.0/8",
        "169.254.0.0/16",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "224.0.0.0/4",
        "::1",
        "fc00::/7",
        "fe80::/10",
        "ff00::/8",
    )

/**
 * VK sign-in and music hosts that connect directly so embedded VK pages do not depend on the built-in
 * proxy. Bare domains also match their subdomains, including m, id and login hosts.
 */
internal val linuxWebViewVkProxyExceptions: List<String> =
    listOf(
        "vk.com",
        "vk.ru",
    )

/** Whether the built-in proxy is disabled or exposes a usable proxy URI for network WebViews. */
internal fun isDesktopWebViewProxyUsable(): Boolean {
    val proxy =
        try {
            desktopNetworkProxy()
        } catch (_: IOException) {
            return false
        }
    return proxy == null || linuxWebViewProxyUri(proxy) != null
}

/**
 * Wry exposes no per-view proxy option, so WebKitGTK's default proxy resolver reads these process variables.
 * Run after settings load and before any WebView starts. libproxy keeps GLib from preferring GNOME's desktop
 * proxy settings; the values never contain credentials, and no_proxy keeps local and LAN hosts direct while
 * VK sign-in and music hosts bypass the proxy.
 */
internal fun configureLinuxWebViewProxyEnvironment(
    osName: String = System.getProperty("os.name"),
    desktopProxy: () -> Proxy? = { desktopNetworkProxy() },
    setEnvironment: (String, String, Int) -> Int = { name, value, overwrite ->
        Native.load("c", LibC::class.java).setenv(name, value, overwrite)
    },
): Boolean {
    if (!osName.lowercase().contains("linux")) return true
    val proxy =
        try {
            desktopProxy()
        } catch (_: IOException) {
            return false
        } ?: return true
    val proxyUri = linuxWebViewProxyUri(proxy) ?: return false
    return setEnvironment("GIO_USE_PROXY_RESOLVER", "libproxy", 1) == 0 &&
        setEnvironment("http_proxy", proxyUri, 1) == 0 &&
        setEnvironment("https_proxy", proxyUri, 1) == 0 &&
        setEnvironment(
            "no_proxy",
            (linuxWebViewLocalProxyExceptions + linuxWebViewVkProxyExceptions).joinToString(","),
            1,
        ) == 0
}

/** Proxy URI for WebKitGTK and its default GLib resolver; snapshots carry no credentials. */
internal fun linuxWebViewProxyUri(proxy: Proxy): String? {
    val address = proxy.address() as? InetSocketAddress ?: return null
    val host = address.hostString.takeIf(String::isNotBlank) ?: return null
    if (address.port !in 1..65535) return null
    val hostPart = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
    val scheme =
        when (proxy.type()) {
            Proxy.Type.HTTP -> "http"
            Proxy.Type.SOCKS -> "socks5"
            else -> return null
        }
    return "$scheme://$hostPart:${address.port}"
}

/** Lightweight check for capability advertisement; verifies files without dlopen-ing WebKitGTK. */
internal fun isLinuxWebKitInstalled(
    osName: String = System.getProperty("os.name"),
    librarySearchPaths: List<File> = linuxWebKitLibrarySearchPaths(),
    ldconfigOutput: () -> String? = { readLdconfigCache() },
): Boolean {
    if (!osName.lowercase().contains("linux")) return true
    if (!isDesktopWebViewProxyUsable()) return false
    if (WaylandScale.isNativeWaylandActive()) return false
    return isWebKitGtkLibraryPresent(librarySearchPaths, ldconfigOutput)
}

/** Probe before composing WebView; missing WebKitGTK 4.1 libraries fail class initialization. */
internal fun isLinuxWebKitAvailable(
    osName: String = System.getProperty("os.name"),
    librarySearchPaths: List<File> = linuxWebKitLibrarySearchPaths(),
    ldconfigOutput: () -> String? = { readLdconfigCache() },
    loadLibrary: (String) -> Unit = { linuxWebKitLibraries.computeIfAbsent(it, NativeLibrary::getInstance) },
): Boolean {
    if (!osName.lowercase().contains("linux")) return true
    if (!isDesktopWebViewProxyUsable()) return false
    // wry reparents WebKitGTK through X11 window handles, which are absent under native Wayland.
    if (WaylandScale.isNativeWaylandActive()) return false
    return isWebKitGtkLibraryAvailable(librarySearchPaths, ldconfigOutput, loadLibrary)
}

private fun isWebKitGtkLibraryPresent(
    librarySearchPaths: List<File>,
    ldconfigOutput: () -> String?,
): Boolean {
    val hasWebKit = librarySearchPaths.any { File(it, LINUX_WEBKIT_SONAME).isFile }
    val hasJavaScriptCore = librarySearchPaths.any { File(it, LINUX_JAVASCRIPTCORE_SONAME).isFile }
    if (hasWebKit && hasJavaScriptCore) return true
    val cache = ldconfigOutput() ?: return false
    return cache.contains(LINUX_WEBKIT_SONAME) && cache.contains(LINUX_JAVASCRIPTCORE_SONAME)
}

/** Whether WebKitGTK 4.1 loads, regardless of how a view would be embedded. */
internal fun isWebKitGtkLibraryAvailable(
    librarySearchPaths: List<File> = linuxWebKitLibrarySearchPaths(),
    ldconfigOutput: () -> String? = { readLdconfigCache() },
    loadLibrary: (String) -> Unit = { linuxWebKitLibraries.computeIfAbsent(it, NativeLibrary::getInstance) },
): Boolean {
    if (!isDesktopWebViewProxyUsable()) return false
    if (!isWebKitGtkLibraryPresent(librarySearchPaths, ldconfigOutput)) return false
    return try {
        // Present libraries can still fail to load when a transitive system dependency is missing.
        loadLibrary(LINUX_WEBKIT_SONAME)
        loadLibrary(LINUX_JAVASCRIPTCORE_SONAME)
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }
}

internal fun linuxWebKitLibrarySearchPaths(
    appDir: String? = System.getenv("APPDIR"),
    ldLibraryPath: String? = System.getenv("LD_LIBRARY_PATH"),
    javaLibraryPath: String? = System.getProperty("java.library.path"),
): List<File> {
    val paths = linkedSetOf<File>()
    appDir
        ?.takeIf(String::isNotBlank)
        ?.let { directory ->
            paths += File(directory, "usr/lib")
            paths += File(directory, "usr/lib64")
            paths += File(directory, "lib")
            paths += File(directory, "lib64")
        }
    sequenceOf(ldLibraryPath, javaLibraryPath)
        .filterNotNull()
        .flatMap { it.split(File.pathSeparatorChar) }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .map(::File)
        .forEach { paths += it }
    paths +=
        listOf(
            File("/usr/lib"),
            File("/usr/lib64"),
            File("/usr/lib/x86_64-linux-gnu"),
            File("/usr/lib/aarch64-linux-gnu"),
            File("/lib/x86_64-linux-gnu"),
            File("/lib/aarch64-linux-gnu"),
            File("/lib64"),
            File("/lib"),
        )
    return paths.toList()
}

internal fun linuxWebKitInstallCommand(osRelease: String? = readOsRelease()): String? =
    when {
        osReleaseMatches(osRelease, "arch", "cachyos", "manjaro", "endeavouros", "garuda") -> "sudo pacman -S webkit2gtk-4.1"
        osReleaseMatches(osRelease, "fedora", "rhel", "centos", "nobara") -> "sudo dnf install webkit2gtk4.1"
        osReleaseMatches(osRelease, "opensuse", "suse") -> "sudo zypper install libwebkit2gtk-4_1-0"
        osReleaseMatches(osRelease, "debian", "ubuntu", "linuxmint") -> "sudo apt install libwebkit2gtk-4.1-0"
        else -> null
    }

internal fun osReleaseMatches(
    osRelease: String?,
    vararg tokens: String,
): Boolean {
    if (osRelease.isNullOrBlank()) return false
    val normalized = osRelease.lowercase()
    return tokens.any { token ->
        Regex("""(?m)^id\s*=\s*"?${Regex.escape(token)}"?\s*$""").containsMatchIn(normalized) ||
            Regex("""(?m)^id_like\s*=\s*.*\b${Regex.escape(token)}\b.*$""").containsMatchIn(normalized)
    }
}

internal fun readLdconfigCache(
    timeoutMillis: Long = 2_000,
    startProcess: () -> Process = { ProcessBuilder("ldconfig", "-p").redirectErrorStream(true).start() },
): String? =
    runCatching {
        val process = startProcess()
        val output = StringBuilder()
        val reader =
            Thread {
                val _ =
                    runCatching {
                        process.inputStream.bufferedReader().use { stream ->
                            val buffer = CharArray(4096)
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                val remaining = 1024 * 1024 - output.length
                                if (remaining > 0) output.appendRange(buffer, 0, minOf(count, remaining))
                            }
                        }
                    }
            }.apply {
                isDaemon = true
                name = "WebKitLibraryProbe"
                start()
            }
        try {
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) return@runCatching null
            reader.join(100)
            if (!reader.isAlive && process.exitValue() == 0) output.toString() else null
        } finally {
            process.destroyForcibly()
        }
    }.getOrNull()

internal fun readOsRelease(): String? =
    sequenceOf("/etc/os-release", "/usr/lib/os-release")
        .map(::File)
        .firstOrNull(File::isFile)
        ?.readText()
