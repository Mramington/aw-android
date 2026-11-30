# ActivityWatch Local for Android

Unofficial fork of [ActivityWatch/aw-android](https://github.com/ActivityWatch/aw-android), based on **v0.14.3**, with local-only collection and experimental support for websites inside the **Yandex app** (`com.yandex.searchapp`). The separate Yandex Browser (`com.yandex.browser`) is also recognized.

Package: `net.activitywatch.android.local`; app version: `0.14.3-local2` (code 49); ABI: ARM64; Android 8.0+ (API 26). This fork is separate from the official Play Store/F-Droid app. Existing upstream build/release instructions are preserved in [README.upstream.md](README.upstream.md); use the instructions below for this branch.

## Changes

- Synchronization is disabled in code; `aw_sync` is not bundled. Android backup is disabled.
- WebView serves bundled dashboard assets and restricts resource requests to the built-in HTTP server on loopback. Explicit user taps on external documentation links can still open a browser.
- The bundled WebUI has automatic release checks and external AI summary calls removed; its CSP restricts connections to the same origin.
- Yandex extraction reads known native toolbar resource IDs from the active window. It does not use arbitrary page text as an address. Editing the address, missing fields, stale nodes, or a truncated tree ends the previous public session and skips the sample.
- Known visible incognito indicators suppress collection. URL/title values and complete Accessibility trees are not written to WebWatcher logs.

These are application-level restrictions, not a system firewall or a complete dependency audit. Android's INTERNET permission remains necessary for the local server.

## Validation and limitations

50 selected JVM tests passed, including 15 Yandex-specific cases, URL parsing, session transitions, bounded traversal and local request filtering. The prepared ARM64 APK passed signature/package checks. On-device validation **failed** for the Yandex app `com.yandex.searchapp` version **26.111** on OnePlus 10R / Android 15: the collector stored **0 browser events** after normal test-page navigation. The address was visible on screen, but the inspected full Accessibility tree did not expose it as text/content-description and contained none of the configured toolbar field IDs. Static resource IDs in the APK are therefore insufficient for this UI. This branch does **not** provide working URL/title collection for that tested configuration. Incognito exclusion is not confirmed; zero private events would be inconclusive when normal capture also fails.

Page titles may be unavailable, hidden toolbars may interrupt sessions, and Unicode hostnames without punycode may be skipped. **Complete incognito exclusion is not established**; an unrecognized private-mode layout could be collected as an ordinary page. Do not rely on this experimental integration to exclude private browsing until it has been checked on the actual device. Battery overhead has not been measured. Sessions are persisted when the page/browser changes or the collector leaves the page.

## Build

Requirements: JDK 17, Android SDK platform 36 and build-tools 36.0.0, Python 3, and the Gradle wrapper (8.14). Configure `ANDROID_HOME` or an untracked `local.properties`. No signing key is included.

The native Rust library is **reused, not rebuilt**, from the official v0.14.3 ARM64 APK. It is not checked into this repository. Exact source revisions, checksums and WebUI asset hashes are in [LOCAL_BUILD_PROVENANCE.json](LOCAL_BUILD_PROVENANCE.json).

From the repository root:

```sh
git submodule update --init --recursive mobile/src/main/res/drawable/media
mkdir -p .local-build
curl --fail --location --output .local-build/upstream-arm64.apk \
  https://github.com/ActivityWatch/aw-android/releases/download/v0.14.3/aw-android-arm64-v8a.apk
python3 scripts/prepare-local-native.py .local-build/upstream-arm64.apk
./gradlew :mobile:assembleStandardRelease
```

The extraction script checks both the APK and library SHA-256 before writing the library. Release builds are **unsigned** by default. To sign locally, supply `AW_LOCAL_KEYSTORE` (absolute file path), `AW_LOCAL_STORE_PASSWORD`, `AW_LOCAL_KEY_ALIAS`, and `AW_LOCAL_KEY_PASSWORD` in the build environment. Keep the key and its passwords outside version control. A differently signed APK cannot update an existing installation signed by another key.

Run the selected tests:

```sh
./gradlew :mobile:testStandardReleaseUnitTest \
  --tests '*YandexExtractionTest' --tests '*BrowserSessionTrackerTest' \
  --tests '*UrlExtractionTest' --tests '*AccessibilityNodeTraversalTest' \
  --tests '*LocalRequestPolicyTest'
```

### WebUI source

Runtime assets are included at `mobile/src/main/assets/local-webui`; generated source maps are omitted. The corresponding upstream source commit and local source patch are published so the modified sources can be inspected and rebuilt:

```sh
git clone https://github.com/ActivityWatch/aw-webui.git .local-build/aw-webui
git -C .local-build/aw-webui checkout 911288b3c0d19b48c01c30aa27c8e193ddc4b9de
git -C .local-build/aw-webui submodule update --init --recursive
git -C .local-build/aw-webui apply ../../local-patches/aw-webui.patch
(cd .local-build/aw-webui && make build ON_ANDROID=1)
```

To replace the bundled assets after rebuilding, copy the contents of `.local-build/aw-webui/dist/` into `mobile/src/main/assets/local-webui/`. Asset hashes can vary with build tooling; a byte-for-byte reproducible build is not claimed. Upstream GitHub Actions/release workflows have not been adapted or enabled for this fork.

## License

[MPL-2.0](LICENSE), as upstream. ActivityWatch and WebUI retain their upstream authorship and notices; dependencies retain their respective licenses. This repository contains application sources and generated dashboard assets, not personal activity databases, signing keys, device dumps, or third-party application APKs.
