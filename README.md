# Wrappli

Turn websites into standalone Android apps, each one a real, separate app.

Share a link to Wrappli (or type an address), check the name, icon and color it read from the
site, and tap **Create app**. Wrappli builds the app right on your phone and installs it. No
computer, no server, no account.

## Screenshots

<p><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1_home.png" width="140" alt="Your apps"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2_new_app.png" width="140" alt="New app"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3_app_menu.png" width="140" alt="An app and its menu"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4_edit.png" width="140" alt="Edit an app"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5_icon_color.png" width="140" alt="Choosing the icon's background"></p>

## Why separate apps

To Android, every app Wrappli creates is a different app. That is what makes it more than a
home-screen shortcut:

- **Its own network route.** Firewalls and VPN apps that work per app (RethinkDNS, for example)
  can send each site through a different connection, such as work sites through the work VPN.
- **Its own storage.** Sign-ins and site data of one app are invisible to the others and to your
  browser. Your browser can stay in incognito while these apps stay signed in.
- **Copies.** A second app for the same site, for a second account.

## Features

**Creating apps**
- Reads the site's Web App Manifest: name, colors, icons (maskable preferred, SVG drawn too),
  start address, scope, shortcuts, share target and link handlers. Falls back to the page's own
  site name, title, icons and theme color.
- Sites behind a browser check are read with a hidden browser
  engine. Sites Wrappli cannot reach at all (behind a VPN or a login) still get an app; once
  opened, the app reads its own site and offers the real name and icon. A shared link's title and
  picture are used when nothing better is found.
- Edit an app any time: name, address, colors, icon (from the site or the gallery), icon
  background (previewed on the icon itself), icon size and shape, removal of the image's own
  background, and a color laid over the image (whole image, all but its lightest or darkest
  color, all but one color you pick, or Photoshop-like blends). Your own choices are never
  overwritten by the site.
- New apps are offered for the home screen; **Copy** makes a second, separate app of the same site
  (another account).
- Your apps in Wrappli as a list or a grid of icons; touch and hold one for its menu, or drag it
  to rearrange. A home screen widget, **Wrappli apps**, with all of them, the ones you use most
  first.

**Inside each app**
- A header bar with the page title or address, or a floating menu button you can drag to any
  edge, or full screen. The menu: reload, reader view,
  **find in page**, copy link, share, open in the browser, home, text and zoom, site permissions,
  and the app's **Settings**.
- **User scripts** per app, like Greasemonkey or Tampermonkey: add a script from a link, from a
  file, or by sharing its page on Greasy Fork to Wrappli. Each app has its own scripts; turn them
  on or off, check for updates, see their code. The common `GM_*` functions are supported.
- **App lock**: an app can ask for your fingerprint, face or screen lock before it opens, and
  hides its preview in recent apps. Turning the lock off asks for it too.
- Pull to refresh, a loading line, the back button, long press on links and images (open, copy,
  share), site shortcuts on a long press of the app icon, and the app in Android's Share menu when
  the site accepts shares.
- Links that open a new window: to the same site, another screen of the app; to another site, a
  pop-up over it (sign-in through other sites works), with its own pull to refresh and an
  **Open in browser** button.
- Links to the site from other apps open in its app (**Link handling**), and so do the
  site's own kinds of links (for example Telegram's `tg:` links). The app also takes the other
  addresses its site names, and ones you add; a switch per address, and a note when Android's
  own setting differs.
- Touch and hold an app's icon for **Settings**, straight to its settings in Wrappli.
- A tapped link to another site that an app on your phone opens (maps, videos, another Wrappli
  app) asks whether to open it there or stay; **Links in other apps** in Wrappli's menu keeps
  your choice for each app.
- File uploads (Android's picker), downloads (saved to Downloads).
- Full-screen video, and optionally a floating video window (picture-in-picture) when you leave
  the app during a full-screen video.
- Background play: sound keeps playing with the screen off, with Android's media controls on the
  lock screen and in the notification shade. Can be turned off per app.
- Camera, microphone, location and protected content (DRM): only after the site asks and you
  allow it, per site ("every visit" or "this time"), with a list in the menu to take it back.
  Each kind can be turned off for the whole app.
- **Notifications**, also while the app is closed: sites that offer push notifications can send
  them once you allow it (per site). Wrappli asks once to listen in the background: it keeps one
  connection to Mozilla's push server (the one Firefox uses) for all your apps, and each message
  is encrypted for the app on your phone. Wrappli's **Notifications** screen shows which apps send
  them, when they last did, and stops any of them. A notification can also be turned off for a
  whole app in its settings.
- **Reader view** on pages with an article: the text and pictures alone, in plain type, with
  larger or smaller text (Mozilla's Readability, the code behind Firefox's Reader View).
- **Text and zoom** per app: text size of pages, and pinch to zoom on every site, also where the
  site turns zooming off.
- **Ad and tracker blocking**, off until you turn it on: the lists RethinkDNS offers (its
  recommended ones to start, or any you choose from its catalog), plus EasyList's page rules to
  hide the empty spaces ads leave. Wrappli downloads the lists only when you turn this on, choose
  lists or tap **Update now**. Each app can turn it off for its site from its menu.
- Theme per app (like the phone, light or dark) and darkening of sites without a dark design.
- Connection safety: plain `http://` is blocked or upgraded to https, unless you allow it for the
  app (everywhere or on the local network only). For a site with a certificate the phone does not
  trust, a clear dialog: go back, open in the browser, continue this time, or always trust that
  certificate (and be told if it ever changes). Certificate authorities you installed on the phone
  are trusted.
- Sites are told the app is Chrome on a phone (or, if you choose, a desktop computer).
- **20 languages.** Wrappli and its apps follow the phone's language, or the one you choose for
  Wrappli and for each app.

**Keeping apps up to date**
- When a new Wrappli version changes the app template, **Update all** rebuilds every app in one go.
  Updates install over the existing apps, so data and logins are kept. Each app also shows a
  waiting update itself (a dot on its menu, or a pop-up without a header) and updates in place.
- When a site changes its name or icon, Wrappli offers the change; nothing is rebuilt without you.
- Password-protected backup and restore of the signing key and all app settings, to a file you
  choose; Android's own backup (Seedvault) is supported too, end-to-end encrypted only. After a
  restore, the apps are listed and installed again in one go.

## What these apps are not

They are WebView apps, not full Progressive Web Apps:

- **Notifications only from sites that send them.** A site must offer push notifications itself
  (Telegram Web does, for example). Some sites offer them only in a desktop browser, and Gmail's
  mobile site has none. Background sync, badging and similar PWA APIs are not available.
- Shared files are not passed to sites yet, only text and links.
- Not yet: sites that ask for a password in a browser dialog (HTTP authentication).
- The floating video window does not work well with every site.

## The signing key: back it up

All your apps are signed on the phone with one key that Wrappli creates. Android only accepts an
update signed with the same key. **If the key is lost (Wrappli uninstalled, phone reset without a
backup), your apps can never be updated again**: only removed and created anew, losing their
data. So make a backup: Wrappli's menu → **Backup…** saves the key and the settings of all your
apps in one password-protected file; **Restore…** on a new phone brings them back and installs the
apps again. Sign-ins and site data stay inside each app and are not in the backup.

## Install

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/arikw/wrappli"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="54"></a>

- **Obtainium**: tap the button on your phone, or add `https://github.com/arikw/wrappli` in
  Obtainium; it installs and updates Wrappli from the releases here.
- **F-Droid**: planned.

Android 10 or later. No Google Play Services, no analytics, no telemetry: Wrappli only connects to
the sites you ask it to read.

### The APK is built from this code

For every release, GitHub builds Wrappli from the release's source code on its own servers and
checks that the APK in the release is exactly that build, apart from its signature (the result is
on the **Verify release** run in the Actions tab). GitHub then signs a statement that this APK
was built from that commit. To check an APK you downloaded, with the
[GitHub CLI](https://cli.github.com/):

```
gh attestation verify wrappli-<version>.apk --repo arikw/wrappli
```

## For developers

How it is built: [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md). Releases:
[`docs/RELEASING.md`](docs/RELEASING.md). Contributions: [`CONTRIBUTING.md`](CONTRIBUTING.md).

## License

Copyright (C) 2026 Arik W. (https://wzmn.net)

Free software under the **GNU General Public License v3.0 or later** ([`LICENSE`](LICENSE)). A
commercial license is available on request: [open an issue](https://github.com/arikw/wrappli/issues).
Details: [`LICENSING.md`](LICENSING.md).
