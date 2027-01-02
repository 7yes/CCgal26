# Veil — Local Gallery App · Design Spec

- **Date:** 2026-12-09
- **Status:** Approved in brainstorming, pending final spec review
- **Platform:** Android only · Kotlin · Jetpack Compose · `minSdk 35` / `targetSdk 37`
- **Package / applicationId:** `com.syes.mgalery` (unchanged) · Display names: **Veil** and **Veil Keys**

---

## 1. Goal

A fast, private, professional-looking local photo gallery:

- See every local picture in a grid; open any picture full-screen and see its details.
- Browse by folder (WhatsApp, Camera, Screenshots…) plus an **All** collection that references the same files.
- Deleting anywhere moves the *same file* to a **Recycle bin**; the bin is emptied manually or automatically after the user leaves Veil (5-minute grace period).
- Tag pictures and find them by tag.
- **Private tags** hide pictures; they are only revealed after fingerprint unlock, and only for the private tags the user selected in a separate launcher entry, **Veil Keys**.

## 2. Scope

### In scope (v1)
1. Photo grid (timeline) of all local **images**. *(Amended 2026-12-23, M5: videos are in scope; the timeline, albums, search, tags, favorites, bin, share and viewer handle images and videos alike.)*
2. Albums: collections (All, Favorites, Recycle bin) + device folders (MediaStore buckets).
3. Full-screen viewer: swipe, pinch/double-tap zoom, shared-element transition from grid.
4. Details sheet: file info, EXIF (camera, ISO, aperture, exposure, focal length), GPS with "Open in Maps", tags.
5. Multi-select (long-press + drag-to-select) with batch **Share · Tag · Favorite · Delete**.
6. Share via the Android system Sharesheet (single and multiple).
7. Favorites (app-local).
8. Recycle bin: restore / restore all, delete forever, empty bin, auto-empty after leaving Veil.
9. Tags: create / rename / delete, assign to one or many photos, search by tags (AND), newest first.
10. Private tags with strict reveal in **Veil** and inclusive browsing + selection management in **Veil Keys**.
11. Timeline date headers, pinch-to-change grid columns (2–6).
12. Light mode, dark mode, optional Material You dynamic color; app name **Veil** with custom adaptive icons.

### Out of scope (later phases)
- Encrypted vault that physically moves private photos into app-private storage (Private option C, phase 2).
- ~~Videos~~ (moved into scope by M5, 2026-12-23).
- ML Kit auto-tag suggestions, duplicate / similar finder.
- Cloud sync / backup of tags.

## 3. Product rules

### 3.1 Folders and "All"
- Folders = MediaStore `BUCKET_ID` / `BUCKET_DISPLAY_NAME`. Cover = newest **visible** photo.
- **All** is a virtual album over the same MediaStore rows. Deleting a photo from All, a folder, search, or the viewer acts on the same file, so it disappears everywhere.

### 3.2 Recycle bin
- Deleting = MediaStore trash (`IS_TRASHED`), never an immediate permanent delete.
- **Empty bin** (manual) permanently deletes every item shown in the bin. **Restore** returns items to their original folder.
- **Auto-empty with grace period:** when the app (Veil or Veil Keys) leaves the foreground, a 5-minute grace timer starts.
  - Coming back within 5 minutes cancels it; the bin is untouched (safe for sharing, quick app switches).
  - After 5 minutes away, the bin is emptied in the background if possible; otherwise it is emptied at the next open, before any content is shown (see §5.4).
  - Auto-empty deletes **only items Veil trashed** (`trash_log`). Items trashed by other apps also appear in the bin but are removed only by the manual **Empty bin** (or the system's own 30-day expiry).
- The bin shows the hint "Emptied when you leave Veil" instead of per-item countdowns.
- Private-hidden photos are hidden in the bin too (strict rule, §3.4).

### 3.3 Tags and search
- Tag names are unique, case-insensitive, trimmed, 1–40 chars.
- A tag is either **regular** or **private** (fixed at creation).
- Built-in tag **"Private"** (private) exists from first run and cannot be renamed or deleted.
- Search: selecting one or more tag chips returns photos that have **all** selected tags (AND), filtered by visibility, ordered by `COALESCE(dateTaken, dateAdded)` **descending** (newest first).
- Search chips list regular tags always, and private tags **only while Veil is unlocked and only if in the reveal selection**.

### 3.4 Private model
- **Veil always opens locked.** While locked, any photo with ≥ 1 private tag is hidden everywhere (grid, albums, counts, covers, search, viewer, bin).
- **Reveal selection:** a persisted set of private tag IDs, edited **only in Veil Keys**.
- **Unlock in Veil:** tap 🔒 → BiometricPrompt → 🔓. While unlocked, the effective revealed set = reveal selection.
- **Strict rule (Veil):** a photo is visible ⇔ every private tag on it ∈ effective revealed set. Photos without private tags are always visible.
  - Example: selection = {Private ana}. Photo tagged {Private ana} → visible. Photo tagged {Private ana, Private house} → hidden.
- **Auto-lock:** Veil relocks whenever its activity leaves the foreground (`onStop`, excluding configuration changes and excluding Veil's own MediaStore consent requests). Next launch / return = locked. Opening the Sharesheet or "Open in Maps" leaves Veil and therefore relocks it.
- Revealed private photos show a small 🔒 badge in grids.
- While unlocked, the tag picker sheet lists all private tags so they can be assigned. If a photo gets a private tag not in the selection, it disappears immediately with a snackbar explaining why.
- No screenshot blocking (user decision 2026-12-11): Veil never sets `FLAG_SECURE`, so screenshots and the Recents thumbnail work even while unlocked.
- If the device has no secure lock screen, private features are disabled with an explanation ("Set a screen lock to use Private tags"). Private photos stay hidden.

### 3.5 Veil Keys (second launcher entry, same install)
- Separate launcher icon + label "Veil Keys", own task (`taskAffinity`), so it behaves like a separate app in launcher and Recents.
- Every time it comes to the foreground it requires BiometricPrompt; it relocks on `onStop`. No screenshot blocking (user decision 2026-12-11): no `FLAG_SECURE`; the one set since M0 is removed in M4.
- Contents:
  1. **Show in Veil:** a switch per private tag → edits the persisted reveal selection.
  2. **Browse private** (inclusive rule): "All private" = every photo with ≥ 1 private tag; selecting one private tag = every photo with that tag, regardless of its other private tags. Opens the same viewer/details.
  3. **Manage private tags:** create, rename, delete (built-in "Private" protected). Deleting requires confirmation: "Photos with only this private tag will become visible." Deleted tags are removed from the reveal selection.
- Regular tags are managed in Veil's Tag manager; private tags only in Veil Keys.

### 3.6 Biometrics
- `BiometricPrompt` with `BIOMETRIC_STRONG or DEVICE_CREDENTIAL` (fingerprint first, device PIN/pattern fallback).
- Lockout / errors → show the system message; nothing is revealed.

## 4. Architecture

Clean Architecture + MVI, three Gradle modules:

```
:app  ──►  :data  ──►  :domain
  └──────────────────►  :domain
```

| Module | Type | Contains | Depends on |
|---|---|---|---|
| `:domain` | Kotlin/JVM library | Models, repository interfaces, use cases, pure policies | coroutines-core, paging-common |
| `:data` | Android library | Room, MediaStore source + sync, DataStore, WorkManager worker, EXIF reader, consent-request impl, Hilt modules | `:domain` |
| `:app` | Android application | MVI base, ViewModels, Compose screens, design system, Navigation 3, biometrics, share, both launcher activities | `:domain`, `:data` |

### 4.1 Libraries
Hilt (DI) · Room + KSP · Paging 3 (+ paging-compose) · Navigation 3 · Coil 3 · Telephoto `zoomable-image-coil3` · WorkManager · androidx.biometric · DataStore Preferences · androidx.exifinterface · lifecycle-process · kotlinx-serialization (nav keys) · Material 3 + icons-extended · core-splashscreen.
Tests: JUnit4, kotlinx-coroutines-test, Turbine, Robolectric, Room testing, Compose UI test.
Exact versions are resolved during implementation via the version catalog.

### 4.2 Domain models
| Model | Fields |
|---|---|
| `MediaItem` | id, uri, name, dateTaken, size, width, height, mimeType, bucketId, bucketName, isFavorite, hasPrivateTags |
| `Album` | id, name, coverUri, count, type = `All \| Favorites \| Folder` |
| `Tag` | id, name, isPrivate, isBuiltIn |
| `TrashedItem` | media, trashedAt?, trashedByVeil |
| `MediaDetails` | path, size, resolution, date, make, model, iso, aperture, exposure, focalLength, location?, tags |
| `LockState` | `Locked \| Unlocked` (in-memory) |
| `RevealSelection` | Set<TagId> (persisted) |
| `ConsentRequest` | opaque type; implemented in `:data` around `IntentSender` |

### 4.3 Pure policies (unit-tested)
- `VisibilityPolicy.isVisible(privateTagIds, revealedIds)` — strict.
- `PrivateBrowserPolicy.matches(privateTagIds, filterTagId?)` — inclusive.
- `AutoEmptyPolicy.shouldEmpty(leftAt, now)` — true when `now − leftAt ≥ 5 min`; only `trashedByVeil` items qualify.
- `TagNamePolicy.validate(name, existing)`.

The SQL queries in `:data` implement the same rules; DAO tests assert parity with the policies.

### 4.4 Use cases
- **Gallery:** `ObserveAlbums`, `ObservePagedMedia(filter)`, `GetMediaDetails`, `ToggleFavorite`, `SyncMedia`.
- **Trash:** `RequestMoveToTrash(ids)`, `RequestRestore(ids)`, `RequestDeleteForever(ids)`, `RequestEmptyTrash`, `CompleteConsent(request, granted)`, `OnAppBackgrounded`, `OnAppForegrounded`, `RequestAutoEmpty`, `ObserveTrash`.
- **Tags:** `ObserveTags(scope)`, `CreateTag(name, isPrivate)`, `RenameTag`, `DeleteTag`, `AssignTags(mediaIds, tagIds)`, `RemoveTags`, `ObserveTagSearch(tagIds)`.
- **Private:** `UnlockVeil`, `LockVeil`, `ObserveLockState`, `ObserveRevealSelection`, `SetTagRevealed(tagId, on)`, `ObservePrivateMedia(tagId?)`.

`ObservePagedMedia` and friends combine `LockState` + `RevealSelection` into the effective revealed set and pass it to the repository.

## 5. Data layer

### 5.1 MediaStore index in Room
MediaStore cannot filter by app tags/favorites/private rules, so `:data` mirrors image metadata into Room; files are never copied.
- Sync triggers: app start, `ContentObserver` on `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` (debounced 500 ms), after consent completions.
- **Amended 2026-12-23 (M5):** the sync reads `MediaStore.Files` filtered to `MEDIA_TYPE_IMAGE` and `MEDIA_TYPE_VIDEO` (one query, one generation, one ID scan) and observes the Files collection. Each row's `uri` is built from the Images or Video collection by media type. `media` gains `mediaType` and `durationMs`; new permission `READ_MEDIA_VIDEO`.
- Incremental: query rows with `GENERATION_MODIFIED > lastGeneration` (incl. trashed via `QUERY_ARG_MATCH_TRASHED = MATCH_INCLUDE`); then an ID-only scan removes rows for files deleted outside the app.
- If `MediaStore.getVersion()` changes → full resync. `lastGeneration` and `mediaStoreVersion` stored in DataStore.

### 5.2 Room schema
| Table | Columns | Notes |
|---|---|---|
| `media` | id PK (= MediaStore `_ID`), uri, name, dateTaken, dateAdded, size, width, height, mime, bucketId, bucketName, relativePath, orientation, isTrashed, dateExpires | Owned by sync. Indexes: (isTrashed, dateTaken), bucketId |
| `favorites` | mediaId PK → media (cascade) | Separate so sync never overwrites |
| `tags` | id PK, name UNIQUE NOCASE, isPrivate, isBuiltIn | "Private" seeded on create |
| `media_tags` | (mediaId, tagId) PK; FKs cascade | Index on tagId |
| `trash_log` | mediaId PK → media (cascade), trashedAt | Written on confirmed trash, removed on restore; marks items eligible for auto-empty |

Strict visibility fragment used by every Veil query:
```sql
NOT EXISTS (SELECT 1 FROM media_tags mt JOIN tags t ON t.id = mt.tagId
            WHERE mt.mediaId = m.id AND t.isPrivate = 1 AND t.id NOT IN (:revealedIds))
ORDER BY COALESCE(m.dateTaken, m.dateAdded * 1000) DESC
```
Tag AND search adds:
```sql
m.id IN (SELECT mediaId FROM media_tags WHERE tagId IN (:tagIds)
         GROUP BY mediaId HAVING COUNT(DISTINCT tagId) = :tagCount)
```

### 5.3 Persistence outside Room (DataStore)
`gridColumns`, `themeMode` (System/Light/Dark), `dynamicColor`, `onboardingDone`, `lastGeneration`, `mediaStoreVersion`, `revealSelection` (Set of tag IDs), `leftAt` (epoch ms when the app last left the foreground; cleared when the grace period is cancelled or the bin is auto-emptied).
`LockState` is **never** persisted (in-memory `StateFlow` singleton, starts `Locked`).

### 5.4 Trash operations
- Trash / restore: `MediaStore.createTrashRequest(uris, true|false)`; delete forever / empty: `createDeleteRequest(uris)`.
- Requests are returned to the UI as `ConsentRequest`; the UI always launches them. With `MANAGE_MEDIA` granted the system auto-approves (no dialog); otherwise one system dialog per batch.
- On success: `CompleteConsent` updates `trash_log` and triggers sync.
- Auto-empty (driven by `ProcessLifecycleOwner`, so it covers both Veil and Veil Keys):
  1. **On background (`ON_STOP`):** `OnAppBackgrounded` stores `leftAt = now` and enqueues unique one-time work `AutoEmptyWorker` with a 5-minute initial delay (`ExistingWorkPolicy.REPLACE`).
  2. **On foreground (`ON_START`):** `OnAppForegrounded` checks `AutoEmptyPolicy.shouldEmpty(leftAt, now)`.
     - `false` → cancel the worker, clear `leftAt` (grace period honoured, also after a process death within 5 min).
     - `true` and Veil-trashed items remain → `RequestAutoEmpty` returns a delete request that the UI launches **before showing content** (silent with `MANAGE_MEDIA`; without it, one system dialog — declining keeps the bin), then clear `leftAt`.
  3. **`AutoEmptyWorker`:** runs **only if `MediaStore.canManageMedia()`**; it sends `createDeleteRequest(veilTrashedUris)` via `PendingIntent.send(...)` with `ActivityOptions.setPendingIntentBackgroundActivityStartMode(MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS)`, then clears `leftAt` and `trash_log` for rows that are gone. Without `MANAGE_MEDIA` it returns immediately and step 2 completes the job on the next open. WorkManager may run it later than 5 minutes (Doze); that is acceptable.
- **Spike result (M0, 2026-12-09, API 37 emulator, images owned by another package, Veil in background):**

  | Approach from a background worker | `MANAGE_MEDIA` granted | Not granted |
  |---|---|---|
  | `ContentResolver.update(IS_TRASHED=1)` | ❌ `RecoverableSecurityException` | ❌ |
  | `ContentResolver.delete()` | ❌ `RecoverableSecurityException` | ❌ |
  | `createTrashRequest(…).send(options)` | ✅ trashed silently, no UI | — |
  | `createDeleteRequest(…).send(options)` | ✅ deleted silently, no UI | ⚠️ system dialog "Allow Veil to delete this photo?" pops over the current app |

  Conclusions: (1) every trash/restore/delete goes through the request APIs, never direct resolver writes; (2) `AutoEmptyWorker` is kept but gated on `canManageMedia()` so it can never show a dialog over another app; (3) no notifications are used.

### 5.5 Details
`ExifInterface` on `setRequireOriginal(uri)` stream (requires `ACCESS_MEDIA_LOCATION` for GPS). Missing fields → "Not available". "Open in Maps" fires a `geo:` intent.

### 5.6 Permissions
| Permission | Purpose |
|---|---|
| `READ_MEDIA_IMAGES` (+ handle `READ_MEDIA_VISUAL_USER_SELECTED`) | Read photos; partial access shows "Allow all" banner |
| `MANAGE_MEDIA` | Trash/delete without dialogs; requested in onboarding via Settings |
| `ACCESS_MEDIA_LOCATION` | GPS in details |
| `USE_BIOMETRIC` | Unlock Veil / open Veil Keys |

## 6. Presentation

### 6.1 MVI base
```kotlin
abstract class MviViewModel<S : UiState, I : UiIntent, E : UiEffect>(initial: S) : ViewModel() {
    val state: StateFlow<S>
    val effects: Flow<E>            // Channel(BUFFERED).receiveAsFlow()
    fun onIntent(intent: I)
    protected fun reduce(block: S.() -> S)
    protected fun emit(effect: E)
}
```
- Each screen: `XxxContract` (State / Intent / Effect), `XxxViewModel`, `XxxRoute` (collects state & effects, launches side effects), `XxxScreen(state, onIntent)` (stateless, previewable).
- Paged lists exposed as separate `Flow<PagingData<…>>`, `cachedIn(viewModelScope)`.
- Common effects: `ShowSnackbar(message, action?)`, `LaunchConsent(request)`, `Share(uris)`, `RequestBiometric`, `Navigate(key)`.

### 6.2 Entry points and navigation (Navigation 3)
- **`MainActivity`** (Veil, `FragmentActivity`):
  `Onboarding → Home { Photos | Albums | Search } → Album → Viewer → Details sheet`; top bar: 🔒/🔓, ⋮ → Recycle bin, Tag manager, Settings.
- **`KeysActivity`** (Veil Keys, `FragmentActivity`, own `taskAffinity`, own icon/label):
  `BiometricGate → KeysHome { Show in Veil | Browse private | Manage private tags } → Private viewer → Details sheet`.

### 6.3 Screens
| Screen | Highlights |
|---|---|
| Onboarding | 2 steps with rationale: photos → Media management |
| Photos | All visible photos, sticky date headers (Today / Yesterday / Month Year), pinch 2–6 columns, shimmer placeholders |
| Albums | Collections row (All, Favorites, Recycle bin with badge) + folder grid (cover, name, count) |
| Album | Same grid component, folder filter |
| Selection mode | Long-press + drag; contextual top bar: Share · Tag · Favorite · Delete; count; haptics |
| Viewer | `HorizontalPager`, Telephoto zoom, tap toggles chrome; bottom bar: Favorite · Share · Tags · Details · Delete; shared-element transition |
| Details sheet | File info, EXIF, location + "Open in Maps", tag chips |
| Tag picker sheet | Assign/remove for 1..n photos; create regular tag inline; private tags listed only when unlocked |
| Search | Text field filters chips; multi-select chips (AND); results grid newest first; empty state |
| Tag manager (Veil) | Regular tags: rename, delete, counts |
| Recycle bin | Hint "Emptied when you leave Veil", select → Restore / Delete forever, Restore all, Empty bin |
| Settings | Theme System/Light/Dark, dynamic color, Media management status + Grant, About |
| Keys: Show in Veil | Switch per private tag (persists reveal selection) |
| Keys: Browse private | Chips: All private + each private tag (inclusive), grid with 🔒 badges |
| Keys: Manage private tags | Create / rename / delete private tags |

### 6.4 Visual design
- Material 3; hand-tuned **light and dark** palettes (brand indigo/violet), optional dynamic color; edge-to-edge.
- Photo grid: 2 dp gutters, square crops, no rounded corners. Album cards: 16 dp radius, bottom gradient scrim for labels.
- Selection: item scales to 0.85 with animated check circle.
- `LargeTopAppBar` collapsing on scroll; lock icon animates 🔒 ↔ 🔓 and shows revealed-tag count.
- Empty states: icon + one-line message + action where relevant.
- Typography: Material 3 type scale; consistent 4 dp spacing grid.

### 6.5 Branding
- **Veil icon:** adaptive icon; background diagonal gradient `#2B2D7C → #7B4DDB`; foreground white rounded photo frame with two mountain peaks and an amber `#FFC86B` sun, a translucent veil curve draped over one top corner; monochrome layer for themed icons.
- **Veil Keys icon:** same background, white keyhole mark inside the rounded frame; monochrome layer.
- Splash: `core-splashscreen` using the Veil foreground mark.
- `app_name = "Veil"`, Keys label `"Veil Keys"`, `rootProject.name = "Veil"`.

### 6.6 Share
`ACTION_SEND` (1) / `ACTION_SEND_MULTIPLE` (n), type `image/*`, content URIs in `EXTRA_STREAM` + `ClipData`, `FLAG_GRANT_READ_URI_PERMISSION`, wrapped with `Intent.createChooser`.

## 7. Error handling
| Situation | Behavior |
|---|---|
| Photos permission denied | Full-screen state + "Grant access"; permanently denied → open app settings |
| Partial access | Persistent banner "Veil can only see some photos · Allow all" |
| Consent cancelled | Snackbar "Cancelled"; no state change |
| File removed externally while viewed | Pager drops it after sync; no crash |
| Image decode error | Neutral placeholder with broken-image icon |
| EXIF unreadable | Fields show "Not available" |
| No secure lock screen | Private features disabled with explanation; private photos stay hidden |
| Biometric lockout / error | System message; stays locked |
| Duplicate / invalid tag name | Inline error in sheet |
| Built-in "Private" tag | Rename / delete disabled |
| Sync / worker failure | Keep last good index; worker `Result.retry()` with backoff |

## 8. Testing
- **`:domain`** (JUnit, coroutines-test, Turbine): all policies (incl. ana + house case, inclusive browse, 5-minute grace boundary, tag validation) and use cases with fake repositories.
- **`:data`** (Robolectric + Room in-memory): visibility SQL, AND search + newest-first order, album counts/covers exclude hidden photos, trash_log lifecycle, reveal-selection persistence, sync diff against a fake MediaStore source.
- **`:app`**: ViewModel intent → state/effect tests; Compose UI tests for multi-select, lock/unlock visibility, Keys selection switches, bin restore; light/dark previews for every screen.
- **Manual (emulator / device):** trash/restore/empty with and without `MANAGE_MEDIA`, worker spike, biometric flows, screenshots work in Veil and Veil Keys (no screenshot blocking), share to another app.

## 9. Milestones
| # | Milestone | Delivers |
|---|---|---|
| M0 | Foundation | Modules `:domain`/`:data`, dependencies, Hilt app, MVI base, theme (light/dark/dynamic), Veil + Veil Keys names/icons/splash, `MANAGE_MEDIA` worker spike |
| M1 | Core gallery | Onboarding/permissions, MediaStore sync, Photos timeline, Albums, folders, Viewer + zoom, Details, Favorites, pinch columns |
| M2 | Select, share & bin | Multi-select + drag, share, trash + undo, Recycle bin (restore, empty), auto-empty after leaving (grace timer, worker, on-open fallback) |
| M3 | Tags & search | Tag picker sheet, Tag manager, Search (AND, newest first) |
| M4 | Private & Veil Keys | Private tags, lock/unlock + strict filter, auto-lock (no screenshot blocking; Keys' `FLAG_SECURE` removed), KeysActivity (selection, browse private, manage private tags) |
| Later | Phase 2 | Encrypted vault, videos, ML Kit tags, duplicate finder |

Each milestone ends with a building app, passing tests, and a manual check on an emulator.
