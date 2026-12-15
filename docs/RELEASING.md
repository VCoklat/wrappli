# Releasing Wrappli

Channels, in order: **GitHub Releases** (Obtainium) → **F-Droid** (with reproducible builds) →
**Accrescent**. All three should ship the *same* signed APK, so users can move between them.

## Why the signature matters more than usual

Users can only update Wrappli with an APK signed by the same key. On top of that, Wrappli keeps the
on-device key that signs all of the user's apps in its own private storage. If a user installs a
differently-signed Wrappli, they must uninstall the old one first — and with it goes that key, so
**none of their apps can be updated again**. Therefore:

- One release key, kept safe and backed up, used for every channel.
- F-Droid must publish *our* signed APK (reproducible build), not one signed with F-Droid's key.

## One-time setup

1. **Release key** (the owner creates and keeps it; never commit it):

   ```
   keytool -genkeypair -v -keystore wrappli-release.jks -alias wrappli \
     -keyalg EC -groupname secp256r1 -validity 36500 -dname "CN=Wrappli"
   ```

   Keep it outside the repository, with a backup elsewhere.
2. **A properties file next to the keystore** (outside the repository):

   ```
   storeFile=wrappli-release.jks
   storePassword=...
   keyAlias=wrappli
   keyPassword=...
   ```

   Point `WRAPPLI_KEYSTORE` at it when building; `scripts/gradle` mounts only that file and the
   keystore it names, read-only. Without it, the release APK is unsigned.

   ```
   WRAPPLI_KEYSTORE=/path/to/wrappli-release.properties scripts/gradle :manager:assembleRelease
   ```

   (A `keystore.properties` in the project root, git-ignored, works too.)
3. Certificate SHA-256, for F-Droid's `AllowedAPKSigningKeys`:

   ```
   $ANDROID_HOME/build-tools/36.0.0/apksigner verify --print-certs wrappli-0.1.0.apk
   ```

## Every release

1. Set `versionCode` (+1) and `versionName` in `manager/build.gradle.kts`.
2. Add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` (≤ 500 characters).
3. Unit tests and the release build:

   ```
   scripts/gradle test :manager:assembleRelease
   ```

4. **Smoke test the shrunk build** on a phone. R8 may break code that is reached by reflection;
   the `smoke` build type is the release build as a separate app (`net.wzmn.wrappli.smoke`), so it
   installs next to an existing Wrappli:

   ```
   scripts/gradle :manager:assembleSmoke
   adb install manager/build/outputs/apk/smoke/manager-smoke.apk
   ```

   Create an app for a site you do not already have (e.g. example.org), open it, edit it, remove
   it; then uninstall the smoke app.
5. **Reproducibility check**: build twice from a clean tree and compare. (2026-11-27: two clean
   builds in the builder container gave identical APKs. F-Droid's build server is a different
   environment; its own check is the real test.)

   ```
   scripts/gradle clean :manager:assembleRelease && sha256sum manager/build/outputs/apk/release/*.apk
   ```

6. Tag `v<versionName>`, push, and create a GitHub release with the APK named
   `wrappli.apk`. Always this name, and the only APK: the share page links to
   `releases/latest/download/wrappli.apk`, F-Droid's `Binaries:` line expects it, and with two
   APKs Obtainium would ask which one to take.
7. Publishing the release starts the **Verify release** workflow
   (`.github/workflows/verify-release.yml`): it builds the tag without the signing key in the same
   container, checks with `apksigcopier` that the released APK is that build plus our signature,
   and attests the released APK (`gh attestation verify wrappli.apk --repo arikw/wrappli`).
   If it fails, the release is not reproducible: find out why before the next one. It can be run
   again by hand for any tag (Actions → Verify release → Run workflow).

## Obtainium

Users add `https://github.com/arikw/wrappli`. Obtainium picks the APK from the latest release.

## F-Droid

1. The metadata F-Droid shows lives in this repository: `fastlane/metadata/android/` (title,
   descriptions, changelogs, icon; screenshots go in `images/phoneScreenshots/`).
2. Open a merge request to [fdroiddata](https://gitlab.com/fdroid/fdroiddata) adding
   `metadata/net.wzmn.wrappli.yml`; the draft is [`docs/fdroid/net.wzmn.wrappli.yml`](fdroid/net.wzmn.wrappli.yml).
3. Things F-Droid reviewers will check, and where we stand:
   - Free license (GPL-3.0-or-later) and free dependencies only: yes (see `LICENSING.md`).
   - No Google Play Services, Firebase, analytics, trackers: none.
   - Builds from source with Gradle: yes. The manager build first builds the `shell` template and
     embeds it; nothing prebuilt is committed.
   - `REQUEST_INSTALL_PACKAGES` / `REQUEST_DELETE_PACKAGES`: needed, it is the app's purpose (as in
     other F-Droid apps that install APKs).
   - Possible anti-feature discussion: none expected.
4. Reproducible builds settings already in place: pinned versions (`gradle/libs.versions.toml`,
   Gradle wrapper with checksum), `vcsInfo` off, dependency-info block off, fixed zip timestamps
   in the engine.

## Accrescent

Accrescent installs from APK sets made from an Android App Bundle (`bundleRelease` + bundletool),
signed with the same release key. To do when we get there:

```
scripts/gradle :manager:bundleRelease
```

then follow Accrescent's developer console instructions for uploading the APK set.
