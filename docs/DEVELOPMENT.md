# Developing Wrappli

How the project is put together and how to build it. For what the app does, see the
[README](../README.md); for releases, [RELEASING.md](RELEASING.md).

## The idea

Every website becomes its own APK with its own package name, and so its own Linux user ID. The
APK is not compiled on the phone: a small prebuilt template app is copied, patched, signed and
installed by the manager.

## Modules

| Module | What it is |
|---|---|
| `shell/` | The template app: one activity with a full-screen WebView, no Compose. The only AndroidX piece is SwipeRefreshLayout. |
| `manager/` | Wrappli itself (Jetpack Compose). Embeds the built shell APK and creates, edits and updates the apps. |
| `apkengine/` | Pure JVM library, no Android dependencies: patches the template, aligns the zip and signs it. |
| `webmanifest/` | Pure JVM library: reads a site's HTML and Web App Manifest into the app's details. |

The two JVM libraries hold the logic that needs the most tests, so they are tested fast on the
JVM, without an emulator.

The manager's build depends on `:shell:assembleRelease`; the unsigned release APK of the shell is
copied into the manager's generated assets as `template.apk`. Nothing generated is committed.

## How an app is made

1. **Read the site** (`webmanifest`): the page, its `<link rel="manifest">`, the manifest's name,
   colors, icons, start address, scope, shortcuts, share target and link handlers; the page's own
   title, icons and theme color when there is no manifest. Sites that refuse a plain request are
   read with a hidden WebView. Sites the manager cannot reach at all (a VPN, a login) are read
   later by the app itself, which reports to the manager.
2. **Patch the template** (`apkengine`, with [ARSCLib](https://github.com/REAndroid/ARSCLib)):
   package name, label, version, link host and link schemes in the binary manifest; every
   attribute that starts with the template's package name is renamed, so two apps never
   conflict. Icons are replaced byte for byte; the app's settings go into `assets/wrapp.json`.
3. **Align and sign**: `resources.arsc` stored and 4-byte aligned, then signed v2 + v3 with
   [apksig](https://android.googlesource.com/platform/tools/apksig).
4. **Install** with `PackageInstaller`. Updates use the same key and a higher version code, so
   each app keeps its data; as the installer of record, the manager updates without a prompt.

## The signing key

One EC P-256 key signs every app. It must be exportable (for backups), so it cannot live in
Android Keystore itself: it is kept as a PKCS#12 encrypted with AES-256-GCM under a Keystore key
(StrongBox when available). Backups re-wrap it under the user's password (PBKDF2-HMAC-SHA256).

## Manager and apps talking

- **App → manager:** a `ContentProvider` in the manager. The provider checks the caller's signing
  certificate; the app checks that the provider belongs to the manager whose certificate hash is
  in its `wrapp.json`.
- **Manager → app:** the manager finds its apps through an intent filter with a manager-specific
  action (no `QUERY_ALL_PACKAGES`), and asks an app to read its site through an explicit broadcast.

## Push notifications

WebView has neither the Notification API nor Web Push, so the apps provide them:

- **The page** gets `Notification`, `PushManager` and `registration.pushManager` from a
  document-start script (shell `WebPush`), talking to the app through a web message listener
  limited to the app's own origins. Subscribing asks the user per site (`SitePermissions`).
- **The address** comes from a UnifiedPush distributor. The manager is one, for its own apps only
  (`PushDistributorReceiver`, callers checked by signature): `MozillaPush` keeps one WebSocket
  (`TinyWebSocket`) to Mozilla's autopush server, in a foreground service that runs only after the
  user turned it on (`PushSetupActivity`) and while some app is registered. Unlike other
  distributors it passes on the `Encryption` / `Crypto-Key` headers, so the older `aesgcm` format
  can be read as well as `aes128gcm` (`WebPushCrypto`, pure JVM, tested with RFC 8291's example).
- **A message** arrives as a broadcast (`PushReceiver`), is decrypted, and is posted to the site's
  own service worker by a hidden WebView (`PushDelivery`). The service worker's script is fetched
  by the app with a small part in front of it (recognized by the `Service-Worker: script` request
  header), which turns its `push`, `notificationclick` and `pushsubscriptionchange` events and
  `showNotification` / `clients.openWindow` into the app's own (requests to `/__wrappli__/…`
  that the app answers itself).
- The manager's **Notifications** screen lists the registrations; "Stop" ends one and blocks the
  site in that app.

## Ad blocking, reader view, zoom

- **Ad blocking** is off until the user turns it on in the manager (`AdBlock`). The lists are the ones
  RethinkDNS offers: its public catalog (`serverless-dns/blocklists`, `config.json`) names each list
  and where it is published; the chosen lists are downloaded only on turn-on, on "Choose lists" and on
  "Update now". Domain lists (hosts, domains, wildcard, plain `||domain^`) become `domains.bin`
  (`DomainSet`: sorted 64-bit hashes, looked up for the host and every domain above it); EasyList's
  page rules (and its list for the phone's language) become `filters.txt` (`AdFilters`, the part of
  the Adblock Plus syntax a WebView can use). `ShellLinkProvider` hands both files to the apps as
  read-only descriptors; an app maps the domains and parses the rules once per run, refuses matching
  requests in `shouldInterceptRequest` and hides ad boxes with a style sheet (shell `AdBlocker`). The
  app's own site is never blocked by a domain list; each app can turn blocking off in its menu.
- **Reader view** (shell `Reader`) runs Mozilla's Readability (`assets/reader/`, Apache-2.0) on a copy
  of the page and shows the article in `ReaderActivity`, a WebView without scripts.
- **Text and zoom** (shell `TextAndZoom`): text size per app, pinch to zoom always on, and "Force
  allow zoom", which takes `user-scalable` / `maximum-scale` out of the viewport and lets one-way
  `touch-action` areas pinch too.

## Build

Builds run in a container (`docker/builder.Containerfile`: a JDK and the Android command-line
tools). Gradle caches and the debug keystore live in a volume, so the debug signature stays the
same between builds.

```
# the image, once (or after changing the Containerfile)
podman build -t localhost/wrapp-builder - < docker/builder.Containerfile

scripts/gradle assembleDebug     # manager/build/outputs/apk/debug/manager-debug.apk
scripts/gradle test              # unit tests: manifest parsing and the APK engine
```

Versions are pinned in `gradle/libs.versions.toml`; the Gradle wrapper is checked by checksum.

## Tests

- `webmanifest`: HTML and manifest fixtures (relative URLs, missing fields, maskable icons,
  fallbacks, bad JSON).
- `apkengine`: run against the real built template: package and label changed, no template
  package name left, icons and settings replaced, alignment, `ApkVerifier` v2 + v3, deterministic
  output, and `aapt2 dump badging` when the SDK is present.
- On a phone: by hand.

## Conventions

- Class names in the shell manifest are fully qualified, never relative: the manifest's package
  attribute is rewritten for every app.
- The apps make no network requests of their own beyond the site, and the manager none beyond the
  sites the user asks it to read and the daily check for a new release (`SelfUpdate`, can be turned
  off). No Google Play Services, no analytics.

## Sharing an app as a link

`ShareLink` writes an app's name, address and settings after the `#` of a link to
https://wrappli.wzmn.net/app/. Android opens such links in Wrappli without asking: the site's
`.well-known/assetlinks.json` names the release certificate. Phones without Wrappli get a page that
leads to installing it.

Links come from strangers: `ShareLink.read` takes only known settings, checks their values, and never
takes the app lock, link schemes or addresses of other sites. User scripts are sent only when the sender ticks it, as addresses; they are
downloaded and added only when the receiver ticks it too.
