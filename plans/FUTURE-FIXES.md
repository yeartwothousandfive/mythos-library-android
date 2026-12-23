# Future Fixes & Improvements — Phased Backlog

Source: full static audit of Mythos Library Android on 2026-12-23, against `HEAD 833b50a`.
Every item below was verified by re-reading the cited code. Nothing in this file has been implemented yet.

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
8. **Every phase exits green** on the CI gate: `./gradlew lintDebug testDebugUnitTest assembleDebug`
   (plus `testReleaseUnitTest assembleRelease` for phases touching minification/signing paths).
9. **Release flow unchanged:** fixes are committed to `main` as they land; version tags follow the
   existing release policy (a phase may span several tags).
10. **Debug-only behavior stays debug-only:** cleartext LAN HTTP and any test hooks never ship in
    release configuration.

---

## Phase overview

| Phase | Theme | Runtime risk | Depends on | Status |
|-------|-------|--------------|------------|--------|
| 0 | Verification baseline, docs & hygiene | None (tests/docs only) | — | In progress |
| 1 | Sync data-integrity guards | Low (prevents data loss) | 0 | Not started |
| 2 | Sync protocol hardening & outbox coalescing | Medium (needs server contract check) | 0, 1 | Not started |
| 3 | Transfer & parser crash/data-loss fixes | Low (local only) | 0 | Not started |
| 4 | Reader lifecycle correctness & memory release | Medium (state machine) | 0 | Not started |
| 5 | Security hardening | Low-Medium (host pinning first) | 0 | Not started |
| 6 | Annotation data safety | Medium (destructive cleanup) | 0, 5 | Not started |
| 7 | Performance quick wins | Low (UI/perf only) | 0 | Not started |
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
- [ ] **DEP-02** Commit the exported Room schema JSON (reconstruct v1 if needed) and write a 1→2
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

## Phase 1 — Sync data-integrity guards

**Goal:** stop sync from silently discarding local reading progress and corrupting the outbox order.
No API contract changes.

**Deployment safety:** behavior changes only remove data loss; well-formed responses behave the same.
All three items are covered by the Phase 0 SyncManager tests.

### Tasks

- [ ] **COR-01** Snapshot existing progress timestamps *before* the book upsert (or replace the REPLACE
      upsert with an UPDATE-then-INSERT upsert that does not delete the parent row), so the 409 filter
      actually sees local rows. Evidence: `SyncManager.kt:133-146`, `MythosDao.kt:78-79`,
      `Entities.kt:63-83`. Effort M, risk MED. Test: newer local progress survives an older server payload.
- [ ] **COR-10** Chunk `deleteBooksNotIn` IDs into batches (≤900) or stage IDs in a temp table.
      Evidence: `MythosDao.kt:114-115`, `SyncManager.kt:130`. Effort S. Test with a 1,500-ID list.
- [ ] **COR-04** Serialize `drainOutbox` (Mutex/single-flight) and guard `syncNow` against overlap.
      Evidence: `SyncManager.kt:219-296,233-237`, `MainShellScreen.kt:278-280`. Effort S. Test: two
      concurrent drains never send the same mutation twice.

### Exit criteria
- A newer local progress row is never overwritten by an older server snapshot.
- Sync succeeds with >999 books.
- Concurrent drain test passes.

---

## Phase 2 — Sync protocol hardening & outbox coalescing

**Goal:** make a malformed/partial sync response non-destructive and stop losing the newest queued
position on conflicts.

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

### Exit criteria
- A 200 response with `ok:false` or missing fields changes nothing locally.
- Queued progress converges to the newest position after reconnect.

---

## Phase 3 — Transfer & parser crash/data-loss fixes

**Goal:** transient failures become retryable, downloads cannot delete each other's temp files, and
hostile book files cannot OOM or overflow the stack.

**Deployment safety:** all changes are local to transfer/parser code; size caps and recursion guards
only affect pathological input. Run the normal-book fixtures plus the new bomb/deep-nesting fixtures.

### Tasks

- [ ] **COR-06** Map `IOException`/HTTP 5xx to `Result.retry()` with backoff; keep `Result.failure()` for
      4xx/validation. Delete the staged upload file only after success or a definitive abort (not in
      `finally`). Evidence: `TransferWorkers.kt:489-507,645-656`. Effort S.
- [ ] **COR-05** Use a per-attempt temp file (or refuse to start while a worker is active), cancel unique
      work in `removeLocalDownload`, and rethrow `CancellationException` instead of writing FAILED.
      Evidence: `TransferWorkers.kt:115-119,353-354,489-507`, `BookDetailScreen.kt:399-451`. Effort S.
- [ ] **SEC-02 / COR-11** Read archive entries through a bounded stream (per-entry and per-book budget),
      cap cached chapter text, and add a decompression-ratio ceiling for MOBI/HUFF. Evidence:
      `ReaderEngines.kt:482,541`, `EpubParser.kt:117-118`, `MobiParser.kt:114-121`. Effort M.
      Test: high-ratio zip fixture aborts gracefully; normal books still open.
- [ ] **SEC-05** Depth/cycle guards: iterative DOM walk or depth cap in `HtmlBlockParser`, visited/depth
      guard in HUFF decompression before marking entries, CSS nesting limit. Evidence:
      `HtmlBlockParser.kt:83-97,196,209`, `MobiParser.kt:250-284`, `SimpleCss.kt:65-73`. Effort S.
- [ ] **PERF-06 / COR** Never retry chapter pagination on the main thread: retry on `Dispatchers.Default`
      with a fresh measurer, or surface the error. Evidence: `EpubMobiReader.kt:770-790`. Effort S.

### Exit criteria
- Dropped connection → download retries and succeeds.
- Failed upload keeps the staged file.
- Zip-bomb and deep-nesting fixtures fail gracefully (no OOM, no StackOverflow).
- Normal book fixtures still open.

---

## Phase 4 — Reader lifecycle correctness & memory release

**Goal:** reader sessions survive rotation and overlapping loads, and book memory is released when the
reader closes.

**Deployment safety:** behavior for a normal single session is unchanged; these fixes only affect
re-entry/rotation/dispose paths. Add a manual QA checklist (rotate, fast back-and-forth, audiobook) per PR.

### Tasks

- [ ] **COR-08** Track and cancel the whole `load()` coroutine (and its annotation collector) so only the
      newest session can update `_uiState`. Evidence: `ReaderViewModel.kt:168-251`, `ReaderScreen.kt:131-136`. Effort S.
- [ ] **COR-09** Move teardown to `onCleared`/explicit close; `onReaderDisposed` should only flush progress.
      Evidence: `ReaderScreen.kt:138-142`, `ReaderViewModel.kt:163-166`. Effort M, risk MED.
      QA: rotate during narration → narration continues; reopen at the latest position.
- [ ] **PERF-02a** Clear `NarratorController.bookSource` and `loadedBookContent` on reader dispose.
      Evidence: `NarratorController.kt:77,136-139`, `ReaderViewModel.kt:154,163-166`. Effort S.

### Exit criteria
- Rotation does not stop narration or lose the last position.
- No stale annotations/book state after fast navigation.
- Closed reader releases the book graph.

---

## Phase 5 — Security hardening

**Goal:** credentials never leave the configured origin, incoming intents are constrained, downloaded
models are verified, and logs are minimized.

**Deployment safety:** SEC-01 must keep same-host cover/paths working (test both cases). SEC-03 keeps
`content://` shares working; only `file://` and ungranted URIs are rejected. SEC-06 fails closed only when
a hash is configured. SEC-04 only reduces log content.

### Tasks

- [ ] **SEC-01** Attach the Bearer only when the resolved URL origin equals the configured server origin
      (or the placeholder rewrite path); route cross-host image/transfer URLs through the Storage client.
      Evidence: `NetworkModule.kt:111,136-140,187-190`, `MythosApp.kt:55`, `SharedComponents.kt:43-44`.
      Effort S. Test: absolute URL to a second MockWebServer host gets no `Authorization`.
- [ ] **SEC-03** Drop the `file` scheme from VIEW filters; reject non-`content` URIs and missing read
      grants; cap staged bytes; stage only after user confirmation. Evidence: `AndroidManifest.xml:85-86`,
      `IncomingUploadSupport.kt:150-185`, `TransferWorkers.kt:160-171`, `MainShellScreen.kt:282-287`. Effort S.
- [ ] **SEC-06** Pin a SHA-256 per TTS voice catalog entry and verify before extraction (fail closed);
      keep the download host fixed over HTTPS. Evidence: `VoiceModelRepository.kt:194-235`,
      `NarratorModels.kt:36-37`. Effort S. Test in `NarratorEngineTest`.
- [ ] **SEC-04** Log filenames as extension+size only; add generic header/JWT redaction with default-deny
      for `Authorization`/`*token*`; rotate/age out the log file; test with off-format secrets.
      Evidence: `AppLogger.kt:54-77,351-365,400-416`, `TransferWorkers.kt:180,210,547`. Effort S.

### Exit criteria
- Token never reaches a second host (test).
- `file://` share is rejected (test); normal `content://` share still uploads.
- Unverified voice archive is refused.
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

## Phase 7 — Performance quick wins

**Goal:** remove main-thread work and recomposition churn without functional change.

**Deployment safety:** each item is independent and can ship alone; UI changes need before/after
screenshots and the normal-navigation QA pass. No item changes data semantics.

### Tasks

- [ ] **PERF-05** Bounded cache for `positionJson -> JsonObject`, reused by bookmark proximity and highlight resolution. Evidence: `AnnotationModels.kt:67-71`, `ReaderViewModel.kt:106-113`, `HighlightAnchorEngine.kt:217-229`. Effort S.
- [ ] **PERF-07** Persist download progress at ~1 s or milestone percentages (always on completion/failure); drive the live bar from WorkManager progress or an in-memory flow. Evidence: `TransferWorkers.kt:416-450`, `MainShellScreen.kt:256-267`. Effort S.
- [ ] **PERF-03** Render each notebook tab as its own `LazyColumn` with item keys. Evidence: `AnnotationComponents.kt:1105-1158`, `BookDetailScreen.kt:470-471`. Effort M.
- [ ] **PERF-04** Replace the single giant `AnnotatedString` with a keyed `LazyColumn`, one styled entry per item. Evidence: `LogsScreen.kt:251-263,387-397,445-487`, `AppLogger.kt:124-130`. Effort M.
- [ ] **PERF-01** Lazy MOBI/AZW3 chapters backed by per-section loaders; keep only the section table eager. Evidence: `MobiParser.kt:503-520,688-710,714`, `EpubParser.kt:57-76`. Effort M, risk MED (needs TEST-03 fixtures).
- [ ] **PERF-02b** LRU-bound `Chapter.cachedBlocks` (e.g. 16–32 chapters). Evidence: `BookModel.kt:135-180`. Effort M, risk MED.

### Exit criteria
- No functional diff; memory/CPU improvement measured or visibly verified.
- Normal books open and page identically.

---

## Phase 8 — Architecture consolidation

**Goal:** reduce the 3–4-way duplication in the reader and annotation stacks.

**Deployment safety:** structure-only. Start only when Phase 0 tests exist and Phases 1–7 are done or
explicitly deferred. Every PR must keep behavior identical and CI green; no feature work mixed in.

### Tasks

- [ ] **DEBT-01** Extract a shared `ReaderPagerHost` (jump handling, settled-page position emission,
      bitmap cache, selection host) parameterized by page source and position codec; move `ReaderHelpers`
      into `reader/engine`; migrate PDF/CBZ → TXT → reflowable. Evidence: `EpubMobiReader.kt:156-160,662-1108,1254-1596`,
      `ReaderEngines.kt:78-169,173-176,243-263,440-463`. Effort L, risk MED.
- [ ] **DEBT-02** One shared lazy `AnnotationList` and one `AnnotationMutationController` used by Reader,
      MainShell and BookDetail ViewModels. Evidence: `AnnotationComponents.kt:786-1375`,
      `ReaderViewModel.kt:550-578`, `AnnotationActionController.kt:123-142`. Effort L, risk MED.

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
