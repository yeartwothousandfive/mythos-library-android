# Mythos Library for Android

A native **Kotlin + Jetpack Compose + Material 3 (Material You)** Android client for [Mythos Library](https://github.com/yeartwothousandfive/mythos-library) — designed for offline-first personal reading, cross-device progress & highlight sync, direct-to-R2 uploads, and automated GitHub Actions builds.

## Highlights

- **Native Material You (Material 3)**: Dynamic color derived from your wallpaper on Android 12+, warm editorial Mythos fallback palette on Android 8–11, edge-to-edge layout, and adaptive navigation (`NavigationBar` on phones, `NavigationRail` on foldables/tablets).
- **Zero Hardcoded Server URLs**: Connect to any self-hosted Mythos Library instance on first launch with your server URL and 6-digit PIN. Server URL and revocable Bearer tokens are encrypted on-device with **Android Keystore (AES-256-GCM)** + Jetpack DataStore.
- **Offline-First Single Source of Truth**: Room SQLite database with FTS4 search, authenticated Coil cover caching, SHA-256 verified book downloads, and WorkManager mutation outbox sync.
- **100% Cross-Device Reader Parity**:
  - **EPUB, MOBI & AZW3**: Pure native Kotlin parser (jsoup + `java.util.zip`) and Jetpack Compose reader with page-turn tap zones/swipe, an optional continuous-scroll mode, and EPUB CFI position parity with Mythos Web.
  - **PDF**: Pure native `android.graphics.pdf.PdfRenderer`.
  - **CBZ**: Pure native `ZipFile` + Coil (LTR/RTL manga & vertical webtoon modes).
  - **TXT**: Pure native Jetpack Compose `LazyColumn` with inline highlights.
  - **External Reader Fallback**: One-tap open via scoped `FileProvider` for CBR or any preferred app.
- **Share-to-Upload**: Share `.epub`, `.pdf`, `.cbz`, `.cbr`, `.mobi`, or `.txt` files directly from Files, Chrome, or Telegram into Mythos Library via direct-to-R2 presigned PUT.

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

| Secret | Value |
| :--- | :--- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded contents of `mythos-release.jks` (`base64 -w 0 mythos-release.jks`) |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias (e.g., `mythos`) |
| `ANDROID_KEY_PASSWORD` | Key password |

## Architecture

- `core/crypto`: `AndroidKeyStore` AES-256-GCM encryption + Jetpack DataStore (`SecureAuthStore`).
- `core/network`: Dual OkHttp clients (`@ApiClient` with Bearer + Render cold-start retry/60s timeouts; `@StorageClient` with zero `Authorization` header for Cloudflare R2 presigned URLs).
- `core/database`: Room SQLite SSOT (`books`, `book_files`, `reading_progress`, `bookmarks`, `highlights`, `notes`, `collections`, `series`, `smart_shelves`, `downloads`, `sync_outbox`).
- `core/sync` & `core/transfer`: WorkManager workers with `FOREGROUND_SERVICE_DATA_SYNC` notifications and atomic `.part` + SHA-256 downloads.
- `feature/*`: Modular feature packages (`auth`, `home`, `library`, `browse`, `detail`, `downloads`, `upload`, `reader`, `settings`).

## License

MIT — see [LICENSE](LICENSE).
