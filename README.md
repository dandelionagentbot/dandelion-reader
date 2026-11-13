# Dandelion Reader

A quiet, dark native Android library and PDF reader for Calibre-Web. Kotlin, Jetpack Compose, Room, and Android's PDF renderer. Designed around a three-column phone library, including the Galaxy S24+; adapts to rotation and font size.

Installable debug APKs are available in [GitHub Releases](https://github.com/dandelionagentbot/dandelion-reader/releases).

## Build and install

Open this folder in Android Studio with **JDK 17**, **Android SDK 36**, and **Build Tools 36.0.0** installed. The Gradle wrapper is included.

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug APK is also uploaded by the repository's **Android** GitHub Actions workflow. Release builds use R8 and resource shrinking; configure your own signing key in Android Studio when generating a signed release APK.

Use the same signing key for updates to retain local data. Android Studio's locally generated debug key can differ from the supplied APK's key.

## Connect

Enter your Calibre-Web address, username, and password. Both a server base address and its OPDS address work, including custom ports, reverse-proxy prefixes, and Tailscale names. Use HTTPS where possible. A plain HTTP address requires the **Trust this HTTP server** checkbox before any credentials are sent. If using Tailscale, connect your phone to your tailnet first.

Calibre-Web must expose OPDS and allow your account to download books. The app follows the server's advertised catalog, pagination, cover, search, and acquisition links. It never edits the remote library, requests conversion, or downloads another format in place of a PDF.

## Read

- **Library** shows the collection; **Reading** shows unfinished books by last read; **Downloaded** shows local PDFs.
- Search titles, authors, tags, series, and descriptions. Filter by author or tag. Cached search works offline.
- Tap a book to open it. Its PDF downloads and validates first, then remains available offline. Long-press a book for details, download management, restart, or mark unread.
- In the reader, swipe vertically in **Continuous** mode or horizontally in **Book-style** mode. Pinch to zoom and pan; double-tap also toggles zoom. Zoomed book pages pan without turning.
- Tap once for controls, mode selection, a page slider, and a page-number jump. Position saves automatically, including when backgrounding or leaving. Removing a local PDF preserves progress.

Settings contain the default reading mode, keep-screen-awake preference, connection, refresh, and downloads. All application surfaces stay dark.

## Implementation and verification

See [architecture and research](docs/architecture.md) and [testing](docs/testing.md) for the rendering design, security boundary, test commands, and verification results. Original editable logo variants are in [branding](branding); [the generator](tools/generate_branding.py) reproduces their Android VectorDrawable and adaptive/themed icon resources.

[Emulator screenshots](docs/screenshots/) use original local test-fixture books.

Credentials use Android Keystore AES-GCM encryption. Metadata, covers, downloads, and progress stay in app-private storage. No analytics, account service, extra backend, storage permission, or permanent background connection. Sustained downloads use Android's foreground-work notification; short downloads stay in the app. Uninstalling the app removes its local data.

Password-protected PDFs require an unprotected PDF copy in your library. Reading progress is local to this device. Files interrupted before validation are safely discarded and retried from the beginning.
