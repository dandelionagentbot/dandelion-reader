# Architecture and design decisions

## Multi-module structure

Dandelion Reader is a two-module Gradle project sharing core networking, parsing, metadata extraction, AI, EPUB, i18n, vector icons, and the Mihon local extension API between Android and Desktop:

- **`:app` (Android — Kotlin, Jetpack Compose, Room v12, minSdk 28, targetSdk 36)**
  - `MainActivity` hosts Books, Shelfmark, and Manga workspaces; `ReaderActivity` hosts PDF and EPUB readers (`PdfReaderView` native tiled `View` + Compose EPUB reader); `MangaReaderActivity` hosts the multi-chapter Manga/Manhwa/Manhua reader.
  - Activity-scoped ViewModels expose `StateFlow` state backed by Room (`LibraryDatabase` v12), DataStore `Preferences`, Android Keystore connection stores, repositories, and WorkManager (`PdfDownloadWorker`, `MangaDownloadWorker`, `MangaUpdateCheckWorker`).
- **`:desktop` (Windows x64 & Linux x64 — Compose Multiplatform JVM 21, SQLite JDBC, PDFium)**
  - `syncSharedSources` and `syncSharedResources` mirror shared pure-Kotlin/JVM packages from `:app` (`network/`, `ai/`, `translate/`, `epub/`, `localmanga/` except `AndroidExtensionLoader`, `eu/kanade/tachiyomi/**`, `tachiyomi/**`, `mihon/**`, `i18n/`, `Symbols`, `DrawingSupport`, `AnnotationExportDialog`, highlight/paper/metadata helpers, and bundled WASI Python assets).
  - `DesktopDatabase` mirrors Room `LibraryDatabase` v12 in WAL-mode SQLite with reactive `MutableStateFlow` invalidation; `DesktopPreferences` persists JSON settings; `DesktopSecretStore` seals credentials via Windows DPAPI or Linux AES-256-GCM.
  - Desktop UI (`DandelionDesktopApp`) organizes navigation into a configurable, collapsible left column and resizable right-hand book, series, filter, and server-queue inspectors, plus full-window PDF, EPUB, and Manga readers.

## Shared Mihon local manga runtime (`localmanga/`, `eu/kanade/tachiyomi/`, `tachiyomi/`, `mihon/`)

Local Manga mode (`mangaLocalMode = true` by default on both Android and Desktop) embeds a native Mihon 1.6/1.7 compatible `source-api` host runtime so users can add repositories and run extensions directly without a Suwayomi-Server:

- **Repository parsing (`ExtensionRepoParser.kt`)**: Normalizes `https://`, `mihon://`, `tachiyomi://`, and `github.com` URLs; automatically falls back from legacy `index.min.json` to modern Mihon v2 `index.pb` when a feed returns 404; decodes gzipped or raw protobuf catalogs (including field `501` `jarUrl` for pre-built JVM JARs) as well as legacy JSON catalogs.
- **Manifest inspection (`BinaryAxmlParser.kt`)**: Parses Android binary XML (`AndroidManifest.xml`, UTF-8 and UTF-16 string pools) plus plain XML fallbacks to resolve extension package names, `tachiyomi.extension.class`, `tachiyomi.extension.factory`, and `tachiyomi.extension.nsfw` metadata.
- **Host ABI & Network stack (`NetworkHelper.kt`, `MihonInjektBootstrap`)**: Registers `Application`, `NetworkHelper`, and `Json` in `Injekt`; provides `OkHttp 5.3.2` (with Brotli & Zstd), `Jsoup`, `kotlinx-serialization-json`, `RxJava 1.3.8`, `Rhino 1.8.0`, and the three required interceptor classes (`UncaughtExceptionInterceptor`, `UserAgentInterceptor`, `CloudflareInterceptor`) expected by Keiyoushi v1.6+ extensions.
- **Platform extension loaders**:
  - **Android (`AndroidExtensionLoader.kt`)**: Downloads extension APKs into app-private storage, sets files read-only (`setWritable(false)`) to satisfy Android 14–16+ `DexClassLoader` security restrictions, instantiates `Source` / `SourceFactory` classes, and extracts embedded extension icons. `app/proguard-rules.pro` keeps the full Mihon host ABI under R8 minification.
  - **Desktop (`DesktopExtensionLoader.kt` + `desktop/.../android/**` compat shims)**: Prefers pre-built JVM `.jar` artifacts (Mihon v2 field `501`) loaded directly via `URLClassLoader`, with automatic `dex2jar` (`.computeFrames(true)`) DEX-to-JAR translation fallback for legacy APKs. Desktop provides lightweight JVM shims for `android.*` (`Context`, `SharedPreferences`, `Uri`, `TextUtils`, `Base64`, `BitmapFactory`, Skia-backed `ImageDecoder`, `androidx.preference.*`).
- **Unified engine (`LocalMangaEngine.kt`)**: Uses sentinel server ID `LOCAL_MANGA_SERVER_ID = "__local_manga__"` so local library series, shelves/categories, chapters, reading progress, offline downloads, bookmarks, and reading history reuse the same database tables and UI components while cleanly isolating local state from any Suwayomi servers. `MangaRepository` (Android) and `DesktopMangaRepository` (Desktop) route all browse, search, detail, chapter, page, download, migration, and direct source-refresh operations through `LocalMangaEngine` when `mangaLocalMode` is enabled, and disable/hide all Suwayomi server-only features (server downloads, server download queue, server deletion, server refresh).

## Manga, Manhwa & Manhua (Local Mode & Suwayomi-Server)

- **Dual Mode & Visual Indicators**: `MangaModeIcon` (Android) and `DesktopMangaModeIcon` (Desktop) render a corner badge differentiating Local mode (warm **`L`**) from Server mode (accent **`S`**). Extension repositories are tucked inside Manga settings and shown only when Local mode is active.
- **Suwayomi-Server Mode**: When Local mode is toggled off, `SuwayomiClient` syncs categories, library series, chapters, progress, extensions, and server download queues over GraphQL (`/api/graphql`) with None, Basic, UI Login, Simple Login, or Bearer authentication. Offline progress mutations queue in `pending_manga_sync` and flush automatically on reconnect.
- **Manga Reader Engine**: Seamless multi-chapter stream supporting strip-sliced **Webtoon** vertical reading (double-tap and pinch zoom), **Paged (RTL / LTR)**, and **Double Page** spreads, with border cropping, side padding, brightness dimming, preloading, per-series reader overrides, RTL scrubber, page-jump dialog, inline mode switcher, and optional mini-HUD.

## Books: Calibre-Web OPDS, Local PDFs/EPUBs & Shelfmark

- **OPDS & Incremental Sync**: `OpdsParser` handles Atom namespaces, `xml:base`, relative links, UUIDs, multiple authors, tags, Calibre-Web XHTML descriptions/series, dual PDF & EPUB acquisition links, navigation entry titles, and OpenSearch templates while rejecting DTD/entity declarations and HTML login pages. `OpdsClient` discovers and synchronizes Calibre-Web & Calibre-Web-Automated regular shelves (`/opds/shelfindex`, `/opds/shelf/<id>`, root `my_shelves`) and Magic Shelves (`/opds/magicshelfindex`, `/opds/magicshelf/<id>`) into `book_shelves` / `book_shelf_cross_ref`, persisting the user's selected shelf in `Preferences` / `DesktopPreferences` across app restarts. Incremental refresh reuses `ETag` and `Last-Modified` validators.
- **Local Book Import & Metadata Extraction**: Local PDFs and EPUBs (`libraryKey = "__local__"`) are content-hashed for deterministic IDs (`local:<sha256[0..20]>`) and enriched via `LocalBookMetadataExtractor` (XMP, PDF Info, EPUB OPF, first-page academic paper layout/typography heuristics, and identifier-gated arXiv/Crossref lookup) paired with 2:3 archival cover framing (`LocalCoverFraming`).
- **Shelfmark Integration**: `ShelfmarkClient` and `ShelfmarkRepository` provide metadata search, source/format/indexer release filtering, download queueing, live status polling, and dismissal/recovery, matched against the local/Calibre-Web library via `findMatchingLibraryBook`.
- **Downloads**: Streams books into `.part` files, validates PDF/EPUB integrity before atomic promotion, and reconciles missing files on startup without dropping reading progress, bookmarks, or highlights.

## Native PDF & EPUB engines

- **PDF Engine**:
  - **Android**: Platform `PdfRenderer` on a dedicated single background thread with 512 px zoom-quantized tiles, heap-proportional LRU bitmap cache (20–64 MiB), and PDFBox (`pdfbox-android`) for TOC outlines, text search, word/range selection, links, and annotated PDF export.
  - **Desktop**: Native **PDFium** bindings (`DesktopPdfEngine`) for crisp high-DPI rendering paired with Apache PDFBox for TOC, links, text extraction, and annotated export.
  - **Modes & Annotations**: Continuous vertical scroll, Paged LTR, Paged RTL, **Paper** (4-quadrant two-column reading with midline overlap via `PaperReadingLayout`), and Double Page spreads; persistent `pdf_page_cache`, `pdf_crop_cache`, `pdf_bookmarks`, `pdf_highlights` (6 preset colors + live HSV palette + per-highlight comments), and `pdf_drawings` (normalized quadratic Bezier ink strokes with 6 preset colors + live HSV palette + 3 stroke widths + eraser/undo); 4 hue-preserving page themes (*Original*, *Sepia*, *Dark*, *Night*).
- **EPUB Engine (`epub/`)**:
  - Shared ZIP/OPF/NCX/NAV parser, CSS/HTML sanitizer and pagination/column layout engine supporting Foliate-style single-page and two-column spreads, interactive text selection (`EpubAnnotationsUi`), saved highlights/comments and page-anchored freehand drawings (`EpubDrawingOverlay`), hierarchical TOC, page themes, typography controls, and user-imported `.ttf`/`.otf` custom fonts (`EpubCustomFonts`).
- **Keyless Translation & Annotated Export (`translate/`, `PdfAnnotationExporter`, `DesktopPdfAnnotationExporter`, `EpubAnnotationExporter`)**:
  - `TranslationClient` queries free keyless Google Translate endpoints (`clients5.google.com/translate_a/t` primary, `translate.googleapis.com/translate_a/single` fallback, and MyMemory tertiary fallback) with paragraph-aware chunking; `TranslationPanel` renders a shared split input/output UI with persisted source and target language codes.
  - `ExportAnnotationsChoiceDialog` prompts before exporting or sharing any PDF/EPUB to choose either **With annotations** (PDF Highlight/Popup/Ink annotations with explicit `/AP /N` appearance streams; EPUB `<mark>` highlights, inline comments, inline `<svg>` vector drawings, and `META-INF/dandelion-annotations.json` with uncompressed first `mimetype`) or **Raw unedited file**.

## OpenRouter AI Reader Assistant (`ai/`)

- Connects directly from the client to OpenRouter's API using a user-supplied API key stored in encrypted local storage (`openrouter_config.sealed` on Desktop, Keystore on Android) with a filterable file-capable model picker.
- Supports text-selection **Ask AI**, native PDF page-slice or full-document attachments, streaming reasoning traces, LaTeX math rendering, Markdown tables, syntax-highlighted code blocks, rotating web search, and a sandboxed **local MicroPython WASI interpreter** (`run_python`) executed in-process without host filesystem or network access.

## Security boundary

Every configured server (Calibre-Web, Shelfmark, Suwayomi-Server) establishes a strict `(scheme, hostname, port)` credential boundary enforced by `TrustedHttp` on every request and redirect—blocking cross-origin redirects, HTTPS downgrades, and embedded URL credentials. Plain HTTP requires explicit per-route user approval. Credentials are encrypted with Android Keystore AES-GCM, Windows DPAPI, or a local Linux AES-256-GCM vault, passwords never enter `SavedStateHandle` or saved state bundles, and Android sets `allowBackup="false"`. Local Manga extensions run strictly in-app under user-added repositories with read-only APK loading on Android 14+.
