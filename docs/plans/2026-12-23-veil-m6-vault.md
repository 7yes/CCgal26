# Veil M6 — Encrypted vault

- **Date:** 2026-12-23 (outline), detailed 2026-12-28
- **Status:** **Approved 2026-12-28.** Decisions D1-D6 answered (D4 changed: sharing from the vault is allowed). Phase A starting.
- **Depends on:** M5 (videos), done
- **Spec:** amends `docs/designs/2026-12-09-veil-gallery-design.md` §3.4, §3.5, §5 (Task 24)

## 1. Goal
Pictures and videos that carry at least one private tag are **encrypted into app-private storage
and permanently deleted from MediaStore**, so no other app (gallery, file manager, cloud backup)
can see them. Veil keeps showing them under the existing private rules (strict in Veil, inclusive
in Veil Keys).

## 2. Decisions already made (user, 2026-12-23)
1. **Tag-driven vault.** The first private tag moves an item into the vault; removing the last
   private tag moves it back out to its original folder.
2. ~~No sharing from the vault.~~ **Changed 2026-12-28: sharing from the vault is allowed**, including
   mixed selections (see §5.7).
3. **App-level lock only.** The Keystore key needs no per-use authentication; Veil's lock and the
   Veil Keys gate decide who can read. Thumbnails and playback never prompt.

## 3. Threat model (what this does and does not protect)
- **Protects against:** other apps with media access, file managers, cloud photo backup, `adb`
  backup, and someone browsing the phone's storage. Original files are gone from MediaStore and
  the vault files are AES-256-GCM encrypted with a hardware-backed key.
- **Does not protect against:** a rooted phone with Veil unlocked and running; someone who
  unlocks Veil; copies made before the move (cloud backup already uploaded them, screenshots);
  a copy the user shares out of the vault (the receiving app keeps what it gets);
  forensic reading of the plaintext metadata we deliberately keep in Room (dates, sizes,
  dimensions, folder name, which tags an item has).
- **Irreversible if Veil's data is lost:** uninstalling Veil, "Clear data", a factory reset, or
  reinstalling with a different signing key destroys the vault key, so the items are gone for good
  (excluded from backup on purpose, otherwise a restore would carry files without their key).
  The plan therefore adds a prominent first-use warning and a **Restore all** action (Task 20).

## 4. Findings in the current code that shape the design
- `MediaSyncer.sync()` calls `dao.markOtherVolumesUnavailable(mounted.keys)`: any row whose
  `volumeName` is not a mounted volume is **hidden**. Vault rows need a pseudo-volume and an
  exclusion there, or the first sync would hide the whole vault.
- Sync, `refresh`, the fingerprint "twin" tag logic (`inheritTwinTags`, `sharePrivateTagsWith
  Twins`, `carry*`) and `store()` work per volume/ID. Vault rows must not be scanned, dropped,
  matched or re-tagged by them.
- Tags, favorites, visibility (`NOT_HIDDEN`, `PRIVATE_MATCH`), the timeline, albums, search and
  paging are all queries over `media` keyed by `media.id`. Keeping vault items **as rows of
  `media`** means every one of them works unchanged (lowest risk).
- Deleting originals needs consent: `MediaStoreConsentRequestFactory` + `ConsentKind.DELETE`
  and `SilentConsentSender` already exist (silent only with `MANAGE_MEDIA`).
- Coil renders `content://` URIs via the custom thumbnail fetcher; `isVideoUri()` sniffs
  `/video/media/` in the URI, which a vault URI will not contain (use the item's type).
- `WorkManager` + Hilt-Work are already dependencies (`AutoEmptyWorker`). **Tink is not.**
- Veil has no notifications today (spec §5.4). A long move needs a foreground service
  notification (see decision D6).

## 5. Design

### 5.1 Identity and index (reuse `media`)
- A vault item is a row of `media` with a **negative `id`** (MediaStore IDs are positive, so
  they can never collide), `volumeName = "vault"`, `isVault = 1` (new column, default 0) and
  `uri = veil-vault://items/<id>`. All existing queries keep working.
- `media.name` holds a placeholder ("Private photo" / "Private video"); the real name, original
  relative path, EXIF/GPS and codec details live in an **encrypted blob** (decision D1).
- Kept in plaintext because queries need them: `sortKey`, `dateTaken`, `size`, `width`,
  `height`, `durationMs`, `mimeType`, `mediaType`, `bucketId`/`bucketName`.
- New table `vault_item`: `mediaId` PK/FK (cascade) · `state` · `originalMediaId` ·
  `originalUri` · `originalVolume` · `originalFingerprint` · `fileName` / `thumbName` (random
  128-bit hex, not derived from the id) · `metaBlob` (encrypted) · `createdAt` · `lastError`.
- While an original is still in MediaStore after the encrypted copy exists (state
  `ENCRYPTED`), the original's `media` row is hidden by `AND NOT EXISTS (SELECT 1 FROM
  vault_item v WHERE v.originalMediaId = m.id)` in the shared `SHOWN` fragment, so no duplicate
  appears when unlocked.
- Vault IDs come from one transactional allocator: `MIN(-1, MIN(id) - 1)`.

### 5.2 Crypto and storage
- **Tink `StreamingAead` (AES256_GCM_HKDF_4KB)**: seekable, so video scrubbing does not need the
  whole file. Associated data = the item's vault id (a file cannot be swapped between items).
- Keyset stored by `AndroidKeysetManager`, wrapped by a hardware-backed Keystore AES-256-GCM
  master key (StrongBox when present), `setUserAuthenticationRequired(false)`.
- **Fail closed on the Keystore** (Tink 1.24 would otherwise write the keyset in CLEARTEXT if the
  master key fails while the preference is absent): before building a keyset, a preflight
  (`MasterKeyGate`: `getOrGenerateNewAeadKey` + encrypt/decrypt round trip) must succeed, and after
  `build()` we require `isUsingKeystore()`; else the just-written entry is removed and
  `VaultKeyException` thrown (nothing cached, next call retries).
- **No silent new key**: `VaultKeyProvider.requireExistingKeys()` throws when the keyset
  preferences are missing (never creates). The move pipeline MUST call it whenever the DB or the
  vault directory already holds items, so a lost preference cannot orphan the vault.
- Files: `context.noBackupFilesDir/vault/items/<hex>`, `vault/thumbs/<hex>`, `vault/tmp/` (never
  backed up by Android). Written to `tmp`, then renamed. A free-space check (size + margin) runs
  before a move starts.
- `dataExtractionRules` / `fullBackupContent` still exclude `vault/` (defence in depth) and the
  keyset preferences (`veil_vault_keys.xml`, essential; covered by `BackupRulesTest`).
- **Sweep safety** (`VaultStorage.sweep`): keeps files with unknown (0) or future mtime, tmp files
  named in the move journal (`knownTmpNames`), and skips a whole `items/`/`thumbs/` directory when
  it would delete every file while its known set is empty (`skippedSuspicious`), unless the caller
  passes `allowDeleteAll` with proof that the database is legitimately empty.
- `VaultCipher.Sealed` hashes are for the verifying step only: never logged (`toString` redacts),
  never persisted outside the encrypted metadata blob. `openChannel` authenticates per segment as
  read; `verify` is the only whole-file check.

### 5.3 Move-in (journaled, resumable, never loses the original)
`QUEUED → COPYING → METADATA → THUMBNAIL → VERIFYING → COMMITTED(ENCRYPTED) → ORIGINAL_DELETED → DONE`
(`FAILED` from any step, with the reason; the original is untouched until `ORIGINAL_DELETED`.)
1. **COPYING:** stream the original through `ContentResolver` into the encrypting writer while
   computing SHA-256 of the plaintext.
2. **METADATA / THUMBNAIL:** read details with the existing `MediaDetailsReader` (EXIF, GPS,
   retriever fields), encrypt them into `metaBlob`; make a ~512 px JPEG thumbnail (photo:
   downsampled decode; video: frame at 1 s) and store it encrypted. A thumbnail failure is not
   fatal (placeholder).
3. **VERIFYING:** decrypt the stored file and compare its hash and size with the plaintext's.
4. **COMMITTED:** one Room transaction inserts the vault `media` row, copies **all tags and the
   favorite** from the original row, and inserts `vault_item`. The item is now viewable.
5. **ORIGINAL_DELETED:** permanent delete of the original through `createDeleteRequest` (never
   the trash: a 30-day trash copy would stay readable). Silent from the worker when
   `MANAGE_MEDIA` is held; otherwise one system dialog per batch launched by the UI. If the user
   denies, the item stays `ENCRYPTED` and a banner says "N private items are still readable by
   other apps · Finish securing" (decision D2).
- The unit of work is a WorkManager worker (`VaultMoveWorker`, unique work, foreground service
  type `dataSync`, `setRequiresStorageNotLow`). Progress is also shown in the app.

### 5.4 Move-out and delete
- **Move-out** (last private tag removed, tag deleted, or Restore all): insert a pending
  MediaStore item at the original `RELATIVE_PATH` and name (collision-safe; fallback
  `Pictures/Veil` or `Movies/Veil`), write the decrypting stream, restore `DATE_TAKEN`, publish,
  verify the hash, sync the new row, **copy regular tags and the favorite to the new row**,
  then remove the vault row and files. Veil owns the new item, so no consent is needed.
- **Delete from the vault:** permanent, after a confirmation (no Undo, no bin: a bin would be a
  second copy). Routed away from the MediaStore trash flow for negative IDs.

### 5.5 Viewing without leaking
- **Gate:** a `VaultAccess` guard is open only while Veil is unlocked or the Keys gate is open;
  decrypting while it is closed throws. Closing it clears Coil's memory cache and releases players.
- **Photos/thumbnails:** a Coil fetcher for `veil-vault://` decrypts into memory (no temp file),
  disk cache disabled for these requests, memory-only cache keys.
- **Videos:** a Media3 `DataSource` over the seekable decrypting channel, used through
  `DefaultMediaSourceFactory`; no temp file and no local proxy.
- **Details** read the encrypted blob; sharing is described in §5.7.
- A test scans every cache/files directory for a marker after viewing (no plaintext on disk).

### 5.6 Tag-driven triggers
`AssignTags` with a private tag → move-in of non-vault items; `RemoveTags` leaving a vault item
with no private tag → move-out; deleting a private tag → first move out every vault item that
would become non-private (confirmation with the count). The built-in "Private" tag stays
undeletable. Private tags can only be assigned while unlocked (existing rule).

### 5.7 Sharing from the vault (decision 2 changed on 2026-12-28)
- Vault items are never written to disk decrypted. A Veil-only `VaultShareProvider`
  (`exported=false`, `grantUriPermissions=true`) serves one share URI per item,
  `content://com.syes.mgalery.vaultshare/<token>/<display name>`. `openFile` returns a **seekable
  proxy file descriptor** (`StorageManager.openProxyFileDescriptor`) backed by the seekable
  decrypting channel, so receiving apps can read, seek and `fstat` (a plain pipe would break
  apps that seek, such as video uploaders). `query` answers `DISPLAY_NAME` (the real name from the
  encrypted blob) and `SIZE`; `getType` returns the MIME type.
- Tokens come from an in-memory `ShareGrantStore`: random, unguessable, valid for 10 minutes, only
  for the items of that share, wiped when the process dies. Opening the Sharesheet relocks Veil
  (spec §3.4); the grant stays valid for its lifetime even though the vault gate is closed.
- `ShareMedia` maps `veil-vault://` items to share URIs and keeps MediaStore URIs for normal items,
  so a mixed selection works with one `ACTION_SEND_MULTIPLE`; the MIME rules stay as they are.
- The first share per Veil session asks once: "Sharing sends a decrypted copy to the other app.
  Veil can't protect it after that." (Share / Cancel).
- Tests: provider round trip (bytes, size, seeks), unknown or expired token rejected, grant
  survives the gate closing, marker scan finds no plaintext on disk, mixed-selection intent.

## 6. Tasks (subagent-driven, TDD, ktlint; never commit; checkpoint per phase)

### Phase A — Crypto core (`:data`)
1. **Tink and key provider.** Add `tink-android` (version via `version_lookup`); `VaultKeyProvider`
   (Keystore master key, `AndroidKeysetManager`); backup exclusion rules. A seam
   (`AeadProvider`) lets unit tests use an in-memory keyset (Robolectric has no Keystore).
2. **`VaultCipher`.** Encrypt stream → file (returns size + SHA-256), decrypting stream, seekable
   channel, byte-array encrypt/decrypt for blobs and thumbnails. Tests: round trip for sizes
   0, 1, 4095, 4096, 4097 and ~20 MB; tamper (flipped byte, truncation) fails; wrong associated
   data fails; seeks at segment boundaries.
3. **`VaultStorage`.** Directory layout, random names, atomic writes, free-space check, deletion,
   orphan/tmp sweep. Tests with a temp directory.

**Checkpoint A.**

### Phase B — Index isolation (`:domain`, `:data`)
4. **Room v7.** `media.isVault` (default 0), table `vault_item`, `AutoMigration(6, 7)`, schema
   file, migration test (rows and tags survive), vault-id allocator, the `NOT EXISTS` clause in
   `SHOWN`.
5. **Sync isolation.** `markOtherVolumesUnavailable`, per-volume queries, `refresh`, and the
   twin/carry tag logic ignore vault rows. Tests: vault rows survive sync under FULL, PARTIAL and
   NONE access, an unmounted volume, a MediaStore version change and the index rescan; private
   tags never leak between a vault row and a look-alike photo.
6. **Domain.** `MediaItem.isVault`, `VaultState`, `VaultRepository` and use cases, fakes.
7. **Carried-over sync hardening** (the vault deletes originals, so a wrongly dropped row
   matters): confirm "missing" IDs with a targeted `_id IN` query before deleting, keep the old
   cursor after a transient failure, a two-volume partial-failure test, one full scan after an
   index reset.

**Checkpoint B.**

### Phase C — Move pipeline (`:data`, `:app` worker)
8. **`VaultMover.moveIn`.** The journaled state machine of §5.3 with hash verification,
   thumbnail and metadata blob, Room commit copying tags and favorite. It MUST call
   `VaultKeyProvider.requireExistingKeys()` first whenever the DB or the vault directory already
   holds items (a lost key preference must never silently start a new key), and pass the
   journal's tmp names as `knownTmpNames` to `VaultStorage.sweep`.
9. **`VaultMoveWorker`.** Foreground worker, journal resume, storage constraint, cancel, retry
   on transient I/O; foreground-service manifest entries and a low-importance notification
   channel.
10. **Original deletion.** `RequestVaultOriginalsDelete` → `ConsentRequest` for `ENCRYPTED`
    items; UI launches it through the existing consent launcher; silent path from the worker with
    `MANAGE_MEDIA`; completion marks `ORIGINAL_DELETED` and refreshes the index; the
    "Finish securing" banner for denied/pending items.
11. **`VaultMover.moveOut`.** §5.4, including name collisions, missing folder fallback,
    interrupted-insert cleanup, copying regular tags and favorite.
12. **Failure injection.** Tests that stop the pipeline after every state and prove the resume
    result; the original is never deleted before `VERIFYING` and `COMMITTED`; low space;
    cancellation mid-copy; thumbnail failure is non-fatal; duplicate selection.

**Checkpoint C.**

### Phase D — Encrypted viewing (`:app`)
13. **`VaultAccess` gate.** Wired to the Veil lock and the Keys gate; closing clears Coil's
    memory cache.
14. **Coil fetchers.** `veil-vault://items|thumbs/<id>` for full images and thumbnails; disk
    cache off; thumbnail/video choice by `MediaItem.type` instead of URI sniffing.
15. **Media3 source.** `VaultDataSource` + factory; `VideoPlayerHost` uses it for vault videos;
    the existing `locked` release applies.
16. **Grid, viewer, Details.** Lock badge reuse, Details from the blob (real name, path, EXIF),
    plaintext audit test (marker scan of cache and files directories after viewing a photo
    and a video).

**Checkpoint D.**

### Phase E — Triggers and UI (`:domain`, `:app`)
17. **`VaultCoordinator`.** Hooks for `AssignTags`, `RemoveTags`, `DeleteTag` (with the
    confirmation count), progress snackbars ("Securing 3 items…").
18. **Delete from the vault.** Routing of vault IDs away from the trash use cases, confirmation
    dialog, grid selection, viewer and Keys browser; mixed selections are split.
19. **Share from the vault** (changed). `GetShareItems` returns vault items; `VaultShareProvider`
    and `ShareGrantStore` (§5.7) with the manifest provider entry; `ShareMedia` maps vault URIs;
    the first-share-per-session confirmation; mixed selections work.
20. **First-use warning and Restore all.** One-time explanation (private items are encrypted,
    removed from other apps, **lost if Veil is uninstalled or its data is cleared**); a Veil
    Keys action "Restore all" (move-out of everything) and the same warning in the Keys
    settings text.
21. **Existing M4 private items.** Veil Keys action "Secure N existing private items"
    (explicit, not automatic: decision D5), progress and errors with a retry list.
22. **Saved-state hygiene** (carried from M4 Phase C). The Keys saved-instance bundle must not
    keep vault IDs or the typed tag name after process death.

**Checkpoint E.**

### Phase F — Hardening and verification
23. **Reviews and fixes.** Read-only phase reviews, fix subagent, re-review.
24. **Spec update** (§3.4, §3.5, §5) and the M6 amendments section.
25. **Device verification** (real phone only with the user's permission; emulator cannot play
    video): MediaStore no longer lists the originals (checked by name/ID); `run-as` shows only
    random file names; marker scan finds no plaintext; hardware-decoder playback and seek of a
    vaulted video; lock → player released and memory cache cleared; interrupted move resumes
    after killing the app; a large (≥ 500 MB) video moves and plays; low-storage failure is
    graceful; move-out restores folder, date, tags and favorite.
26. **Carried-over trash-log items.** An item Veil trashed, restored and re-trashed by another
    app staying in `trash_log`, and `trash_log` rows on an SD card unmounted during a MediaStore
    rebuild escaping `forgetLogsOfChangedVolumes` (the fingerprint work closes them).

**Checkpoint F.**

## 7. Decisions (answered by the user, 2026-12-28)
D1 agreed (placeholder name + encrypted blob). D2 agreed (keep the item encrypted, banner
"Finish securing", never delete silently). D3 agreed (first-use warning + Restore all). **D4
changed: sharing from the vault is allowed, mixed selections included (§5.7).** D5 agreed (explicit
button). D6 agreed (one low-importance notification, no permission request). Original wording:
- **D1 Metadata privacy.** Recommended: placeholder name in `media.name`, real name, path and
  EXIF/GPS inside the encrypted blob. Alternative: keep names in plaintext (simpler Details, but
  a stolen database shows file names).
- **D2 Original deletion refused or impossible.** Recommended: keep the item `ENCRYPTED`
  (original stays hidden in Veil), show the "Finish securing" banner, never delete silently.
- **D3 Vault loss on uninstall / clear data.** Recommended: first-use warning + Restore all in
  M6. Alternative, later: an encrypted export file the user can store elsewhere.
- **D4 Share with a mixed selection.** Recommended (not chosen): block the whole share. The user
  chose to allow sharing from the vault.
- **D5 Existing M4 private items.** Recommended: explicit "Secure N existing private items"
  action with a confirmation. Alternative: secure them automatically on first launch.
- **D6 Foreground notification.** A long move needs a foreground service notification. Recommended:
  one low-importance channel "Vault", no permission request (the service still runs if the user
  has notifications off), in-app progress as the main signal. This is the first notification in
  Veil (spec §5.4 said none).

## 8. Risks
- A tag toggled by mistake moves data twice; warn before the first private tag on a video, and
  the move-out is the undo for a tag removal.
- Big videos take time, battery and temporary space (original + encrypted copy coexist until
  `ORIGINAL_DELETED`).
- Without `MANAGE_MEDIA`, one system delete dialog per batch while moving in.
- Decryption cost in grids: thumbnails are small (≈512 px) and cached in memory only; check
  scroll smoothness on the phone.
- Items already uploaded to a cloud photo service stay there.
- A vault item shared out of Veil leaves it decrypted; the receiving app keeps its own copy.
- Some receiving apps may read a shared file slowly or refuse a proxy file descriptor; check
  common targets (Messages, Drive, WhatsApp) on the phone in Task 25.

## 9. Carried over from M5 and earlier (mapped to tasks)
- Fingerprint gaps in `trash_log` (re-trashed by another app; SD card unmounted during a
  rebuild) → Task 26.
- Sync hardening (targeted `_id IN` confirmation, keep cursor after a transient failure,
  two-volume partial-failure test, one full scan after an index reset) → Task 7.
- Keys saved-state leak after process death → Task 22.
- Vault videos need an encrypted frame at move-in, no plaintext thumbnail in Coil's cache →
  Tasks 8 and 14.
- Real-device checks never done in M5 (rotated phone video, locked private video, process death
  mid-playback, mixed-selection share, trash from another app) → fold into Task 25 where they
  touch vault items.

## Amendments (Phase A, 2026-12-28)
- **Task 1:** Tink `tink-android` 1.24.0. `VaultKeyProvider` (`streamingAead()`, `aead()`,
  `requireExistingKeys()`), `AndroidKeystoreVaultKeyProvider` (keysets `veil_vault_keyset_stream`
  and `veil_vault_keyset_aead` in the preference file `veil_vault_keys`, master key
  `android-keystore://veil_vault_master`, TEE-backed Keystore: Tink's client cannot request
  StrongBox). Test double `InMemoryVaultKeyProvider` (Robolectric has no Keystore).
- **Review finding, fixed (HIGH):** in Tink 1.24.0 a Keystore failure while creating the first
  keyset is swallowed and the keyset is then written to the preference **unencrypted**. The
  provider now preflights the master key (create + encrypt/decrypt round trip) before building a
  keyset, refuses a manager that is not using the Keystore and removes the preference entry it
  just wrote. Callers must call `requireExistingKeys()` whenever the database or vault directory
  already holds items, so a lost preference file can never silently create a new key and orphan
  the vault.
- **Task 2:** `VaultCipher` (`encrypt`, `openStream`, `openChannel`, `verify`, `encryptBytes`,
  `decryptBytes`); associated data `veil-vault/v1/<PURPOSE>/<id>` binds each ciphertext to its item
  and purpose. Tink's seekable channel cannot report `size()` before a first read, so
  `openChannel` primes it with a one-byte read. Integrity of a channel is per segment as it is
  read; `verify` (full sequential read, size and SHA-256) is the only whole-file check. The
  plaintext hash is for the VERIFYING step only: never logged (`Sealed.toString` redacts it) and
  never persisted outside the encrypted metadata blob.
- **Task 3:** `VaultStorage` in `noBackupFilesDir/vault` (items, thumbs, tmp; random 128-bit names).
  **Device finding:** a hard-link commit passed the JVM tests but failed on a real Android
  filesystem (`AccessDeniedException`: SELinux denies `link`); commit is a plain `Files.move`
  without options (fails instead of replacing). `sweep` keeps young files, files with an unknown
  or future modification time and journal-known tmp files, and refuses to delete every file in a
  directory when its known set is empty (`skippedSuspicious`) unless `allowDeleteAll`.
- **Backup:** the key preference exclusion (`veil_vault_keys.xml`) is the essential rule, in
  `cloud-backup`, `device-transfer` and `backup_rules`, checked by `BackupRulesTest`; the `vault/`
  file exclusion is now defence in depth because the vault lives in `noBackupFilesDir`.
- **Verification:** 9 instrumented tests on the emulator (real Keystore, real filesystem, seekable
  reads), JVM: data 249, app 288. Instrumented runs must target the emulator by serial.
- **Process:** new key-provider/sweep tests were written together with the code; the instrumented
  suite found the hard-link problem that the JVM suite could not.

## Amendments (Phase B review, 2026-12-28) - contract for Phase C Tasks 8, 10 and 11
- **Task 8 (`VaultMover.moveIn`):** the commit is ONE Room transaction: insert the vault `media`
  row, copy tags and favorite, insert `vault_item` (ENCRYPTED, original id, uri, volume and
  fingerprint) and delete the `vault_job`, so the overview never shows the job and the item
  together or neither. Call `VaultKeyProvider.requireExistingKeys()` before any move whenever the
  database or the vault directory already holds items. Vault ids come only from
  `VaultDao.enqueueMoveIn` (persisted monotonic sequence: an id is never reused).
- **Task 10 (original deletion):** after MediaStore confirms the deletion call
  `VaultDao.completeOriginalRemoval(originalMediaId)`, NEVER `clearOriginal` directly. It deletes
  the original's `media` row (cascading its tags and favorite), forgets the carried tags of its
  fingerprint and secures the item in one transaction; otherwise the original would show twice
  and the sync's drop would carry its private tags to the restored file. `updateItemState(...,
  SECURED)` also nulls the original columns.
- **Task 11 (`moveOut`):** for an item still ENCRYPTED whose original was never deleted (the user
  refused) call `VaultDao.cancelEncrypted(vaultId)` first: it writes no file, copies the vault
  row's current tags and favorite onto the original, deletes the vault row (the item cascades) and
  returns the file names to delete. When it answers not applicable (item not ENCRYPTED, original
  gone or another photo), run the regular move-out of §5.4.
- **Visibility:** an ENCRYPTED original is hidden (`SHOWN`) and is no tag donor only while its
  id AND fingerprint match the item's, so a reused MediaStore id is never hidden. Vault rows are
  exactly the negative ids.

## Amendments (Phase B, 2026-12-28)
- **Task 4 (Room v7):** `media.isVault`, tables `vault_item` (ENCRYPTED / SECURED / RESTORING),
  `vault_job` (QUEUED / RUNNING / FAILED, the PRE-commit journal: an item in flight has no
  `media` row yet) and `vault_sequence` (persisted monotonic id counter), `VaultDao`; `AutoMigration(6, 7)`.
  Phase B was uncommitted when the sequence table and the unique index on `vault_job.vaultId`
  were added, so v7 is still one step. `SHOWN` hides an original only while its encrypted copy
  is ENCRYPTED and the id AND fingerprint match.
- **Task 5 (isolation):** vault rows are never scanned, dropped, hidden, re-matched or used as
  tag donors/recipients (SQL donor exclusion; the `vault` pseudo-volume is filtered out of the
  sync); an original dropped while its copy is ENCRYPTED carries no tags, which closes the
  move-out loop (a restored file inheriting the carried private tag and being re-encrypted).
  `VaultDao.forgetCarriedTags(fingerprint)` for the pipeline.
- **Task 6 (domain):** `MediaItem.isVault`, `VaultOverview` (queued, running, failed,
  awaitingOriginalDelete, restoring, secured), `VaultRepository` (`enqueueMoveIn`,
  `observeOverview`; nothing else yet, no stubs), `EnqueueVaultMoveIn`, `ObserveVaultOverview`,
  `RoomVaultRepository` (single-query overview, names allocated on the IO dispatcher),
  `FakeVaultRepository`.
- **Task 7 (sync hardening):** ids reported missing are confirmed with `scanIds` before they are
  dropped (a partial `ids()` set no longer drops live rows); a failing volume keeps its old
  cursor when the version, access and index version are unchanged; the two-volume partial
  failure and the one-full-scan-after-reset behavior are pinned by tests (the latter already held).
- **Review findings fixed:** the Phase C helpers now enforce the order of steps
  (`completeOriginalRemoval`, `cancelEncrypted`); a stale ENCRYPTED original id can no longer hide
  an unrelated photo; ids are never reused (share grants, Coil cache keys and saved selections
  are keyed by id); `TrashDao.trashable` excludes vault rows; the 30,000-row scale test slowdown
  (7 s to 23 s) was a real regression from the new predicates and is back to about 8 s.
- **Known gaps for later phases:** the bin and `trashable` queries still return an ENCRYPTED
  original trashed by another app (the grids hide it; routing vault ids away from the trash flow
  is Task 18); `RoomMediaRepository.details()` and the share rows (`visibleShareRows`) still treat
  vault rows like MediaStore items (Tasks 16 and 19); `requireExistingKeys()` is still a
  convention for the pipeline; under PARTIAL access every sync now sends hidden indexed ids to
  MediaStore for confirmation (a new per-sync query cost).
- **Results:** `:domain` 81, `:data` 354, `:app` 288 tests, ktlint clean.
- **Move-out entry points:** `updateItemState` is `internal`. `VaultDao.beginRestore(vaultId)` is
  the only way to RESTORING (`USE_CANCEL` when the original is still indexed, `STARTED`,
  `ALREADY_RESTORING` to resume, `NOT_ELIGIBLE`); `VaultDao.finishRestore(vaultId, newMediaId)`
  completes it (regular tags and favorite onto the new row, no private tags, carried tags of the
  fingerprint forgotten, vault row deleted, returns the file names to delete).

## Amendments (Phase C review, 2026-12-29)
- **Data loss fixed:** (1) a cancellation after `finishRestore` no longer deletes the restored file:
  the finish and the file deletions run in `NonCancellable` and clear the attempt's pending row;
  (2) a cancellation after `commitMoveIn` no longer deletes the committed files (commit in
  `NonCancellable`, `attempt.committed`), and `VaultOriginals` refuses to request an original unless
  the copy is intact (item file and thumbnail exist, header authenticates, size equals the vault
  row's, keys present); (3) `originalUsable` (cancel / `beginRestore`) now also requires
  `isTrashed = 0`; (4) a singleton `VaultLifecycleLock` is held for the whole silent deletion and
  the whole `enqueueMoveOut`, and an in-memory registry (10 min TTL) marks the originals of an open
  consent request: `enqueueMoveOut` returns `VaultMoveOutOutcome(handled, deferred)`; (5)
  `finishRestore` answers `RE_SECURE` when the vault row has a private tag: the Veil-owned restored
  file and its index row are removed and `abortRestore` returns the item to SECURED
  (`MoveOutResult.ReSecured`, not a failure); a private tag the sync carried onto the new row is
  stripped; (6) any non-cancellation Exception is a failed attempt (`IO_ERROR`, `SecurityException`
  = `ORIGINAL_UNAVAILABLE`), `runnableJobs` ignores RUNNING jobs at the attempt limit and the worker /
  recovery turn them into FAILED; (7) an explicit `enqueueMoveOut` for an item already RESTORING
  resets `restoreAttempts` and `lastError`.
- **Other:** lock-screen visibility SECRET (channel and notification); `VaultMeta.takenAt` is the
  original's real `dateTaken` (null when none) and the mover asks `restoreDateTaken` after publish;
  the banner says "Nothing can be finished right now" and `secureVanishedOriginals()` runs on Home
  start; `request()` refreshes its candidates first, `ORIGINAL_CHANGED` refreshes once, the restored
  file is `sync()`ed before the encrypted copy goes, the recovery path schedules with
  `ExistingWorkPolicy.KEEP`; `VaultSweeper` runs at process start and after each worker pass (never
  `allowDeleteAll`). The test crash doubles are now `Error`s (a real process death is not catchable).
- **DECISION FOR THE USER (LOCATION_ACCESS_NEEDED):** without `ACCESS_MEDIA_LOCATION` MediaProvider
  hands out a redacted copy (GPS stripped, same size) that would verify against itself, and the
  original would then be deleted. The reader now throws `LocationAccessNeededException`: the job
  stays QUEUED (not counted, never FAILED) until the permission is granted; with the permission a
  refusal is an IOException (no silent fallback). Recommended default: require the permission
  (silently altering the EXIF of the only copy is data alteration). The alternative is to accept the
  redacted copy for users who deny it. The app asks for the permission with the media permissions;
  nothing yet explains a move waiting for it (Phase E UI).
- **Known limitation (check on a real phone, Task 25):** MediaProvider drops DATE_TAKEN when a pending
  row is published; `restoreDateTaken` updates and reads it back, non-fatally. If updates are ignored
  the date is not restored (a non-sensitive warning is logged once) and restored screenshots or
  downloads sort by DATE_ADDED.
- **Known limitations kept:** an edit that keeps the file size (same fingerprint) after the copy
  cannot be told from the original (the weak fingerprint): the request refreshes the index but
  cannot see it; a restore started while the original is unreachable (hidden by a partial grant, in
  the bin) rightly leaves a duplicate next to it.
- **Task 17 requirement (coordinator):** tag changes on vault rows must reconcile. Besides reacting to
  `RemoveTags`, run a reconcile at start and after worker passes that finds vault items whose row has
  NO private tag and enqueues their move-out, so a deferred (consent dialog open), failed or exhausted
  restore is never forgotten; also finish a restore when the tag comes back (`ReSecured`).
- **Results:** `:domain` 90, `:data` 567, `:app` 302 tests, ktlint clean, `assembleDebug` ok. The
  invariant model gained RESTORING private tags (I1/I4 strict: a restore that drops one fails),
  bin trashing, same-size edits, location denial and cancellation probes; 150 seeds still pass.

## Amendments (Phase C review, round 2, 2026-12-29)
- **Request race closed:** `VaultOriginals.request()` holds the `VaultLifecycleLock` for its whole build
  (refresh, integrity reads, in-flight registration); only then can `enqueueMoveOut` run, and it finds
  the ids in flight and defers. The worker's silent path, already under the lock, uses
  `requestWithinLock()` (the lock is not reentrant).
- **Missing location permission is quiet and visible:** `OriginalReader.canReadOriginals()` is asked at
  the start of `doWork`; without the permission the pass skips the move-ins (restores still run),
  shows no foreground notification and asks for no retry. A revoked permission mid-run ends the move-in
  part of the pass the same way (`WorkStep.NEEDS_LOCATION`). The queued jobs keep
  `lastError = LOCATION_ACCESS_NEEDED`, are never counted as attempts, and show in
  `VaultOverview.needsLocationAccess` (part of `needsAttention`, a subset of `queued`). They run again
  from the recovery at process start, the next explicit enqueue, or **Phase E calling
  `scheduleIfPending()` right after the user grants the permission** (Task 17/21 UI).
- **"Never published public" precisely:** the vault row is checked for a private tag at the start of the
  restore, immediately before `writer.publish`, and inside `finishRestore`. The file is published only
  if there was no private tag at the last check before publish; a tag added after it is caught at
  `finishRestore`, which removes the restored copy and re-secures the item (`ReSecured`). A window of a
  few milliseconds remains in which the restored file is visible to other apps.
- **DATE_TAKEN evidence:** `restoreDateTaken` returns `DateRestore` (`RESTORED`, `IGNORED`,
  `NOT_NEEDED`) and `MoveOutResult.Restored.dateRestored` carries it. `VaultCycleRealTest` prints the
  observed outcome and asserts consistency only. **User-visible limitation:** photos without an EXIF
  DATE_TAKEN may sort by restore time after "Remove from vault". **Task 25:** read the printed outcome
  on a real phone, restore a screenshot and a download, check the timeline position.
- **Smaller:** failures log the exception class name only; `AndroidOriginalReader` no longer wraps a
  `SecurityException` (it reaches the mover as `ORIGINAL_UNAVAILABLE`); discarding or cleaning a restored
  row removes its index row in the database only (no MediaStore query, no wait for the sync's mutex).
- **Task 17 text (reconcile):** `resetRestoreAttempts` runs only from an explicit user action, never
  from the worker or a reconcile; `VaultMoveOutOutcome.deferred` must be consumed by the reconcile (the
  deferred item has no private tag and is still ENCRYPTED/SECURED, so the at-start reconcile finds it
  and asks again once the dialog is over).
