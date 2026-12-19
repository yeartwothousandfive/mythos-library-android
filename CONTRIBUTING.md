# Contributing to Mythos Library Android

Thank you for helping keep Mythos Library Android clean, maintainable, and reliable!

## Core Principles

1. **Material 3 First**: Prefer official Material 3 components, dynamic color tokens (`MaterialTheme.colorScheme.*`), and adaptive layouts (`NavigationBar` / `NavigationRail`). Avoid hardcoded colors outside the fallback editorial theme or reader themes.
2. **Offline-First SSOT**: UI screens observe Room `Flow`s and never hold remote-only state as the primary source of truth.
3. **Strict Dual-Client Networking**:
   - Always use `@ApiClient` for Mythos backend `/api/v1/*` requests (attaches Bearer token + `MythosAndroid/...` User-Agent + cold-start timeouts).
   - Always use `@StorageClient` for direct Cloudflare R2 presigned URLs (never sends `Authorization` headers to R2).
4. **Zero Deprecated Security APIs**: Credentials must use `KeystoreCrypto` (`AndroidKeyStore` AES-256-GCM) + DataStore — never plain `SharedPreferences` or deprecated `EncryptedSharedPreferences`.
5. **Cross-Device Position Parity**: Reader `position_json` payloads must remain byte-for-byte compatible with the Mythos Library Web PWA.
6. **Pinned Dependencies**: All library and plugin versions live in `gradle/libs.versions.toml` with explicit pinned versions (no `+` ranges).

## Quality Gate

Every pull request must pass `.github/workflows/ci.yml`:
- Gradle Wrapper validation
- `./gradlew lintDebug testDebugUnitTest assembleDebug`

For release changes, ensure `app/proguard-rules.pro` keeps any new `@Serializable` DTOs, Retrofit endpoints, or `@JavascriptInterface` bridge methods.
