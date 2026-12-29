# Sync Protocol (Android ↔ Mythos Library server)

How the Android client pulls library state and pushes local mutations through Mobile API v1.
Code references: `core/sync/SyncManager.kt`, `core/sync/SyncMappers.kt`, `core/network/MythosApiDtos.kt`,
`feature/reader/ReaderViewModel.kt` (`persistProgressSnapshot`), `feature/reader/ProgressSaveCoordinator.kt`.

## Clients & auth

All `/api/v1/*` calls go through the `@ApiClient` OkHttp client: dynamic host rewrite from the
user-configured server URL, `Authorization: Bearer <token>`, `MythosAndroid/...` User-Agent, and a
cold-start retry for idempotent GETs on 502/503/504. File downloads/uploads to presigned R2 URLs use
the separate `@StorageClient`, which never sends `Authorization`.

## Pull: `GET /api/v1/sync?since=<server_time_utc>`

`since` is the `lastSyncUtc` persisted in `SecureAuthStore`, omitted for a forced full sync.
The response (`SyncResponseDto`) is applied inside one Room transaction:

| Field | Handling |
|-------|----------|
| `ok` | Currently informational; the client does not reject `ok:false` (Phase 2 hardening). |
| `existing_book_ids` | The authoritative book list. **Empty list ⇒ `clearAllBooks()`**; otherwise local book IDs absent from `existing_book_ids` are deleted in ≤900-ID chunks (`deleteBooksByIds`) so libraries with ≥1,000 books stay under SQLite's variable limit. Note: an absent field still deserializes to an empty list today (Phase 2 fix). |
| `books[]` | Upserted into `books` via `@Upsert` (in-place update without deleting parent rows or cascade-wiping child rows) and `book_files`. Each book's `progress_by_format` becomes `reading_progress` rows. |
| `full_sync` | When true, **all annotations are cleared** before the payload's annotations are upserted. Defaults to `true` when absent. |
| `annotations` | Bookmarks/highlights/notes upserted by `(type, id)` composite key. |
| `collections`, `series`, `smart_shelves` | Fully replaced every sync (clear + upsert). |
| `server_time_utc` | Stored as the next `since` cursor, but only when non-blank. |
| `storage` | Used/quota bytes for the UI. |
| `reader_preferences` | Parsed for reader settings. |

### Progress merge (stale-snapshot protection)

Incoming `reading_progress` rows only overwrite local rows when
`SyncMappers.shouldOverwriteProgress(existing.updatedAt, incoming.updatedAt)`:

- no local row → accept;
- local timestamp blank → accept;
- incoming timestamp blank → **reject**;
- otherwise accept when `incoming >= existing` (string compare after normalizing
  `T`→space and dropping a trailing `Z`).

This prevents a `/api/v1/sync` snapshot taken before an in-flight `POST /progress` commit from
downgrading newer server-confirmed progress. Existing progress timestamps are snapshotted before
upserting books, and `upsertBooks` uses `@Upsert` (UPDATE on conflict, never DELETE+INSERT) so
`reading_progress` and `book_files` foreign-key cascades are not triggered.

## Push: outbox lifecycle

```
Reader / UI mutation
   └─ SyncManager.enqueue* → sync_outbox row (type, entityId, payloadJson, createdAtEpochMs)
        └─ scheduleBackgroundOutboxFlush() → unique WorkManager job "mythos_sync_outbox" (REPLACE)
             └─ SyncOutboxWorker → SyncManager.drainOutbox() (also called at the start of syncNow)
```

`syncNow()` and `drainOutbox()` are serialized via `syncMutex` and `outboxMutex` (strictly
ordered `syncMutex → outboxMutex`) so overlapping syncs or background worker runs cannot replay
the same mutation twice. `drainOutbox()` hydrates `SecureAuthStore.currentSession()` before
calling `/api/v1/*` so cold-process WorkManager runs have the server URL and Bearer token loaded.

`drainOutbox()` processes rows oldest-first (`createdAtEpochMs, id`):

| Mutation | API call | Dropped when |
|----------|----------|--------------|
| `FAVORITE` | `POST /books/{id}/favorite` | 2xx |
| `STATUS` | `POST /books/{id}/status` with `{reading_status}` | 2xx |
| `RATING` | `POST /books/{id}/rating` with `{rating}` | 2xx |
| `BOOK_DELETE` | `DELETE /books/{id}` | 2xx or **404** |
| `PROGRESS` | `POST /books/{id}/progress` (`SaveProgressRequestDto`) | 2xx or **409** |
| unknown type | none | always (logged and dropped for forward compatibility) |

- On `PROGRESS` success the server `updated_at` in the response is written back to the Room row.
- On **409** the mutation is dropped: conflicts are resolved interactively in the reader, which
  reads `server_progress` from the error body.
- Transport errors, 4xx/5xx (other than the cases above) leave the row queued and make the worker
  return `Result.retry()` with exponential backoff (15 s base). Malformed payload JSON is treated
  like a failure: the row stays queued.
- There is no per-row retry counter increment today (`retryCount`/`lastError` are unused columns).

## Reading progress save path (reader)

1. `ProgressSaveCoordinator` debounces position changes (2 s) and serializes saves so a new save
   never cancels an in-flight `POST`.
2. `SyncManager.acquireProgressSaveToken()` is held while a save runs; `syncNow` awaits
   `awaitActiveProgressSaves()` before pulling, so closing the reader then syncing cannot race.
3. The request carries `base_updated_at` = newest of the Room `updatedAt` and the reader's
   server-confirmed value; `force` bypasses the conflict check.
4. HTTP 200 → server `updated_at` is written to Room and the reader state.
5. HTTP 409 → the reader parses `server_progress` from the error body and offers resolution;
   nothing is silently lost at that point, but an outbox-drained 409 is dropped.
6. Network error → the same request is enqueued as a `PROGRESS` outbox row.

## `position_json` parity

`position_json` blobs are produced/consumed identically to the Mythos Library Web PWA and are
stored verbatim (server `position` object → `JsonObject.toString()` → Room `positionJson`).
Never rename or reinterpret fields; the Android app and the PWA must be able to hand positions back
and forth byte-for-byte.

## Timestamp formats

Server timestamps are UTC strings (typically `YYYY-MM-DD HH:MM:SS` or ISO-8601 with `T`/`Z`).
Comparison normalizes both forms (`normalizeUtcTimestamp`) instead of parsing to `Instant`, so mixed
formats remain comparable. Device clocks are never used as the authoritative progress timestamp.

## Backward-compatibility rules for DTO changes

1. Absent fields must mean "skip", never "wipe" (use nullable DTO fields for destructive paths).
2. Never add a required field to a request the deployed server may not send/accept.
3. Do not tighten response acceptance without confirming the live PHP contract first.
4. Keep JSON key names (`@SerialName`) stable; the PHP serializer is lenient but the PWA shares
   these payloads.

## Known gaps (tracked in `plans/FUTURE-FIXES.md`)

- `ok:false` and absent `full_sync`/`existing_book_ids` can trigger destructive branches (Phase 2, `COR-02`).
- Superseded progress/status/rating mutations are not coalesced before draining (Phase 2, `COR-03`/`PERF-08`).
- Terminal 4xx and corrupt JSON outbox rows are not yet dropped or retry-capped (Phase 2, `COR-14`).
