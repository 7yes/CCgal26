# Veil M5 — Videos

- **Date:** 2026-12-23
- **Status:** Draft, awaiting user approval
- **Spec:** `docs/designs/2026-12-09-veil-gallery-design.md` (videos were "out of scope"; Task 1 amends it)
- **Next:** M6 vault (`2026-12-23-veil-m6-vault.md`), which must handle photos and videos

## Goal
Videos appear everywhere photos do: timeline, albums, search, tags, favorites, selection, share,
recycle bin, details. The viewer plays them. Private-tag rules apply to videos unchanged.

## Findings that shape the plan
- `fingerprint` (`size:WxH`) already exists (DB v3), so the old "per-row fingerprint" item is done.
- DB is `version = 5` with `AutoMigration`s. M5 adds v5→v6 (new columns with defaults; no data loss).
- MediaStore `_ID` is unique across images and videos (same `files` table). Spike in Task 2 confirms it.
- **Sync approach:** query `MediaStore.Files` for `MEDIA_TYPE IN (IMAGE, VIDEO)` instead of adding a
  second source. One query, one observer, one generation, one `ids()` scan. The row `uri` is built
  from the Images or Video collection by media type, because consent requests and Coil need
  typed collection URIs.
- Trash/restore/delete already go through `createTrashRequest`/`createDeleteRequest`, which work
  for videos as is.

## Task list (subagent-driven, sequential; TDD; ktlint after each; never commit)

### Phase A — Data (`:domain`, `:data`)
1. **Spec amendment.** Move videos from out-of-scope to scope; note the Files-collection sync.
2. **Spike (throwaway test or adb):** confirm `_ID` uniqueness across images and videos on the
   API 37 emulator; confirm `GENERATION_MODIFIED` and `getGeneration` cover Files.
3. **Domain model.** `MediaItem` gains `type: MediaType {Image, Video}` and `durationMs: Long?`.
   `MediaFilter` gains a `type` dimension (All / Photos / Videos) combinable with existing
   filters. Update fakes and `MediaBuilders`.
4. **Room v6.** `MediaEntity` gets `mediaType INTEGER NOT NULL DEFAULT 1` and
   `durationMs INTEGER`. `AutoMigration(5, 6)`, exported schema, migration test. Queries get a
   `:type` clause (null = any); albums, counts and covers count both types.
5. **Sync.** `AndroidMediaStoreSource` reads `Files` with the media-type selection, adds
   `DURATION` and `MEDIA_TYPE` to the projection, builds the typed URI, observes
   `Files.getContentUri(EXTERNAL)`. Update `SilentConsentSender` collection check.
   Sync tests with a fake source containing videos (incremental, delete, trashed).
6. **Access.** `READ_MEDIA_VIDEO` in the manifest, `MediaPermissions`, onboarding and
   `AndroidMediaAccessRepository` (FULL needs both; `READ_MEDIA_VISUAL_USER_SELECTED` stays PARTIAL).
   Existing users: banner "Allow videos" instead of re-running onboarding.

**Checkpoint A** — build, tests green, user commit.

### Phase B — Grid, albums, search (`:app`)
7. **Thumbnails.** Add `coil-video`; `MediaThumbnail`/`MediaThumbnailImage` request a frame
   (1 s or first) for videos. Placeholder and error states stay.
8. **Cells.** Duration badge (`m:ss` / `h:mm:ss`, a pure formatter with tests) and play glyph on
   video cells; keep the 🔒 badge and selection overlay working together.
9. **Filter.** Photos / Videos / All chips on the Photos tab and in folders; persisted per
   screen in the ViewModel (not DataStore). Search results show both types.
10. **Albums.** Counts include videos; covers use the newest visible item of either type.

**Checkpoint B** — user commit.

### Phase C — Viewer and playback
11. **Player core.** Add `media3-exoplayer` + `media3-ui` (Compose). A `VideoPlayerHost` owns one
    `ExoPlayer`, created when a video page is settled and released on page change, `ON_STOP`
    and disposal. Pager pre-fetch must not create players.
12. **Viewer UI.** Video page: surface, play/pause, seek bar, mute, tap toggles chrome (same as
    photos). Auto-play on settle, pause on leave. Shared-element transition uses the thumbnail.
    Telephoto zoom stays photo-only.
13. **Lifecycle edge cases.** Rotation keeps position; Veil auto-lock pauses and drops the
    player; deleting the current video advances the pager.

**Checkpoint C** — user commit.

### Phase D — Details, share, trash, tests
14. **Details.** Video fields: duration, codec, frame rate, bitrate (`MediaMetadataRetriever`
    in `MediaDetailsReader`); hide EXIF rows for videos; GPS from the video location tag.
15. **Share.** `ShareImages` becomes `ShareMedia`; MIME is per item (all-same → that type,
    mixed → `*/*`). Strings say "item(s)", not "photo(s)", where both can appear.
16. **Bin / favorites / tags.** Verify they work for videos; fix copy; add tests.
17. **Verification.** `:domain`, `:data`, `:app` tests, ktlint, then a short device run
    (emulator with sample videos): grid, play, seek, share, trash/restore, private tag hides a video.

**Checkpoint D** — add "Device verification" and "Amendments" sections to this plan; user commit.

## Dependencies (resolved with `version_lookup`)
`coil-video`, `androidx.media3:media3-exoplayer`, `androidx.media3:media3-ui-compose`.
Remember `release(37) { minorApiLevel = 1 }` and Hilt metadata workarounds if any module is added
(none planned).

## Risks
- Large libraries: first full sync now includes videos; keep batch sizes and test a 100k-row fake.
- Thumbnail decoding for videos is slower than photos; limit concurrency and size in Coil.
- ExoPlayer plus shared-element transitions can flash; fall back to a fade if needed.
- Partial-access users see only the videos they picked; banner copy must say "photos and videos".

## Amendments (Phase A, 2026-12-23)
- **Task 2 (spike) skipped:** no emulator was running and only a personal device was attached.
  `_ID` is the primary key of the single MediaStore `files` table, so it is unique across
  images and videos. Verify on a device at Checkpoint D, together with the `Files` query
  (`media_type IN (1,3)` combined with `GENERATION_MODIFIED` / `_ID IN`), which has no unit test.
- **Task 3 design:** `MediaFilter` is unchanged; the type is a separate
  `MediaTypeFilter { All, Photos, Videos }` parameter (default `All`) on `pagedMedia`,
  `positionOf`, `ObservePagedMedia` and `GetMediaPosition`. Album counts and covers include both types.
- **Task 4:** Room v6 (`mediaType` 1/3, `durationMs`); `TYPE_MATCH` in every listing/count/position
  query. Its tests were written after the implementation.
- **Task 5:** sync reads `MediaStore.Files`; a one-time full rescan (`INDEX_VERSION` 2) indexes
  videos on existing installs without touching tags/favorites. Review fix: cursors of volumes
  unmounted during that upgrade sync are dropped (tested), so they get a full scan on remount.
- **Task 6:** `FULL` needs images and videos; a single grant is `PARTIAL`, so existing users see
  the partial banner (copy now says "photos and videos").

### Deferred to later phases
- **Phase B:** banner "Allow all" does nothing when `READ_MEDIA_VIDEO` is permanently denied
  (`permanentlyDenied` is only set when access is `NONE`); add an "Open settings" path for
  `PARTIAL`. Album cover and thumbnails need `coil-video` (covers are Video-collection URIs).
  Photo-oriented copy in albums/grid.
- **Phase C:** verify video orientation/aspect (MediaStore `ORIENTATION` may be null for videos;
  `MediaMappers` swaps width/height by `orientation % 180`).
- **Phase D:** `ShareImages` hard-codes `image/*`; `MediaDetailsReader` runs EXIF on videos
  (swallowed, shows "Not available"); trash/bin/tag copy says "photo(s)".
- **Later cleanups:** the Files `ContentObserver` also fires for audio/documents (wasted debounced
  syncs); `SilentConsentSender`'s wait can end early on an unrelated file change; no 100k-row sync test.

Phase A status: `:domain` green, `:data` 167, `:app` 203, ktlint clean. **Checkpoint A: waiting for the user's commit.**

## Amendments (Phase B, 2026-12-23)
- **Task 7:** `coil-video` registered explicitly in `VeilApp.newImageLoader` (`VideoFrameDecoder`,
  decode capped at 2 concurrent; photos are unaffected because their fetcher returns an image
  directly). Frame at 1 s. Videos are detected by `isVideoUri` (`/video/media/` in the URI),
  because `Album` carries only a cover URI. Thumbnail cache key `thumb-$id` relies on the
  shared-`files`-table `_ID` (same device check as Phase A).
- **Task 8:** play glyph + duration badge (bottom-start) in the shared `PhotoCell`, so it shows in
  the grid, search, bin and Keys' private browser. Album covers get no badge (not a media cell).
  `durationMs == 0` shows "0:00".
- **Task 9:** All · Photos · Videos chips on every `GridScreen` (Home Photos, folders, Favorites),
  disabled during selection. `type` is ViewModel state (not persisted, no `SavedStateHandle`: no
  ViewModel in the repo uses it) and reaches the viewer through `ViewerKey.type`
  (`MediaTypeRef`, default All). Search and Keys browse keep All.
- **Task 10:** `album_count` plural now says "N item(s)" (also used by the tag lists). Banner:
  a PARTIAL grant that Android will no longer prompt for flips "Allow all" to "Open settings".
  Review fix: it is blocked only when the missing permission already had its rationale showing
  before this ask and has none now (`isPartialBlocked`, tested), so one dismissal does not flip it.
  The partial-blocked detection needs a device check (grant images only, deny videos twice;
  Android 14 "Select photos" must still re-prompt).
- Process note: Task 4 and Task 10's last fix wrote tests together with or after the code.

### Deferred to later phases
- **Phase C:** the viewer still renders a video as a still image (Task 11-13).
- **Phase D copy:** photo-only wording remains in `grid_empty`, the bin plurals, "Tag %d photo(s)",
  share strings, tag-removal plural, `tags_empty_body`, search strings, private-tag plurals,
  Keys hints, lock strings, `message_nothing_revealed`, `message_hidden_by_tag`, `onboarding_photos_title`.
- **Device check (Checkpoint D):** video frames at ~1 s (and clips under 1 s), grid smoothness
  with many videos, the chips, the blocked-partial banner.

Phase B status: `:domain` green, `:data` 167, `:app` 227, ktlint clean. **Checkpoint B: waiting for the user's commit.**

## Amendments (Phase C, 2026-12-23)
- **Task 11:** `media3` 1.11.2 (`media3-exoplayer`, `media3-ui-compose`; no Material 3 Compose
  artifact: controls are drawn by us). `feature/viewer/video/`: pure `VideoPlayback.kt` (state,
  reducer, `shouldHoldPlayer`, `shouldAutoPlay`, `resumePositionMs`, `pageOwnsPlayer`) and
  `VideoPlayerHost.kt` (at most one `ExoPlayer`, owned for the settled video page only).
- **Task 12:** video pages show the grid thumbnail as poster and a Media3 `ContentFrame` over it
  (poster is the shutter, so no black flash); controls (centre play/pause, seek row with
  elapsed/total, mute) share `chromeVisible`; the seek row sits above the action row.
  Error state with Retry. The Slider overload used is deprecated (`SliderState` overload is a follow-up).
- **Task 13:** rotation/lock/delete/sheets reviewed. Sheets pause the video (`covered`); it does
  not resume when the sheet closes (the user taps play). A rotated phone video shows swapped
  resolution text in Details (reading `METADATA_KEY_VIDEO_ROTATION` during sync was rejected as
  too costly); grid cells are always square and the viewer uses the decoded size, so only Details
  is affected.
- **Review fixes (Phase C):** the saved session kept a stale `wasPlaying`, so a paused video
  would autoplay after rotation or process restore. It is now kept live by the player listener
  and read at save time. Also fixed: stale player handed to a page for a frame
  (`playerFor(mediaId)`), release on ON_STOP no longer waits for a recomposition, position reset
  on media switch, snackbar lifted above the seek row, the centre button follows play-when-ready
  intent, the seek scrim consumes taps, a Retry action, and the saved session is hoisted above
  the `itemCount > 0` block.
- **Not done / deferred:** Share chooser or the system delete-consent dialog only pause Veil
  (no ON_STOP), so the video keeps playing; `SurfaceView` inside the pager may ignore
  alpha/clip during shared-element and predictive-back transitions; the poster after ON_STOP is
  the 1 s thumbnail, not the current frame; the seek label width jitters.
- **Device checks (Checkpoint D):** plays with audio; pause then rotate stays paused; Recents
  and back; swipe A→B with no stale frame; Details/Tags over a playing video; delete the current
  video; locked private video; Retry on a corrupt file; snackbar/seek-row layout (the 48 dp row
  height is an assumption); shared-element morph on a video.

Phase C status: `:app` 257 tests, `:domain`/`:data` green, ktlint clean, `assembleDebug` builds. A second review found a 4x/s recomposition regression (fixed with a derived `hasError`), `retry()` ignoring `covered` (fixed) and a stale-hold window after ON_STOP (guarded). **Checkpoint C: waiting for the user's commit.**

## Deferred-items ledger and revised Phase D scope (2026-12-23)
Audit of every item deferred so far (this plan's amendments and `docs`/memory lists). Status
checked against the code at commit `7ae0546`.

### Done
- Per-row fingerprint (DB v3); banner "Open settings" for a blocked video permission (Task 10);
  `coil-video` covers/thumbnails (Task 7); unmounted-volume rescan bug (Phase A fix);
  `partialBlocked` false positive; stale saved player session; stale player handoff; ON_STOP
  release; snackbar/seek-row overlap; Retry; session hoisting; 4x/s recomposition regression.

### Phase D (revised tasks, all will be done in this phase)
- **Task 14 Details for videos:** duration, codec, frame rate, bitrate; no EXIF rows for videos;
  GPS from the video location tag; **rotation-aware resolution** (`METADATA_KEY_VIDEO_ROTATION`,
  read only here, for one item, so there is no per-row cost in sync). Fixes the swapped
  resolution gap from Phase C.
- **Task 15 Share:** `ShareImages` becomes `ShareMedia` with per-item MIME (same type → that
  type, mixed → `*/*`); share strings say "items".
- **Task 16 Copy sweep + checks:** every photo-only string (`grid_empty`, bin plurals,
  "Tag %d photo(s)", tag-removal plural, `tags_empty_body`, search strings, private-tag plurals,
  Keys hints, lock strings, `message_nothing_revealed`, `message_hidden_by_tag`,
  `onboarding_photos_title`, `no_screen_lock_body`, `share_no_app`); a `durationMs == 0` badge
  shows the glyph only; tests that bin, favorites and tags work for videos.
- **Task 17 Hardening (new):**
  - Observe the Images and Video collections (two registrations, one flow) instead of the whole
    Files collection, in `AndroidMediaStoreSource.changes()` and `SilentConsentSender`: stops
    audio/document changes from triggering syncs and ending the consent wait early.
  - **M1 deferred, now relevant:** `MediaSyncObserver` cancels an in-flight sync on `ON_STOP`;
    the one-time video rescan makes a long first sync likely, so run `syncMedia()` in the
    app-scoped CoroutineScope (`di/ApplicationScope.kt`) and cancel only the change collection.
  - Sync scale test with a large fake index (images + videos, tens of thousands of rows).
  - Viewer: pause the video when Veil is paused but not stopped and not changing configuration
    (Share chooser, system delete-consent dialog); migrate the deprecated `Slider` overload to
    the `SliderState` one; fixed-width seek labels (no jitter).
- **Task 18 Verification:** `:domain`, `:data`, `:app` tests, ktlint, `assembleDebug`, then the
  device run (needs a device choice: only a personal phone was attached; the skipped Task 2
  spike, the `Files` query, and every device check listed in the Phase A/B/C amendments).

### Accepted, not fixed (documented limits)
- Poster after ON_STOP is the 1 s thumbnail, not the current frame.
- A sheet pauses the video and it stays paused on close (by design: the user taps play).
- `SurfaceView` in the pager may ignore alpha/clip in shared-element and predictive-back
  transitions: checked on the device; fall back to a fade if it looks wrong.
- Search keeps showing both types without a type filter.

### Moves to M6 (vault), added to its plan
- "A picture Veil trashed, then restored and re-trashed by another app, stays in `trash_log`" and
  "log rows on an SD card unmounted during a MediaStore rebuild" (the fingerprint work closes them).
- Sync hardening: confirm `missing` IDs with a targeted `_id IN` query before deleting; keep the
  old cursor after a transient failure; two-volume partial-failure test; one full scan after an
  index reset. The vault deletes originals, so wrongly dropped rows matter more.
- M4 Phase C: the Keys saved-instance bundle keeps old private ids/tag name after process death
  (the vault must not leak item ids or names there).

### Stays in the v1 backlog (unrelated to videos or the vault)
Accessible alternative to pinch for grid density; grid doesn't scroll to the photo you return
from; deprecated `rememberModalBottomSheetState`; Gradle 9.9.4; atomic `ToggleFavorite`;
`@Upsert` for large scans; album cover tie-break; folder query index; batch Favorite feedback;
bin-hint wording for other apps' items; tag-name whitespace/zero-width policy; tag picker key
size cap; search chip animation/IME inset; rename cursor position; stale-selection pruning;
auto-empty dialog stacking; snackbar/Undo lost on rotation; and the other M2/M3 review items.

## Amendments (Phase D, 2026-12-23)
- **Task 14:** `MediaDetails` gains `type`, `durationMs`, `videoCodec`, `frameRate`, `bitrate`.
  `MediaDetailsReader.readVideo` uses `MediaMetadataRetriever` + `MediaExtractor` (both released in
  `finally`) for the single item shown; resolution is rotation-aware (`displaySize`), location comes
  from an ISO 6709 parser (`VideoMetadata.kt`; exactly 0,0 is treated as "no GPS"). Details rows for
  videos replace the camera/EXIF rows. This closes the swapped-resolution gap from Phase C.
- **Task 15:** `ShareImages` → `ShareMedia`; `ShareItem(uri, mimeType)` flows from `MediaDao`
  (`visibleShareRows`, same `VISIBLE` filter and order) through `GetShareItems`. MIME rule: same exact
  type → it; all images → `image/*`; all videos → `video/*`; otherwise `*/*`.
- **Task 16:** photo-only copy rewritten to "item(s)" / "photos and videos"; a 0 or null duration
  shows only the play glyph (`durationLabel`); `VideoParityTest` and `VideoTrashUseCasesTest` lock in
  that bin, favorites, tags and private rules behave the same for videos (no bug found).
- **Task 17:** observers watch the Images and Video collections (not all of Files); sync is
  single-flight in the app scope (`SingleFlight`, with one follow-up) and survives ON_STOP;
  30,000-row `MediaSyncerScaleTest` (about 7 s); viewer pauses on ON_PAUSE unless the activity is
  changing configuration; non-deprecated `Slider(state=...)`; fixed-width seek labels.
- **Review fix (Phase D):** the single-flight follow-up could be lost between the exit check and
  the release; both are now one critical section (`SingleFlight.finished()`), tested.
- **Still open (device only):** the `Files` query and `_ID` uniqueness (skipped Task 2 spike); that
  trashing/restoring a video from another app notifies the typed Images/Video URIs (the grid must
  update); every device check listed in the Phase A, B and C amendments; sharing a video and a
  mixed selection to a real app; Details on a portrait video and a GPS video.
- **Known limits:** after the Share chooser or the delete-consent dialog the video stays paused;
  on pre-Android-10 split-screen ON_PAUSE also fires on focus loss; no host-level test of the
  ON_PAUSE/ON_RESUME sequence (only the pure helpers are tested).

Phase D status: `:app` 284 tests, `:data` 186, `:domain` green, ktlint clean, `assembleDebug` builds.
**Checkpoint D (code): waiting for the user's commit. Device verification: not run yet.**

## Device verification, partial (emulator `Medium_Phone_API_37.0`, 2026-12-23)
Run on the emulator only (never the personal phone). Test videos were made with `screenrecord`
(H.264, no audio, no rotation metadata): a 37 ms clip, a clip whose duration MediaStore reports as
0, a 12 s clip, and a clip recorded while Veil was open.
- **Task 2 spike, confirmed:** 78 images and 3 videos, zero `_ID` overlap; the `Files` query
  indexes images and videos (all 4 video rows reached Room).
- **Upgrade banner, confirmed:** an install with the photo permission only shows "Veil can only
  see some photos and videos · Allow all"; the video permission was granted without a dialog.
- **Videos chip, confirmed:** videos are listed newest first with real frames, the 12 s clip shows
  `0:12`, the 0-duration clip shows only the play glyph, the 37 ms clip shows `0:00`.
- **Live update, confirmed:** a video recorded while Veil sat on All appeared at the top within
  about 6 s, with no interaction.
- **Partial access, confirmed:** with the video permission revoked, the 4 videos are hidden (not
  deleted) and the photos stay.
- **BUG FOUND (open):** after "Allow all" the sync is fast and correct (Room had `isAvailable = 1`
  for all 4 videos within 3 s, checked with `run-as` + `sqlite3` on a copy of `veil.db`), but the
  All timeline never shows them, not even minutes later. Tapping the Videos chip and back to All
  does show them, so only a re-query helps. A brand-new inserted video refreshes the list, so the
  paging source is not invalidated when existing rows flip `isAvailable` 0 → 1 (suspects: the
  write path in `MediaDao`/`MediaSyncer`, or how `RoomMediaRepository` builds the paging source).
  A fix was in progress (`RoomMediaRepository.kt` and `AvailabilityInvalidationTest.kt`, uncommitted).
- **Not yet checked:** playback and the player controls, Details on a video, sharing a video and a
  mixed selection, trash/restore of a video from another app, the blocked-video-permission banner
  flow (the grant here was automatic, so "Open settings" was not exercised), delete in the viewer.

## Device verification, result (emulator `Medium_Phone_API_37.0`, 2026-12-28)
- **Bug fixed: All timeline didn't show newly available videos.** Not a data or paging bug (Room
  and the paging source were correct): the lazy grid keeps the item it shows in place, so rows
  prepended above it landed above the viewport. `KeepTopInView` in `PhotoGrid.kt` scrolls to the
  top when the first row changes and the user was at the top; a grid scrolled away is left alone.
  Test: `PhotoGridTopTest` (red, then green). `AvailabilityInvalidationTest` keeps guarding the
  data layer. Side effects: `unitTests.isIncludeAndroidResources = true` and Compose UI test deps
  for `:app` unit tests; `ShareMediaTest` now uses an Activity context. The other grids that use
  `PhotoGrid` (Keys private browser) share the behavior: not checked on a device.
- **Emulator limitation, not an app bug:** this API 37 image's `c2.goldfish.h264.decoder` fails on
  the first input buffer (SELinux denies `mediacodec` access to the app's shared memory;
  `queueCSDInputBuffer` error 14). It fails at runtime, so Media3's decoder fallback does not
  trigger; the viewer correctly shows "Can't play this video" with Retry. With the goldfish
  decoders excluded temporarily (reverted, not shipped) the software decoder played the clip, so
  the player UI could be verified. Real hardware decoders are not verified.
- **Added:** `onPlayerError` logs the error code and cause (`VideoPlayer` tag) instead of
  swallowing it; the player is built with `setEnableDecoderFallback(true)`.
- **Verified on the emulator:** `_ID` uniqueness; Files query; upgrade banner; Videos chip, frames
  and badges; live new video; partial-access hiding; after "Allow all" videos appear under
  "Today" without touching a chip; playback auto-starts; pause, resume and restart after the end;
  mute toggle; seek bar with elapsed/total, above the action row; Details for a video (date, path,
  size, resolution 1080 × 2400, duration, `video/avc`, bitrate; frame rate and location "Not
  available" for a screen recording); Share chooser for a video (`video/mp4`, "Sharing 1 file");
  trash from the viewer with consent, snackbar "1 item moved to the Recycle bin · Undo" and the
  pager advancing; Undo (second consent dialog) restores the video; error state and Retry on an
  unplayable clip.
- **Not verified (needs a real device or more setup):** playback with a hardware decoder and
  sound; rotation and process death mid-playback; the locked private video; trashing a video from
  another app and the grid updating; the blocked-permission banner ("Open settings", the emulator
  grants the video permission silently); Details for a portrait phone video and a GPS video;
  sharing a mixed selection; the shared-element morph on a video.

## Real-device verification (Pixel 10 Pro, Android 37, 2026-12-28)
Run with explicit permission, only on the user's phone's debug install of Veil (no uninstall),
reading the screen through accessibility-tree text rather than screenshots, never reading the
Location value of a real video, with the app database copied aside first (copy deleted afterwards).
- **Upgrade on real data: OK.** The installed debug build (Room v5, 224 indexed items, 5 tags) was
  updated in place: the v5→v6 migration and the app start worked, the library showed, and the
  banner "Veil can only see some photos and videos" appeared (the video permission had never been
  granted).
- **"Allow all": OK.** The phone granted the video permission without a dialog, the banner went
  away, and the user's videos appeared at the top under "Today" with duration badges and no chip
  interaction: the `KeepTopInView` grid fix works on real hardware.
- **Playback: OK.** An 18 s H.264 clip played (decoder `c2.google.avc.decoder`), position advanced
  0:05 → 0:10, no `Playback failed`, an `AudioTrack` (media/movie usage) was created and audio focus
  held, so sound output is live. (Audibility itself is not checkable from here.)
- **Details: OK.** Size, resolution 528 × 944, duration 0:18, `video/avc`, bitrate 1.7 Mbps; frame
  rate "Not available" for this WhatsApp-processed clip. MediaStore stores the same upright size
  with orientation 0, so the rotation swap itself was **not** exercised (a rotated phone video is
  still unverified).
- **Share: OK.** The chooser intent carried a `video/mp4` clip; closed with Back.
- **Configuration change during playback: OK.** The screen was recreated twice (dark-mode toggle,
  restored to dark afterwards; the log showed the player released and rebuilt each time). A paused
  video stayed paused at the same position (0:01 → 0:01 → 0:01); a playing video kept playing
  without restarting (0:05 → 0:10 → 0:15). This is the saved-session bug found in review.
- **New recorded clip shows up on return to Veil: OK** (a 4 s `screenrecord` of the launcher).
- **Blocked video-permission banner: not reproducible.** On the emulator and on this phone the
  video permission is granted automatically when photo access is already granted, so a "videos
  denied" state does not occur for users who have granted photos; the "Open settings" path stays
  covered by unit tests only.
- **Trash/restore of a video by another app, and removing the test clip: NOT done.** Both were
  attempted through MediaStore/`adb` on the phone and the action was denied by the tool's safety
  classifier, so they were not retried. The test clip `/sdcard/Movies/veil_dev_test.mp4` (4 s
  recording of the launcher, made by this verification) is still on the phone.
- **Still unverified:** rotated phone video details; locked private video; shared-element morph;
  mixed-selection share; trash from another app; process death mid-playback; GPS video details.
