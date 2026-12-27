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
- **Android (`:app:testDebugUnitTest`)**: OPDS metadata/namespaces/series/PDF+EPUB formats, pagination, search, reverse-proxy and Tailscale multi-route handling, trusted redirects, authentication failures, TLS verification, unsafe XML, accent-insensitive search, reading geometry/zoom anchors/Paper 4-quadrant mode, PDF & EPUB highlights/comments/drawings/annotated export (`V3110FeaturesTest`), keyless translation client & fallback chain, local academic paper & EPUB metadata extraction, OpenRouter AI assistant & WASI MicroPython tool calls, app updater SHA-256 verification, Room v1→v11 migrations, durable state, atomic downloads, Suwayomi-Server GraphQL, and Local Manga mode (`LocalMangaModeTest`).
- **Desktop (`:desktop:test`)**: Desktop SQLite schema & migrations (including `pdf_drawings` & annotation summaries), DPAPI/vault secret sealing, PDF/EPUB/Paper/highlight/drawing/annotated-export & AI flows (`DesktopV3110Test`), configurable left column & panel layout, and Local Manga end-to-end integration (`DesktopLocalMangaTest`).
- **Desktop Visual Verification (`:desktop:renderScreenshots`)**: Renders 27 high-resolution (1440×900) headless Compose Skiko screenshots under `docs/screenshots/desktop/` covering Books library, Left Column customizer, PDF Double Page/PDFium/Fit Width/Fit Height/Paper Mode/Highlights, EPUB spreads & custom `.ttf` fonts, OpenRouter AI settings & assistant panels, local academic paper import, Local & Server Manga modes, and v3.11.0 split text translation, drawing tool & pen color picker, annotated/raw export choice dialog, and EPUB highlights & drawings (`24-pdf-translate-panel.png`, `25-pdf-drawing-mode.png`, `26-export-annotations-prompt.png`, `27-epub-annotations-and-drawings.png`).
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

## Verification record (v3.11.1)

Verified on **2026-12-27** using Linux x64, JDK 21 (Desktop) / JDK 17 target (Android), Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Android JUnit/Robolectric suite (`:app:testDebugUnitTest`) | **213 passed** across 30 suites (incl. `V3110FeaturesTest`: keyless translation fallback chain, drawing codec/colors, Room v10→v11 migration, PDF & EPUB annotated export); 0 failures, 0 errors, 0 skipped |
| Desktop JVM test suite (`:desktop:test`) | **47 passed** across 5 suites (incl. `DesktopV3110Test`: `pdf_drawings` DB & summaries, preference persistence, distinct Highlighter/Draw/HighlightsList icons, borderless color pickers, PDFium-verified annotated PDF & EPUB export, raw byte equality); 0 failures, 0 errors, 0 skipped |
| Android lint (`:app:lintDebug`) | **0 errors** |
| Desktop Windows staging (`:desktop:stageWindowsLibs`) | Verified 96 staged Windows runtime JARs |
| Desktop visual inspection (`:desktop:renderScreenshots`) | **27/27** high-resolution screenshots rendered and visually inspected (verifying distinct broad chisel-marker Highlighter vs. upright fountain-pen-nib Drawing icons pinned permanently on every PDF & EPUB left sidebar, containerless color pickers with expandable custom HSV wheel, and refined Display settings) |
| Live Android 16 emulator verification (`T3_Pixel_8`, API 36, 1080×2400) | Verified distinct fountain-pen nib icon in reader top bar, redesigned containerless Reader Settings sheet (both collapsed and expanded inline HSV spectrum), live keyless translation (`English (auto) → Spanish`), freehand PDF & EPUB drawing + undo, and annotated PDF & EPUB export to `Downloads/Dandelion` |
| Release artifacts (`v3.11.1`) | Signed R8-minified Android `.apk` (smoke-tested live on Android 16), Linux `.AppImage`, Linux `.deb`, Windows `.exe` installer, and `SHA256SUMS` |

**Scope notes:** Desktop native installers are verified on Linux x64 (`.AppImage` and `.deb`) and cross-staged/compiled for Windows x64 (`.exe` via Go installer stub + bundled Temurin JRE + PDFium natives). Physical high-refresh-rate phone frame timing, One UI icon masking, and private live Calibre-Web/Suwayomi server logins remain outside automated emulator scope. Password-protected PDFs require an unprotected copy.
