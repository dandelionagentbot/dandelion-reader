# Architecture and design decisions

## App structure

Single Android application module with one primary Compose activity (`MainActivity`) and two dedicated reader activities (`ReaderActivity` for PDFs, `MangaReaderActivity` for Manga/Manhwa/Manhua). Compose drives the entire UI and Manga reader; a native Android `View` (`PdfReaderView`) owns tiled PDF drawing, link hit-testing, and direct multi-touch gestures. Activity-scoped ViewModels expose `StateFlow` state backed by the application-owned Room database, DataStore preferences, encrypted connection stores, and repositories.

- `network/`: OPDS parser & catalog client, Shelfmark REST client, Suwayomi-Server GraphQL client, multi-route address handling, and origin-checked authenticated HTTP (`TrustedHttp`).
- `data/`: Room database (`LibraryDatabase` v5: books, progress, downloads, reading sessions, PDF page/crop caches, PDF bookmarks, manga categories/series/chapters/pending sync), Keystore-backed connection stores (`SecureConnectionStore`, `SecureShelfmarkStore`, `SecureSuwayomiStore`), DataStore `Preferences`, repositories, and WorkManager workers (`PdfDownloadWorker`, `MangaDownloadWorker`, `MangaUpdateCheckWorker`).
- `reader/`: `ReadingGeometry`, tiled `PdfEngine` & `PdfReaderView`, `PdfMetadata` (TOC, links, text search & selection via PDFBox), `MangaTiling` (strip slicing, border cropping, double-page pairing, bounded bitmap LRU), `ReaderMiniHud`, and reader activities/ViewModels.
- `ui/`: 6-theme `DandelionTheme` (`AppPalette` + `Ink`), original outline vector `Symbols`, `OnboardingScreen` + `AnimatedOverlayScreen` / `PredictiveBackContainer`, `FastScroller`, Books library & sheets, Shelfmark Browse/Releases/Activity sheets, and Suwayomi Manga library/updates/browse/extensions/migrate/detail screens.

Room is the source of truth for reading progress and unified reading sessions (`reading_sessions` records both Book and Manga sessions, respecting Manga Incognito mode). Progress writes are rate-limited, serialized, and flushed on pause, stop, view detachment, and ViewModel teardown.

## Books: Calibre-Web OPDS, Local PDFs & Shelfmark

- **OPDS & Incremental Sync**: `OpdsParser` handles Atom namespaces, `xml:base`, relative links, UUIDs, multiple authors, tags, Calibre-Web XHTML descriptions/series, acquisition links, and OpenSearch templates while rejecting DTD/entity declarations and HTML login pages. Incremental refresh reuses `ETag` and `Last-Modified` validators.
- **Library Display & Filtering**: `LibraryViewModel` combines reactive Room streams with persisted DataStore display preferences (`bookGridColumns`, `bookSort`, `bookSortAscending`, `bookGroupBySeries`) and SavedStateHandle multi-filters (status, downloaded-only, author, series, tag, search text).
- **Shelfmark Integration**: `ShelfmarkClient` and `ShelfmarkRepository` provide metadata search, source/format/indexer release filtering, download queueing, live status polling (active only while downloads are in progress), and dismissal/recovery. `findMatchingLibraryBook` matches Shelfmark entries to Calibre-Web books to surface **"In library"** badges, automatically trigger an incremental OPDS sync on download completion, and offer one-tap **Open in Library**.
- **Downloads**: WorkManager streams selected PDFs into `.part` files, validates headers/EOF and renders a verification sample with `PdfRenderer` before atomic promotion under a mutex shared with cancellation/removal.

## PDF engine

Uses Android's platform `PdfRenderer` on a dedicated single background thread (one open native page at a time), paired with PDFBox (`com.tom-roush:pdfbox-android`, excluding BouncyCastle) for TOC outlines, text search, word/range selection, and PDF link annotations.

- **Reading Modes**: Continuous vertical scroll (double-precision coordinates + binary page lookup), Paged LTR, Paged RTL, and Double Page spreads (with optional landscape auto-pairing and RTL spread ordering).
- **Tiling & Caching**: Visible 512 px tiles render at quantized zoom-aware resolution within a bounded heap-proportional LRU cache (20–64 MiB), bridged by low-cost page previews. Measured page dimensions and white-margin crop bounds persist in Room (`pdf_page_cache`, `pdf_crop_cache`).
- **Page & App Theming**: `PageThemeFilter` applies hue-preserving `ColorMatrix` filters (*Original*, *Sepia*, *Dark*, *Night*). Selection highlights, search matches, and drag handles dynamically follow the active `AppPalette`.
- **Gestures & Controls**: Direct two-finger pointer tracking (`MotionEvent` pointer IDs) keeps zoom anchored between fingers down to `1.0x`. Optional tap zones, optional hardware volume-key navigation, live TOC scrubber context, RTL scrubber mirroring, inline mode popover, and an optional always-on mini-HUD (page, clock, battery).

## Manga, Manhwa & Manhua (Suwayomi-Server)

- **Sync & Offline**: GraphQL client (`SuwayomiClient`) syncs categories (shelves), library series, chapter lists, reading/bookmark state, and extensions against Suwayomi-Server v2.x. Offline progress mutations queue in `pending_manga_sync` and flush automatically on reconnect.
- **Reader Engine**: Seamless multi-chapter stream supporting strip-sliced **Webtoon** vertical reading (with animated tap-centered double-tap zoom and mid-scroll pinch zoom), **Paged (RTL / LTR)**, and **Double Page** spreads. Includes border cropping, side padding, brightness dimming, preloading, RTL scrubber, page-jump dialog, inline mode popover, optional volume-key navigation, and optional mini-HUD.
- **Navigation & Craft**: Overlay screens (`MangaSeriesDetailScreen`, `SourceBrowseScreen`, `MangaMigrateScreen`) use `AnimatedOverlayScreen` transitions (respecting system animator scale) and Android 14+ `PredictiveBackContainer` gestures. Chapter rows support swipe-to-mark-read with toggleable haptic feedback (`CLOCK_TICK`), and long lists/grids include a draggable fast-scroll thumb.

## Security boundary

Every configured server establishes a strict `(scheme, hostname, port)` credential boundary enforced by `TrustedHttp` on every request and redirect (blocking cross-origin redirects, HTTPS downgrades, and embedded URL credentials). Plain HTTP requires explicit per-route user approval. Credentials are encrypted with non-exportable Android Keystore AES-GCM keys, passwords never enter SavedStateHandle or bundles, and `allowBackup="false"` keeps private app data off backups and device transfers.
