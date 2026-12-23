<div align="center">

# Mythos Library for Android

**Offline-first personal reading, native EPUB/MOBI/PDF/CBZ/TXT readers, and web-synced highlights & annotations — crafted with Kotlin, Jetpack Compose, and Material 3.**

[![Android CI](https://github.com/yeartwothousandfive/mythos-library-android/actions/workflows/ci.yml/badge.svg)](https://github.com/yeartwothousandfive/mythos-library-android/actions/workflows/ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/yeartwothousandfive/mythos-library-android?color=D8A164&label=Release)](https://github.com/yeartwothousandfive/mythos-library-android/releases)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)
[![License: MIT](https://img.shields.io/badge/License-MIT-25424B.svg)](LICENSE)

</div>

<br />

<p align="center">
  <img src="docs/screenshots/hero-showcase.jpg" alt="Mythos Library for Android — Home, Native Reader with Highlights, and Personal Notebook" width="100%" />
</p>

<br />

## Screenshots

<p align="center">
  <img src="docs/screenshots/screen-home.jpg" alt="Home & Continue Reading (Void Night Dark Theme)" width="23.5%" />
  &nbsp;
  <img src="docs/screenshots/screen-reader-highlights.jpg" alt="Native EPUB Reader with Inline Highlights & 5-Color Selection Bar" width="23.5%" />
  &nbsp;
  <img src="docs/screenshots/screen-notebook.jpg" alt="Personal Notebook with Type, Book & Color Filters" width="23.5%" />
  &nbsp;
  <img src="docs/screenshots/screen-light-detail.jpg" alt="Book Detail & Notebook in Warm Paper Light Theme" width="23.5%" />
</p>

<p align="center">
  <sub><em>Home & Bookshelf &nbsp;·&nbsp; Native Reader & Highlights &nbsp;·&nbsp; Personal Notebook &nbsp;·&nbsp; Book Detail (Light Theme)</em></sub>
</p>

---

## Highlights

- **Mythos Brand Kit & Material You (Material 3)**: Editorial Void Night & Warm Paper dark/light palettes with a one-tap toggle for wallpaper-derived **Material You dynamic color** on Android 12+, edge-to-edge layout, and adaptive navigation (`NavigationBar` on phones, `NavigationRail` on foldables & tablets).
- **Web-Parity Highlights, Annotations & Personal Notebook**:
  - Long-press text in EPUB, MOBI/AZW3, or TXT to open the docked **5-color highlight bar** (**Amber**, **Sage**, **Sky**, **Rose**, **Violet**), attach commentary notes, or copy passages.
  - Inline highlights render directly on the page and open the inspector/editor on tap.
  - Full **Bookmarks, Highlights & Notes** management inside the reader Notebook sheet, Book Detail screen, and cross-library Personal Notebook — complete with multi-word search, book & color filters, jump-to-location, and **Markdown export**.
  - Bidirectional sync with [Mythos Library Web](https://github.com/yeartwothousandfive/mythos-library) via EPUB range CFIs and TXT paragraph offsets.
- **Native Multi-Format Readers**:
  - **EPUB, MOBI & AZW3**: Pure native Kotlin parser (jsoup + `java.util.zip`) with lazy per-chapter loading & pagination, tap zones/swipe, optional continuous scroll, and cross-device CFI position sync.
  - **PDF**: Native `android.graphics.pdf.PdfRenderer` with pinch/double-tap zoom and dark/sepia filters.
  - **CBZ**: Native `ZipFile` comic reader with LTR & RTL manga modes.
  - **TXT**: Native Compose reader with inline highlights and paragraph-level resume.
  - **External Reader Fallback**: One-tap open via scoped `FileProvider` for `.cbr` or any external app.
- **Zero Hardcoded Server URLs & Encrypted Auth**: Connect to any self-hosted [Mythos Library](https://github.com/yeartwothousandfive/mythos-library) server on first launch using your server URL and 6-digit PIN. Credentials and revocable Bearer tokens are encrypted on-device with **Android Keystore (AES-256-GCM)** + Jetpack DataStore.
- **Offline-First Sync & Direct-to-R2 Uploads**: Room SQLite single source of truth, SHA-256 verified offline downloads, WorkManager mutation outbox sync, Android Share-to-Upload via direct presigned PUT, and an in-app diagnostic log viewer with `.log` export.

---

## Getting Started

1. Download the latest signed APK from [**GitHub Releases**](https://github.com/yeartwothousandfive/mythos-library-android/releases) (or grab a debug build from the latest [**Android CI**](https://github.com/yeartwothousandfive/mythos-library-android/actions/workflows/ci.yml) artifact).
2. Install on Android 8.0+ (API 26+).
3. Enter your self-hosted [Mythos Library](https://github.com/yeartwothousandfive/mythos-library) server URL and 6-digit PIN.

### Building from Source

Requirements: **JDK 17**, Android **SDK platform 35** + **build-tools 35.0.0**, and a `local.properties` pointing at the SDK (see `local.properties.example`).

```bash
cp local.properties.example local.properties   # then set sdk.dir=/path/to/Android/Sdk
./gradlew assembleDebug                        # app/build/outputs/apk/debug/
./gradlew ktlintCheck lintDebug testDebugUnitTest   # CI quality gate
```

To build a signed release APK, export the same four signing variables the release workflow uses (`ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) and run `./gradlew assembleRelease`. Without them the release build is unsigned.

---

## Automated Builds (GitHub Actions)

- **Every push / PR to `main`** (`.github/workflows/ci.yml`): validates Gradle Wrapper, runs Android Lint + Debug Unit Tests, and uploads a downloadable Debug APK artifact.
- **Every semantic tag `v*.*.*`** (`.github/workflows/release.yml`): runs Release Unit Tests, builds an R8-minified signed Release APK, verifies the signature with `apksigner`, generates `SHA256SUMS.txt`, and publishes to **GitHub Releases**.

### Configuring Release Signing Secrets

Generate a persistent PKCS12 keystore once and back it up safely offline (never commit it to git):

```bash
keytool -genkeypair -v \
  -keystore mythos-release.jks \
  -storetype PKCS12 \
  -keyalg RSA -keysize 4096 \
  -validity 10000 \
  -alias mythos
```

Set these four GitHub Repository Secrets (`Settings → Secrets and variables → Actions` or via `gh secret set`):

- `ANDROID_KEYSTORE_BASE64` — Base64-encoded contents of `mythos-release.jks` (`base64 -w 0 mythos-release.jks`)
- `ANDROID_KEYSTORE_PASSWORD` — Keystore password
- `ANDROID_KEY_ALIAS` — Key alias (e.g., `mythos`)
- `ANDROID_KEY_PASSWORD` — Key password

---

## Architecture

- `core/annotations` — Highlight palette, filtering, bookmark proximity, Markdown exporter, and unified `AnnotationRepository`.
- `core/crypto` — `AndroidKeyStore` AES-256-GCM encryption + Jetpack DataStore (`SecureAuthStore`).
- `core/database` — Room SQLite SSOT (`books`, `book_files`, `reading_progress`, `annotations`, `collections`, `series`, `smart_shelves`, `downloads`, `sync_outbox`) with schema migrations.
- `core/logging` — In-memory ring buffer & `.log` export (`AppLogger`, `LogRedactor`).
- `core/network` — Dual OkHttp clients (`@ApiClient` with Bearer auth + cold-start retry/60s timeouts; `@StorageClient` with zero `Authorization` header for Cloudflare R2 presigned URLs) and PHP-resilient Kotlinx JSON serializers.
- `core/sync` & `core/transfer` — WorkManager workers with `FOREGROUND_SERVICE_DATA_SYNC` notifications and atomic `.part` + SHA-256 transfers.
- `core/ui` — Mythos Brand Kit Material 3 theme, typography, dynamic color support, and brand vector artwork.
- `feature/*` — Modular UI packages (`annotations`, `auth`, `browse`, `detail`, `downloads`, `home`, `library`, `logs`, `main`, `reader` + pure-JVM `reader/engine`).

---

## License

MIT — see [LICENSE](LICENSE).
