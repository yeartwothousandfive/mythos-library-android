# Future Fixes & Improvements — Phased Backlog

Source: full static audits of Mythos Library Android on 2026-12-23 (`HEAD 833b50a`) and
2026-12-29 (`HEAD 7288b3a`). Every item below was verified by re-reading the cited code.

Update the checkboxes and the status table as work lands. One line per item: ID, what to do,
evidence, effort (S/M/L), and the test that proves it.

---

## Deployment-safety contract (applies to every phase)

1. **Phases ship independently.** A phase never requires a later phase to be correct; later phases
   may be dropped at any time without leaving an earlier one half-broken.
2. **Test before behavior change.** Any fix that changes runtime behavior lands only after the
   corresponding characterization test from Phase 0 exists and passes against the old behavior.
3. **Destructive data paths fail closed.** Changes to sync clearing, annotation deletion, or
   download cleanup must add a guard that skips destruction when the payload is absent/ambiguous,
   plus an integration test proving the safe case (newer local data survives).
4. **API/DTO changes stay backward compatible** with the currently deployed PHP server: absent
   fields must mean "skip", never "wipe"; no new required field; no tightened response acceptance
   without confirming the live server contract first.
5. **No Room schema change without** committed schema JSON, a migration test, and a manual
   upgrade check from the previous release database.
6. **Caps and limits only affect pathological input.** Reader/transfer size caps must be proven
   against normal books (existing fixtures) as well as bomb/truncated fixtures.
7. **Large refactors never mix with behavior changes.** Phase 8 is structure-only: same behavior
   before and after, verified by the Phase 0 tests.
8. **Every phase exits green** on the CI gate: `./gradlew ktlintCheck lintDebug testDebugUnitTest assembleDebug`
   (plus `testReleaseUnitTest assembleRelease` for phases touching minification/signing paths).
9. **Release flow unchanged:** fixes are committed to `main` as they land; version tags follow the
   existing release policy (a phase may span several tags).
10. **Debug-only behavior stays debug-only:** cleartext LAN HTTP and any test hooks never ship in
    release configuration.

---

## Phase overview

| Phase | Theme | Runtime risk | Depends on | Status |
|-------|-------|--------------|------------|--------|
| 0 | Verification baseline, docs & hygiene | None (tests/docs only) | — | Done |
| 1 | Sync data-integrity guards & cold-start auth hydration | Low (prevents data loss) | 0 | Done (pending CI) |
| 2 | Sync protocol hardening & outbox coalescing | Medium (needs server contract check) | 0, 1 | Not started |
| 3 | Transfer, PDF/CBZ, TTS download & parser crash/data-loss fixes | Low (local only) | 0 | Not started |
| 4 | Reader, Narrator JNI & Activity lifecycle correctness | Medium (state machine) | 0 | Not started |
| 5 | Security hardening | Low-Medium (host pinning first) | 0 | Not started |
| 6 | Annotation data safety | Medium (destructive cleanup) | 0, 5 | Not started |
| 7 | Performance & UI quick wins | Low (UI/perf only) | 0 | Not started |
| 8 | Architecture consolidation | Medium (large diffs, no behavior change) | 0–7 recommended | Not started |
| 9 | Direction features | Low (additive, server-first) | 0, server API | Not started |

---

## Phase 0 — Verification baseline, docs & hygiene

**Goal:** make every later phase provable. No production code changes.

**Deployment safety:** test-only dependencies, documentation, formatting and removal of verified-unused
dependencies. The only build-affecting change is DEBT-03; confirm a release build after it.

### Tasks

- [x] **TEST-01** Add an Android-bound test layer (Robolectric + androidx.test + room-testing) so
      Keystore crypto, Room and WorkManager code can be exercised. Evidence: `app/build.gradle.kts:41,181-184`;
      no `androidTest` dir; `KeystoreCrypto.kt:27-51` and `SecureAuthStore.kt:52-96` untested. Effort M.
      Test: KeystoreCrypto round-trip/tamper/IV-uniqueness; SecureAuthStore save/clear/key-invalidation.
- [x] **DEP-02** Commit the exported Room schema JSON (reconstruct v1 if needed) and write a 1→2
      migration test that preserves colliding bookmark/highlight/note IDs. Evidence:
      `MythosDatabase.kt:28-29,40-81`, `app/build.gradle.kts:130-133`; no `app/schemas`. Effort S.
- [x] **TEST-02** Characterization tests for SyncManager merge + outbox drain. Evidence:
      `SyncManager.kt:101-193,219-296`. Effort M. Cover: empty `existingBookIds`, `fullSync`,
      stale-progress arbitration, 409 progress drop, unknown mutation drop, failed mutation stays queued.
- [x] **TEST-04** Transfer integrity tests (checksum mismatch, truncated file, missing file, atomic rename).
      Evidence: `TransferWorkers.kt:341-471,532`. Effort M. Extract the verification/rename logic into a
      pure function if needed.
- [x] **TEST-03** MOBI/EPUB edge-case fixtures: PalmDOC, HUFF/CDIC, KF8/combo, truncated records, broken OPF.
      Evidence: `MobiParser.kt:87,198-231,304-352,622-713`; only an uncompressed MOBI6 fixture exists
      (`NativeReaderEngineTest.kt:346-377`). Effort M.
- [x] **TEST-05** AnnotationRepository CRUD/error tests with MockWebServer + in-memory Room. Evidence:
      `AnnotationRepository.kt:37-53,272-309`. Effort S-M.
- [x] **TEST-06** Replace wall-clock assertions in interceptor tests with attempt-count/cancellation
      assertions (inject a virtual clock). Evidence: `ApiClientInterceptorTest.kt:173-184,222-233`. Effort S.
- [x] **DX-01** Add `AGENTS.md` (architecture map, build/test commands, invariants: dual clients,
      Keystore-only credentials, position parity, pinned catalog) and a `CLAUDE.md` pointer. Effort S.
- [x] **DX-02** Document building from source (JDK 17, SDK 35, `local.properties`, debug command,
      release-signing env vars) and add `local.properties.example`. Evidence: `README.md:60-64`,
      `CONTRIBUTING.md:16-20`, `app/build.gradle.kts:12-28`. Effort S.
- [x] **DX-03** Add ktlint (pinned in the catalog) and a CI `ktlintCheck` step; the rules already exist in
      `.editorconfig:14-16` but nothing enforces them. Effort S.
- [x] **DEP-01** Make dependency drift visible (enable the disabled lint checks or add Renovate/Dependabot for
      Gradle). Evidence: `app/build.gradle.kts:126`, `libs.versions.toml:2-22`. Effort S for visibility.
- [x] **DOCS-01** Write `docs/sync-protocol.md`: payload fields, merge/clear rules, 409 handling, outbox
      lifecycle, timestamp formats. Evidence: `SyncManager.kt:108-166`, `CONTRIBUTING.md:13`. Effort S-M.
- [x] **DEBT-03** Remove unused declared dependencies: `androidx.navigation.compose` and
      `androidx.compose.ui.tooling.preview` (zero imports). `com.google.android.material` stays:
      `themes.xml` inherits `Theme.Material3.DayNight.NoActionBar` from it.
      Evidence: `app/build.gradle.kts:142,150,155`. Effort S. Verify with a release build.

### Exit criteria
- CI green with the new tests.
- Every module touched by Phases 1–7 has at least one characterization test.
- Room schema JSON committed; migration test passes.

---

## Phase 1 — Sync data-integrity guards & cold-start auth hydration

**Goal:** stop sync from silently discarding local reading progress, failing on ≥1,000 books,
replaying concurrent outbox mutations, or failing in cold background WorkManager processes.
No API contract changes.

**Deployment safety:** behavior changes only remove data loss and cold-process failures;
well-formed responses behave the same. All four items are covered by SyncManager / worker tests.

### Tasks

- [x] **COR-01** Replace `OnConflictStrategy.REPLACE` book upsert with `@Upsert` (or UPDATE-then-INSERT)
      that does not delete the parent row and cascade-wipe `reading_progress` / `book_files`, and snapshot
      existing progress before upserting so `shouldOverwriteProgress` sees local rows. Evidence:
      `SyncManager.kt:133-146`, `MythosDao.kt:78-79`, `Entities.kt:40-83`. Effort M, risk MED.
      Test: newer local progress and local `book_files` survive an older server payload.
- [x] **COR-10** Delete missing books without exceeding SQLite's 999-parameter limit (query local IDs,
      compute diff in Kotlin, and delete removed IDs in chunks ≤900). Evidence:
      `MythosDao.kt:114-115`, `SyncManager.kt:130`. Effort S. Test with a 1,500-ID list.
- [x] **COR-04** Serialize `drainOutbox` (Mutex/single-flight) and guard `syncNow` against overlap.
      Evidence: `SyncManager.kt:101-193,219-296,233-237`, `MainShellScreen.kt:278-280`. Effort S.
      Test: two concurrent drains never send the same mutation twice; overlapping `syncNow` calls serialize.
- [x] **COR-13** Hydrate `SecureAuthStore` (`authStore.currentSession()`) before making `@ApiClient`
      calls in cold-process background paths (`SyncManager.drainOutbox()`, `DownloadBookWorker`,
      `UploadBookWorker`) so background WorkManager runs after process death never fail with empty
      `snapshotServerUrl()`/`snapshotBearerToken()` or delete queued uploads. Evidence:
      `SecureAuthStore.kt:50-100`, `NetworkModule.kt:328-331`, `SyncManager.kt:219-234,333-340`,
      `TransferWorkers.kt:341-366,522-553,644-646`. Effort S. Test: cold `SecureAuthStore` (uncollected
      `sessionFlow`) + `drainOutbox()` hydrates credentials and sends Bearer auth.

### Exit criteria
- A newer local progress row is never overwritten by an older server snapshot.
- Sync succeeds with >999 books.
- Concurrent drain and `syncNow` tests pass.
- Cold-process `drainOutbox()` and transfer workers hydrate credentials from DataStore before API calls.

---

## Phase 2 — Sync protocol hardening & outbox coalescing

**Goal:** make a malformed/partial sync response non-destructive, stop losing the newest queued
position on conflicts, and eliminate infinite poison-pill outbox retries.

**Deployment safety:** requires confirming the deployed server always sends `ok`, `full_sync` and
`existing_book_ids`. The guards default to *skip the destructive branch*, which is backward compatible
even if an older server omits fields. No server change is required for COR-02; COR-03 keeps the
existing 409 semantics but rebases once.

### Tasks

- [ ] **COR-02** Reject payloads unless `ok` is true, and make `fullSync`/`existingBookIds` nullable so
      "absent" is distinguishable from "empty"; skip destructive branches when absent. Evidence:
      `SyncManager.kt:115-131,149-151`, `MythosApiDtos.kt:58-61`. Effort S. Tests with PHP-default JSON shapes.
- [ ] **COR-03** Coalesce pending progress mutations per (book, format) to the newest payload before
      draining, and on 409 rebase once using the returned `server_progress.updated_at` (or persist and
      retry) instead of dropping silently. Evidence: `SyncManager.kt:256-268`,
      `ReaderViewModel.kt:799-810`. Effort M, risk MED. Test: offline saves A→B→C end with C on the server.
- [ ] **PERF-08** Collapse outbox rows per (type, entityId) keeping the newest, and delete superseded IDs
      in one statement after success. Evidence: `SyncManager.kt:220-293`. Effort M. Test: N offline edits
      produce 1 request per entity.
- [ ] **COR-14** Prevent poison-pill outbox loops: drop terminal 4xx client errors (400/404/422) and
      malformed `payloadJson` after logging, persist `retryCount`/`lastError` on transient failures with
      a retry cap, and stop `ReaderViewModel.persistProgress` from queueing terminal 4xx responses.
      Evidence: `SyncManager.kt:227-295`, `ReaderViewModel.kt:849-853`. Effort S. Test: 404/422 and
      corrupt JSON rows are dropped and do not wedge `SyncOutboxWorker`.

### Exit criteria
- A 200 response with `ok:false` or missing fields changes nothing locally.
- Queued progress converges to the newest position after reconnect.
- Terminal 4xx or corrupt outbox rows cannot loop forever.

---

## Phase 3 — Transfer, PDF/CBZ, TTS download & parser crash/data-loss fixes

**Goal:** transient failures become retryable, downloads cannot delete each other's temp files,
PDF/CBZ/TTS media resources cannot race or leak, and hostile book files cannot OOM or overflow the stack.

**Deployment safety:** all changes are local to transfer/parser code; size caps and recursion guards
only affect pathological input. Run the normal-book fixtures plus the new bomb/deep-nesting fixtures.

### Tasks

- [ ] **COR-06** Map `IOException`/HTTP 5xx to `Result.retry()` with backoff; keep `Result.failure()` for
      4xx/validation. Delete the staged upload file only after success or a definitive abort (not in
      `finally`), and clean up partial `tempFile` on staging exception. Evidence:
      `TransferWorkers.kt:155-177,479-497,635-646`. Effort S.
- [ ] **COR-05** Use a per-attempt temp file (or refuse to start while a worker is active), cancel unique
      work in `removeLocalDownload`, and rethrow `CancellationException` instead of writing FAILED.
      Evidence: `TransferWorkers.kt:115-119,353-354,479-497`, `BookDetailScreen.kt:399-451`. Effort S.
- [ ] **SEC-02 / COR-11** Read archive entries through a bounded stream (ignoring spoofable `ZipEntry.size`;
      per-entry and per-book budget), cap cached chapter text, and add decompression/allocation ceilings in
      `MobiParser`: `MAX_RECORD_BYTES`, `MAX_TOTAL_TEXT_BYTES`, `MAX_SECTION_BYTES`, `tagxLength` bounds
      before `ArrayList` allocation (`MobiParser.kt:322-325`), `loadKf8Text` `totalFragLen` cap
      (`MobiParser.kt:735-741`), `setupHuffCdic` `j * 2 + 2 <= data.size` & `codeLength` bounds
      (`MobiParser.kt:234-240`), `decompressPalmDoc` `Int`-overflow guard (`MobiParser.kt:158-160`), and
      `parseHeader` size checks (`MobiParser.kt:988-1025`). Evidence: `ReaderEngines.kt:480-485,541`,
      `EpubParser.kt:114-119`, `MobiParser.kt:97-122,153-195,234-284,322-325,735-741,988-1025`. Effort M.
      Test: high-ratio zip and crafted MOBI/KF8 fixtures abort gracefully; normal books still open.
- [ ] **SEC-05** Depth/cycle guards & close safety: iterative DOM walk or depth cap in `HtmlBlockParser`,
      visited/depth guard in HUFF decompression and `readKf8Toc` cyclic `parent` walk (`MobiParser.kt:793-809`),
      CSS `@media`/`@supports` nesting limit (`SimpleCss.kt:65-73`), and `@Synchronized` + `closed` flag in
      `MobiParser.close()` plus `runCatching` on `mobi-flow:` (`MobiParser.kt:61-63,877-892`). Effort S.
- [ ] **COR-15** Fix `PdfBookReaderView` / `CbzBookReaderView` resource safety: guard `page.width > 0`
      and cap `targetHeight` (`<= 2048`/`4096`), track `ParcelFileDescriptor`/`PdfRenderer`/`ZipFile` in
      `AtomicReference` to close on `LaunchedEffect` cancellation, and serialize `PdfRenderer.close()`
      with `renderMutex` + closed flag. Evidence: `ReaderEngines.kt:198-227,301-321,388-425`. Effort S.
- [ ] **COR-16** Fix `VoiceModelRepository` download/playback reliability: claim `activeDownloads`
      atomically (`putIfAbsent` + `remove(voiceId, job)`), cancel the OkHttp `Call` on coroutine cancel,
      `join()` cancelled install in `removeVoice()` before `deleteRecursively()`, cap `.tar.bz2`/`.mp3`
      download bytes and `VoiceArchiveExtractor` entry count, leave `AudioTrack`/`MediaPlayer` `release()`
      to owning coroutine `finally` blocks, and surface `MediaPlayer` errors via `resumeWithException`.
      Evidence: `VoiceModelRepository.kt:178-305,348-466`, `VoiceArchiveExtractor.kt:42-78`. Effort M.
- [ ] **PERF-06 / COR** Never retry chapter pagination on the main thread: retry on `Dispatchers.Default`
      with a fresh measurer, or surface the error. Evidence: `EpubMobiReader.kt:770-790`. Effort S.

### Exit criteria
- Dropped connection → download retries and succeeds.
- Failed upload keeps the staged file.
- Zip-bomb, crafted MOBI/KF8, extreme-aspect PDF, and deep-nesting fixtures fail gracefully (no OOM, no StackOverflow).
- Normal book fixtures still open.

---

## Phase 4 — Reader, Narrator JNI & Activity lifecycle correctness

**Goal:** eliminate Sherpa-ONNX JNI crashes and TTS leaks, make reader and book-detail navigation
respect Android Back and config changes, and release book memory on close.

**Deployment safety:** behavior for a normal single session is unchanged; these fixes eliminate
native crashes, Back-exit bugs, and rotation/re-entry races. Add a manual QA checklist (rotate,
fast back-and-forth, Back gesture, audiobook voice switch) per PR.

### Tasks

- [ ] **COR-17** Eliminate Sherpa-ONNX `OfflineTts` native use-after-free (`SIGSEGV`) in
      `NarratorController`: keep `ensurePiperTts()` + `tts.generate()` inside a single `piperMutex.withLock`
      block with a `@Volatile released` flag, and run `free()` under `piperMutex` on an independent
      cleanup scope so `releaseNativeTtsEngines()` and voice switching never free a handle mid-inference.
      Evidence: `NarratorController.kt:679-685,700-706,791-810,911-920`. Effort S-M.
- [ ] **COR-18** Fix `TtsAudioSupport.initSystemTextToSpeech()` to call `cont.resumeWithException(IOException(...))`
      instead of `cont.cancel(IOException(...))` so Android TTS init failures enter caller error handlers
      instead of rethrowing `CancellationException`, leaking AudioFocus/`BroadcastReceiver`, and wedging UI.
      Evidence: `TtsAudioSupport.kt:122-130`, `NarratorController.kt:636-651`, `VoiceModelRepository.kt:335-340`.
      Effort S. Test: failed TTS init releases focus/receiver and surfaces error state.
- [ ] **COR-19** Track `NarratorController` chapter-load coroutines (`openAtLocator`, `previousChapter`,
      `nextChapter`, `jumpToChapter`) in a single cancellable `chapterLoadJob` (cancelled in `stopAndClose()`
      and `detachBook()`, re-verifying `bookSource === source`), and clear `isPreparing = false` on empty-text
      error returns. Evidence: `NarratorController.kt:145-215,316-355`. Effort S.
- [ ] **COR-08** Track and cancel the whole `load()` coroutine (and its annotation collector + background
      refresh) so only the newest session can update `_uiState`. Evidence: `ReaderViewModel.kt:168-252`,
      `ReaderScreen.kt:131-136`. Effort S.
- [ ] **COR-09** Move teardown to `onCleared`/explicit close; `onReaderDisposed` should only flush progress.
      Evidence: `ReaderScreen.kt:138-142`, `ReaderViewModel.kt:163-166`. Effort M, risk MED.
      QA: rotate during narration → narration continues; reopen at the latest position.
- [ ] **PERF-02a** Clear `NarratorController.bookSource` and `loadedBookContent` on reader close.
      Evidence: `NarratorController.kt:77,136-139`, `ReaderViewModel.kt:154,163-166`. Effort S.
- [ ] **COR-20** Navigation & Activity/screen lifecycle fixes:
      - Add `BackHandler(onBack = onBack)` in `BookDetailScreen` and close reader via `BackHandler` in
        `ReaderScreen` when no sub-overlay is open (`BookDetailScreen.kt:192-263`, `ReaderScreen.kt:151-156`).
      - Persist `MainActivity.incomingUploads` across config changes and hold splash screen until
        `loadedSession != null` (`MainActivity.kt:46-58,107-113`).
      - Guard `AuthViewModel.verifyServer()` with `isBusy` and clear stale `infoMessage` on login success;
        distinguish `Loading` vs `NotFound` in `BookDetailScreen`; add `verticalScroll` to empty-state
        `LibraryScreen` so `PullToRefreshBox` works (`AuthViewModel.kt:76-85,172`, `BookDetailScreen.kt:205-210`,
        `LibraryScreen.kt:78-137`). Effort M.

### Exit criteria
- Closing the reader or switching voices mid-synthesis never crashes natively.
- System Back navigates back cleanly from Reader and Book Detail without exiting the app.
- Rotation does not stop narration, lose shared upload intents, or lose the last position.
- No stale annotations/book state after fast navigation; closed reader releases the book graph.

---

## Phase 5 — Security hardening

**Goal:** credentials never leave the configured origin, incoming intents and external MIME types are
constrained, sign-out isolates server data, downloaded models are verified, and logs are minimized.

**Deployment safety:** SEC-01 must keep same-host cover/paths working (test both cases). SEC-03 keeps
`content://` shares working; only `file://` and ungranted URIs are rejected. SEC-06 fails closed only when
a hash is configured. SEC-04 only reduces log content.

### Tasks

- [ ] **SEC-01** Attach the Bearer only when the resolved URL origin `(scheme, host, port)` equals the
      configured server origin (or the placeholder rewrite path), and only trigger 401 session revocation
      for configured-server origins; omit `Accept: application/json` for Coil image requests and route
      cross-host image/transfer URLs without Bearer. Evidence: `NetworkModule.kt:140-171,216-219`,
      `MythosApp.kt:52-56`, `SharedComponents.kt:41-48`, `TransferWorkers.kt:372-378,610-611`. Effort S.
      Test: absolute URL to a second MockWebServer host gets no `Authorization` and its 401 does not revoke session.
- [ ] **SEC-03** Drop the `file` scheme from VIEW filters; reject non-`content` URIs and missing read
      grants; cap staged bytes & URI count; stage only after user confirmation. Evidence:
      `AndroidManifest.xml:43-196`, `IncomingUploadSupport.kt:150-185`, `TransferWorkers.kt:143-177`,
      `MainShellScreen.kt:282-287`. Effort S.
- [ ] **SEC-06** Pin a SHA-256 per TTS voice catalog entry and verify before extraction (fail closed);
      keep the download host fixed over HTTPS. Evidence: `VoiceModelRepository.kt:194-235`,
      `NarratorModels.kt:36-37`. Effort S. Test in `NarratorEngineTest`.
- [ ] **SEC-07** Gate `signOut()` behind `ConfirmActionDialog` (highlighting pending offline mutations),
      clean up staged uploads on sign-out, and wipe local Room tables, `lastSyncUtc`, and queued WorkManager
      jobs when switching Mythos servers so Server A's outbox/cursor never leaks to Server B. Evidence:
      `MainShellScreen.kt:194-230,371-373`. Effort S-M.
- [ ] **SEC-08** Derive `ACTION_VIEW` external open MIME type from the validated `file.format` allowlist
      instead of trusting server-supplied `BookFileEntity.mimeType`. Evidence: `BookDetailScreen.kt:428-437`,
      `TransferWorkers.kt:213-232`. Effort S.
- [ ] **SEC-09** Synchronize `KeystoreCrypto.getOrCreateKey()`, stop caching transient Keystore decrypt
      failures permanently in `SecureAuthStore`, and align `normalizeServerUrl()` with
      `network_security_config.xml` (reject `http://` in release builds; allow localhost cleartext only in
      debug config). Evidence: `KeystoreCrypto.kt:34-50`, `SecureAuthStore.kt:62-79,184-208`,
      `network_security_config.xml:1-5`. Effort S.
- [ ] **SEC-10** Defense-in-depth `voiceId` allowlist/path-separator validation in `VoiceModelRepository.voiceDir()`
      and `removeVoice()` before `deleteRecursively()`. Evidence: `VoiceModelRepository.kt:295,561`. Effort S.
- [ ] **SEC-04** Log filenames as extension+size only; add generic header/JWT redaction with default-deny
      for `Authorization`/`*token*`; rotate/age out the log file; test with off-format secrets.
      Evidence: `AppLogger.kt:54-77,351-365,400-416`, `TransferWorkers.kt:180,210,547`. Effort S.

### Exit criteria
- Token never reaches a second host and external 401 never revokes session (test).
- `file://` share is rejected (test); normal `content://` share still uploads.
- Switching servers wipes prior server Room/outbox/cursor state.
- Unverified voice archive is refused; external open uses allowlisted MIME types.
- Redaction tests with off-format secrets pass.

---

## Phase 6 — Annotation data safety

**Goal:** annotation refresh never deletes local data on a bad payload, and deleted books stop leaving
phantom downloads/annotations.

**Deployment safety:** COR-12 is destructive cleanup; it must run only inside a successful sync
transaction for books confirmed removed by the server, and delete download files only after their DB
rows are gone. Keep a manual check that a normal library sync deletes nothing.

### Tasks

- [ ] **COR-07** Apply the refresh only when `ok` is true, and merge by `(type,id)` (upsert + delete only
      IDs absent from a successful full payload) instead of unconditional delete-all. Evidence:
      `AnnotationRepository.kt:37-53`, `MythosApiDtos.kt:328-333`. Effort S, risk LOW-MED.
      Test: `ok:false`/truncated payload leaves local annotations intact.
- [ ] **COR-12** In the sync transaction, delete downloads (and their files) and annotations for books no
      longer present. Evidence: `MythosDao.kt:114-118`, `Entities.kt:85-106,132-147`,
      `DownloadsScreen.kt:105-153`. Effort S. Test: removed book leaves no download row, no file, no notebook entry.

### Exit criteria
- Bad annotation payload → zero local deletions.
- Server-side book deletion reclaims storage and removes phantom UI entries.

---

## Phase 7 — Performance & UI quick wins

**Goal:** remove main-thread work, Binder clipboard crashes, and recomposition churn without functional change.

**Deployment safety:** each item is independent and can ship alone; UI changes need before/after
screenshots and the normal-navigation QA pass. No item changes data semantics.

### Tasks

- [ ] **PERF-09** Skip non-matching chapters in `HighlightAnchorEngine.resolveChapterHighlights()` without
      touching `chapter.blocks` (inspect `sectionIndex` / CFI spine step / `chapterIndexForFraction` first)
      so Compose highlight rendering never triggers synchronous main-thread EPUB ZIP I/O + Jsoup parsing.
      Evidence: `HighlightAnchorEngine.kt:217-229`, `EpubMobiReader.kt:1062-1068,1530-1536`. Effort S.
- [ ] **PERF-10** Cap `LogsScreen.copyLogsToClipboard()` to a safe Binder limit (~200 KB tail + truncation
      note) wrapped in `runCatching` to prevent `TransactionTooLargeException` crashes, and move log
      export/share coroutines out of `rememberCoroutineScope()` into `LogsViewModel`. Evidence:
      `LogsScreen.kt:178-233`. Effort S.
- [ ] **PERF-05** Bounded cache for `positionJson -> JsonObject`, reused by bookmark proximity and highlight resolution. Evidence: `AnnotationModels.kt:67-71`, `ReaderViewModel.kt:106-113`, `HighlightAnchorEngine.kt:217-229`. Effort S.
- [ ] **PERF-07** Persist download progress at ~1 s or milestone percentages (always on completion/failure); drive the live bar from WorkManager progress or an in-memory flow. Evidence: `TransferWorkers.kt:416-450`, `MainShellScreen.kt:256-267`. Effort S.
- [ ] **PERF-03** Render each notebook tab as its own `LazyColumn` with item keys. Evidence: `AnnotationComponents.kt:1105-1158`, `BookDetailScreen.kt:470-471`. Effort M.
- [ ] **PERF-04** Replace the single giant `AnnotatedString` with a keyed `LazyColumn`, one styled entry per item. Evidence: `LogsScreen.kt:251-263,387-397,445-487`, `AppLogger.kt:124-130`. Effort M.
- [ ] **PERF-01** Lazy MOBI/AZW3 chapters backed by per-section loaders; keep only the section table eager, binary-search `mobi6Filepos`, and pre-index `fid -> sectionIndex`. Evidence: `MobiParser.kt:503-520,541,688-710,714,905-910`, `EpubParser.kt:57-76`. Effort M, risk MED (needs TEST-03 fixtures).
- [ ] **PERF-02b** LRU-bound `Chapter.cachedBlocks` (e.g. 16–32 chapters). Evidence: `BookModel.kt:135-180`. Effort M, risk MED.
- [ ] **PERF-11** Remaining UI/Compose perf & polish: offload `File.exists()` in `BookDetailScreen` and
      `walkTopDown()` in `NarratorController.resolveEffectiveVoice` from Main; switch `BookCoverArtwork`
      from `SubcomposeAsyncImage` to `AsyncImage`; remove composition-time `HashMap` mutation & cap window
      in `ContinuousScrollBookReader`; fix `DownloadsScreen` nested `Scaffold` double insets & confirm
      offline file deletion; sort `HomeScreen` "Recently Added" by `createdAt`; preserve annotation editor
      drafts across rotation; add missing `TextOverflow.Ellipsis` on single-line titles/filenames.
      Evidence: `BookDetailScreen.kt:230,358-396`, `NarratorController.kt:446-455`, `LibraryComponents.kt:61-68`,
      `EpubMobiReader.kt:1292,1417-1453`, `DownloadsScreen.kt:60-72,124-138`, `HomeScreen.kt:47`,
      `AnnotationComponents.kt:278-321`. Effort M.

### Exit criteria
- No functional diff; memory/CPU improvement measured or visibly verified.
- Normal books open and page identically; copying full logs never crashes Binder IPC.

---

## Phase 8 — Architecture consolidation

**Goal:** reduce the 3–4-way duplication in the reader and annotation stacks and split oversized files.

**Deployment safety:** structure-only. Start only when Phase 0 tests exist and Phases 1–7 are done or
explicitly deferred. Every PR must keep behavior identical and CI green; no feature work mixed in.

### Tasks

- [ ] **DEBT-01** Extract a shared `ReaderPagerHost` (jump handling, settled-page position emission,
      bitmap cache, selection host) parameterized by page source and position codec; move `ReaderHelpers`
      into `reader/engine`; migrate PDF/CBZ → TXT → reflowable; split `EpubMobiReader.kt` (1,664 LOC).
      Evidence: `EpubMobiReader.kt:156-160,662-1108,1254-1596`, `ReaderEngines.kt:78-169,173-176,243-263,440-463`.
      Effort L, risk MED.
- [ ] **DEBT-02** One shared lazy `AnnotationList` and one `AnnotationMutationController` used by Reader,
      MainShell and BookDetail ViewModels; split `AnnotationComponents.kt` (1,375 LOC). Evidence:
      `AnnotationComponents.kt:786-1375`, `ReaderViewModel.kt:550-578`, `AnnotationActionController.kt:123-142`.
      Effort L, risk MED.
- [ ] **DEBT-04** Split oversized `MobiParser.kt` (1,116 LOC → compression, INDX, KF8) and
      `NarratorController.kt` (1,044 LOC → `PiperSynthesizer`, `NarratorAudioFocus`); wire or delete
      dead `BookContent.resolveInternalLink`; replace silent `catch (_: Throwable)` in
      `ProgressSaveCoordinator.drainLoop` with `Exception` + logging hook; use `.update` and report all
      errors in `MainShellViewModel.stageIncomingUploads`. Evidence: `MobiParser.kt`, `NarratorController.kt`,
      `BookModel.kt:59-67`, `ProgressSaveCoordinator.kt:157-159`, `MainShellScreen.kt:165-182`. Effort M.

### Exit criteria
- Reader and annotation behavior unchanged (QA checklist + tests).
- Duplicated code sites reduced; no new god files.

---

## Phase 9 — Direction features

**Goal:** close the visible product gaps. These are additive features, each needing its own design
spike and server-side contract.

**Deployment safety:** server-first: a feature ships on Android only after the Mobile API v1 endpoint
exists and is backward compatible. No existing DTO fields change meaning.

### Tasks

- [ ] **DIR-01** Collections/Series/Smart Shelf management: spike the Mobile API v1 CRUD + add/remove-book
      endpoints, extend the outbox with `COLLECTION_*` mutations, turn Browse cards into detail screens.
      Evidence: `BrowseScreen.kt:35,92-95`, `SyncManager.kt:154-161`, `MythosApiService.kt:13-134`
      (no collection endpoints). Effort M-L.
- [ ] **DIR-02** Annotation import: Markdown/JSON parser + server bulk-import endpoint + ID-mapping and
      content-hash dedupe, surfaced from Book Detail with a preview. Evidence:
      `AnnotationModels.kt:180-196` (export only), `MythosDatabase.kt:36-39` (composite key).
      Effort M, risk MED.

### Exit criteria
- Each feature has a small design doc (API shape, ID/merge strategy, rollback) before implementation.
- Android stays compatible with servers that do not yet expose the new endpoints.
