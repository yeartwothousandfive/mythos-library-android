# AGENTS.md — Mythos Library Android

Guidance for AI coding agents working in this repository. Keep this file short, current and
practical; the code is the source of truth when they disagree.

## What this project is

A native Android client (Kotlin + Jetpack Compose + Material 3) for a self-hosted Mythos Library
PHP server. The companion public repository is `mythos-library-android`; the web/PWA counterpart
lives in the `mythos-library` repository. The app is offline-first: Room SQLite is the single
source of truth for the UI, and a WorkManager outbox syncs mutations to the server.

- Application ID: `com.mythos.library`
- `minSdk` 26, `targetSdk`/`compileSdk` 35, JDK 17 toolchain
- Versions are pinned in `gradle/libs.versions.toml` (no dynamic `+` ranges)

## Architecture map

```
app/src/main/java/com/mythos/library/
├── MainActivity.kt / MythosApp.kt     # Entry point, Hilt app, notification channels
├── core/
│   ├── annotations/                  # Palette, filters, exporters, AnnotationRepository (CRUD SSOT)
│   ├── common/                       # Small shared Kotlin extensions
│   ├── crypto/                       # KeystoreCrypto (AES-256-GCM) + SecureAuthStore (DataStore)
│   ├── database/                     # Room entities, DAO, database + MIGRATION_1_2
│   ├── logging/                      # AppLogger ring buffer, LogRedactor, .log export
│   ├── network/                      # DTOs, Retrofit service, dual OkHttp clients, PHP-tolerant serializers
│   ├── sync/                         # SyncManager (pull + outbox drain) and SyncMappers
│   ├── transfer/                     # WorkManager download/upload workers, share-intent intake
│   └── ui/                           # Brand Material 3 theme and shared components
└── feature/
    ├── auth/ home/ library/ browse/ detail/ downloads/ logs/ main/ annotations/
    └── reader/                       # Reader UI, ViewModel and the pure-JVM engine/
        └── engine/                   # EPUB/MOBI parsers, HTML/CSS block parser, positions, TOC
```

Tests live in `app/src/test/java/com/mythos/library/` mirroring the package layout.

## Build & test commands

```bash
# Android SDK is required; point local.properties at it (see local.properties.example)
./gradlew ktlintCheck lintDebug testDebugUnitTest assembleDebug   # CI gate
./gradlew testReleaseUnitTest assembleRelease          # minification/signing changes
./gradlew testDebugUnitTest --tests 'com.mythos.library.SyncManagerTest'
-PtargetAbis=arm64-v8a                                 # build one ABI split locally
```

- `APP_VERSION_NAME` / `APP_VERSION_CODE` env vars override the version (CI uses run number).
- Release signing env vars: `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`,
  `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` (all required together; otherwise the release
  build is unsigned).
- Kotlin formatting rules are in `.editorconfig` (120 cols, 4-space indent, Compose function
  naming exempt).

## Invariants (do not break)

1. **Offline-first SSOT** — Screens observe Room `Flow`s; never hold remote-only state as primary.
2. **Dual HTTP clients** — `@ApiClient` for Mythos `/api/v1/*` (Bearer + User-Agent + cold-start
   retry); `@StorageClient` for R2 presigned URLs and *never* with an `Authorization` header.
3. **Keystore-only credentials** — Server URL and Bearer token go through `KeystoreCrypto` +
   DataStore. Never plain `SharedPreferences` or deprecated `EncryptedSharedPreferences`.
4. **Position parity** — Reader `position_json` payloads must stay byte-for-byte compatible
   with the Mythos Library Web PWA, and `/api/v1/*` JSON contracts must stay backward-compatible
   with the deployed PHP server (absent fields mean "skip", never "wipe").
5. **Pinned catalog** — All dependency and plugin versions live in `gradle/libs.versions.toml`.
6. **Zero hardcoded servers** — The server URL is user-configured at runtime; never commit one.
7. **Destructive data paths fail closed** — Sync clearing, annotation deletion and download
   cleanup must skip destruction when the payload is absent or ambiguous.
8. **Reader engine stays JVM-only** — `feature/reader/engine` must not import Android APIs so it
   stays unit-testable on the JVM.

## Testing conventions

- JVM unit tests: JUnit 4 + `kotlinx-coroutines-test` + MockWebServer + Turbine.
- Android-bound code (Room, Keystore, WorkManager) is tested with Robolectric under
  `app/src/test`; no `androidTest` source set is used.
- Every behavior fix should land with a characterization test that fails against the old code.
- Room schema JSON is exported to `app/schemas` and committed; schema changes need a migration
  test.
