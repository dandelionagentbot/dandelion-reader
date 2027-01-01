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
- **Android (`:app:testDebugUnitTest`)**: OPDS metadata/namespaces/series/PDF+EPUB formats, Calibre-Web & Calibre-Web-Automated regular/Magic Shelf OPDS sync, pagination, persistence, and Room v11→v12 migration (`V3130CalibreShelvesTest`), recursive Books local folders, unified Calibre-Web + local folder pull-to-refresh & offline resilience, Room v12→v13 migration, and Manga local comics (CBZ + `ComicInfo.xml`, real RAR4 CBR via `unrar5j`, renamed-ZIP CBR, PDF comics, image-EPUB vs prose-EPUB, subfolder multi-chapter series, and unified Manga refresh in `V3140LocalFoldersAndComicsTest`), pagination, search, reverse-proxy and Tailscale multi-route handling, trusted redirects, authentication failures, TLS verification, unsafe XML, accent-insensitive search, reading geometry/zoom anchors/Paper 4-quadrant mode, PDF & EPUB highlights/comments/drawings/annotated export (`V3110FeaturesTest`), Supertonic 3 Read Aloud manifest/downloader, EN/ES language detection, LaTeX & PDF math speech verbalization, and 2-column math text assembly (`V3120ReadAloudTest`), keyless translation client & fallback chain, local academic paper & EPUB metadata extraction, OpenRouter AI assistant & WASI MicroPython tool calls, app updater SHA-256 verification, Room v1→v13 migrations, durable state, atomic downloads, Suwayomi-Server GraphQL, and Local Manga mode (`LocalMangaModeTest`).
- **Desktop (`:desktop:test`)**: Desktop SQLite schema & migrations (including `local_folders`, `local_folder_entries`, `book_shelves`, `book_shelf_cross_ref`, `pdf_drawings` & annotation summaries), DPAPI/vault secret sealing, Calibre-Web-Automated shelf sync, filtering, server isolation, and cross-restart shelf persistence (`DesktopV3130Test`), Desktop direct-link Books local folders, symlink-cycle safety, zero user file deletion, unified Calibre + folder refresh, cross-restart persistence, and Desktop Manga local comics across CBZ/CBR/PDF/EPUB + watched folders (`DesktopV3140Test`), PDF/EPUB/Paper/highlight/drawing/annotated-export & AI flows (`DesktopV3110Test`), Supertonic 3 ONNX Runtime EN/ES synthesis, math superscript PDF extraction & TTS preference persistence (`DesktopV3120Test`), crash-free shutdown/database close ordering, post-close Flow/SQLite resilience, `file:` URI & Unicode CLI arg resolution, and Linux `AppRun` working-directory crash-log isolation (`DesktopV3121Test`), configurable left column & panel layout, and Local Manga end-to-end integration (`DesktopLocalMangaTest`).
- **Desktop Visual Verification (`:desktop:renderScreenshots`)**: Renders 34 high-resolution (1440×900) headless Compose Skiko screenshots under `docs/screenshots/desktop/` covering Books library, Calibre-Web-Automated shelves, and local book folders (`01-books-library.png`, `30-books-shelf-filtered.png`, `31-books-local-folders.png`, `32-books-settings-local-folders.png`), Left Column customizer, PDF Double Page/PDFium/Fit Width/Fit Height/Paper Mode/Highlights, EPUB spreads & custom `.ttf` fonts, OpenRouter AI settings & assistant panels, local academic paper import, Local & Server Manga modes plus local CBZ/CBR/PDF/EPUB comics & watched folders (`33-manga-local-comics.png`, `34-manga-settings-local-comics.png`), split text translation, drawing tool & pen color picker, annotated/raw export choice dialog, EPUB highlights & drawings, and Supertonic 3 Read Aloud (`28-pdf-read-aloud-download.png`, `29-epub-read-aloud-playing.png`).
- **Windows Classpath Verification (`:desktop:stageWindowsLibs`)**: Stages all Windows runtime JARs and verifies required PDFium, Skiko, ONNX Runtime, `unrar5j`, Mihon `source-api`, `dex2jar`, and icon entries are present.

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

## Verification record (v3.15.0)

Verified on **2027-01-01** using Linux x64, JDK 21 (Desktop) / JDK 17 target (Android), Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Android JUnit/Robolectric suite (`:app:testDebugUnitTest`) | **240 passed** across 34 suites (including `V3150SuwayomiRefreshToggleTest`); 0 failures, 0 errors, 0 skipped |
| Desktop JVM test suite (`:desktop:test`) | **67 passed** across 10 suites (including `DesktopV3150Test`); 0 failures, 0 errors, 0 skipped |
| Android lint & builds (`:app:lintDebug`, `:app:lintVitalRelease`, `:app:assembleDebug`, `:app:assembleDebugAndroidTest`, `:app:assembleRelease`) | **0 errors**; debug, androidTest, and signed R8-minified release APKs built cleanly |
| Desktop visual verification (`:desktop:renderScreenshots`) | Rendered and visually inspected **41** headless Skiko screenshots (incl. `04-manga-library.png`, `06-settings-ocean-theme.png`, `09-epub-reader-custom-ttf-settings.png`, `12-pdf-reader-highlights-palette.png`, `15-ai-openrouter-settings.png`, `22-manga-local-settings.png`, `23-manga-server-settings.png`, `25-pdf-drawing-mode.png`, `32-books-settings-local-folders.png`, `34-manga-settings-local-comics.png`, `36-servers-suwayomi.png`, `39-settings-appearance-hud.png`, `40-manga-reader-quick-options.png`, `41-pdf-reader-quick-options.png`) |
| Windows classpath verification (`:desktop:stageWindowsLibs`) | Verified **98** staged Windows JARs (Skiko, PDFium, ONNX Runtime, `unrar5j`, Mihon `source-api`, `dex2jar`, icons) |
| Live Android 16 emulator verification (`T3_Pixel_8`, API 36, 1080×2400) | Installed signed R8-minified release APK (`versionCode=56`, `versionName=3.15.0`), visually verified aligned Editorial Folio Book & Manga Settings hubs (with matching 3-column reading snapshots), bottom-ruled settings search, Reading sub-screens with live mini-previews, Suwayomi 1×5 uniform Auth picker, live `"Update Suwayomi on pull to refresh"` toggle in both OFF/ON states, Appearance & HUD 2×3 hairline theme picker, EPUB Reader tabbed quick options (`Text`, `Display`, `Tools` with uniform 1×3 reading mode selector), and aligned Manga Reader tabbed quick options (`Display` & `Controls`) |

## Verification record (v3.14.0)

Verified on **2026-12-29** using Linux x64, JDK 21 (Desktop) / JDK 17 target (Android), Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Android JUnit/Robolectric suite (`:app:testDebugUnitTest`) | **238 passed** across 33 suites (incl. `V3140LocalFoldersAndComicsTest`: recursive Books local folders, incremental rescan preserving progress/edited metadata, unified Calibre-Web + local folder pull-to-refresh & offline resilience, Room `MIGRATION_12_13`, CBZ + `ComicInfo.xml`, real RAR4 CBR via `unrar5j` + renamed-ZIP fallback, PDF comics, image-EPUB vs prose-EPUB routing, subfolder multi-chapter natural sort, and unified Manga refresh); 0 failures, 0 errors, 0 skipped |
| Desktop JVM test suite (`:desktop:test`) | **65 passed** across 9 suites (incl. `DesktopV3140Test`: direct-link recursive Books local folders with zero copying, symlink-cycle safety, zero user file deletion, cross-restart persistence, unified Calibre + local folder refresh, Desktop Manga local comics across CBZ/CBR/PDF/EPUB with Skia page decode & native PDFium rendering, watched comic folders, and unified Manga sync); 0 failures, 0 errors, 0 skipped |
| Android lint (`:app:lintDebug`, `:app:lintVitalRelease`) | **0 errors** |
| Desktop visual verification (`:desktop:renderScreenshots`) | Rendered and visually inspected **34** headless Skiko screenshots (incl. `31-books-local-folders.png`, `32-books-settings-local-folders.png`, `33-manga-local-comics.png`, `34-manga-settings-local-comics.png`) |
| Windows classpath verification (`:desktop:stageWindowsLibs`) | Verified **98** staged Windows JARs (Skiko, PDFium, ONNX Runtime, `unrar5j`, Mihon `source-api`, `dex2jar`, icons) |
| Live Android 16 emulator verification (`T3_Pixel_8`, API 36, 1080×2400) | Installed signed R8-minified release APK (`versionCode=53`, `versionName=3.14.0`), visually verified Onboarding `"Local folder"`, SAF recursive folder selection (`DandelionBooks/Botany/` + `DandelionBooks/Essays/Alpine/`), Settings Local folders list, Calibre-Web OPDS fixture connection + **single pull-to-refresh updating BOTH Calibre-Web and newly added local folder PDF**, Manga mode empty state & SAF comic folder scan (`DandelionComics/Wind Valley/` with CBZ, real RAR4 CBR, and PDF), pull-to-refresh discovering newly added CBR & CBZ chapters, and live rendering of both RAR4 `.cbr` and `.pdf` chapters inside `MangaReaderActivity` |

## Verification record (v3.13.2)

Verified on **2026-12-29** using Linux x64, JDK 21 (Desktop) / JDK 17 target (Android), Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Android JUnit/Robolectric suite (`:app:testDebugUnitTest`) | **233 passed** across 32 suites; 0 failures, 0 errors, 0 skipped |
| Desktop JVM test suite (`:desktop:test`) | **61 passed** across 8 suites (incl. expanded `unifiedDesktopIconsMatchAndroidSvgAndBrandMarkRenders` verifying 1024×1024 master artwork, 512×512 Desktop PNG, multi-res 7-entry Windows ICO, synchronized SVG, `DandelionBrandMark` rendering, all 5 Android adaptive foreground mipmap densities `108`–`432` px, and 512×512 Android in-app `dandelion_mark.png`); 0 failures, 0 errors, 0 skipped |
| Android lint (`:app:lintDebug`, `:app:lintVitalRelease`) | **0 errors**, 0 icon/drawable/mipmap warnings |
| Windows classpath verification (`:desktop:stageWindowsLibs`) | Verified 97 staged Windows JARs (Skiko, PDFium, ONNX Runtime, Mihon `source-api`, `dex2jar`, updated icons) |
| Desktop packaging (`tools/package_desktop.py`) | Built & verified Linux `.AppImage`, Linux `.deb` (`3.13.2`), and Windows `.exe` installer (`3.13.2`) |
| Release artifacts (`v3.13.2`) | Signed R8-minified Android `.apk` (`versionCode=52`, `versionName=3.13.2`), Linux `.AppImage`, Linux `.deb`, Windows `.exe` installer, and `SHA256SUMS` |

## Verification record (v3.13.1)

Verified on **2026-12-29** using Linux x64, JDK 21 (Desktop) / JDK 17 target (Android), Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Android JUnit/Robolectric suite (`:app:testDebugUnitTest`) | **233 passed** across 32 suites (incl. expanded `V3120ReadAloudTest` & `PdfMetadataTest`: single-column per-character span reading order, real `valid.pdf` full-line extraction, two-column academic papers with full-width headers/footers, asymmetric/staggered columns, TOC non-splitting, edge-line digit preservation, and two-up `CropBox` clipping); 0 failures, 0 errors, 0 skipped |
| Desktop JVM test suite (`:desktop:test`) | **61 passed** across 8 suites (incl. expanded `DesktopV3120Test`: full single-column PDF & `field-notes.pdf` extraction + speech chunking, two-column paper with full-width title/abstract + footer page-number stripping, two-up `CropBox` clipping, and live Supertonic 3 ONNX EN/ES synthesis); 0 failures, 0 errors, 0 skipped |
| Android lint (`:app:lintDebug`, `:app:lintVitalRelease`) | **0 errors** |
| Windows classpath verification (`:desktop:stageWindowsLibs`) | Verified 97 staged Windows JARs (Skiko, PDFium, ONNX Runtime, Mihon `source-api`, `dex2jar`, icons) |
| Desktop packaging (`tools/package_desktop.py`) | Built & verified Linux `.AppImage`, Linux `.deb` (`3.13.1`), and Windows `.exe` installer (`3.13.1`) |
| Release artifacts (`v3.13.1`) | Signed R8-minified Android `.apk` (`versionCode=51`, `versionName=3.13.1`), Linux `.AppImage`, Linux `.deb`, Windows `.exe` installer, and `SHA256SUMS` |

## Verification record (v3.13.0)

Verified on **2026-12-28** using Linux x64, JDK 21 (Desktop) / JDK 17 target (Android), Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Android JUnit/Robolectric suite (`:app:testDebugUnitTest`) | **226 passed** across 32 suites (incl. `V3130CalibreShelvesTest`: OPDS entry-title navigation parsing, CWA regular & Magic Shelf sync + pagination + root `my_shelves` deduplication + sibling probe fallback + transient-error protection, Room `MIGRATION_11_12`, DataStore `bookSelectedShelfId` persistence, and shelf filtering across Library/Reading/Downloaded); 0 failures, 0 errors, 0 skipped |
| Desktop JVM test suite (`:desktop:test`) | **58 passed** across 8 suites (incl. `DesktopV3130Test`: end-to-end CWA regular/Magic Shelf sync, book filtering, cross-restart `DesktopAppContainer` shelf persistence, deleted-shelf fallback, and multi-server SQLite shelf isolation); 0 failures, 0 errors, 0 skipped |
| Android lint (`:app:lintDebug`, `:app:lintVitalRelease`) | **0 errors** |
| Desktop visual verification (`:desktop:renderScreenshots`) | Rendered and visually inspected 30 headless Skiko screenshots (`01-books-library.png` with editorial shelf strip + clickable Book Details shelves, `30-books-shelf-filtered.png` with active shelf filtering + Filter Inspector Shelf selector) |
| Desktop packaging (`tools/package_desktop.py`) | Built & verified Linux `.AppImage`, Linux `.deb`, and Windows `.exe` installer (`3.13.0`) |
| Live Android 16 emulator verification (`T3_Pixel_8`, API 36, 1080×2400) | Installed signed R8-minified release APK (`versionCode=50`, `versionName=3.13.0`), verified live Room v11→v12 upgrade, connected to Calibre-Web-Automated OPDS fixture server (`tools/calibre_fixture_server.py`), visually verified shelf tab strip, Filter sheet Shelves facet, Book Details clickable Shelves, empty-shelf state, and confirmed selected shelf (`Field Research` & off-screen 4th shelf `Nature Picks (Magic)`) persists and auto-scrolls into view across app close & relaunch |
| Release artifacts (`v3.13.0`) | Signed R8-minified Android `.apk`, Linux `.AppImage`, Linux `.deb`, Windows `.exe` installer, and `SHA256SUMS` |

**Scope notes:** Desktop native installers are verified on Linux x64 (`.AppImage` and `.deb`) and cross-staged/compiled for Windows x64 (`.exe` via Go installer stub + bundled Temurin JRE + PDFium natives). Physical high-refresh-rate phone frame timing, One UI icon masking, and private live Calibre-Web/Suwayomi server logins remain outside automated emulator scope. Password-protected PDFs require an unprotected copy.
