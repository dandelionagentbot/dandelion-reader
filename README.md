# Dandelion Reader

A quiet, native **Android, Windows & Linux** reader for **Books (Calibre-Web OPDS, local PDFs & Shelfmark)** and **Manga / Manhwa / Manhua (Suwayomi-Server)**—built with Kotlin, Jetpack Compose / Compose Multiplatform, SQLite/Room, and native PDF rendering.

Installable releases for **Windows (`.exe` installer)**, **Linux (`.AppImage` & `.deb`)**, and **Android (signed `.apk`)** are available in [GitHub Releases](https://github.com/dandelionagentbot/dandelion-reader/releases).

## Highlights

- **Dual Books & Manga modes** with a first-run onboarding chooser (**Calibre-Web**, **Suwayomi-Server**, **Local PDFs**, or **Shelfmark**) and one-tap switching between Books and Manga.
- **Books Library (Calibre-Web OPDS + Local PDFs)**
  - Multi-server support with backup routes (LAN, Tailscale, public HTTPS) and incremental OPDS sync with `ETag` / `Last-Modified` validators.
  - Flexible library views: **List / 2–4 column grid density**, **Series grouping**, **6 sort orders** (Alphabetical, Last read, Recently added, Author, Series, Unread first), combinable multi-filters (Status, Downloaded, Author, Series, Tag), offline search, and a draggable **fast-scroll thumb**.
  - Import and read local device PDFs & EPUBs (`OpenDocument`, `ACTION_VIEW`, `ACTION_SEND`) without connecting a server—automatically extracting rich bibliographic metadata (titles, multi-column authors, abstracts, venues/publishers, series, tags/keywords, language, ISBNs, and publication years) from XMP, PDF Info, EPUB OPF, first-page paper typography, and identifier-gated arXiv/Crossref lookup, paired with crisp 2:3 archival paper cover framing and editorial fallback covers.
- **Shelfmark Browse Integration (Books mode)**
  - Search books across configured metadata providers, inspect native PDF/EPUB releases by source, format, and indexer, monitor live download activity, and retry failed downloads on alternate providers.
  - **"In library"** badges on matching titles, automatic incremental OPDS refresh when downloads complete, and one-tap **Open in Library**.
- **Native Tiled PDF Reader**
  - **Continuous**, **Paged**, **Paper** (4-part two-column reading mode: left column top/bottom then right column top/bottom for 4× crisp zoomed pages), and **Double Page** modes (plus auto double-page spreads in landscape), direct two-finger pinch zoom & pan, automatic white-margin cropping, brightness dimming, and **4 Page Themes** (*Original*, *Sepia*, *Dark*, *Night*).
  - **Persistent local PDF highlighting** saved in SQLite/Room with **6 preset colors + live HSV color palette** inside Reader Settings, tap-to-recolor/copy/delete highlights, a dedicated Highlights list, in-document text search, long-press text selection, PDF internal/external links with return pill, Table of Contents & Bookmarks sheet (auto-scrolled to active section), live TOC context while scrubbing, inline mode switcher, and jump-to-page dialog.
- **Suwayomi-Server Manga, Manhwa & Manhua Mode**
  - Synced Suwayomi shelves/categories (create/show/hide shelves, multi-server & backup routes, Basic/Bearer/None auth), Updates feed with optional **new-chapter notifications**, Sources & Global Search, Extensions manager, and Entry Migration.
  - Seamless multi-chapter **Webtoon** strip-tiled reader with animated tap-centered double-tap zoom, **Paged (RTL / LTR)**, and **Double Page** spreads, RTL scrubber, page-jump dialog, inline mode switcher, and **Match Theme / Dark Ink / OLED Black / Soft Gray** backgrounds.
  - Swipe-to-mark-read chapters (with toggleable haptic tick), bulk selection, device & server download queues, and **Incognito mode**.
- **Global Comfort, Themes, Languages & Reading Stats**
  - **6 App Themes**: *Green*, *Purple*, *OLED Black*, *Dark*, *Ocean Dark*, and *Light*.
  - **Language picker** in Global settings supporting **English** and **Español (España)** (Castilian Spanish) across both Android and Desktop.
  - Global toggles for **hardware volume-key page turning**, **subtle always-on mini-HUD** (page, clock, battery), **chapter-swipe haptics**, and **in-app GitHub Releases updater** with SHA-256 verification and automatic restart.
  - Unified **Reading Statistics & History** across Books and Manga (total time, 7-day chart, streaks, recent sessions), smooth animated screen transitions, and Android 14+ **Predictive Back** support.

## Build and install

### Android
Open this folder in Android Studio with **JDK 17+**, **Android SDK 36**, and **Build Tools 36.0.0** installed. The Gradle wrapper is included.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release builds use R8 minification and resource shrinking; provide signing credentials via `signing.properties` or `DANDELION_*` environment variables when building a signed release APK (`./gradlew :app:assembleRelease`).

Use the same signing key for updates to retain local data.

### Windows & Linux Desktop
The `:desktop` module shares the networking stack and vector symbols with Android, moves all navigation and action controls into a **configurable left column** (width presets, icon rail, show/hide & reorder buttons), encrypts credentials with **Windows DPAPI** (AES-256-GCM on Linux/macOS), and saves all Book & Manga downloads under **`Documents\DandelionReader`** (`~/Documents/DandelionReader` on Linux).

- **Windows Installer:** Download `DandelionReader-Setup-Windows-x64.exe` from Releases and double-click to install into `%LOCALAPPDATA%\Programs\DandelionReader` with Start Menu & Desktop shortcuts and Windows Apps & Features uninstall support. No Java installation required.
- **Linux Universal Executable:** Download `DandelionReader-Linux-x64.AppImage`, make it executable (`chmod +x DandelionReader-Linux-x64.AppImage`), and run it on any distro.
- **Linux Debian / Ubuntu Installer:** Download `DandelionReader-Linux-x64.deb` and install with `sudo apt install ./DandelionReader-Linux-x64.deb`.
- **Run from source (Windows / Linux / macOS, JDK 21):**
  ```sh
  ./gradlew :desktop:run
  ```
- **Build native packages from source:**
  ```sh
  ./gradlew :desktop:packageDeb   # Debian/Ubuntu .deb on Linux
  ./gradlew :desktop:packageMsi   # Windows .msi on Windows
  ```

## Connect

- **Calibre-Web**: Enter one or more server routes (base URL or OPDS URL, including custom ports, reverse-proxy prefixes, or Tailscale names) and credentials. Plain HTTP requires explicit per-route approval before credentials are sent.
- **Shelfmark**: Connect with your Shelfmark server URL and API key to browse metadata, pick releases, and track ingest into Calibre-Web-Automated.
- **Suwayomi-Server**: Connect via GraphQL (`/api/graphql`) with None, Basic, or Bearer auth and optional backup routes.
- **Local PDFs**: Open any PDF directly from Android's document picker or share sheet.

## Security & Architecture

See [architecture and design](docs/architecture.md) and [testing](docs/testing.md) for rendering design, security boundaries, test commands, and verification notes. Original editable logo variants live in [branding](branding); [tools/generate_branding.py](tools/generate_branding.py) reproduces their VectorDrawable and adaptive/themed icon assets.

Credentials are encrypted via Android Keystore AES-GCM and strictly origin-isolated per service. Metadata, covers, downloads, and reading history stay in app-private storage with `allowBackup="false"`, zero analytics, and no extra backend. Password-protected PDFs require an unprotected copy.
