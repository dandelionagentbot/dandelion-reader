# Testing

## Local unit tests, lint, screenshots, and builds

Run Android and Desktop verification sequentially (avoid running concurrent Gradle invocations on memory-constrained hosts):

```sh
# Android unit tests (Robolectric + SQLite + MockWebServer), lint, and debug APK
ANDROID_HOME=/path/to/android-sdk ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-parallel

# Desktop unit & integration tests, headless Skiko UI screenshots, and Windows runtime staging check
./gradlew :desktop:test :desktop:renderScreenshots :desktop:stageWindowsLibs --no-parallel
```

What the suites cover:
- **Android (`:app:testDebugUnitTest`)**: OPDS metadata/namespaces/series/PDF+EPUB formats, pagination, search, reverse-proxy and Tailscale multi-route handling, trusted redirects, authentication failures, TLS verification, unsafe XML, accent-insensitive search, reading geometry/zoom anchors/Paper 4-quadrant mode, PDF highlights/comments/export, local academic paper & EPUB metadata extraction, OpenRouter AI assistant & WASI MicroPython tool calls, app updater SHA-256 verification, Room v1→v10 migrations, durable state, atomic downloads, Suwayomi-Server GraphQL, and **Local Manga mode** (`LocalMangaModeTest`: default local mode, Mihon v2 protobuf `index.pb` + field `501` `jarUrl` & legacy `index.min.json` parsing, URL normalization, binary `AndroidManifest.xml` AXML decoding, and disabled server actions).
- **Desktop (`:desktop:test`)**: Desktop SQLite schema & migrations, DPAPI/vault secret sealing, PDF/EPUB/Paper/highlight & AI flows, configurable left column & panel layout, and **Local Manga end-to-end integration** (`DesktopLocalMangaTest`: default local mode, disabled server features, local shelves, live Keiyoushi `index.min.json` → `index.pb` fallback, xkcd JAR install/browse/chapters/direct source refresh/Skia image decode, xkcd APK `dex2jar` translation, and live MangaDex search).
- **Desktop Visual Verification (`:desktop:renderScreenshots`)**: Renders 23 high-resolution (1440×900) headless Compose Skiko screenshots under `docs/screenshots/desktop/` covering Books library, Left Column customizer, PDF Double Page/PDFium/Fit Width/Fit Height/Paper Mode/Highlights, EPUB spreads & custom `.ttf` fonts, OpenRouter AI settings & assistant panels, local academic paper import, and Local & Server Manga modes (`04-manga-library.png`, `21-manga-local-extensions.png`, `22-manga-local-settings.png`, `23-manga-server-settings.png`).
- **Windows Classpath Verification (`:desktop:stageWindowsLibs`)**: Stages all Windows runtime JARs and verifies required PDFium, Skiko, Mihon `source-api`, `dex2jar`, and icon entries are present.

Reports: `app/build/reports/tests/testDebugUnitTest/`, `desktop/build/reports/tests/test/`, and `app/build/reports/lint-results-debug.html`.

## Android instrumented & device tests

Connect a device or boot an emulator, then:

```sh
./gradlew :app:assembleDebugAndroidTest connectedDebugAndroidTest
```

Use an emulator or a dedicated test installation. `CoreDeviceTest` exercises real platform PDF rendering, a mixed-size PDF, a 1,000-page document with bounded bitmap-cache assertions, Android Keystore, durable Room state, and Android's XML parser. `ReaderJourneyTest` exercises authenticated HTTP, cover cache, WorkManager downloads, native gestures, reading modes, orientation recreation, offline opening, and local removal/progress retention.

To run the host force-stop persistence check (`RestartCheckpointTest`) and collect artifacts under `artifacts/device/`:

```sh
python3 tools/verify_device.py
# With multiple devices: python3 tools/verify_device.py --serial DEVICE_SERIAL
```

## Reproducible manual Calibre-Web fixture server

```sh
python3 tools/calibre_fixture_server.py --port 8765
```

On an emulator, connect to `http://10.0.2.2:8765/calibre`, with `reader` / `test-password`, explicitly approving HTTP. This server exists only for verification; no fixture endpoint or credentials enter production builds.

## Verification record (v3.10.0)

Verified on **2026-12-26** using Linux x64, JDK 21 (Desktop) / JDK 17 target (Android), Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Android JUnit/Robolectric suite (`:app:testDebugUnitTest`) | **205 passed** across 29 suites; 0 failures, 0 errors, 0 skipped |
| Desktop JVM test suite (`:desktop:test`) | **43 passed** across 4 suites (including live Keiyoushi `index.pb`, xkcd JAR & APK `dex2jar`, and MangaDex search); 0 failures, 0 errors, 0 skipped |
| Android lint (`:app:lintDebug`) | **0 errors** |
| Desktop Windows staging (`:desktop:stageWindowsLibs`) | Verified 96 staged Windows runtime JARs (incl. Mihon `source-api` & `dex2jar`) |
| Desktop visual inspection (`:desktop:renderScreenshots`) | **23/23** high-resolution screenshots rendered and visually inspected (including Local `L` & Server `S` Manga badges, decluttered Browse → Extensions, and Manga settings) |
| Live Android 16 emulator verification (`T3_Pixel_8`, API 36, 1080×2400) | Verified Onboarding, Local Manga default (`L` badge), Manga settings toggle & Server mode (`S` badge), Extension repositories tucked cleanly in Manga settings, real Keiyoushi `index.pb` (1,804 extensions), native Android 16 read-only `DexClassLoader` install of `xkcd` & `MangaDex`, live MangaDex browse/series detail/local library/chapter reader page rendering, and zero server options in Local mode |
| Release artifacts (`v3.10.0`) | Signed R8-minified Android `.apk` (smoke-tested live on Android 16), Linux `.AppImage`, Linux `.deb`, Windows `.exe` installer, and `SHA256SUMS` |

**Scope notes:** Desktop native installers are verified on Linux x64 (`.AppImage` and `.deb`) and cross-staged/compiled for Windows x64 (`.exe` via Go installer stub + bundled Temurin JRE + PDFium natives). Physical high-refresh-rate phone frame timing, One UI icon masking, and private live Calibre-Web/Suwayomi server logins remain outside automated emulator scope. Password-protected PDFs require an unprotected copy.
