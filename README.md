# Dandelion Reader

A quiet, native **Android, Windows & Linux** reader for **Books (Calibre-Web OPDS, local PDFs & EPUBs, Shelfmark)** and **Manga / Manhwa / Manhua (Local Mihon Extensions & Suwayomi-Server)**—built with Kotlin, Jetpack Compose / Compose Multiplatform, SQLite/Room, native PDFium / Android `PdfRenderer`, and a shared Mihon extension runtime.

Installable releases for **Windows (`.exe` installer)**, **Linux (`.AppImage` & `.deb`)**, and **Android (signed `.apk`)** are available in [GitHub Releases](https://github.com/dandelionagentbot/dandelion-reader/releases).

## Platforms

| Platform | Package | PDF Engine | Manga Runtime | Credential Storage |
| --- | --- | --- | --- | --- |
| **Android** (9+ / API 28–36) | `DandelionReader-Android.apk` | Platform `PdfRenderer` + PDFBox | Native read-only `DexClassLoader` (Android 14–16+ compliant) + Suwayomi GraphQL | Android Keystore AES-256-GCM |
| **Windows** (x64) | `DandelionReader-Setup-Windows-x64.exe` | Native PDFium + PDFBox | Native JVM `.jar` (`URLClassLoader`) + `dex2jar` APK translation + Suwayomi GraphQL | Windows DPAPI |
| **Linux** (x64) | `DandelionReader-Linux-x64.AppImage`, `DandelionReader-Linux-x64.deb` | Native PDFium + PDFBox | Native JVM `.jar` (`URLClassLoader`) + `dex2jar` APK translation + Suwayomi GraphQL | AES-256-GCM local vault |

## Highlights

- **Dual Books & Manga modes** with a first-run onboarding chooser (**Calibre-Web**, **Manga & Manhwa**, **Local PDFs**, or **Shelfmark**) and one-tap switching between Books and Manga.
- **Local-Only Manga Mode (Default) & Suwayomi-Server Mode**
  - **Local Mode (default ON)** runs Mihon / Tachiyomi extensions directly on Android, Windows, and Linux without needing a server.
  - **Unmistakable Mode Badges**: the Manga icon carries a warm **`L`** badge in Local mode and an accent **`S`** badge in Server mode across navigation tabs, mode switchers, and settings so online and offline modes are clear at a glance.
  - **Extension Repositories** (tucked cleanly inside **Manga settings** whenever Local mode is enabled): add Mihon v2 (`index.pb`, including pre-built JVM JAR URLs) or legacy Tachiyomi (`index.min.json` / `index.json`) feeds using `https://`, `mihon://`, `tachiyomi://`, or `github.com` repository URLs.
  - **Full Native Workflow**: install, update, and uninstall extensions in **Browse → Extensions**, browse sources (*Popular*, *Latest*, *Search*), run **Global Search** across installed sources, organize local shelves/categories, migrate entries between installed sources, download chapters offline, and check installed sources directly for new chapters (with optional new-chapter notifications).
  - **Local Comics & Watched Folders (CBZ, CBR, PDF, EPUB)**: import single comic files or add full folders (recursively scanning subfolders) in Manga mode alongside Mihon extensions or Suwayomi-Server. Supports **CBZ**, **CBR** (RAR4 & RAR5 via `unrar5j`, plus renamed-ZIP fallback), **PDF**, image-based **EPUB** comics, and reflowable text/light-novel **EPUB**s (opening natively in the EPUB reader with progress synced back to Manga mode), with `ComicInfo.xml` metadata parsing, natural chapter sorting, automatic subfolder-to-series grouping, and unified pull-to-refresh / Refresh rescanning.
  - **Clean Separation of Server Features**: in Local mode, all server-only actions (server downloads, deleting server downloads, Server Download Queue, Suwayomi server management, and server library refreshes) are hidden/disabled; refreshing rechecks installed sources directly. Toggle **Local mode** off in Manga settings at any time to switch to **Suwayomi-Server** (GraphQL `/api/graphql`, multi-server & backup routes, None/Basic/UI/Simple/Bearer auth, server download queue, and offline progress sync).
- **Manga, Manhwa & Manhua Reader**
  - Seamless multi-chapter **Webtoon** strip-tiled reader with animated tap-centered double-tap zoom and pinch zoom, **Paged (RTL / LTR)**, and **Double Page** spreads, border cropping, side padding, page preloading, per-series reader mode overrides, RTL scrubber, page-jump dialog, inline mode switcher, and **Match Theme / Dark Ink / OLED Black / Soft Gray** backgrounds.
  - Swipe-to-mark-read chapters (with toggleable haptic tick on Android), bulk selection, device download management, and **Incognito mode**.
- **Books Library (Calibre-Web OPDS + Local PDFs & EPUBs)**
  - Multi-server support with backup routes (LAN, Tailscale, public HTTPS), dual-format PDF + EPUB detection, and incremental OPDS sync with `ETag` / `Last-Modified` validators.
  - **Calibre-Web & Calibre-Web-Automated Shelves**: automatically syncs regular, public, and **Magic Shelves** over OPDS (`/opds/shelfindex`, `/opds/magicshelfindex`), displays a one-tap editorial shelf tab strip and searchable shelf filter across Library, Reading, and Downloaded views, lists clickable shelves in book details, and persists the selected shelf across closing and reopening the app.
  - Flexible library views: **List / multi-column grid density**, **Series grouping**, **6 sort orders** (Alphabetical, Last read, Recently added, Author, Series, Unread first), combinable multi-filters (Status, Downloaded, Shelf, Author, Series, Tag), accent-insensitive offline search, and a draggable **fast-scroll thumb** on Android.
  - **Local Book Folders & Unified Refresh**: add local folders (recursively scanning subfolders for **PDFs & EPUBs**) via Android Storage Access Framework or Desktop's direct-link folder watcher (zero file duplication; original files on disk are never deleted). Pulling down to refresh on Android or clicking **Refresh** (`F5` / `Ctrl+R`) on Desktop rescans all added folders **and** updates Calibre-Web OPDS together in a single gesture, with independent error isolation if the server is offline.
  - Import and read local PDFs & EPUBs without connecting a server—automatically extracting bibliographic metadata (titles, multi-column authors, abstracts, venues/publishers, series, tags/keywords, language, ISBNs, and publication years) from XMP, PDF Info, EPUB OPF, first-page paper typography, and identifier-gated arXiv/Crossref lookup, paired with crisp 2:3 archival paper cover framing and editorial fallback covers.
- **Shelfmark Browse Integration (Books mode)**
  - Search books across configured metadata providers, inspect native PDF/EPUB releases by source, format, and indexer, monitor live download activity, and retry failed downloads on alternate providers.
  - **"In library"** badges on matching titles, automatic incremental OPDS refresh when downloads complete, and one-tap **Open in Library**.
- **Native PDF & EPUB Readers**
  - **PDF Reader**: **Continuous**, **Paged (LTR / RTL)**, **Paper** (4-part two-column quadrant reading mode: left column top/bottom then right column top/bottom for 4× crisp zoomed scientific papers), and **Double Page** spreads (with auto double-page on wide screens/landscape), native PDFium (Desktop) / tiled `PdfRenderer` (Android), Fit Width / Fit Height zoom presets, automatic white-margin cropping, brightness dimming, and **4 Page Themes** (*Original*, *Sepia*, *Dark*, *Night*).
  - **Persistent PDF & EPUB Highlights, Comments, and Freehand Drawings**: saved locally in SQLite/Room (`pdf_highlights` & `pdf_drawings`) with **6 preset colors + live HSV color palette** for both the **Highlighter** and **Drawing Pen** inside reader settings, stroke width presets, pen/eraser/undo toolbar, optional notes/comments per highlight, tap-to-recolor/comment/copy/delete, dedicated Highlights panel/list, in-document text search, text selection, internal/external links with return pill, Table of Contents & Bookmarks, and jump-to-page dialog.
  - **Keyless Split Text Translation**: select any text in a PDF or EPUB and tap **Translate** to open a clean Google-Translate-style split panel (language selector bar above side-by-side editable input and live translated output boxes), powered by free keyless translation endpoints with locally persisted input/output languages and zero language-pack downloads.
  - **Offline Read Aloud (Supertonic 3 + LaTeX Math Speech)**: optional on-demand download (~383 MB, SHA-256 verified, removable anytime) directly from the reader sidebar (Desktop) or bottom bar (Android) to read PDFs and EPUBs aloud completely offline with **10 natural bilingual voices** (`F1`–`F5`, `M1`–`M5`) in **English and Spanish**, adjustable playback speed (`0.8×`–`1.6×`), automatic page/chapter turning, and spoken verbalization of inline/display LaTeX & PDF mathematical notation.
  - **Annotated or Raw Export & Share (PDF & EPUB)**: exporting or sharing a PDF or EPUB prompts whether to include your annotations (**comments, highlights, and drawings** embedded natively as PDF Highlight/Popup/Ink annotations or EPUB `<mark>` + inline comments + `<svg>` drawings) or export the **raw unedited file**.
  - **EPUB Reader**: reflowable Foliate-style single-page and two-column spread reader, interactive text selection, saved highlights & freehand drawings, hierarchical TOC, page themes, typography & spacing controls, and **custom `.ttf` / `.otf` font import**.
- **OpenRouter AI Reader Assistant (PDF & EPUB)**
  - Optional AI assistant configured with your own **OpenRouter API key** and file-capable model picker in Settings (encrypted at rest).
  - Highlight any passage and tap **Ask AI**, attach current page ranges or full PDFs as native document context, stream reasoning traces, render LaTeX math, Markdown tables, and syntax-highlighted code blocks, and let the model execute sandboxed calculations via an embedded **local MicroPython WASI interpreter** or rotating web search.
- **Desktop Workspace & Global Comfort**
  - **Configurable Desktop Layout**: resizable left navigation column (collapsible to a 68 dp icon rail, show/hide & reorder buttons, panel-size reset) and resizable right-hand book/series/filter inspectors; all Book & Manga downloads save cleanly under **`Documents/DandelionReader`** (`Books/` and `Manga/`).
  - **6 App Themes**: *Green*, *Purple*, *OLED Black*, *Dark*, *Ocean Dark*, and *Light*.
  - **Bilingual Localization**: **English** and **Español (España)** (Castilian Spanish) across Android and Desktop.
  - **Reading Comfort & Updates**: hardware volume-key page turning (Android), subtle always-on mini-HUD (page, clock, battery), chapter-swipe haptics, unified **Reading Statistics & History** across Books and Manga, Android 14+ **Predictive Back**, and **in-app GitHub Releases updater** with SHA-256 verification.

## Build and install

### Android
Open this folder in Android Studio with **JDK 17+**, **Android SDK 36**, and **Build Tools 36.0.0** installed. The Gradle wrapper is included.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release builds use R8 minification and resource shrinking (with ProGuard keep rules preserving the Mihon host ABI for dynamically loaded extensions); provide signing credentials via `signing.properties`, `~/.config/dandelion-reader/signing.properties`, or `DANDELION_*` environment variables when building a signed release APK (`./gradlew :app:assembleRelease`). Use the same signing key for updates to retain local data.

### Windows & Linux Desktop
- **Windows Installer:** Download `DandelionReader-Setup-Windows-x64.exe` from Releases and double-click to install into `%LOCALAPPDATA%\Programs\DandelionReader` with Start Menu & Desktop shortcuts and Apps & Features uninstall support. No Java installation required.
- **Linux Universal Executable:** Download `DandelionReader-Linux-x64.AppImage`, make it executable (`chmod +x DandelionReader-Linux-x64.AppImage`), and run it on any distro.
- **Linux Debian / Ubuntu Installer:** Download `DandelionReader-Linux-x64.deb` and install with `sudo apt install ./DandelionReader-Linux-x64.deb`.
- **Run from source (Windows / Linux / macOS, JDK 21):**
  ```sh
  ./gradlew :desktop:run
  ```
- **Build release packages from source:**
  ```sh
  python3 tools/package_desktop.py --out-dir dist   # Linux AppImage, .deb, and Windows .exe installer
  ./gradlew :desktop:packageDeb                     # Debian/Ubuntu .deb on Linux
  ./gradlew :desktop:packageMsi                     # Windows .msi on Windows
  ```

## Connect & Configure

- **Local Manga Mode (Default)**: Open **Manga settings → Extension repositories**, add a Mihon (`index.pb`) or Tachiyomi (`index.min.json`) repository URL, then install sources from **Browse → Extensions**.
- **Suwayomi-Server**: Toggle **Local mode** off in **Manga settings** and connect via GraphQL (`/api/graphql`) with None, Basic, UI Login, Simple Login, or Bearer auth and optional backup routes.
- **Calibre-Web**: Enter one or more server routes (base URL or OPDS URL, including custom ports, reverse-proxy prefixes, or Tailscale names) and credentials. Plain HTTP requires explicit per-route approval before credentials are sent.
- **Shelfmark**: Connect with your Shelfmark server URL and API key to browse metadata, pick releases, and track ingest into Calibre-Web-Automated.
- **Local Books**: Open any PDF or EPUB directly from Android's document picker/share sheet or Desktop's **Import PDF / EPUB** action.
- **OpenRouter AI**: Add your OpenRouter API key and choose a model in **Settings → AI Reader Assistant**.

## Documentation & Security

- [Architecture and design](docs/architecture.md) — module structure, shared Mihon runtime, PDF/EPUB/Manga engines, AI tooling, and security boundaries.
- [Testing and verification](docs/testing.md) — Android & Desktop unit/integration suites, headless screenshot rendering, device journeys, and verification records.
- [Desktop database guide](docs/desktop-database.md) — SQLite schema, file paths, and cross-machine progress sync recipes for Linux and Windows.
- Master icon artwork and branding variants live in [branding](branding); [tools/generate_branding.py](tools/generate_branding.py) and `./gradlew :desktop:generateWindowsIcon` reproduce the Android adaptive/monochrome icons and Desktop PNG/ICO/SVG assets.

Credentials are encrypted via Android Keystore AES-GCM, Windows DPAPI, or a local Linux AES-256-GCM vault and strictly origin-isolated per service. Metadata, covers, downloads, extensions, and reading history stay local with `allowBackup="false"` on Android, zero analytics, and no extra backend. Password-protected PDFs require an unprotected copy.
