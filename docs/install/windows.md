# Install on Windows

## Requirements and download

Use Windows 10 or later on x64 or ARM64. Choose the stable installer for your architecture when available, or the portable ZIP, through [the download channels](README.md#get-the-package). Upstream ships a native x64 executable and bundles Java on ARM64. This fork bundles Java in `Metrolist-Anticensor-windows-x64-<version>.zip`. Login requires Microsoft Edge WebView2 Runtime.

## Install and verify

1. [Verify the checksum](README.md#verify-a-download).
2. Run the installer, or extract the complete portable ZIP to a writable directory. To keep settings, the library and caches in a `.metrolist` folder beside `Metrolist.exe`, create an empty `portable.txt` next to it now, before the first launch. See [portable mode](../desktop.md#portable-mode).
3. Launch Metrolist and check playback and login.
4. Restart and confirm that saved credentials return.

Keep the extracted runtime and helper files with the executable. A portable ZIP does not register an installed application or Start Menu entry.

## Scoop

The [Metrolist bucket](https://github.com/MetrolistGroup/scoop-bucket) installs the portable ZIP for x64 or ARM64 and follows stable releases:

```powershell
scoop bucket add metrolist https://github.com/MetrolistGroup/scoop-bucket
scoop install metrolist/metrolist
```

Scoop adds a Start Menu shortcut. Update with `scoop update metrolist` and remove with `scoop uninstall metrolist`. The in-app updater does not install over a Scoop copy.

## Update and uninstall

Back up first. Registered installations can use the stable installer update in settings. On the nightly update channel, x64 installations update to each nightly the same way; the [nightly prerelease](https://github.com/MetrolistGroup/Metrolist/releases/tag/nightly) ships `Metrolist-Installer-windows-x64.exe`, which also installs the nightly directly. It downloads the installer for the architecture already installed. Portable installations replace their extracted directory after quitting. In portable mode, copy `portable.txt` and the `.metrolist` folder into the new directory before launching it; otherwise the new copy uses the user profile instead. See [desktop updates](../desktop.md#updates-and-restore).

Uninstall a registered copy through Windows Settings, Apps. For portable copies, delete the extracted directory and shortcuts. Profile data and music outside it can remain. Sign out first if removing saved credentials.

## Common problems

Confirm the source and checksum before allowing a blocked download. Do not disable Windows security globally. For failed login, check WebView2 Runtime and the bundled helper. Include the [desktop log](../desktop.md#logs-and-profiling) in a failure report.

### Home does not load behind a TUN-mode client (portable ZIP only)

The Windows JVM ZIP from this fork includes `Metrolist-TUN.cmd` beside `Metrolist.exe`. Try it if Home times out over a VPN tunnel.

1. Exit Metrolist from the system tray. Closing the window can leave the old process running.
2. If you added the two flags below to `app\Metrolist.cfg`, remove them or restore your original file from backup before comparing launches.
3. Run `Metrolist-TUN.cmd` without administrator privileges and check Home. To return to normal startup, exit from the tray again and run `Metrolist.exe`.

The script appends `-Djava.net.preferIPv4Stack=true` and `-Djdk.tls.namedGroups=x25519,secp256r1,secp384r1` to `JAVA_TOOL_OPTIONS` for this launch only. The JVM cannot use IPv6 or negotiate the hybrid post-quantum group `X25519MLKEM768` in this mode. The script does not set a proxy.
