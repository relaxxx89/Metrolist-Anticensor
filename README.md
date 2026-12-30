<div style="display: flex; gap: 1rem;">
  <img src="fastlane/metadata/android/en-US/images/icon.png" alt="Metrolist app icon" width="200" height="200" />
  <div>
      <h1>Metrolist Anticensor</h1>
      <h3>A Material Design YouTube Music client for Android, iOS and desktop with uncensored playback</h3>
      <p>Fork of <a href="https://github.com/MetrolistGroup/Metrolist">MetrolistGroup/Metrolist</a> that adds uncensored playback, anti-censorship network options and playback effects.</p>
      <div style="display: flex; gap: 1rem;">
        <a href="https://github.com/relaxxx89/Metrolist-Anticensor/releases"><img src="https://img.shields.io/github/v/release/relaxxx89/Metrolist-Anticensor?style=for-the-badge&labelColor=0d1117" alt="Latest release" /></a>
        <a href="https://github.com/relaxxx89/Metrolist-Anticensor/blob/main/LICENSE"><img src="https://img.shields.io/github/license/relaxxx89/Metrolist-Anticensor?style=for-the-badge&labelColor=0d1117" alt="License" /></a>
        <a href="https://github.com/relaxxx89/Metrolist-Anticensor/releases"><img src="https://img.shields.io/github/downloads/relaxxx89/Metrolist-Anticensor/total?style=for-the-badge&labelColor=0d1117" alt="Downloads" /></a>
      </div>
  </div>
</div>

<br>

<div style="display: flex; gap: 0.5rem; align-items: center;">
  <a href="https://www.blacksmith.sh"><img src="assets/blacksmith-powered.svg" alt="CI powered by Blacksmith" height="32" /></a>
  <a href="https://signpath.org"><img src="assets/signpath-powered.svg" alt="Signing powered by SignPath" height="32" /></a>
  <a href="https://sentry.io"><img src="assets/sentry-powered.svg" alt="Monitoring powered by Sentry" height="32" /></a>
  <a href="https://app.greptile.com/signup?ref=MTM4MzkwOjA5NzYwNWQ3LTcxMjEtNDFhZS04MzRkLTExOTNiNGYzYWRkYQ=="><img src="assets/greptile-powered.svg" alt="Reviews powered by Greptile" height="32" /></a>
  <br>
  <sub>Upstream community:</sub>
  <a href="https://dsc.gg/metrolist"><img src="https://img.shields.io/badge/Discord-5865F2?style=for-the-badge&logo=discord&logoColor=white" alt="Upstream Discord" height="32" /></a>
  <a href="https://t.me/metrolistapp"><img src="https://img.shields.io/badge/Telegram-2CA5E0?style=for-the-badge&logo=telegram&logoColor=white" alt="Upstream Telegram" height="32" /></a>
</div>

<br>

> [!WARNING]
> <details>
>   <summary>The use of Metrolist to access YouTube Music may violate YouTube's Terms of Service.</summary>
>   <p>You use Metrolist at your own risk. You are solely responsible for any consequences. Metrolist's contributors are not liable for damages, claims or actions against your account. We have received no reports of bans or restrictions for using Metrolist, but that does not guarantee your account's safety.</p>
> </details>
>
> YouTube Music is region-restricted. If the service is unavailable in your region, you need a [VPN or proxy in a supported region](https://one.one.one.one/) to use the app. [Changing your DNS](https://developers.cloudflare.com/1.1.1.1/setup/) can bypass some blocks.

## Metrolist Anticensor — what is different

This fork keeps the upstream Metrolist client and adds uncensored playback and anti-censorship tooling for Android, desktop and iOS. Details: [Desktop](docs/desktop.md) · [Audio processing](docs/audio-processing.md) · [iOS parity](docs/ios-parity.md) · [Remote API](docs/remote-api.md) · [AUR package](aur/anticensor/README.md).

> **Коротко о форке**
>
> - Локальные нецензурированные замены из собственной папки с музыкой, каталоги сообщества, ручные правила и исключения, стриминг и скачивание с SoundCloud, переключение оригинал/нецензурированная версия.
> - Эффекты Slowed + Reverb и Chopped &amp; Screwed со смарт-чопами по битам, пресетами, фиолетовым грейдом и экспортом замедленного рендера на desktop; нормализация громкости с ограничителем -1 dBFS.
> - Прокси через переменные окружения и настройки desktop, восстановление после TLS/IPv6 таймаутов на Windows; сборки для Android, Linux (AppImage и AUR), Windows portable и iOS IPA.

### Uncensor

- Local uncensored recording replacements from your own music folder (**Settings → Storage → Metrolist Uncensor**)
- Community catalogs with an optional extended catalog, plus manual rules and exclusions
- SoundCloud fallback streaming and manual download
- A/B uncensored/original switch: desktop player badge, Android player menu, and iOS per-session toggle in settings
- Replacement history and diagnostics
- Rules export and import as JSON

### Playback effects

- **Slowed + Reverb** and **Chopped & Screwed** one-tap modes with editable reverb, room, darkness and chop repeats
- Beat-aware smart chops
- Purple grade toggle
- Undo and saved presets
- Desktop only: synced video chops and slowed + reverb render export

### Audio

- Uniform loudness normalization: boost capped at +6 dB with a -1 dBFS lookahead limiter
- Live loudness estimation when loudness metadata is missing

### Network and anti-censorship

- Environment proxy: `HTTP_PROXY`, `HTTPS_PROXY`, `ALL_PROXY` and `NO_PROXY`
- Desktop in-app proxy settings (HTTP and SOCKS5)
- Windows TLS handshake and IPv6 timeout recovery
- FFmpeg uses the configured environment proxy

### Platforms and builds

- **Android:** APK
- **Linux:** AppImage and AUR `metrolist-anticensor-bin` ([package notes](aur/anticensor/README.md))
- **Windows:** installer and portable ZIP
- **iOS:** IPA (sideload or re-sign)
- This fork does not publish macOS builds; use upstream Metrolist for macOS.

### Limitations

- HTTPS proxy endpoints are not supported because credentials would be sent in plaintext; use an HTTP or SOCKS5 proxy instead.
- Playback effects are unavailable on cast output, Listen Together and iOS HLS fallback.
- Automix is unsupported on iOS.
- YouTube Music Video Canvas is unavailable on desktop and iOS.
- Encrypted HLS SoundCloud streams are rejected.
- Uncensor catalogs are third-party community lists; a catalog entry is a hint, not proof that a recording is censored.

<div align="center">

<h1><a id="screenshots"></a>Android screenshots</h1>

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/android-1.png" alt="Android - Home screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/android-2.png" alt="Android - Library screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/android-3.png" alt="Android - Recognize music screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/android-4.png" alt="Android - Listen together screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/android-5.png" alt="Android - Player screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/android-6.png" alt="Android - Lyrics screen" width="30%" />

</div>

<div align="center">

<h1><a id="screenshots"></a>Desktop screenshots</h1>

<img src="fastlane/metadata/android/en-US/images/Screenshots/desktop-1.png" alt="Home screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/Screenshots/desktop-2.png" alt="Library screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/Screenshots/desktop-3.png" alt="Player screen" width="30%" />

</div>

<div align="center">

<h1><a id="screenshots"></a>iOS screenshots</h1>

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/ios/ios-1.png" alt="iOS - Home screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/ios/ios-2.png" alt="iOS - Library screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/ios/ios-3.png" alt="iOS - Listen together screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/ios/ios-4.png" alt="iOS - Player screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/ios/ios-5.png" alt="iOS - Artist screen" width="30%" />
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/ios/ios-6.png" alt="iOS - Account menu" width="30%" />

</div>

<div align="center">
<h1>Features</h1>
</div>

- YouTube Music playback with or without signing in
- Android 7+, iOS 15+, Windows 10+, macOS 15+ and Linux support
- Material 3 Expressive design
- Discord Rich Presence and scrobbling through Last.fm and ListenBrainz
- No ads
- Listen Together for shared playback online
- Casting to Google Cast, F-Cast and SONOS devices, and over DLNA (Android and desktop)
- Backup and playlist imports from 30+ clients and 6 services
- Spotify and Apple Music links that open the same music from search
- Music recognition through Shazam
- Lyrics with translation and romanization
- Translations in over 15 languages
- Video playback (Android and desktop)
- Content filters for AI-generated content, explicit-only playback and SFW-only playback
- Canvas from Apple Music, Spotify and YouTube Music
- Player, thumbnail, miniplayer and background styles
- Custom fonts and app icons

> [!TIP]
> <p>See the <a href="https://metrolist.cc/#faq">FAQ</a> for common questions.</p>

<br>

<div align="center">

<h1><a id="download-now"></a>Download now</h1>

<p>Setup guides: <a href="docs/install/android.md">Android</a> · <a href="docs/install/ios.md">iOS</a> · <a href="docs/install/windows.md">Windows</a> · <a href="docs/install/linux.md">Linux</a></p>
<p>Fork builds are on the <a href="https://github.com/relaxxx89/Metrolist-Anticensor/releases/latest">Metrolist Anticensor releases page</a>; release assets follow the <code>Metrolist-Anticensor-*</code> naming pattern.</p>

<h3>Android</h3>
<p><sub>Android 7+ · <code>Metrolist-Anticensor-android-&lt;version&gt;-&lt;build&gt;.apk</code> · <a href="docs/install/android.md#update-and-uninstall">update and uninstall</a></sub></p>
<p>
  <a href="https://github.com/relaxxx89/Metrolist-Anticensor/releases/latest"><img alt="Download the Metrolist Anticensor Android APK" src="assets/badges/platform/android-stable.svg"></a>
</p>
<p><sub>Two signed APKs are published with the same app ID <code>com.metrolist.music</code> and signing certificate, so switching between them in place keeps app data: <code>Metrolist-Anticensor-android-&lt;version&gt;-&lt;build&gt;.apk</code> (Standard, with the in-app updater) and <code>Metrolist-Anticensor-android-&lt;version&gt;-&lt;build&gt;-foss.apk</code> (FOSS, no in-app updater: update manually or with Obtainium). The signing certificate SHA-256 fingerprint is printed in the build job log. Earlier debug or differently signed upstream builds cannot be updated in place: export a backup, uninstall the old app, install this APK and restore the backup.</sub></p>

<h3>iOS</h3>
<p><sub>iPhone and iPad · iOS 15+ · sideload or re-sign with AltStore, SideStore, TrollStore or Sideloadly</sub></p>
<p>
  <a href="https://github.com/relaxxx89/Metrolist-Anticensor/releases/latest"><img alt="Download the Metrolist Anticensor iOS IPA" src="assets/badges/platform/ios-ipa.svg"></a>
</p>
<p><sub>Release asset: <code>Metrolist-Anticensor-ios-&lt;version&gt;-&lt;build&gt;.ipa</code>, ad-hoc signed with app-group entitlements.</sub></p>
<p><sub><b>AltStore / SideStore auto-update:</b> add the source URL <a href="https://github.com/relaxxx89/Metrolist-Anticensor/releases/latest/download/metrolist-anticensor-altstore.json">https://github.com/relaxxx89/Metrolist-Anticensor/releases/latest/download/metrolist-anticensor-altstore.json</a>, install Metrolist Anticensor from that source, and tap Update when a new release is offered. Neither tool installs new versions silently; they refresh the app's signing automatically (7-day certificates: AltStore Classic uses Background Refresh with AltServer on the same Wi-Fi, SideStore uses its on-device daemon). Keep the same Apple ID and bundle ID to update.</sub></p>

<h3>Windows</h3>
<p><sub>Windows 10+ · installer <code>metrolist-installer-windows-x64-&lt;version&gt;-&lt;build&gt;.exe</code> · or portable x64 ZIP <code>Metrolist-Anticensor-windows-x64-&lt;version&gt;-&lt;build&gt;.zip</code></sub></p>
<p>
  <a href="https://github.com/relaxxx89/Metrolist-Anticensor/releases/latest"><img alt="Download the Windows x64 installer" src="assets/badges/platform/windows-installer.svg"></a>
  <a href="https://github.com/relaxxx89/Metrolist-Anticensor/releases/latest"><img alt="Download the portable Windows x64 ZIP" src="assets/badges/platform/windows-portable.svg"></a>
</p>
<p><sub>The installer is per-user, adds a Start menu shortcut and uninstaller, and supports in-app updates. It is unsigned, so Windows SmartScreen may warn on first launch; the portable ZIP remains available as an alternative.</sub></p>

<h3>macOS</h3>
<p><sub>This fork does not publish macOS builds; use the upstream <a href="https://github.com/MetrolistGroup/Metrolist">Metrolist</a> project (<a href="docs/install/macos.md">macOS install guide</a>).</sub></p>

<h3>Linux</h3>
<p><sub>glibc · x86_64 · <code>Metrolist-Anticensor-linux-x64-&lt;version&gt;-&lt;build&gt;.AppImage</code></sub></p>
<p>
  <a href="https://github.com/relaxxx89/Metrolist-Anticensor/releases/latest"><img alt="Download the Metrolist Anticensor Linux AppImage" src="assets/badges/platform/linux-appimage.svg"></a>
</p>
<p><b>Arch Linux</b> <sub><a href="https://aur.archlinux.org/packages/metrolist-anticensor-bin">AUR package</a> <code>metrolist-anticensor-bin</code>, x86_64 only · <a href="aur/anticensor/README.md">package notes</a></sub></p>

```sh
yay -S metrolist-anticensor-bin
```

</div>

<br>

<div align="center">

<h1><a id="support-the-project"></a>Support the project</h1>

Metrolist is free and open-source. Donations support its development. The links below go to the upstream Metrolist maintainers.

<p>
  <a href="https://github.com/sponsors/nyxiereal"><img src="https://img.shields.io/badge/Sponsor-nyxiereal-ea4aaa?style=for-the-badge&logo=githubsponsors&logoColor=white" alt="Sponsor nyxiereal" /></a>
  <a href="https://www.buymeacoffee.com/mostafaalagamy"><img src="https://img.shields.io/badge/Buy%20Me%20a%20Coffee-mostafaalagamy-FFDD00?style=for-the-badge&logo=buymeacoffee&logoColor=black" alt="Buy Me a Coffee" /></a>
  <a href="https://github.com/sponsors/l6t9"><img src="https://img.shields.io/badge/Sponsor-l6t9-ea4aaa?style=for-the-badge&logo=githubsponsors&logoColor=white" alt="Sponsor l6t9" /></a>
  <a href="https://github.com/sponsors/adrielggmotion"><img src="https://img.shields.io/badge/Sponsor-adrielggmotion-ea4aaa?style=for-the-badge&logo=githubsponsors&logoColor=white" alt="Sponsor adrielggmotion" /></a>
</p>

<details>
  <summary>Donate Monero to Mo Agamy</summary>
  <p>
    <img src="assets/XMR.png" alt="Monero QR code" width="150" />
  </p>

44XjSELSWcgJTZiCKzjpCQWyXhokrH9RqH3rpp35FkSKi57T25hniHWHQNhLeXyFn3DDYqufmfRB1iEtENerZpJc7xJCcqt

</details>
</div>

<br>

<div align="center">

<h1>Special thanks</h1>

Metrolist uses these projects and services.

<table>
  <thead>
    <tr>
      <th align="center">Project</th>
      <th align="center">Contribution</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td align="center"><a href="https://github.com/aleksey-saenko/MusicRecognizer">MusicRecognizer</a></td>
      <td>Music recognition through the Shazam API</td>
    </tr>
    <tr>
      <td align="center"><a href="https://github.com/MetrolistGroup/innertubex">InnerTubeX</a></td>
      <td>YouTube streaming engine</td>
    </tr>
    <tr>
      <td align="center">Lyprio</td>
      <td>Lyrics provider</td>
    </tr>
    <tr>
      <td align="center"><a href="https://github.com/MetrolistGroup/metroserver">metroserver</a></td>
      <td>Listen Together real-time synchronization backend</td>
    </tr>
    <tr>
      <td align="center"><a href="https://www.blacksmith.sh">Blacksmith</a></td>
      <td>GitHub Actions runners for CI</td>
    </tr>
    <tr>
      <td align="center"><a href="https://app.greptile.com/signup?ref=MTM4MzkwOjA5NzYwNWQ3LTcxMjEtNDFhZS04MzRkLTExOTNiNGYzYWRkYQ==">Greptile</a></td>
      <td>AI code review on pull requests</td>
    </tr>
  </tbody>
</table>
</div>

<br>

<div align="center">

<h1><a id="translations"></a>Translations</h1>

[![Crowdin](https://badges.crowdin.net/metrolist/localized.svg)](https://crowdin.com/project/metrolist)

<p>We use Crowdin to translate Metrolist. <a href="https://crowdin.com/project/metrolist">Contribute a translation</a>.</p>
</div>

<br>

<div align="center">
<h1>Contributors</h1>
<p>To contribute code, start with the <a href="docs/README.md">developer docs</a>.</p>
<a href="https://github.com/MetrolistGroup/Metrolist/graphs/contributors">
  <img src="https://contrib.rocks/image?repo=MetrolistGroup/Metrolist" alt="Contributors" />
</a>
</div>

<br>

> [!WARNING]
> <h2>Legal disclaimer</h2>
> <p>This project is not affiliated with, funded, authorized or endorsed by YouTube, Google LLC, MetroList MLS, or their affiliates and subsidiaries.</p>
>
> <p>Metrolist Anticensor is an unofficial fork of Metrolist and is not affiliated with or endorsed by the upstream Metrolist project.</p>
>
> <p>All trademarks, service marks, and intellectual property rights referenced in this project belong to their respective owners.</p>

<br/>

<div align="center">

**Fork maintained by [relaxxx89](https://github.com/relaxxx89). Upstream developed by [the Metrolist development team](https://github.com/MetrolistGroup).**

**This project stands with Palestine 🇵🇸**

</div>
