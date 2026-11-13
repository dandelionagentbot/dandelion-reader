# Architecture and design decisions

## App structure

One application module, a library activity and a reader activity. Compose renders the interface; a native `View` owns PDF drawing and gestures. Small activity-scoped ViewModels expose Flow state. The application owns the Room database, preferences, encrypted connection, and repository; no dependency-injection framework is needed.

- `network/`: OPDS parser, catalog traversal, server-address handling, authenticated HTTP.
- `data/`: Room metadata/progress/download records, encrypted connection, DataStore preferences, repository, and PDF worker.
- `reader/`: document geometry, renderer/cache, gesture surface, lifecycle persistence, and controls.
- `ui/`: dark design system, original outline symbols, library, connection, and sheets.

Room is the source of truth for reading progress. It stores a stable server-scoped UUID key, zero-based page, page count, normalized within-page offset, completion, reading mode, and last-read time. Normalized offsets survive changes of width/density. Progress writes are rate-limited by the gesture surface, serialized, and protected against older writes replacing a newer checkpoint. Activity pause, stop, view detachment, and ViewModel teardown flush the latest position. The library suspends its full Room observation while the reader is active.

## OPDS and offline storage

The parser handles Atom namespaces, `xml:base`, relative links, UUIDs, multiple authors, categories, Calibre-Web XHTML descriptions/series, acquisition MIME types, and OpenSearch templates. It rejects DTD and entity declarations, limits XML size/depth/node count, and refuses HTML login pages. Traversal prioritizes Calibre-Web's **advertised** alphabetical catalog and its **advertised** All entry, then follows every `next` link with cycle protection. Other OPDS navigation feeds can be traversed too. No Calibre-Web metadata or reading-progress API is assumed.

Metadata appears in batches and remains available if a later request fails. Only a successful complete catalog traversal marks missing remote books unavailable. Downloaded books remain accessible. Covers are fetched with the same authentication into durable private files, downsampled, and displayed asynchronously through a shared Coil loader with a 10% heap memory-cache ceiling. Cover files are independent of an evictable HTTP image cache.

Local search normalizes accents and case once per query and matches all partial terms across cached metadata. Sparse cached results can be supplemented through the advertised OPDS/OpenSearch template. Author and tag filters use the same cached metadata.

Downloads use unique WorkManager work per book. A worker streams only the selected PDF link into a `.part` file, checks storage/response/byte count/PDF header and EOF, opens the real platform renderer, renders a validation sample, fsyncs, and promotes the file atomically. File promotion and database availability share a mutex with cancellation/removal. A cancelled worker cannot resurrect a removed copy. Retryable interruptions restart safely; successful PDFs are reused. Startup reconciles database records with files and WorkManager state. Sustained transfers are promoted to foreground work after ten seconds, with a cancel action; Android may still defer background work under its own scheduling policy.

## PDF engine

The implementation uses the maintained Android platform `PdfRenderer`, available throughout the supported Android 9+ range. All native PDF access runs on one dedicated background thread; only one native page is open at a time. Adjacent tiles reuse that page's parsed content and decoded-image cache; the page closes when rendering becomes idle or changes pages. The document's size index is O(page count), while bitmap memory is bounded independently of page count.

- Continuous mode uses double-precision document positions and a binary page lookup, with all pages fitted to the same width and narrow gaps.
- Book mode fits each page to the viewport, centers it, and snaps horizontal swipes with `OverScroller`. Page turns are disabled above fitted zoom.
- Two active `MotionEvent` pointer IDs track span and midpoint directly, keeping the document point attached to the fingers as they move. This avoids `ScaleGestureDetector`'s physical minimum-span cutoff, which can end an inward pinch before fitted zoom is reached. Panning is clamped to document/page bounds; returning to minimum zoom restores the fitted geometry. Native `GestureDetector` and `OverScroller` handle taps, single-finger drags, and inertia.
- Low-cost nearby previews cover transitions. Visible 512-pixel tiles render at quantized, zoom-aware resolution. A conflated priority queue discards obsolete work. Preview and tile LRUs share a budget of one-fifth of the heap, clamped to 20–64 MiB; displayed resolution is adjusted to fit the tile budget.
- Renderer, pages, file descriptor, worker, and bitmaps are released on teardown. Construction and cancellation paths also close resources.

The viewer preserves the PDF's original page colors. It contains no editor, annotation, conversion, or text-recoloring subsystem. Password-protected PDFs produce an explicit error instead of an unusable download.

## Security boundary

One approved `(scheme, hostname, port)` is the credential boundary. Every authenticated catalog, cover, search, and PDF request is checked, including every redirect, before credentials are attached. Cross-origin redirects, HTTPS downgrades, and embedded URL credentials are rejected. Same-origin reverse-proxy redirects work. OkHttp uses normal TLS trust and hostname verification; there is no permissive trust manager.

Android network-security configuration must permit dynamic HTTP hosts to support arbitrary private servers. The HTTP client enforces the user's encrypted, per-connection HTTP approval at runtime; there is no unauthenticated alternative client in production. Credentials never appear in URLs, logging interceptors, analytics, or exported state. Passwords are excluded from saved UI bundles. AES-GCM authenticates encrypted connection storage with a non-exportable Android Keystore key. Backups and device transfers exclude application data.

## Design research

Reviewed before implementation, then checked against the selected APIs:

- [Apple Human Interface Guidelines](https://developer.apple.com/design/human-interface-guidelines/), particularly [layout](https://developer.apple.com/design/human-interface-guidelines/layout), [typography](https://developer.apple.com/design/human-interface-guidelines/typography), and [motion](https://developer.apple.com/design/human-interface-guidelines/motion): content hierarchy, alignment, negative space, adaptive text, progressive disclosure, and brief purposeful transitions. These informed the cover-led grid and restrained controls; the implementation uses native Android APIs.
- [Google's Android skills](https://github.com/android/skills): reviewed source and applied the relevant edge-to-edge and Compose performance guidance. No third-party installation script was run. Lifecycle-aware collection, lazy keys/content types, asynchronous images, and main-thread isolation were used.
- [AndroidX PDF releases](https://developer.android.com/jetpack/androidx/releases/pdf), [PdfViewerFragment](https://developer.android.com/reference/androidx/pdf/viewer/fragment/PdfViewerFragment), [PdfView](https://developer.android.com/reference/androidx/pdf/view/PdfView), and [PdfViewerState](https://developer.android.com/reference/kotlin/androidx/pdf/compose/PdfViewerState): reviewed the beta/experimental APIs and controls rather than assuming a horizontal book pager. A custom surface gives both requested modes and exact gesture ownership on Android 9+.
- [Android PdfRenderer](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer): verified seekable local-file ownership, page lifecycle, rendering matrices, and background-thread requirements.
- [Android scale-detector implementation](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android11-release/core/java/android/view/ScaleGestureDetector.java): verified its minimum-span ending behavior during device testing before choosing direct two-finger tracking.
- [PdfiumAndroidKt](https://github.com/johngray1965/PdfiumAndroidKt) and [AndroidPdfViewer](https://github.com/DImuthuUpe/AndroidPdfViewer): reviewed maintained PDFium bindings and viewer controls. The platform engine avoids shipping an additional native PDF engine/ABI matrix while allowing the custom tiled renderer.
- [Calibre-Web OPDS implementation](https://github.com/janeczku/calibre-web/blob/master/cps/opds.py), [index template](https://github.com/janeczku/calibre-web/blob/master/cps/templates/index.xml), and [acquisition template](https://github.com/janeczku/calibre-web/blob/master/cps/templates/feed.xml): confirmed Basic authentication, UUIDs, alphabetical/All navigation, offset pagination, covers, search templates, and format-specific links.
- [Calibre Content Server documentation](https://manual.calibre-ebook.com/server.html): reviewed server access and proxy-prefix considerations. Calibre-Web OPDS remains the production integration.
- [Long-running WorkManager work](https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running) and [Coil image loaders](https://coil-kt.github.io/coil/image_loaders/): checked download lifecycle and shared image-cache configuration.

Pinned stable dependencies form a reproducible, compatible build rather than relying on dynamic versions. The PDF engine is supplied and updated by Android. The original brand combines two open pages with a dandelion stem, seed head, and drifting seed. Full-color and monochrome vectors use the adaptive-icon safe area, including One UI masking; the app's UI symbols are also a small original vector set.
