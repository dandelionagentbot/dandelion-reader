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
- **Android (`:app:testDebugUnitTest`)**: OPDS metadata/namespaces/series/PDF+EPUB formats, pagination, search, reverse-proxy and Tailscale multi-route handling, trusted redirects, authentication failures, TLS verification, unsafe XML, accent-insensitive search, reading geometry/zoom anchors/Paper 4-quadrant mode, PDF & EPUB highlights/comments/drawings/annotated export (`V3110FeaturesTest`), Supertonic 3 Read Aloud manifest/downloader, EN/ES language detection, LaTeX & PDF math speech verbalization, and 2-column math text assembly (`V3120ReadAloudTest`), keyless translation client & fallback chain, local academic paper & EPUB metadata extraction, OpenRouter AI assistant & WASI MicroPython tool calls, app updater SHA-256 verification, Room v1→v11 migrations, durable state, atomic downloads, Suwayomi-Server GraphQL, and Local Manga mode (`LocalMangaModeTest`).
- **Desktop (`:desktop:test`)**: Desktop SQLite schema & migrations (including `pdf_drawings` & annotation summaries), DPAPI/vault secret sealing, PDF/EPUB/Paper/highlight/drawing/annotated-export & AI flows (`DesktopV3110Test`), Supertonic 3 ONNX Runtime EN/ES synthesis, math superscript PDF extraction & TTS preference persistence (`DesktopV3120Test`), configurable left column & panel layout, and Local Manga end-to-end integration (`DesktopLocalMangaTest`).
- **Desktop Visual Verification (`:desktop:renderScreenshots`)**: Renders 29 high-resolution (1440×900) headless Compose Skiko screenshots under `docs/screenshots/desktop/` covering Books library, Left Column customizer, PDF Double Page/PDFium/Fit Width/Fit Height/Paper Mode/Highlights, EPUB spreads & custom `.ttf` fonts, OpenRouter AI settings & assistant panels, local academic paper import, Local & Server Manga modes, split text translation, drawing tool & pen color picker, annotated/raw export choice dialog, EPUB highlights & drawings, and Supertonic 3 Read Aloud (`28-pdf-read-aloud-download.png`, `29-epub-read-aloud-playing.png`).
- **Windows Classpath Verification (`:desktop:stageWindowsLibs`)**: Stages all Windows runtime JARs and verifies required PDFium, Skiko, ONNX Runtime, Mihon `source-api`, `dex2jar`, and icon entries are present.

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

## Verification record (v3.12.0)

Verified on **2026-12-27** using Linux x64, JDK 21 (Desktop) / JDK 17 target (Android), Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Android JUnit/Robolectric suite (`:app:testDebugUnitTest`) | **220 passed** across 31 suites (incl. `V3120ReadAloudTest`: Supertonic 3 manifest/downloader, EN/ES language detection, LaTeX & PDF math speech verbalization, 2-column superscript/subscript text assembly); 0 failures, 0 errors, 0 skipped |
| Desktop JVM test suite (`:desktop:test`) | **50 passed** across 6 suites (incl. `DesktopV3120Test`: live ONNX Runtime Supertonic 3 EN/ES 44.1 kHz synthesis, PDF superscript extraction, TTS preference persistence); 0 failures, 0 errors, 0 skipped |
| Android lint (`:app:lintDebug`) | **0 errors** |
| Desktop Windows staging (`:desktop:stageWindowsLibs`) | Verified all staged Windows runtime JARs incl. `ai/onnxruntime/OrtEnvironment.class` |
| Desktop visual inspection (`:desktop:renderScreenshots`) | **29/29** high-resolution screenshots rendered and visually inspected (verifying left-sidebar Read Aloud optional Supertonic 3 download prompt and active 10-voice EN/ES player, unified borderless Reading Mode & Page Appearance trays matching Language/App Theme, and decluttered selection bar with icon-only Copy and far-right Close button) |
| Live Android 16 emulator verification (`T3_Pixel_8`, API 36, 1080×2400) | Verified live signed R8-minified release APK: Read Aloud button left of the icon-only Reading Mode button across PDF & EPUB readers, optional Supertonic 3 download bottom sheet, icon-only Reading Mode selector popup, unified borderless Reading Mode & Page Appearance pickers in Settings & Reader Settings, and decluttered PDF text selection bar (no Share/Search, icon-only Copy, Close `X` on far right next to AI) |
| Release artifacts (`v3.12.0`) | Signed R8-minified Android `.apk` (smoke-tested live on Android 16), Linux `.AppImage`, Linux `.deb`, Windows `.exe` installer, and `SHA256SUMS` |

**Scope notes:** Desktop native installers are verified on Linux x64 (`.AppImage` and `.deb`) and cross-staged/compiled for Windows x64 (`.exe` via Go installer stub + bundled Temurin JRE + PDFium natives). Physical high-refresh-rate phone frame timing, One UI icon masking, and private live Calibre-Web/Suwayomi server logins remain outside automated emulator scope. Password-protected PDFs require an unprotected copy.
