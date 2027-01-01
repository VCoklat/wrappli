<img src="docs/images/cover.webp" width="100%" alt="VH Wrappli: any website as its own Android app">

# VH Wrappli

Turn websites into standalone Android apps, each one a real, separate app — built right on your phone, with no computer, no server, and no account.

**VH Wrappli** is an actively maintained fork of [`arikw/wrappli`](https://github.com/arikw/wrappli) by **Dedy Van Hauten** ([LinkedIn](https://www.linkedin.com/in/dedyvanhauten/)), focused on **Android 5.1+ compatibility**, **data/battery/low-RAM efficiency**, **home-server sign-in (VH Suite / HomeSuite)**, **stronger built-in YouTube & social tweaks**, and **stable dot-versioned releases**.

## Why this fork exists (VH Wrappli vs upstream)

Upstream `arikw/wrappli` targets newer phones (Android 9+ on trial, `-beta` pre-releases) and intentionally omits several site-specific efficiency and compatibility features. **VH Wrappli** keeps upstream improvements (synced through `v0.1.14-beta.3`; see [`RELEASE_NOTES.md`](RELEASE_NOTES.md)) and adds:

| Area | Upstream (`arikw/wrappli`) | VH Wrappli (`VCoklat/wrappli`) |
|---|---|---|
| **Android support** | Android 9+ (trial) — single `wrappli.apk` | **Android 5.1+** (`wrappli-android5.1.apk`, `:shelllite` API 21+) **and** **Android 9+** (`wrappli-android9.apk`, `:shell` API 28+) |
| **Releases** | `-beta` pre-releases (`wrappli.apk`) | **Stable releases** (`v0.1.14.xx`), `VH Wrappli` cocoa-gold branding, release notes per build |
| **HTTP Basic/Digest sign-in** | Not yet supported | **Built-in dialog** ([`HttpSignIn.kt`](shell/src/main/java/net/wzmn/wrappli/shell/HttpSignIn.kt)) for home servers, routers, and VH Chat (`gomuks`), tested in CI |
| **Data, battery & video saver** | Basic saver / mobile data only | Hardware-only VP9/AV1 (H.264 fallback), no HDR, max 30 fps, **480p short-side cap on all networks except Android TV** (vertical videos stay allowed), **360p start on mobile data / slow lines / ≤ 3 GB RAM phones**, YouTube Ambient Mode off, `navigator.connection.saveData = true`, up to **200 MB WebView site cache** ([`SiteFiles.kt`](shell/src/main/java/net/wzmn/wrappli/shell/SiteFiles.kt)), lighter password-form watcher |
| **Social & YouTube optimizations** | Standard filter lists & basic YouTube script | Expanded YouTube ad blocker (`get_watch`, `resolve_url` prefetch, Shorts ads, `about:blank` iframe `JSON.parse`/XHR guards, single seek-to-end per ad, Lite support too); lighter **WhatsApp Web** (`LIGHT_CHAT`); **Facebook/Instagram** CDN warm-up, telemetry/font blocking, lean intercept path, and bypassing `OfflineStore` unless *Offline only* is on |
| **Low-RAM stability & crash notes** | Closes app if renderer crashes twice in 30 s | **Stays open** ([`RendererGone.kt`](shell/src/main/java/net/wzmn/wrappli/shell/RendererGone.kt)): waits for tap instead of killing the app (verified on 2 GB RAM emulators), plus opt-in shareable **crash diagnostic notification** ([`CrashNote.kt`](shell/src/main/java/net/wzmn/wrappli/shell/CrashNote.kt), respects disabled notifications on Android 13+) |
| **UI & localization** | Standard settings layout | Grouped settings with icons and explanations, consistent Indonesian terminology, persistent *Load images* option |
| **CI quality gates** | Build + basic smoke tests | Parallel **API 21, 27, 28** smoke tests, `android5-lint`, Android 14 ad-blocking test, **real-site stability tests** on Android 10/14/16 (`situs-uji.yml`), **2 GB RAM YouTube test** (`youtube-uji.yml`), and **drift-free benchmark gate** (`build-apk.yml`, `hemat-uji.yml`, `scripts/bench.py --gate`) |

*(Note: Upstream `v0.1.14-beta.4` is currently 5 commits ahead of the last sync at `2c6f278` and will be merged separately.)*

## Screenshots

<p><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1_home.png" width="140" alt="Your apps"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2_new_app.png" width="140" alt="New app"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3_app_menu.png" width="140" alt="An app and its menu"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4_edit.png" width="140" alt="The settings of an app"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5_icon_color.png" width="140" alt="Choosing the icon"></p>

## Why separate apps

To Android, every app VH Wrappli creates is a different app. That is what makes it more than a home-screen shortcut:

- **Its own network route.** Firewalls and VPN apps that work per app (RethinkDNS, for example) can send each site through a different connection, such as work sites through the work VPN.
- **Its own storage.** Sign-ins and site data of one app are invisible to the others and to your browser. Your browser can stay in incognito while these apps stay signed in.
- **Copies.** A second app for the same site, for a second account.

## Features

**Making apps**

- **Quick setup**: share a link, or type an address or a site's name, and the name, icon and colors are filled in
- **HTML files**: make an app from an HTML file on your phone
- **Multiple accounts**: each app has its own sign-ins and storage, and you can make copies of an app
- **Icon editor**: one of the site's icons or your own picture, with background, size, shape, monochrome/themed icons, and color
- **Default settings**: what new apps start with, also for the apps you already have
- **Sharing**: send an app with its settings as a link
- **Updates**: update all your apps at once and stay signed in
- **Backup**: save your apps and their settings in a password-protected file
- **Home screen widget**: your apps, the most used first

**Reading, browsing & efficiency**

- **Layout**: a header bar, a floating menu button or no menu at all (two-finger tap or long pull down), with or without system bars
- **Data & battery saver**: chip-decoded VP9/AV1 (else H.264), no HDR, max 30 fps, max 480p short side on all networks except Android TV (360p start on mobile data, slow lines, or ≤ 3 GB RAM phones), YouTube Ambient Mode off, `navigator.connection.saveData = true`, persistent *Load images* on mobile data, a slow line noticed while you browse (fonts left out, videos smaller), lazy loading, lighter WhatsApp Web, and Meta telemetry/font blocking
- **Larger site cache**: up to 200 MB managed by the WebView itself when supported and > 2 GB free space is available ([`SiteFiles.kt`](shell/src/main/java/net/wzmn/wrappli/shell/SiteFiles.kt))
- **Dark mode**: for each app, also on sites that don't have one
- **Reader view**: only the article's text and pictures
- **Zoom and text size**: pinch to zoom works on every site
- **Find in page, Print/PDF, Downloads & uploads**: including `blob:` downloads, `FileSaver.js` filenames, and `showSaveFilePicker` fallback
- **Desktop site & Auto refresh**: per app, including a computer Chrome profile option
- **Offline mode**: pages you visited can open without a connection (skipped for Facebook and Instagram unless *Offline only* is enabled, and for home-server pages that keep themselves with a service worker)

**Ad blocking and add-ons**

- **Ad blocking**: blocks ads, trackers, ad windows, and "get our app" banners using mapped rules ([`AdHider.kt`](shell/src/main/java/net/wzmn/wrappli/shell/AdHider.kt)), plus enhanced built-in YouTube ad blocking ([`YouTubeAds.kt`](shell/src/main/java/net/wzmn/wrappli/shell/YouTubeAds.kt)) and `:shelllite` support
- **User scripts**: add them from Greasy Fork, a link, or a file
- **Extensions (experimental)**: Chrome and Firefox extensions, such as uBlock Origin and page translators, added once and turned on in the apps you choose

**Video, sound and notifications**

- **Push notifications**: from sites that offer them, also while the app is closed
- **Background playback**: sound keeps playing with the screen off, with lock screen controls
- **Picture-in-picture**: a video you're watching continues in a small floating window
- **Full-screen video**: turns by the video's shape (with rotate button) and restores scroll position on exit

**Links, files & home servers**

- **HTTP Basic/Digest sign-in**: native dialog for routers, self-hosted dashboards, and VH Suite (`gomuks`)
- **Link handling**: links to a site open in its app, and links to other sites can open in their own apps or in the browser, with exceptions you set
- **File handling**: apps of sites that open files, such as Photopea, can appear in Android's "Open with"

**Privacy, security & stability**

- **VPN friendly**: per-app VPN and firewall apps can treat each site separately
- **Passwords and passkeys**: each app can save and fill its own, encrypted on your phone (off until you turn it on), with a lighter sign-in form watcher
- **App lock**: opens with your fingerprint, face, or screen lock (works on Android 9+ too)
- **Incognito**: an app can forget everything each time it closes
- **Site permissions & secure connections**: per-site camera, microphone, and location; unencrypted HTTP blocked except local-network rules you allow
- **Crash recovery & opt-in note**: stays open when the WebView renderer stops repeatedly, and offers a quiet, share-only-if-you-want diagnostic note on the next open

**Devices and languages**

- **Android TV (beta)**: remote navigation, excluded from the 480p video cap
- **Languages**: 21, and each app can have its own (with refined, consistent Indonesian settings labels)

## What these apps are not

They are WebView apps, not full Progressive Web Apps:

- **Notifications only from sites that send them.** A site must offer push notifications itself (Telegram Web and VH Chat do, for example). Background sync, badging, and similar PWA APIs are not available.
- **Notifications go through Mozilla's push server**, the one Firefox uses. Wrappli keeps one connection to it for all your apps, only if you allow a site to notify you. Each message is encrypted for the app on your phone.
- Shared files are not passed to sites yet, only text and links.
- The floating video window does not work well with every site.

## The signing key: back it up

All your apps are signed on the phone with one key that VH Wrappli creates. Android only accepts an update signed with the same key. **If the key is lost (app uninstalled or phone reset without a backup), your apps can never be updated again**: only removed and created anew, losing their data. Make a backup in **Settings** → **Backup…** to save the key and app settings in one password-protected file; **Restore…** on a new phone brings them back and reinstalls the apps. Android's own backup works too when end-to-end encrypted (Seedvault). Sign-ins, saved passwords/passkeys, site data, and extensions are not in the backup.

## Install

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/VCoklat/wrappli"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="54" align="middle"></a>

- **Obtainium**: tap the button above or add `https://github.com/VCoklat/wrappli` to install and update directly from GitHub Releases here.
- **Android 9+ APK**: download [`wrappli-android9.apk`](https://github.com/VCoklat/wrappli/releases/latest/download/wrappli-android9.apk) (full `:shell`, latest Compose & WebKit).
- **Android 5.1–8.1 APK**: download [`wrappli-android5.1.apk`](https://github.com/VCoklat/wrappli/releases/latest/download/wrappli-android5.1.apk) (API 22+ manager + lightweight ES5 `:shelllite`).

All builds are published publicly by GitHub Actions ([`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)) with SHA-256 digests listed on each Release. *(Upstream reproducible attestation in `verify-release.yml` runs only on `arikw/wrappli`.)*

No Google Play Services, no analytics, no telemetry: VH Wrappli only connects to the sites you ask it to read, to what you turn on yourself (filter lists, extensions, notifications), to Wikidata when you search by site name, to public icon collections (via jsDelivr) when you search for an icon, and once a day to GitHub to check for a new version (turn it off under **Check for updates**). Crash notes are never sent automatically — only shared if you tap the notification.

## For developers

How it is built: [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md). Releases: [`docs/RELEASING.md`](docs/RELEASING.md). Contributions: [`CONTRIBUTING.md`](CONTRIBUTING.md). Release notes: [`RELEASE_NOTES.md`](RELEASE_NOTES.md).

Benchmarking & test workflows:
- `scripts/bench.py` & `scripts/bench-server.py` (`.github/workflows/hemat-uji.yml`, `mulai-uji.yml`): measures start time, busy/scroll/background CPU, memory, and data usage with drift-resistant ordering and `--gate` regression checks.
- `scripts/smoke-android5.sh`, `smoke-signin.sh`, `smoke-lock.sh`, `smoke-offline.sh`, `smoke-youtube.sh`, `smoke-sites.sh`, `test-ads.sh`: automated checks across API 21, 27, 28, 29, 34, and 36.

## License

Original project Copyright (C) 2026 Arik W. (https://wzmn.net) — [`arikw/wrappli`](https://github.com/arikw/wrappli).
VH Wrappli fork maintained by Dedy Van Hauten ([LinkedIn](https://www.linkedin.com/in/dedyvanhauten/)).

Free software under the **GNU General Public License v3.0 or later** ([`LICENSE`](LICENSE)). Details: [`LICENSING.md`](LICENSING.md).
