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
- **Desktop (`:desktop:test`)**: Desktop SQLite schema & migrations (including `pdf_drawings` & annotation summaries), DPAPI/vault secret sealing, PDF/EPUB/Paper/highlight/drawing/annotated-export & AI flows (`DesktopV3110Test`), Supertonic 3 ONNX Runtime EN/ES synthesis, math superscript PDF extraction & TTS preference persistence (`DesktopV3120Test`), crash-free shutdown/database close ordering, post-close Flow/SQLite resilience, `file:` URI & Unicode CLI arg resolution, and Linux `AppRun` working-directory crash-log isolation (`DesktopV3121Test`), configurable left column & panel layout, and Local Manga end-to-end integration (`DesktopLocalMangaTest`).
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

## Verification record (v3.12.1)

Verified on **2026-12-28** using Linux x64, JDK 21 (Desktop) / JDK 17 target (Android), Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Android JUnit/Robolectric suite (`:app:testDebugUnitTest`) | **220 passed** across 31 suites; 0 failures, 0 errors, 0 skipped |
| Desktop JVM test suite (`:desktop:test`) | **56 passed** across 7 suites (incl. `DesktopV3121Test`: close-safe SQLite/Flow observers, `DesktopAppContainer.close()` background-coroutine draining, full `DandelionDesktopApp` + PDF/EPUB reader disposal & progress persistence, `file:` URI + decomposed Unicode CLI paths, and Linux `AppRun` working-directory isolation); 0 failures, 0 errors, 0 skipped |
| Android lint (`:app:lintDebug`, `:app:lintVitalRelease`) | **0 errors** |
| Desktop Windows staging & PE verification (`:desktop:stageWindowsLibs` + `package_desktop.py`) | Verified all 97 staged Windows JARs (`3.12.1`) and compiled Go `DandelionReader.exe` launcher flags (`-Xrs`, `-XX:-CreateCoredumpOnCrash`, `-XX:ErrorFile=...\\logs\\hs_err_pid%p.log`) |
| Linux `.AppImage` & `.deb` live verification | Verified `.cfg` JVM options (`-Xrs`, `-XX:-CreateCoredumpOnCrash`, `.deb` `-XX:ErrorFile=/tmp/dandelion-reader-hs_err_pid%p.log`), confirmed `SIGTERM` exits cleanly without invoking shutdown hooks, confirmed deliberate JVM fatal crash writes `hs_err_pid*.log` only into `$XDG_DATA_HOME/DandelionReader/logs/` with zero files or core dumps in the simulated user documents folder |
| Live Android 16 emulator verification (`T3_Pixel_8`, API 36, 1080×2400) | Verified signed R8-minified release APK (`versionCode=49`, `versionName=3.12.1`) installs, launches, and renders Library cleanly with zero runtime errors |
| Release artifacts (`v3.12.1`) | Signed R8-minified Android `.apk`, Linux `.AppImage`, Linux `.deb`, Windows `.exe` installer, and `SHA256SUMS` |

**Scope notes:** Desktop native installers are verified on Linux x64 (`.AppImage` and `.deb`) and cross-staged/compiled for Windows x64 (`.exe` via Go installer stub + bundled Temurin JRE + PDFium natives). Physical high-refresh-rate phone frame timing, One UI icon masking, and private live Calibre-Web/Suwayomi server logins remain outside automated emulator scope. Password-protected PDFs require an unprotected copy.
