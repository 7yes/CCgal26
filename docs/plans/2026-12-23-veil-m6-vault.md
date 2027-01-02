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
    after killing the app; a large (≥ 500 MB) video moves and plays; **vault video through
    `VaultDataSource` (Task 15): hardware-decoder playback starts, scrubbing and seeking work
    (also on a not-faststart MP4 whose `moov` is at the end, and an MKV/WebM), a 500 MB video
    starts without a long delay, Veil lock and the Keys gate closing stop and release the player,
    the Retry button works after unlock, and `run-as` finds no plaintext/temp file after playing;** low-storage failure is
    graceful; move-out restores folder, date, tags and favorite. **Added by the Phase D review:**
    (a) peak memory and time of the viewer for large vault photos (Telephoto probably cannot subsample
    a `veil-vault://` source and may decrypt twice, once to probe and once to decode; if so a follow-up
    is decode-to-size inside the fetcher); (b) on the real phone, `PRAGMA secure_delete` reads 1 on the
    production database (the emulator's platform SQLite already defaults to ON) and a scan of the `.db`
    and `-wal` after a move-in finds no real name or folder; (c) MediaProvider's own thumbnail cache of
    the original (made by `loadThumbnail`, outside the sandbox) is gone after the original is deleted.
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

## Amendments (Phase D, Task 15, 2026-12-29)
- `core/media/VaultDataSource` (`BaseDataSource`, non-network): `open` parses `veil-vault://items/<id>`
  (anything else is an IOException), bridges `VaultContentReader.openItem` with `runBlocking` on the
  loader thread, clamps position and length to the plain size (position past the end = 0 bytes, never
  negative) and returns the exact length (no `Content-Length` assumption). `read` goes straight into the
  caller's array, a channel failure closes the channel and surfaces as `DataSourceException` caused by
  `VaultCorruptException`; a closed gate / missing item / corrupt header keep their cause class
  (`VaultLockedException`, ...) with constant messages. `close` is idempotent and safe after a failed open.
- Hook: `vaultMediaSourceFactory` = `DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx,
  VaultDataSource.Factory(reader)))` (DefaultDataSource sends every scheme it does not know to its base
  factory; proven by `VaultDataSourceFlowTest`). Used by `VideoPlayerHost.acquire` only for vault uris;
  reached through `LocalVaultPlayback` (provided by MainActivity and KeysActivity from the injected
  `VaultPlayback(reader, VaultAccess.isOpenFlow)`). Vault items get `MediaItem.Builder().setMimeType(...)`.
- Lock: `Viewer` `locked` already covers vault items (`isPrivate`); additionally the host collects the
  gate (`watchVaultGate`) and releases a vault player on open to closed, and `shouldHoldPlayer(vaultClosed)`
  keeps it from being rebuilt until the gate reopens (then the position resumes).
- **Unit-test limits:** Robolectric's frozen clock never lets Media3's load-retry backoff elapse, so the
  error state of a failed open (it appears after ~3 s of retries on a device) is not asserted; real
  decoding, MP4 `moov`-at-end through the real extractor and ExoPlayer seeking are device-only (Task 25).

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

## Amendments (Phase D, Task 16, 2026-12-29)
- **Details:** `RoomMediaRepository.details(id)` branches on `isVault` / negative id to
  `VaultContentReader.details`; `VaultAccessException` (locked, missing, corrupt) and `VaultKeyException`
  read as null = the sheet's existing "not available" (nothing logged). The sheet shows the real name,
  folder, size, resolution, date and camera or video rows with the existing formatters, "Open in Maps"
  when a location exists, plus ONE line "Stored encrypted in Veil" (`State.storedEncrypted`, true for
  negative ids). The sha256 never leaves `:data`. The `DetailsViewModel` hidden guard is unchanged.
- **Grid / viewer:** the lock badge now uses `MediaItem.isPrivate` (private tag OR vault). The viewer top
  bar keeps the placeholder name (no per-page decrypt). **Share and Delete of a vault item are refused**
  with the snackbar "Not available for private items yet" (`TrashMessage.NotAvailableForPrivate`, shown
  by the existing grid/viewer snackbar host): `GridViewModel` (a selection containing any negative id is
  refused whole and kept, so the user can trim it), `ViewerViewModel` (`media.isVault`). Nothing reaches
  MediaStore. Plan Tasks 18 (delete) and 19 (share) replace these guards. Favorite, tags, selection
  and Details work on vault rows (tests).
- **AUDIT FINDING, fixed:** deleting an original's index row left its real name and folder in the Room
  `-wal` file (old page images) until the database is closed; reproduced on the emulator. `VaultDao.scrubWal()`
  (`PRAGMA wal_checkpoint(TRUNCATE)`, best effort, outside any transaction) now runs after every
  `VaultOriginals` pass that secured items (`requestWithinLock`, `secureVanishedOriginals`, `complete`).
  Residue that remains by design (the original's row lives in `media` until the original is deleted) is
  bounded by that moment. Any other deletion of a plaintext row (a normal sync drop) leaves the same kind
  of residue until the next truncating checkpoint; not a vault item's concern.
- **Plaintext that exists by design (D1):** `media` TEXT columns `volumeName` (`vault`), `uri`
  (`veil-vault://items/<id>`), `name` (placeholder), `mimeType`, `bucketName`, `fingerprint`
  (`size:WxH`), `relativePath` (NULL for vault rows); numeric `sortKey`, `dateTaken`, `dateAdded`, `size`,
  `width`, `height`, `durationMs`, `bucketId`, tags and favorite. `vault_item` TEXT/BLOB columns: `state`,
  `fileName` / `thumbName` (random 128-bit hex), `metaBlob` (encrypted), `lastError` (reason codes),
  `originalUri`, `originalVolume`, `originalFingerprint` (only while ENCRYPTED, NULL once SECURED),
  `restoreUri` (only while RESTORING). `vault_job`: `state`, `fileName`, `thumbName`, `tmpNames`,
  `lastError`. `VaultPlaintextAuditTest` pins these sets: a new TEXT or BLOB column fails it until reviewed.
  Outside the sandbox: MediaStore's own thumbnail cache for the original (made by `loadThumbnail`) belongs
  to MediaProvider and goes with the original; it is not visible to the app and was not inspected.
- **Results:** JVM audit (`:data`, Robolectric, file-backed Room DB with WAL): a photo and a video with a
  64-byte marker at the start, across a 4 KB segment boundary, in the middle and at the end, unique name,
  folder, EXIF make/model, codec and the plaintext hash (raw and hex, also UTF-16LE): none found in any
  file under the temp / app / external trees (vault files, tmp, caches, `.db`, `-wal`, `-shm`), open and
  closed database; while ENCRYPTED the database is excluded (the original's index row is plaintext by
  design). The vault file is larger than the plaintext and shares no 16-byte window with it. Device audit
  (`VaultPlaintextAuditRealTest`, emulator): insert, index, private tag, `moveIn`, original deleted through
  the resolver, `VaultOriginals.complete`, thumbnail + full read + seeks + details through a reader with an
  open gate; every file under `dataDir` (databases, shared_prefs, cache, code_cache, files, no_backup) and
  the external cache/files dirs scanned with the database open and closed: nothing found; MediaStore has no
  row with the original name. Without `scrubWal` the same test fails on the device (name, folder and run
  prefix in `veil_audit_it.db-wal`). Counts: `:domain` 91, `:data` 597, `:app` 398; instrumented 26 (run
  by the Gradle tool, results XML 26/0 failures; the single audit class printed 1 PASSED).

## Amendments (Phase D review, 2026-12-29)
- **One database builder:** `VeilDatabase.builder(context, name)` (Seed + `SecureDeleteCallback`) is used by
  `StorageModule`, `VaultPlaintextAuditTest` and `RealStackRig`'s file-database mode. `onOpen` runs
  `PRAGMA secure_delete = ON` (a query: the pragma answers a row). The setting is per connection and
  applies to the writing (primary) connection. Both the Robolectric SQLite and the emulator's platform
  SQLite already default to ON, so the callback is belt and braces; the audits are luck-proof (600 filler
  rows share the audited rows' pages, the secret is first checkpointed into the main file, then deleted,
  then the main `.db` is scanned) and were proven red with the pragma forced OFF (3 audit failures plus
  the builder test).
- **`scrubWal()` is bounded and retried:** `checkpointUntilTruncated` reads the busy flag of
  `PRAGMA wal_checkpoint(TRUNCATE)`, retries 3 times 100 ms apart on IO, and answers false when a reader
  kept the log (never throws). A busy log is retried later: `RoomVaultSweeper.sweepQuietly` (process start
  and every worker pass) and `MediaSyncer` (a `scrubPending` flag set by every drop, run after the mutex
  is released at the end of `sync()` and `refresh()`, kept while busy). `MediaDao.walCheckpoint` is the
  raw query. Tested with a real second connection holding a read snapshot (busy: false, log kept; after
  it closes the retry truncates the log).
- **Channel leak:** `VaultContentSource.openItem` runs the open in its own job and delivers through a
  cancellable continuation whose `resume(..., onCancellation)` closes an undelivered channel, so a caller
  cancelled at any moment gets nothing and the channel is closed exactly once. `thumbnail` returns a
  `ByteArray` (nothing to leak). Cancelling the caller no longer interrupts the header read itself.
- **Share defence in depth:** `shareMediaIntent` throws `IllegalArgumentException` (no item named) for any
  `veil-vault://` uri; `Context.shareMedia` reports it as FAILED and starts nothing. Task 19 replaces it
  with token-granted provider uris.
- **`VaultDataSource.read`:** a channel returning -1 while bytes remain (a truncated file) is a
  `DataSourceException` caused by `VaultCorruptException`, the channel closed; `InterruptedIOException`
  and `ClosedByInterruptException` propagate as an interruption and `ClosedChannelException` (closed by
  another thread) is a plain I/O failure, none of them corrupt.
- **Audit coverage (JVM, production builder, 600 fillers):** photo + video SECURED, the sync dropping an
  ENCRYPTED original by itself, a failed move-in, `cancelEncrypted`, and a full restore: no content marker,
  hash, real name, folder or EXIF string in any file of the app dir with the database open and closed.
  Where the original's index row legitimately exists (failed move-in, cancel) or returns (restore, as a
  public file) only content is required to be absent.
- **Tests de-flaked:** `VideoPlayerHostVaultTest` has no sleeps. Negative checks use a positive control
  (a vault video's loader reaches the reader, and the reader was asked for the vault id only) and the
  closed-gate case waits for the refused attempt. `WAIT_MS` is a failure bound only.
- **Production clear lambda:** `VaultAccessWatcherProductionTest` drives the Hilt constructor with a real
  `VaultAccess` and the `SingletonImageLoader` path. `VeilApp.newImageLoader` itself (a Hilt application)
  cannot be built in a JVM test; its components are covered by the fetcher tests and `diskCache(null)` is a
  Task 25 device check.

## Amendments (Phase E, Task 17, 2026-12-29)
- **`VaultCoordinator`** (`:domain`, `usecase/vault`, `@Singleton`, over `VaultRepository` + `TagRepository`; no
  Android). The tag use cases call it, so every screen that edits tags (grid, viewer, picker, Keys browser,
  tag managers) triggers the vault the same way, with no ViewModel plumbing:
  `AssignTags(repo, vault)`: before the write `candidatesToSecure` (the ordinary, non-vault pictures WITHOUT a
  private tag, only when the assigned tags hold a private one), after the write `secure` (= `enqueueMoveIn`);
  `RemoveTags` and `DeleteTag` (when it deleted) call `reconcile()` after the write. A failure on the vault side
  never fails or undoes the tag change (quiet; the next reconcile / the Task 21 button finds it).
- **M4 private items are NOT auto-secured:** the candidates exclude any picture that already had a private tag,
  so giving an old private picture a second private tag does nothing; only a picture that becomes private
  through `AssignTags` is queued. Tags the SYNC carries by fingerprint never trigger a move-in (not an
  `AssignTags`). A picture whose enqueue failed stays an ordinary private picture (Task 21 finds it).
- **Reconcile** = `VaultRepository.reconcile()` (`RoomVaultRepository`, also `VaultReconciler` for the worker):
  queues the move-out of every vault item that is SECURED or ENCRYPTED and whose row has NO private tag
  (`VaultDao.itemsWithoutPrivateTag`), through the same path as `enqueueMoveOut` but NOT explicit. It runs at
  process start (`VaultMoveRecovery`, after the sweep and `scheduleIfPending`), at the end of every worker pass
  (after the silent deletion, before the sweep; failures logged by class), after every `RemoveTags` / `DeleteTag`,
  and after the "Finish securing" dialog is answered (that is how a `deferred` item is asked again). Serialized by
  a mutex in the coordinator. Covers: a restore deferred behind the consent dialog, a move-in that committed after
  the user had removed the tag (an ENCRYPTED item with its original still there is simply cancelled), a failed
  `enqueueMoveOut`, and tag edits made while the app was killed.
- **Attempts are never reset automatically.** Reconcile skips items already RESTORING (they only get the
  worker scheduled via `scheduleIfPending` while attempts remain) and `moveOut(..., explicit = false)` does not
  call `resetRestoreAttempts`. Explicit resets: `enqueueMoveOut` (user) and the new `retryStalledRestores()`
  (the "Try again" button). Model invariant **I9** (`VaultInvariantWorld.opReconcile`): a reconcile never lowers
  the `restoreAttempts` of a RESTORING item.
- **Stalled restores are visible:** `VaultOverview.stalledRestores` (RESTORING at the attempt limit, a subset of
  `restoring`, part of `needsAttention`). `VaultStatus` (`VaultCoordinator.status`) is the UI's progress state:
  `securing` (queued minus waiting-for-location, plus running), `restoring` (minus stalled), `needsLocationAccess`,
  `failed`, `awaitingOriginalDelete`, `stalledRestores`; the groups never overlap.
- **Tag came back during a restore:** unchanged `ReSecured` path (the worker's restore of an item with a private
  tag re-secures it); a stalled restore whose tag came back is re-secured by the user's "Try again" (it resets
  the attempts, the worker then answers `ReSecured`).
- **Delete a private tag:** `restoredByDeleting(tagId)` (`VaultDao.countLosingLastPrivateTag`: vault items that
  carry the tag and no other private tag) fills the Keys delete dialog a moment after it opens (only into the
  dialog it was asked for): "N encrypted items will leave the vault and become readable by other apps again."
  Order: the tag is deleted first, then reconcile restores (the plan said "first move out"; the end state is the
  same and no data is at risk, but for the few milliseconds up to the reconcile a vault item without a private tag
  is visible in the normal grid, as a vault row it is still decrypted only through the gate).
- **UI (Home, in the existing banner column):** `VaultProgressBanner` ("Securing 3 items…" / "Restoring 2
  items…", polite live region, decorative spinner) instead of a transient snackbar: a banner survives rotation and
  does not time out, and a screen reader hears it without interruption. `LocationAccessBanner`: rationale text +
  "Allow" (system dialog for `ACCESS_MEDIA_LOCATION` via `rememberLocationPermissionLauncher`; once the system will
  not ask again, `isLocationBlocked`, the action reads "Open settings"); a grant calls `locationAccessGranted()`
  = `scheduleIfPending()`; every Home resume with items waiting does the same (the user may have granted it in
  Settings). `StalledRestoresBanner` ("N private items could not be restored. They stay encrypted in Veil. · Try
  again"). The existing "Finish securing" banner is unchanged.
- **Not done / limitations:** (1) no Veil-Keys-side copy of these banners (Home only; Keys browser has no banner
  column); (2) the first move-in of a picture can still hit the location prompt only after the worker has run
  once (the job is queued, the banner appears from the overview); (3) a stalled RESTORING item is only retried by
  the button, there is no automatic backoff beyond the worker's own; (4) the vault row that loses its last
  private tag through a DB-only path nobody calls reconcile for (sync carry) is found at the next start / worker
  pass / tag edit, not instantly; (5) the invariant model drives `reconcile` but the worker in the model keeps a
  no-op reconciler (its items are created without private tags on purpose, a real reconcile would restore them).
- **Results:** `:domain` 123, `:data` 632, `:app` 426 tests, all green; `assembleDebug` ok; ktlint clean. New
  tests: `VaultCoordinatorTest` (17), `TagVaultTriggersTest` (11), `VaultReconcileTest` (14), worker (+4),
  recovery (+2), Home (+10), Private tags (+3), picker (+2), overview/status (+4), `LocationBlockedTest` (4).

### Task 17 review fixes (2026-12-29)
- **Reconcile before the silent deletion; un-privated items are never offered for deletion.** The worker now
  runs `reconcileQuietly()` BEFORE `deleteOriginalsSilently()`, and `VaultOriginals.verdictOf` answers `Wait` for an
  ENCRYPTED item whose vault row has no private tag (so neither the silent path nor the "Finish securing"
  request builds a deletion for it; the reconcile cancels it back to its original). Tests: worker with
  `canManageMedia = true` and the REAL reconciler (original kept, nothing sent, no restore written; a private item
  still has its original deleted silently); `VaultReconcileTest` (request skips the un-privated item). Existing
  tests that commit items without a private tag and expect a deletion now give them a private tag
  (`VaultOriginalsTest`, `VaultPhaseCReviewTest`, worker `given`); the invariant world's `grantAll` keeps the tag
  through the dialog. New model invariant **I10**: an original is never deleted for an item without a private tag.
- **Location 'blocked' heuristic.** `isLocationBlocked(granted, askedBefore, rationale)`; "asked once" is persisted
  in the existing `veil_permission_history` prefs (`location_asked`, and the media dialog's `photos_asked` counts
  too: it requests this permission as well). Never asked is not blocked; asked with no rationale is blocked; no
  `LocalActivity` falls back to "Open settings" at once. `locationPermissionState()` is read on every Home resume
  (`Intent.LocationPermissionChecked`), so granting in Settings clears `locationBlocked`.
- **Cancellation.** `AssignTags`, `RemoveTags` and `DeleteTag` run write + vault trigger in `withContext(
  NonCancellable)`; the ViewModels (picker toggle, Keys, tag manager) go through them, so a closed screen cannot
  drop the enqueue or leave an item RESTORING unscheduled. Tests with a gated repository and a cancelled caller.
- **Model coverage.** The invariant world's worker runs the REAL reconciler in a third of its passes (always in
  the settle), so reconcile + silent deletion are exercised together over the 150 seeds (I9, I10).
- **DeleteTag** reconciles in a `finally` (a failing reveal-selection store cannot skip it). The Keys delete
  dialog keeps Delete disabled until the vault count has loaded (`Dialog.Delete.restoredFromVault` is null while
  loading). **Accepted exposure:** a vault row without a private tag is visible in the normal grid (metadata only:
  placeholder name, size, date; content stays behind the gate) from the tag removal / deletion until its restore
  runs.
- **Stalled restore with its tag back:** the reconcile returns it to SECURED (`abortRestore`) when it has no
  pending MediaStore row (`restoreUri` null); with a leftover pending row it stays stalled until the user's "Try
  again" (the mover's re-secure path cleans that row). Test in `VaultReconcileTest`.
- **Banners.** `LocationAccessBanner` and `StalledRestoresBanner` are polite live regions. Limitation:
  `VaultProgressBanner` counts QUEUED jobs (including ones backing off after a failed attempt) as "Securing N…";
  telling them apart would need an extra overview column (attempts > 0), not done.
- **Deferred (not done, on purpose):** a safety valve for MASS tag loss (e.g. a bulk tag delete or a corrupt tag
  table making every vault item look un-privated and restoring them all at once). The reconcile trusts the tag
  table; a confirmation / rate limit before restoring many items at once is a candidate for Task 20/23.
- **Results:** `:domain` 127, `:data` 638, `:app` 429 tests, all green; `assembleDebug` ok; ktlint clean.

## Amendments (Phase E, Task 18, 2026-12-29)
- **Domain:** `VaultRepository.deleteItems(ids): VaultDeleteOutcome(deleted, busy, locked)` + use case `DeleteVaultItems`
  (drops non-negative ids and repeats, never calls the repository with nothing). `FakeVaultRepository` (`deleteCalls`,
  `deleted`, `busyIds`, `locked`). The bin use cases `RequestMoveToTrash`, `RequestRestore`, `RequestDeleteForever` now drop
  non-positive ids (a vault id can never reach MediaStore, even from a future caller); `TrashDao`'s bin queries
  (`IN_BIN_ANY`) exclude `isVault = 1` rows (`trashable` already did). Vault rows are never `isTrashed`, so `trash_log`,
  empty-bin and auto-purge never see one (tests pin all four queries); the sync never touches vault rows (Task 5).
- **Data (`RoomVaultRepository.deleteItems`, `VaultDao.deleteSecuredItem`):** DECISION: only a SECURED item can be deleted.
  ENCRYPTED (original still readable in MediaStore: deleting the copy would turn the original visible again, and the user
  would believe the photo gone) and RESTORING (mid-flight) answer `busy` and change nothing; the user finishes securing,
  waits for the restore, or removes the private tag (the existing cancel path gives an ordinary picture back). Order: ONE
  transaction deletes the `media` row (item, tags and favorite cascade) and any journal job naming the vault id, THEN the
  encrypted file and thumbnail are deleted. A crash in between leaves orphan ciphertext only, never a row without files;
  `VaultSweeper` removes it after the 24 h grace. The per-item step runs in `NonCancellable`. The call holds the
  `VaultLifecycleLock` (never interleaves with `enqueueMoveOut`'s cancel or the silent deletion of originals) and is
  idempotent (a repeated id is MISSING, a stray vault `media` row without an item is removed too).
- **Gate:** DECISION: deleting needs the vault gate open (`VaultGate`, the same policy as decrypting: Veil unlocked or Keys
  gate open), checked before and again after the lock is acquired; closed gives `locked` and deletes nothing. `RoomVaultRepository`
  takes the gate as a constructor dependency (an `internal` 4-argument constructor with an open gate serves the tests).
  Deleting does not need the Keystore keys (a vault whose keys are lost can still be cleaned out).
- **UI:** one shared confirmation, `VaultDeleteDialog` (`DeleteConfirm(ordinary, vault)`): vault only = "Delete N private
  items permanently?" + "The encrypted copy is erased from Veil. This can't be undone, and it won't go to the Recycle
  bin." + "Delete permanently"; mixed = "Delete N items?" with one line per kind ("M items will move to the Recycle bin.
  You can undo this." / "K private items will be deleted permanently. This can't be undone.") + "Delete". DECISION (simplest
  clear option): one combined dialog, not two steps. On confirm the vault part runs first (`VaultDeleter`, message
  `TrashMessage.VaultDeleted(deleted, kept)` / `VaultDeleteFailed`), then the ordinary part goes through the unchanged
  consent + Undo flow; a declined consent keeps the ordinary selection. `NotAvailableForPrivate` stays for Share (Task 19).
  Grid (`GridViewModel`: `confirmDelete` state, `DeleteConfirmed/Dismissed`, cleared when Veil locks, double tap deletes
  once), Viewer (`confirmDeleteId`; the pager drops the deleted page by itself, the last one closes the viewer) and the
  Keys browser (NEW: long-press selection with a bar that replaces the chips, Delete, Recycle bin consent + snackbar for the
  ordinary part). Keys uses the same `ViewerRoute`, so the viewer change covers both. Strings (plurals, polite live region
  for the selection count) are in `strings.xml`; no names or paths are logged.
- **Tests:** `:domain` +5 (`DeleteVaultItemsTest`), `:data` +18 (`VaultDeleteTest` 14 incl. crash before the rows, crash
  between rows and files + sweep, lock wait, gate, busy states, id never reused, sync cannot resurrect, bin queries; model +4),
  `:app` +19 (grid 9, viewer 5, Keys browser 7 replacing the two old refusal tests). Model (`VaultInvariantTest`, 150 seeds,
  new `delete` op, a quarter die between rows and files): **I11** a deleted item is gone from every table, never returns, no
  tag/favorite/job row survives and no file of it survives the delete or the next sweep; **I12** an ENCRYPTED or RESTORING item
  is never deleted and stays intact. Mutating the DAO to allow RESTORING deletes made 4 tests (incl. the 150-seed model) fail.
  The model also needed one pre-existing bookkeeping fix: a reconcile that restores an untracked photo whose original is hidden
  by a partial grant legitimately leaves a twin (the new random sequences hit it; the product behaviour is the documented one).
- **Limitations / not done:** (1) an ENCRYPTED item cannot be deleted from the vault until it is secured (see decision);
  (2) orphan ciphertext after a crash between rows and files waits for the 24 h sweep grace, and when the deleted item was the
  LAST one the sweep's mass-delete guard (`skippedSuspicious`, no known files) keeps the orphan until another item exists
  (a few KB-MB of ciphertext, unreadable without the item's metadata); (3) in a mixed delete the vault part is final before the
  system consent dialog for the bin part is answered (the user confirmed both in the dialog); (4) no instrumented test of the
  delete on the emulator (only compiled): the pipeline is covered by the real-Room + real-filesystem JVM tests; (5) the Keys
  browser selection bar has no Share/Tag actions (Delete only).
- **Results:** `:domain` 132, `:data` 656, `:app` 448 tests green; `assembleDebug` and `:data:compileDebugAndroidTestKotlin` ok;
  ktlintCheck clean for all three modules.

### Task 18 review fixes (2026-12-29)
- **WAL scrub:** `RoomVaultRepository.deleteItems` calls `dao.scrubWal()` after the lock and the transactions whenever
  `deleted > 0`, so the deleted row's folder, date and fingerprint do not linger in the `-wal` file. `VaultDeleteWalTest`
  (file database, marker in the vault row's `bucketName`) fails without it. The delete is NOT added to
  `VaultPlaintextAuditTest` (the audit scans for content/names; the vault row holds only placeholders, and the WAL test pins
  the one residue a delete can leave).
- **Per-item failures:** each item's step is wrapped (CancellationException rethrown); an unexpected exception counts in the new
  `VaultDeleteOutcome.failed` and the rest of the batch still goes (test with a DB trigger that aborts one row: 2 deleted, 1
  failed, the failed item's row and files untouched). The old "crash before the row" test now expects `failed = 1` instead of a throw.
  The message names what was deleted plus the failures ("2 private items deleted permanently. 1 private item couldn't be deleted").
- **Vault failure stops the mixed delete:** `VaultDeleter.delete` returns `VaultDeleteResult(message, proceed)`; `proceed` is false
  when the vault was locked, an item failed or an unexpected exception was thrown. Grid and Keys browser then show the message,
  do NOT start the bin consent and keep the whole selection to retry. Busy ("kept") items do not stop the ordinary part.
- **Ordinary ids snapshot at confirm time** (before the vault await) in both view models: a selection changed meanwhile is not
  part of the bin request (tests change the selection inside the awaited fake).
- **No empty snackbar:** nothing deleted, refused or failed (all ids already gone) and an empty id list yield no message
  (`VaultDeleter` returns early on an empty list without asking the repository); the viewer shows nothing either.
- **markDuplicatesOfReconcile check:** with the old condition (`!p.tracked || model private tags || no bytes`) restored locally and
  the model's first-failure catch replaced by a collector, exactly ONE of the 150 seeds fails: seed 43 (I5 "same content twice:
  rows [3, 9001]"). Log: another app edits original 3 while its job is queued (untracked photo), the copy then commits with the
  edited content, a PARTIAL sync hides original 3 (`selected=[4]`), the reconcile restores the item (no private tag) and the
  restored file 9001 sits next to the hidden, still existing original 3. That is the documented legitimate twin (a restore started
  while the original is unreachable); only the model's bookkeeping skipped untracked photos. The helper now asks the row's own
  tags and marks the twin. Local revert undone; the 150 seeds pass.

## Amendments (Phase E, Task 19, 2027-01-02)
- **Built (`:data`):** `ShareGrantStore` (in-memory, `SecureRandom` 128-bit tokens as 22 base64url chars, 10 min from creation and never
  extended by a lookup, injectable `Clock`, cap 2000 with expired-first then oldest eviction, synchronized, `revoke(itemIds)`,
  `revokeTokens`, `clear`; nothing persisted, so a process death wipes it). `RoomVaultShareGrants` (`VaultShareGrants`, what the UI
  calls): needs the `VaultGate` open at the start AND before every item, reads the real name / MIME / plain size through the gated-by-
  construction `VaultContentSource.meta`, stores the sanitised name, returns `Granted(items)` in request order (ordinary ids and repeats
  dropped), `Locked` or `Failed`; ALL OR NOTHING: any failure revokes the tokens already issued. `TokenGatedVaultShareSource`
  (`VaultShareSource`, what the provider calls): `info(token)` / `open(token)`, every failure (unknown, malformed, expired, item gone, corrupt,
  keys lost) is the same `FileNotFoundException("No such share")`; it does NOT look at the gate (grant survives the Sharesheet relocking
  Veil). SECURITY BOUNDARY: `VaultContentSource` stays `internal` to `:data`; only these two classes hold it; the provider sees
  `VaultShareSource` (token in, channel out) and the UI sees `VaultShareGrants` (gate checked, no reads). `VaultShareEndpoint` (provider logic
  without the ContentProvider shell, testable): `query` answers `DISPLAY_NAME` + `SIZE` (null for a dead token), `type`, `open(uri, "r")`
  only (any other mode, including `rw`, `rt`, is refused before the token is looked at), uri must be exactly `/<token>/<name>`.
  `ChannelProxyCallback` over the decrypting channel: `onGetSize`, `onRead` fills the whole request except at EOF (offset >= size answers 0),
  `onRelease` closes the channel (idempotent), failures are EIO/EINVAL `ErrnoException` with no message. `StorageManagerProxyOpener`:
  `openProxyFileDescriptor(MODE_READ_ONLY, callback, handler)` on ONE lazily created `HandlerThread` ("veil-share-proxy") shared by all
  descriptors. `VaultShareProvider` (`exported=false`, `grantUriPermissions=true`, authority `com.syes.mgalery.vaultshare`, declared in the
  app manifest, class in `:data`) reaches the endpoint through a Hilt `EntryPoint` (fails closed with FileNotFoundException / null before
  Hilt is up); `insert/update/delete` throw `UnsupportedOperationException`. `sanitizeShareName`: separators and control chars become `_`,
  blanks trimmed, dots-only/empty becomes `item`, >120 chars cut in the middle keeping the extension. `RoomVaultRepository.deleteItems`
  revokes the grants of every item it deleted (Task 18 interaction; even without that, an open after deletion is a clean not found).
- **Built (`:domain`/`:data` for Keys):** `MediaRepository.privateShareItemsOf(ids)` + `GetPrivateShareItems` + `MediaDao.privateShareRows`
  (shown rows with a private tag, revealed or not; vault rows always have one). Needed because Keys' browse is inclusive while
  `GetShareItems` applies the revealed set (it would drop every private item in Keys).
- **Built (`:app`):** `VaultSharing` (`@Singleton`): `needsConfirmation(ids)` / `confirm()` (the once-per-session flag) and
  `prepare(items)`, which swaps `veil-vault://items/<id>` items for granted provider URIs and the real MIME type, in place, and leaves every
  other item alone (no grant call at all for an ordinary selection). `VaultShareDialog` ("Sharing sends a decrypted copy to the other app.
  Veil can't protect it after that." Share / Cancel, strings in `strings.xml`). Grid, Viewer and the Keys browser (NEW Share icon in its
  selection bar) use the same three steps: ask once if the selection has a vault id, `prepare`, emit `Effect.Share` (or
  `TrashMessage.ShareLocked` / `ShareFailed`). Mixed selections go out as ONE `ACTION_SEND_MULTIPLE` (`ACTION_SEND` for one) with the
  unchanged MIME rules and `FLAG_GRANT_READ_URI_PERMISSION` + ClipData covering MediaStore and provider URIs alike. `shareMediaIntent` still
  refuses a raw `veil-vault://` URI (defence in depth; the mapping happens in `VaultSharing`, not inside the intent builder).
  `TrashMessage.NotAvailableForPrivate` and its string are removed (nothing refuses Share any more). The `mediaItem(isVault = true)` fixture now
  carries a `veil-vault://items/<id>` uri like the real index.
- **Decisions:** (1) SESSION = the process. A lock or relock does NOT reset the question: opening the Sharesheet relocks Veil (spec 3.4), so
  resetting on lock would ask again on every share. Dismissing the dialog leaves it unanswered (it asks again next time); an open dialog is
  closed when Veil locks (grid). (2) Share needs the gate open at share start; Keys session counts as open (same `VaultAccess`). Locked:
  message "Unlock to share private items", nothing granted. (3) All or nothing: one unreadable item fails the whole share with
  "Couldn't prepare the private items to share" rather than silently sharing fewer items. (4) The selection is cleared when the share starts
  (double-tap protection, as before); it stays while the question is open and when the selection exceeds `MAX_SHARE_COUNT` (no grants are
  created for a share that will be refused). (5) A grant is per item per share: sharing the same item twice gives two tokens. (6) Revocation on
  delete is in the repository, not the UI. (7) No file is created anywhere for a share: the provider reads the decrypting channel on demand.
- **Tests:** JVM `:domain` 134 (+2), `:data` 702 (+`ShareGrantStoreTest` 12, `VaultShareNamesTest` 6, `VaultShareFlowTest` 24, +1 DAO), `:app` 499
  (`VaultSharingTest` 9, Grid 54, Viewer 27, Keys browser 22, `ShareMediaTest` 21 incl. provider-uri and mixed intents); all green.
  `VaultShareFlowTest` runs the REAL `VaultCipher` over a temp dir: bytes, size, random-offset reads, EOF, gate-closed-after-grant reads,
  no-grant + closed gate reads nothing, expired = unknown = malformed (identical messages), item file gone, delete revokes, rollback when the
  gate closes half way / an item fails / keys are missing, write modes refused, release closes the channel once, a proxy failure closes the
  channel, marker scan of tmp/cache/files/noBackup finds nothing. Instrumented `VaultShareRealTest` (emulator-5554, real
  `openProxyFileDescriptor` through `ContentResolver.openFileDescriptor`): 7 of 7 passed (whole read = original bytes, `fstat` size, seeks in
  a `FileInputStream` and `Os.lseek` SEEK_SET/SEEK_END, EOF read, query name/size, getType, `w/rw/rwt/wt/wa` refused with nothing opened, unknown
  token, grant survives a closed gate while a new grant is `Locked`, closing the descriptor closes every channel, and no marker / real name /
  EXIF string anywhere under dataDir + external app dirs with the database open and closed). The test APK registers the real provider under
  `com.syes.mgalery.data.test.vaultshare` (the app's authority would clash with an installed Veil) and wires it through
  `VaultShareProvider.testEndpoint`.
- **Not green, not caused by Task 19:** the full instrumented suite shows 4 failures in `VaultCycleRealTest` (`aCancellationRightAfterTheMoveOutFinishKeepsTheRestoredFile`,
  `aTamperedVaultFileFailsTheRestoreCleanly`, `aLargeFileStreamsThroughTheWholeStack`, `aPublishedButUnfinishedRestoreLeavesExactlyOneRestoredRow`): their
  `moveIn` helper moves in an item WITHOUT a private tag and `secure()` then does `checkNotNull(originals.request())`, which is null since the Task 17 review
  fix (`verdictOf` answers Wait for an ENCRYPTED item without a private tag). The tests were not updated then; left alone here.
- **Limitations:** (1) one shared `HandlerThread` serialises the reads of all open descriptors (a receiver stuck mid-read delays the others). (2)
  A receiving app may keep a descriptor or copy the bytes for as long as it likes: the 10-minute token only limits NEW opens; an app that
  re-opens the URI after 10 minutes gets a not found (some apps, e.g. a retried upload, will fail). (3) The URI (with the real file name) is
  visible to the receiving app and to the system's URI-permission table (memory); it is not persisted, but `dumpsys` on a debuggable/rooted
  device shows it. (4) The name in the URI is the real name: anything the receiver logs or uploads carries it (by design, spec 5.7). (5) No
  grant is created for more than 500 items (the cap of the intent). (6) A MediaStore item whose index row is not yet synced is not shared by
  Keys (`privateShareRows` is index based). (7) No UI test of the dialog (ViewModel state is tested; the composables are previews).
- **Task 25 (real phone) must check:** share a vault photo and a vault video to Gmail, WhatsApp, Google Drive/Photos and "Save to Files"
  and confirm each reads through the proxy descriptor (size, name, type shown correctly); a video upload that seeks (Drive/YouTube style);
  a large (>500 MB) video from the vault (read throughput, no ANR, no growth of `cache`/`files`); sharing a mixed selection of 3 vault +
  3 ordinary items in ONE Sharesheet; sharing after the Sharesheet relocked Veil (grant still works, Veil shows the lock screen); the
  token expiring (open after 10 min fails cleanly, the app shows its own error); the dialog appears once per process and again after
  force-stop; Keys share from its own task; TalkBack reads the dialog and the Share action of the Keys selection bar; `run-as` listing of
  `cache`/`files` after a share shows nothing new.

### Task 19 review fixes (2027-01-02)
- **Instrumented suite green (A):** `VaultCycleRealTest` now creates ONE private tag per test (`privateTagId`, lazy), assigns it in the `moveIn`
  helper and in the large-file test before `enqueueMoveIn`, and removes it (`unprivate(vaultId)`) before `enqueueMoveOut` in the restore tests (a
  restore of an item that still has a private tag is `ReSecured`, by design). The other androidTest files (`VaultPlaintextAuditRealTest`,
  `VaultShareRealTest`) already tagged; `VaultStackTest`, `OriginalIoRealTest`, `MediaStoreWriterRealTest` do no move-ins. Full `:data:connectedDebugAndroidTest`
  on emulator-5554 (which on this run was the AVD `Pixel_9a_73`, 17): result XML 35 tests, 0 failures (`VaultCycleRealTest` 9, `VaultShareRealTest` 7,
  audit 3, stack 4, keystore 5, writer 5, original io 2).
- **1. Bounded open channels:** `TokenGatedVaultShareSource` allows 8 open channels per token and 64 overall; beyond that `open` is the same
  `FileNotFoundException("No such share")`. The slot is taken before the open, released when the channel is closed (`CountedChannel`, exactly once;
  the descriptor's `onRelease` closes it) and when the open itself fails. Tests: per-token cap, global cap, failed opens keep no slot, release frees
  the slot also after a failed proxy.
- **2. Over the cap with vault items:** Grid and Keys browser never hand a raw `veil-vault://` uri to the intent: past `MAX_SHARE_COUNT` (checked on the
  ids and again on the items after `getShareItems`) a selection that contains vault items answers `TrashMessage.ShareTooMany` (the existing "too many"
  plural); an ordinary selection still goes to the Route, which refuses it as before. No grant is made; the selection stays. Tests in both view models.
- **3. Names:** `sanitizeShareName` also replaces format characters (`Character.FORMAT`: bidi overrides/isolates, U+200E/F, zero-width, BOM) and the
  line/paragraph separators with `_`; a cut never leaves a lone high surrogate. Tests.
- **4. No test hook in production:** `VaultShareProvider` is `open` with `protected open fun endpoint()`; the androidTest `TestVaultShareProvider`
  overrides it and is the class registered (test authority) in the androidTest manifest.
- **5. Monotonic expiry:** `ShareGrantStore` takes a `() -> Long` time source; production is `SystemClock::elapsedRealtime` (`@Inject constructor()`,
  no wall clock, no Hilt `Clock`); tests pass `MutableClock::millis`.
- **6. Selection restored:** when the share did not happen, the selection is given back (unless the user started a new one meanwhile): `Failed` in
  Grid and Keys, `Locked` in Keys. DECISION: in the Grid a `Locked` answer is NOT restored while Veil's lock state is LOCKED (a selection of private
  items must not outlive the lock); if Veil is unlocked it is restored. Viewer has no selection (nothing to restore). Tests for all three cases.
- **8.** `RoomVaultRepository`'s `shares` parameter is required (`@Inject` gets THE singleton store); the 4-argument internal test constructor builds its own
  store, and the two tests that used the 5-argument form pass one.
- **Cross-UID check (emulator-5554, done):** with a freshly installed debug build, `adb shell content query --uri content://com.syes.mgalery.vaultshare/x`
  (shell UID 2000) fails with `java.lang.SecurityException: Permission Denial: opening provider com.syes.mgalery.data.vault.VaultShareProvider from (null)
  (pid=..., uid=2000) that is not exported from UID 10236`. The debug build was uninstalled afterwards.
- **Task 25 checklist, add:** repeat `adb shell content query --uri content://com.syes.mgalery.vaultshare/x` on the real phone (it must throw
  SecurityException; in-process tests cannot cover cross-UID enforcement). Skipped on purpose: review item 7.
- **Results:** `:domain` 134, `:data` 709 (`ShareGrantStoreTest` 12, `VaultShareNamesTest` 9, `VaultShareFlowTest` 28), `:app` 503 (Grid 57, Keys browser 23);
  all green; `assembleDebug`, `:data:compileDebugAndroidTestKotlin` and ktlintCheck (3 modules) clean.
