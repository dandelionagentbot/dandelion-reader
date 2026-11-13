# Testing

## Local tests and build

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

Tests cover OPDS metadata/namespaces/series/formats, pagination, search, reverse-proxy and Tailscale address handling, trusted redirects, authentication failures, TLS verification, unsafe XML, response limits, accent-insensitive search, geometry/zoom anchors, durable Room state, stale progress writes, atomic PDF promotion, storage failure, corruption, cancellation, and interrupted transfers. HTTP tests use MockWebServer. Room and download tests use Robolectric with actual SQLite behavior. Test credentials and catalogs are isolated fixtures, absent from the production APK.

Reports: `app/build/reports/tests/testDebugUnitTest/` and `app/build/reports/lint-results-debug.html`.

## Device tests

Connect a device or boot an emulator, then:

```sh
./gradlew connectedDebugAndroidTest
```

Use an emulator or a dedicated test installation. The device journey selects a fixture server and leaves test books for the force-stop check; reconnect your own Calibre-Web server after running it.

`CoreDeviceTest` exercises real platform PDF rendering, a mixed-size PDF, a 1,000-page document with bounded bitmap-cache assertions, Android Keystore, durable Room state, and Android's XML parser. `ReaderJourneyTest` runs the real application's HTTP, cover cache, WorkManager download, native gestures, both modes, mode-switch anchors, orientation recreation, offline opening, and local removal/progress retention. Its server follows the checked-in Calibre-Web-shaped fixtures. Screenshots are written to the app's private `files/verification/` directory only by the tests.

An instrumented process cannot force-stop itself and keep its test runner alive. The host verification script installs both debug APKs, runs the native tests and journey, force-stops the app, then runs `RestartCheckpointTest` in a new process without the fixture server. It rejects failed or skipped checks and collects screenshots and logs under `artifacts/device/`:

```sh
python3 tools/verify_device.py
# With multiple devices: python3 tools/verify_device.py --serial DEVICE_SERIAL
```

Also inspect font scale, portrait/landscape, TalkBack, system-bar contrast, and reduced-motion settings on the target phone. A software emulator cannot establish Galaxy S24+ frame rate or physical gesture feel.

## Reproducible manual server

```sh
python3 tools/calibre_fixture_server.py --port 8765
```

On an emulator, connect to `http://10.0.2.2:8765/calibre`, with `reader` / `test-password`, explicitly approving HTTP. This server exists only for verification; the shipped app always connects to the address the user enters. The editable test PDFs and original cover fixtures can be regenerated with `tools/make_test_fixtures.py` (development-only Pillow and ReportLab). Branding generation uses only Python's standard library.

## Verification record

Verified on **2026-11-13** using Linux, JDK 17, Android SDK/Build Tools 36, and the checked-in Gradle wrapper.

| Check | Result |
| --- | --- |
| Local JUnit/Robolectric suite | 46 passed; zero failures, errors, or skips |
| Debug APK and instrumentation APK | Built successfully |
| Optimized release APK (R8 and resource shrinking) | Built successfully; unsigned for your own release signing |
| Android lint | Zero errors |
| Native device suite | Five core checks and the complete reader journey passed |
| Host force-stop, then a new instrumented process | Offline PDF reopened at the saved page and offset; passed without a server |
| Device checks in total | Seven passed; zero skips |

The Android 11/API 30 emulator used a 720 × 1560 display at 280 dpi. The authenticated OPDS fixture exposed alphabetical navigation, an All feed, pagination, three books, two PDF acquisitions, and three covers. The journey checked real authenticated retrieval, cached search, PDF-only behavior, WorkManager downloads, both reading modes, zoom/pan, exact minimum zoom, horizontal gesture ownership, controls, mode changes, landscape recreation, offline file reuse, the final-page boundary/completion, and removing a download while retaining all reading fields and a monotonic timestamp. Separate core checks used real platform rendering and a 1,000-page PDF with bitmap-cache budget assertions. The host script then actually force-stopped the app and checked restoration in another process.

Library, continuous reading, book-style controls, and landscape screenshots were inspected after the final polish pass. These are real app captures using original local fixture books, not a production-library substitute. See [screenshots](screenshots/).

The emulator had no hardware acceleration. Verify-only package installation and disabled system window/transition animations avoided emulator watchdog failures; app animators remained enabled. These checks establish behavior, not Galaxy S24+ frame rate or physical gesture feel.

**Not verified here:** login against the private live Calibre-Web server (no address or credentials were supplied), physical S24+ performance, One UI masking on the actual launcher, TalkBack operation, all font scales, and physical gesture navigation. The production integration follows the reviewed Calibre-Web OPDS implementation; no fixture endpoint or credentials enter the application APK. Password-protected PDFs require an unprotected library copy. Interrupted transfers retry safely from the beginning; reading progress is local to this installation.
