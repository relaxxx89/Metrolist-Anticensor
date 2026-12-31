# Install on Windows

## Requirements and download

Use Windows 10 or later on x64. Download the Windows x64 installer `metrolist-installer-windows-x64-<version>-<build>.exe` or the portable ZIP `Metrolist-Anticensor-windows-x64-<version>-<build>.zip` from the [Metrolist Anticensor releases](https://github.com/relaxxx89/Metrolist-Anticensor/releases). The x64 package is a native executable and needs no Java. Login requires Microsoft Edge WebView2 Runtime. The fork publishes no Windows ARM64 or nightly packages.

> [!NOTE]
> Earlier Anticensor installers could resolve the upstream Metrolist release. If you installed with one of those, run the corrected installer from the fork releases once manually instead of waiting for an in-app update. It replaces the installed app with the exact fork build.

## Install and verify

1. [Verify the checksum](README.md#verify-a-download).
2. Run the installer, or extract the complete portable ZIP to a writable directory. To keep settings, the library and caches in a `.metrolist` folder beside `Metrolist.exe`, create an empty `portable.txt` next to it now, before the first launch. See [portable mode](../desktop.md#portable-mode).
3. Launch Metrolist and check playback and login.
4. Restart and confirm that saved credentials return.

Keep the extracted runtime and helper files with the executable. A portable ZIP does not register an installed application or Start Menu entry.

## Update and uninstall

Back up first. Registered installations can use the stable installer update in settings; the installer and in-app updates resolve only the exact fork release tag `vVERSION-BUILD` and its checksummed `Metrolist-Anticensor-windows-x64-VERSION-BUILD.zip`, and never fall back to upstream Metrolist releases. Portable installations replace their extracted directory after quitting. In portable mode, copy `portable.txt` and the `.metrolist` folder into the new directory before launching it; otherwise the new copy uses the user profile instead. See [desktop updates](../desktop.md#updates-and-restore).

Uninstall a registered copy through Windows Settings, Apps. For portable copies, delete the extracted directory and shortcuts. Profile data and music outside it can remain. Sign out first if removing saved credentials.

## Common problems

Confirm the source and checksum before allowing a blocked download. Do not disable Windows security globally. For failed login, check WebView2 Runtime and the bundled helper. Include the [desktop log](../desktop.md#logs-and-profiling) in a failure report.
