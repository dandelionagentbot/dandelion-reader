# Dandelion Reader — Desktop Database Guide (Linux & Windows)

This document explains how Dandelion Reader's desktop SQLite database and local application data work on **Linux** and **Windows**, with a focus on **manually syncing reading progress, bookmarks, highlights, and reading history** between machines.

---

## 1. File Locations

Dandelion Reader stores its database, caches, preferences, local Mihon extensions, custom fonts, and encrypted credentials in a per-user application data directory, separate from downloaded books and manga.

### Database Path

| OS | Default Database Path | Environment Variable Override |
| --- | --- | --- |
| **Linux** (AppImage, `.deb`, source) | `~/.local/share/DandelionReader/library.db` | `$XDG_DATA_HOME/DandelionReader/library.db` (used if `XDG_DATA_HOME` is set and non-blank) |
| **Windows** (`.exe` / `.msi` / source) | `%LOCALAPPDATA%\DandelionReader\library.db` (typically `C:\Users\<User>\AppData\Local\DandelionReader\library.db`) | Falls back to `%USERPROFILE%\AppData\Local\DandelionReader\library.db` if `LOCALAPPDATA` is unset |

### Other Files in the App Data Directory

| Path | Purpose | Safe to sync across OSes? |
| --- | --- | --- |
| `library.db` (+ `library.db-wal`, `library.db-shm`) | SQLite 3 database (books, progress, bookmarks, highlights/comments, sessions, local & Suwayomi manga library) | **Merge specific tables** (do not blindly overwrite across OSes — see §3) |
| `preferences.json` | App theme, language, reader defaults, `mangaLocalMode` (default `true`), sidebar layout, OPDS `ETag`/`Last-Modified` validators | Mostly portable, though `syncKey`/`mangaSyncKey` depend on server IDs |
| `local-manga/` | Local Manga Mode repositories (`repos.json`), installed extensions metadata (`installed.json`), cached catalog (`catalog.json`), and downloaded `.jar`/`.apk` artifacts (`extensions/`) | `repos.json` is portable; reinstall extensions from repositories rather than syncing OS-specific cache paths |
| `fonts/` | User-imported custom EPUB `.ttf` / `.otf` font files | **Yes** |
| `secrets/` | Encrypted credentials (`calibre_connections.sealed`, `shelfmark_connection.sealed`, `suwayomi_connections.sealed`, `openrouter_config.sealed`, plus `.vault.key` on Linux) | **No.** Windows uses Win32 DPAPI (tied to that Windows user/machine); Linux uses AES-256-GCM with `.vault.key` |
| `covers/` | Cached cover images | **No.** Referenced by OS-specific absolute paths in the DB |
| `render-cache/`, `manga-cache/` | Temporary render and image caches | **No.** Regenerated automatically |

### Downloads Directory (Separate from App Data)

- **Linux:** `~/Documents/DandelionReader/Books/` and `~/Documents/DandelionReader/Manga/`
- **Windows:** `<User Documents>\DandelionReader\Books\` and `<User Documents>\DandelionReader\Manga\` (resolved via Win32 `FOLDERID_Documents`, so OneDrive-redirected `Documents` folders are respected)

---

## 2. SQLite Engine, WAL Mode, and Lifecycle Rules

Desktop uses `sqlite-jdbc` (`org.xerial:sqlite-jdbc`) with these PRAGMAs enabled on open:

```sql
PRAGMA journal_mode = WAL;
PRAGMA synchronous = NORMAL;
PRAGMA foreign_keys = ON;
```

Two rules are **critical** before reading or writing `library.db` externally:

1. **Always close Dandelion Reader first.**
   - The app keeps one JDBC connection open for its entire lifetime and refreshes the UI using in-memory reactive signals (`MutableStateFlow`), **not** filesystem watchers. External SQLite edits made while the app is running will not appear in the UI and can be overwritten or conflict with active writes.
2. **Account for WAL companion files (`library.db-wal` and `library.db-shm`).**
   - Because WAL mode is enabled, recent progress writes may still sit in `library.db-wal` until checkpointed.
   - **Never copy only `library.db`** while `library.db-wal` exists and is non-empty.
   - Before copying `library.db` to another machine, close the app and either:
     - Checkpoint into the single `.db` file:
       ```sh
       sqlite3 library.db "PRAGMA wal_checkpoint(TRUNCATE);"
       ```
     - Or create a clean single-file snapshot with SQLite's online backup command:
       ```sh
       sqlite3 library.db ".backup library-snapshot.db"
       ```

---

## 3. Why You Should Merge Tables Instead of Copying `library.db` Whole

If you replace a Windows `library.db` with a Linux `library.db` (or vice versa), several columns contain **OS-specific absolute paths**:

- `downloads.path` (e.g., `/home/alice/Documents/DandelionReader/Books/Dune.pdf` vs `C:\Users\alice\Documents\DandelionReader\Books\Dune.pdf`)
- `books.coverPath` and `manga_series.coverPath`
- `manga_chapters.localPath`

On startup, Dandelion Reader runs download reconciliation: any row in `downloads` with `state = 'ready'` whose `path` does not exist on disk is automatically removed from `downloads` (your `progress`, `pdf_bookmarks`, and `pdf_highlights` rows are left intact). Syncing only the progress and annotation tables avoids breaking local download paths and cover paths.

---

## 4. How IDs Work (Matching Books & Manga Across Linux & Windows)

All `sha256_hex(...)` hashes below are lowercase 64-character hex SHA-256 digests of UTF-8 bytes.

### A. Local PDFs & EPUBs (`libraryKey = '__local__'`)

When you import a local PDF or EPUB on either Linux or Windows, Dandelion hashes the **raw file contents**:

```text
libraryKey = "__local__"
book.id    = "local:" + sha256_hex(file_bytes)[0..19]   (first 20 hex chars)
```

- **Result:** If the exact same PDF or EPUB file is imported on both Linux and Windows, `book.id` is **100% identical** on both machines, regardless of filename or folder path.

### B. Calibre-Web OPDS Books (`libraryKey != '__local__'`)

When a Calibre-Web server is first added, Dandelion derives its server `id` (`libraryKey`) from the **initial primary OPDS endpoint URL** (with any trailing `/` removed):

```text
libraryKey = sha256_hex(endpoint.trimEnd('/'))
book.id    = sha256_hex(libraryKey + "|" + remoteId)
```

where `remoteId` is the Atom `<entry><id>` returned by Calibre-Web (typically `urn:uuid:<uuid>`, falling back to the first acquisition `href` or cover `href` if `<id>` is absent).

- **Important:** If you configured Linux with `https://books.example.com/opds` and Windows with `http://192.168.1.50:8083/opds` as their **initial** server address, each machine will have a **different `libraryKey`** and therefore a **different `book.id`** — even if you later added the other URL as a backup route.
- **How to keep `book.id` identical:** Add the server on both machines using the **exact same primary URL** first (then add LAN/Tailscale backup routes afterwards).
- **How to sync if `libraryKey` differs:** Match books across databases using `books.remoteId` (e.g., `urn:uuid:...`) and map `remote.progress.bookId` to the target machine's `main.books.id` (see §6, Scenario B).

### C. Local Manga Mode & Suwayomi-Server Manga (`manga_series` & `manga_chapters`)

- **Local Manga Mode (default):** Uses the fixed sentinel server ID `serverId = '__local_manga__'`. Series and chapter `remoteId` values are deterministic hashes derived from `(sourceId, remoteUrl)`, so the same series and chapter from the same Mihon extension produce identical IDs across Linux, Windows, and Android:
  ```text
  serverId          = "__local_manga__"
  manga_series.id   = "__local_manga__:" + remoteId
  manga_chapters.id = "__local_manga__:ch:" + remoteId
  ```
- **Local Comics (`__local_comic__`):** Single-file imports (stored in `Documents/DandelionReader/Manga/Local/`) and direct-linked watched comic folders (`local_folders` with `scope = 'manga'` and `local_folder_entries`) use `serverId = '__local_comic__'`, coexisting alongside both Local Mode and Suwayomi-Server libraries.
- **Local Book Folders:** Watched book folders are stored in `local_folders` (`scope = 'books'`) and `local_folder_entries`, direct-linking PDFs & EPUBs in place without copying or deleting user files on disk.
- **Suwayomi-Server Mode:** Reading progress syncs automatically through **Suwayomi-Server** via GraphQL (`updateChapter`), with offline edits queued in `pending_manga_sync`. IDs are:
  ```text
  serverId          = sha256_hex("suwayomi:" + endpoint.trimEnd('/'))   # without /api/graphql
  manga_series.id   = serverId + ":" + remoteId                          # e.g. "<hash>:42"
  manga_chapters.id = serverId + ":ch:" + remoteId                       # e.g. "<hash>:ch:105"
  ```

---

## 5. Database Schema Reference (Room v10 Parity)

Desktop's schema mirrors Android Room `LibraryDatabase` v10 (without Room's `room_master_table`). Although `PRAGMA foreign_keys = ON` is executed, the table DDL does not declare `FOREIGN KEY` constraints — inserting a `progress`, `pdf_bookmarks`, or `pdf_highlights` row before its `books` row exists will succeed and link automatically once that book is synced or imported with the matching `bookId`.

### Tables Relevant to Reading Progress & Annotations Sync

#### 1. `progress` — PDF / EPUB Reading Progress (Primary Sync Target)

```sql
CREATE TABLE IF NOT EXISTS progress (
    bookId    TEXT PRIMARY KEY NOT NULL,
    page      INTEGER NOT NULL DEFAULT 0,
    pageCount INTEGER NOT NULL DEFAULT 0,
    offset    REAL NOT NULL DEFAULT 0,
    mode      TEXT NOT NULL DEFAULT 'CONTINUOUS',
    started   INTEGER NOT NULL DEFAULT 1,
    finished  INTEGER NOT NULL DEFAULT 0,
    lastRead  INTEGER NOT NULL DEFAULT 0
);
```

| Column | Type / Values | Notes |
| --- | --- | --- |
| `bookId` | `TEXT` (PK) | Matches `books.id` |
| `page` | `INTEGER` | **0-based** page/chapter index (`0` = page 1 in UI, `pageCount - 1` = last page) |
| `pageCount` | `INTEGER` | Total pages (or EPUB spine items) |
| `offset` | `REAL` | Fractional vertical scroll offset within `page` (`0.0` to `1.0`), or quadrant offset in `PAPER` mode (`0.0`, `0.25`, `0.50`, `0.75`) |
| `mode` | `TEXT` | One of `'CONTINUOUS'`, `'BOOK'` (Paged LTR), `'BOOK_RTL'` (Paged RTL), `'PAPER'` (4-part two-column), `'DOUBLE_PAGE'`. Invalid values fall back to `'CONTINUOUS'` |
| `started` | `INTEGER` (`0`/`1`) | Book shows under **Reading** when `started = 1 AND finished = 0` |
| `finished` | `INTEGER` (`0`/`1`) | Set automatically when reaching the final page |
| `lastRead` | `INTEGER` | Unix epoch timestamp in **milliseconds** |

**Key behaviors to know:**
- **Last-write-wins:** `saveProgress()` checks `SELECT lastRead FROM progress WHERE bookId = ?` and ignores updates where `existing.lastRead > new.lastRead`.
- **How "Mark as unread" works:** Executes `DELETE FROM progress WHERE bookId = ?`. There is **no tombstone column** — upsert-only merges will restore a book marked unread on Machine A from Machine B unless you track deletions externally.

#### 2. `pdf_bookmarks` — Per-Book PDF Bookmarks

```sql
CREATE TABLE IF NOT EXISTS pdf_bookmarks (
    bookId    TEXT NOT NULL,
    page      INTEGER NOT NULL,
    label     TEXT NOT NULL DEFAULT '',
    createdAt INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (bookId, page)
);
```

- `page` is **0-based**; `createdAt` is Unix epoch **milliseconds**.

#### 3. `pdf_highlights` — Persistent Multi-Color PDF Highlights & Comments

```sql
CREATE TABLE IF NOT EXISTS pdf_highlights (
    id        TEXT PRIMARY KEY NOT NULL,
    bookId    TEXT NOT NULL,
    page      INTEGER NOT NULL,
    colorArgb INTEGER NOT NULL,
    text      TEXT NOT NULL DEFAULT '',
    comment   TEXT NOT NULL DEFAULT '',
    rectsJson TEXT NOT NULL,
    createdAt INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS index_pdf_highlights_bookId ON pdf_highlights(bookId);
CREATE INDEX IF NOT EXISTS index_pdf_highlights_bookId_page ON pdf_highlights(bookId, page);
```

- `id` is a UUID string; `page` is **0-based**; `colorArgb` is a signed 32-bit ARGB integer; `rectsJson` stores normalized (`0..1`) bounding rectangles; `comment` stores optional user notes.

#### 4. `reading_sessions` — Reading History & Statistics (Books + Manga)

```sql
CREATE TABLE IF NOT EXISTS reading_sessions (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    bookId     TEXT NOT NULL,
    bookTitle  TEXT NOT NULL,
    startedAt  INTEGER NOT NULL,
    endedAt    INTEGER NOT NULL,
    durationMs INTEGER NOT NULL,
    pagesRead  INTEGER NOT NULL,
    startPage  INTEGER NOT NULL,
    endPage    INTEGER NOT NULL,
    dayKey     TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_sessions_endedAt ON reading_sessions(endedAt);
```

- Records both **Book** sessions (`bookId = books.id`) and **Manga** sessions (`bookId = manga_series.id`, skipped when Manga Incognito is enabled).
- Desktop writes a session on reader close if `durationMs >= 5000` (5 seconds).
- **Important when merging:** `id` is a local `AUTOINCREMENT` integer. **Never merge by `id`** — omit `id` on `INSERT` and deduplicate by `(bookId, startedAt, endedAt)`.

---

### Other Tables (Metadata, Local Files, Caches, Manga)

#### 5. `books`, `book_shelves` & `book_shelf_cross_ref` — Catalog Metadata & Calibre-Web Shelves

Columns (`books`): `id` (PK), `libraryKey`, `remoteId`, `title`, `authors` (JSON string array), `description`, `tags` (JSON array), `series`, `coverUrl`, `coverPath` *(OS-specific)*, `pdfUrl`, `pdfBytes`, `epubUrl`, `epubBytes`, `revision`, `searchText`, `seenAt` (epoch ms), `available` (`0`/`1`), `publishedAt` (epoch ms), `language`, `publisher`, `isbn`, `formats` (JSON array, e.g. `'["PDF","EPUB"]'`).

Calibre-Web & Calibre-Web-Automated regular and Magic Shelves are cached in `book_shelves(libraryKey, id, name, isMagic, sortOrder)` and `book_shelf_cross_ref(libraryKey, shelfId, bookId)`. The user's active shelf filter (`bookSelectedShelfId`) is stored in `preferences.json`.

A book is displayed in the library only when `(libraryKey = <activeServerLibraryKey> OR libraryKey = '__local__')` **and** `(available = 1 OR downloads.state = 'ready')`.

#### 6. `downloads` — Downloaded / Imported Local Book Files *(OS-specific, do not sync)*

Columns: `bookId` (PK), `state` (`'queued' | 'running' | 'ready' | 'failed'`), `bytes`, `total`, `path` *(OS-specific absolute path)*, `error`.

#### 7. `pdf_page_cache` & `pdf_crop_cache` — Rendering Caches *(Local-only, do not sync)*

- `pdf_page_cache(bookId PK, fileLength, lastModified, pageCount, dimensionsJson)`
- `pdf_crop_cache(bookId PK, fileLength, lastModified, cropsJson)`

Validated against local file size and modification time; automatically rebuilt as needed.

#### 8. Manga Tables — Local Manga Mode (`__local_manga__`) & Suwayomi-Server Mirror

- `manga_categories(serverId, id, name, sortOrder, isDefault, hidden)` — PK `(serverId, id)`. `hidden` is a local shelf visibility toggle.
- `manga_series(id PK, serverId, remoteId, title, author, artist, description, status, genresJson, sourceId, sourceName, thumbnailUrl, coverPath, inLibrary, unreadCount, downloadedCount, totalChapters, lastReadAt, latestChapterAt, preferredReaderMode, searchText, remoteUrl)` — `preferredReaderMode` (`'WEBTOON' | 'PAGED_RTL' | 'PAGED_LTR' | 'DOUBLE_PAGE' | NULL`) is a per-series override; `remoteUrl` stores the Mihon source series URL for local mode.
- `manga_category_cross_ref(seriesId, categoryId)` — PK `(seriesId, categoryId)`.
- `manga_chapters(id PK, seriesId, remoteId, name, chapterNumber, scanlator, uploadDate, fetchedAt, pageCount, isRead, isBookmarked, lastPageRead, lastReadAt, localState, localPath, localBytes, serverDownloaded, sourceOrder, remoteUrl)` — `lastPageRead` is **0-based**; `isRead` and `isBookmarked` are `0`/`1`; `remoteUrl` stores the Mihon source chapter URL for local mode.
- `pending_manga_sync(chapterId PK, serverId, remoteChapterId, isRead, lastPageRead, isBookmarked, updatedAt)` — offline mutations waiting to be sent to Suwayomi-Server (unused in Local Manga mode).

---

## 6. Practical Recipes for Manual Progress Sync

Always **close Dandelion Reader on both machines** and **make a backup copy** of `library.db` before running any merge.

First, checkpoint the source database on Machine A so all WAL writes are inside `source.db`:

```sh
sqlite3 /path/to/machineA/library.db ".backup source.db"
```

### Check Whether `libraryKey` Matches Between Machines

Run this on both databases:

```sql
SELECT libraryKey, COUNT(*) AS book_count FROM books GROUP BY libraryKey;
```

- If all non-`__local__` `libraryKey` values are identical (or you only use local books), use **Scenario A**.
- If your Calibre-Web server has a different `libraryKey` on Linux vs Windows, use **Scenario B**.

---

### Scenario A: Same `bookId` on Both Machines (Local Books or Identical Calibre-Web Primary URL)

Run against the target machine's `library.db` (replace `source.db` with the backup from the other machine):

```sql
ATTACH DATABASE 'source.db' AS src;

BEGIN IMMEDIATE;

-- 1. Merge Book/PDF/EPUB reading progress (keep whichever side has the newer lastRead)
INSERT INTO progress (bookId, page, pageCount, offset, mode, started, finished, lastRead)
SELECT bookId, page, pageCount, offset, mode, started, finished, lastRead
FROM src.progress
ON CONFLICT(bookId) DO UPDATE SET
    page      = excluded.page,
    pageCount = excluded.pageCount,
    offset    = excluded.offset,
    mode      = excluded.mode,
    started   = excluded.started,
    finished  = excluded.finished,
    lastRead  = excluded.lastRead
WHERE excluded.lastRead > progress.lastRead;

-- 2. Merge PDF bookmarks (keep newer label/timestamp on conflict)
INSERT INTO pdf_bookmarks (bookId, page, label, createdAt)
SELECT bookId, page, label, createdAt
FROM src.pdf_bookmarks
ON CONFLICT(bookId, page) DO UPDATE SET
    label     = excluded.label,
    createdAt = excluded.createdAt
WHERE excluded.createdAt > pdf_bookmarks.createdAt;

-- 3. Merge PDF highlights & comments (keep newer version on conflict)
INSERT INTO pdf_highlights (id, bookId, page, colorArgb, text, comment, rectsJson, createdAt)
SELECT id, bookId, page, colorArgb, text, comment, rectsJson, createdAt
FROM src.pdf_highlights
ON CONFLICT(id) DO UPDATE SET
    colorArgb = excluded.colorArgb,
    text      = excluded.text,
    comment   = excluded.comment,
    rectsJson = excluded.rectsJson,
    createdAt = excluded.createdAt
WHERE excluded.createdAt > pdf_highlights.createdAt;

-- 4. Merge reading history sessions (deduplicate by bookId + timestamps; let id autoincrement)
INSERT INTO reading_sessions (bookId, bookTitle, startedAt, endedAt, durationMs, pagesRead, startPage, endPage, dayKey)
SELECT s.bookId, s.bookTitle, s.startedAt, s.endedAt, s.durationMs, s.pagesRead, s.startPage, s.endPage, s.dayKey
FROM src.reading_sessions s
WHERE NOT EXISTS (
    SELECT 1 FROM reading_sessions m
    WHERE m.bookId = s.bookId
      AND m.startedAt = s.startedAt
      AND m.endedAt = s.endedAt
);

COMMIT;
DETACH DATABASE src;
```

To do a **two-way sync** between Machine A and Machine B:
1. Run the script above with `source = A` into `B` (so `B` now has the merged state).
2. Run it again with `source = B` into `A` (so `A` gets the same merged state).

---

### Scenario B: Different Calibre-Web `libraryKey` on Linux vs Windows

When the two machines were originally connected to the same Calibre-Web server using different URLs (e.g., LAN IP vs HTTPS domain), join through `books.remoteId` to translate `bookId`:

```sql
ATTACH DATABASE 'source.db' AS src;

BEGIN IMMEDIATE;

-- Build a temporary bookId mapping (handles both __local__ direct matches and OPDS remoteId matches)
CREATE TEMP TABLE id_map AS
SELECT sb.id AS src_id, mb.id AS dst_id
FROM src.books sb
JOIN main.books mb
  ON (sb.libraryKey = '__local__' AND mb.libraryKey = '__local__' AND sb.id = mb.id)
  OR (sb.libraryKey != '__local__' AND mb.libraryKey != '__local__' AND sb.remoteId = mb.remoteId);

-- 1. Merge progress with remapped bookId
INSERT INTO progress (bookId, page, pageCount, offset, mode, started, finished, lastRead)
SELECT m.dst_id, p.page, p.pageCount, p.offset, p.mode, p.started, p.finished, p.lastRead
FROM src.progress p
JOIN id_map m ON m.src_id = p.bookId
ON CONFLICT(bookId) DO UPDATE SET
    page      = excluded.page,
    pageCount = excluded.pageCount,
    offset    = excluded.offset,
    mode      = excluded.mode,
    started   = excluded.started,
    finished  = excluded.finished,
    lastRead  = excluded.lastRead
WHERE excluded.lastRead > progress.lastRead;

-- 2. Merge PDF bookmarks with remapped bookId
INSERT INTO pdf_bookmarks (bookId, page, label, createdAt)
SELECT m.dst_id, b.page, b.label, b.createdAt
FROM src.pdf_bookmarks b
JOIN id_map m ON m.src_id = b.bookId
ON CONFLICT(bookId, page) DO UPDATE SET
    label     = excluded.label,
    createdAt = excluded.createdAt
WHERE excluded.createdAt > pdf_bookmarks.createdAt;

-- 3. Merge PDF highlights & comments with remapped bookId
INSERT INTO pdf_highlights (id, bookId, page, colorArgb, text, comment, rectsJson, createdAt)
SELECT h.id, m.dst_id, h.page, h.colorArgb, h.text, h.comment, h.rectsJson, h.createdAt
FROM src.pdf_highlights h
JOIN id_map m ON m.src_id = h.bookId
ON CONFLICT(id) DO UPDATE SET
    colorArgb = excluded.colorArgb,
    text      = excluded.text,
    comment   = excluded.comment,
    rectsJson = excluded.rectsJson,
    createdAt = excluded.createdAt
WHERE excluded.createdAt > pdf_highlights.createdAt;

-- 4. Merge reading sessions with remapped bookId (falling back to original bookId for manga sessions)
INSERT INTO reading_sessions (bookId, bookTitle, startedAt, endedAt, durationMs, pagesRead, startPage, endPage, dayKey)
SELECT COALESCE(m.dst_id, s.bookId), s.bookTitle, s.startedAt, s.endedAt, s.durationMs, s.pagesRead, s.startPage, s.endPage, s.dayKey
FROM src.reading_sessions s
LEFT JOIN id_map m ON m.src_id = s.bookId
WHERE NOT EXISTS (
    SELECT 1 FROM reading_sessions cur
    WHERE cur.bookId = COALESCE(m.dst_id, s.bookId)
      AND cur.startedAt = s.startedAt
      AND cur.endedAt = s.endedAt
);

DROP TABLE id_map;
COMMIT;
DETACH DATABASE src;
```

*(Note: If you have multiple different Calibre-Web servers configured on the same machine, filter the `id_map` query by the specific source and target `libraryKey` values to avoid colliding `remoteId`s across servers.)*

---

## 7. Quick Inspection & Debugging Queries

```sql
-- View all books with their current reading progress (1-based page number for display)
SELECT
    b.title,
    b.libraryKey,
    b.remoteId,
    p.page + 1 AS current_page_1based,
    p.pageCount,
    p.finished,
    p.mode,
    datetime(p.lastRead / 1000, 'unixepoch', 'localtime') AS last_read_local
FROM books b
JOIN progress p ON p.bookId = b.id
ORDER BY p.lastRead DESC;

-- View local manga library series and chapter read/download counts
SELECT title, sourceName, totalChapters, unreadCount, downloadedCount
FROM manga_series
WHERE serverId = '__local_manga__' AND inLibrary = 1
ORDER BY title;
```

---

## 8. Common Pitfalls Checklist

- **Pages are 0-based:** Page 1 in the UI is `0` in `progress.page`, `pdf_bookmarks.page`, `pdf_highlights.page`, `reading_sessions.startPage/endPage`, and `manga_chapters.lastPageRead`.
- **Timestamps are Unix milliseconds:** Dividing by `1000` gives Unix seconds. Writing seconds instead of milliseconds will make `lastRead` look like 1970 and lose every conflict check.
- **Close the app before writing:** Running SQL updates while Dandelion Reader is open won't trigger UI updates and risks being overwritten when the app saves progress.
- **Don't ignore `-wal` / `-shm`:** Always checkpoint (`PRAGMA wal_checkpoint(TRUNCATE);`) or use `.backup` before transferring `library.db`.
- **Don't sync `secrets/` or `downloads`:** Credentials use OS-specific encryption (DPAPI vs local key), and downloads store OS-specific absolute paths.
- **Unreads aren't tombstoned:** Marking a book unread deletes its `progress` row, so simple upsert merges won't clear progress on the other machine.
- **SQLite version for `unixepoch('now')`:** Requires SQLite 3.38+ (older `sqlite3` CLIs can use `CAST(strftime('%s', 'now') AS INTEGER) * 1000`).
