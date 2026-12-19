# Security Policy

## Reporting a Vulnerability

If you discover a security issue in Mythos Library Android, please report it privately via GitHub Security Advisories rather than opening a public issue.

## Security Architecture

- **No Hardcoded Server URLs or Credentials**: Server endpoints and Bearer tokens are entered by the user at runtime and encrypted at rest using hardware-backed `AndroidKeyStore` (`AES/GCM/NoPadding`, 256-bit key, random 12-byte IV per write).
- **HTTPS Enforced in Release Builds**: `app/src/main/res/xml/network_security_config.xml` sets `cleartextTrafficPermitted="false"` globally for release builds (cleartext local LAN HTTP is permitted only in debug builds).
- **Scoped Private Storage**: Downloaded books live in app-private internal storage (`filesDir/books/`) and are shared with external reader apps only on explicit user action via `FileProvider` with temporary read-only URI grants.
- **Sandboxed Native EPUB/MOBI Rendering**: EPUB/MOBI/AZW3 files are parsed in-process by a pure-JVM Kotlin engine that strips scripts/forms/media, never executes embedded JavaScript, and only reads resources embedded in the book archive. There is no WebView or remote network access in the reader.
- **Instant Device Revocation**: Lost or stolen devices can be disconnected immediately from the Mythos Library web `/system` panel (`POST /system/mobile-tokens/{id}/revoke`).
