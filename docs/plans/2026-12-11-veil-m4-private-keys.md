# Veil M4 — Private Tags & Veil Keys Implementation Plan

> **For agentic workers:** Use `mobiai-mobile-executing-plans-with-subagents` (recommended) or `mobiai-mobile-executing-plans` to implement this plan task-by-task. Steps use checkbox syntax for tracking. **Never run `git commit`/`git push`** — at each checkpoint, stop and tell the user the changes are ready for them to commit. New files are staged with `git add <exact paths>` (never `git add -A`); modified tracked files are not staged. After every task run `./gradlew ktlintFormat` then `./gradlew ktlintCheck` and fix leftovers by hand (never suppress rules or edit `.editorconfig`; code lines stay within 100 characters).
>
> **Tooling in this environment:** run Gradle through the `mcp__ide-tools__studio_gradle_build` tool (`commandLine` = the tasks below, without `./gradlew`); `./gradlew` from the IDE shell times out. Run plain shell commands (git, rm, adb) with `pty: false`. If KSP fails with "Number of loaded files in snapshots differs", delete `<module>/build/kspCaches` and `<module>/build/generated/ksp` and rerun; if that doesn't help, run `:<module>:clean` or one build with `-Pksp.incremental=false`. IDE edit tools can time out and land late: after every edit, check the file with `git diff` (or read it back) before moving on, and never edit one file with parallel tool calls.

**Goal:** Private tags end to end. Veil always opens locked and hides every photo with an unrevealed private tag everywhere (strict rule); 🔒 → BiometricPrompt → 🔓 reveals the reveal selection; Veil relocks on leaving (screenshots are never blocked). Veil Keys (the second launcher entry) asks for BiometricPrompt on every foreground and offers Show in Veil, Browse private (inclusive) and Manage private tags. Before any of that, private tags are made rebuild-safe: they follow a picture whose MediaStore ID changes, and a sync under partial access can no longer vouch for rows it never saw.

**Architecture:**
- `:domain` gets `LockState`, `VisibilityPolicy` (strict), `PrivateBrowserPolicy` (inclusive), `LockRepository`, `RevealSelectionRepository`, `MediaFilter.Private`, `MediaItem.hasPrivateTags` and the private use cases. `ObserveRevealedTags` turns lock + selection into the effective revealed set; every gallery use case passes that set to its repository (spec §4.4).
- `:data` threads one strict SQL fragment (`NOT_HIDDEN`, in `db/Visibility.kt`) and a `:revealedIds` parameter through every query that shows, counts, covers or searches pictures, adds the inclusive private queries, an in-memory lock, the DataStore reveal selection, and the rebuild safety (Room v5 `carried_tags`, `VolumeCursor.verified`).
- `:app` adds `androidx.biometric`, a shared unlock prompt, app-level snackbars, the Home lock button, auto-lock in `MainActivity` (no screenshot blocking anywhere; Veil Keys' existing `FLAG_SECURE` is removed), private-aware grid/viewer/picker/search/details, and the Veil Keys app: a gate, its own Navigation 3 back stack, and three tabs that reuse the grid, viewer, details and tag picker.

**Tech Stack:** Kotlin 2.5.0, AGP 9.5.3, KSP 2.3.15, Hilt 2.61, Room 2.8.5, Paging 3.5.3, DataStore 1.3.0, Compose BOM 2026.12.00 / Material 3 1.5.0, Navigation 3 1.2.2, Robolectric 4.18.1. **New: `androidx.biometric:biometric` 1.4.0** (latest stable, looked up 2026-12-11).

**Platform:** Android (minSdk 35, target 37, compileSdk 37.1)

**Spec:** `docs/designs/2026-12-09-veil-gallery-design.md` (M4 row of §9; §3.3, §3.4, §3.5, §3.6, §4.2–4.4, §5.2, §5.3, §6.2–6.4, §7, §8). Deferred items: `veil-deferred-review-items` memory (two privacy items decided below as Decisions 12 and 13).

---

## Decisions that need your OK before execution

> **Changed after review (2026-12-11):** Decision 6 no longer blocks screenshots. Veil sets no `FLAG_SECURE` while unlocked, and Task 10 removes the one `KeysActivity` already had; the device checklist now checks that screenshots work in both apps.

1. **New dependency `androidx.biometric` 1.4.0 + `USE_BIOMETRIC`.** One prompt helper for Veil and Veil Keys: `BiometricPrompt` with `BIOMETRIC_STRONG or DEVICE_CREDENTIAL` (fingerprint first, PIN / pattern / password fallback, spec §3.6), built per request on the visible `FragmentActivity`.
   - Cancel (user, system, back) is silent. Every other error, lockout included, shows the system's own message in a snackbar, and nothing unlocks (spec §7).
2. **The strict rule lives in SQL, in one place.** `db/Visibility.kt` gets `NOT_HIDDEN` (spec §5.2): no private tag outside `:revealedIds`.
   - `VISIBLE` = shown (not trashed, available) **and** `NOT_HIDDEN`, so the timeline, folders, Favorites, album counts and covers, tag counts, tag search, `positionOf` and share URIs all follow it. The bin list, its count and Empty bin / Restore all use `IN_BIN` = in the bin **and** `NOT_HIDDEN`.
   - Not filtered on purpose: per-item bin lookups (`inBin`, for a selection the user made) and auto-empty (`trashedByVeil`: Veil trashed those pictures itself, so they go even while hidden).
   - Domain repositories take `revealed: Set<Long>` with a default of `emptySet()` (the safe default: nothing revealed). DAO parity tests check the SQL against `VisibilityPolicy` for every reveal set, including the spec's ana + house case.
3. **`LockState` is an in-memory singleton** (`InMemoryLockRepository`, starts `LOCKED` in every process, never persisted, spec §5.3).
   - `ObserveRevealedTags` = the reveal selection ∩ existing private tags while `UNLOCKED`, else ∅. While locked it never reads DataStore.
   - Gallery use cases `flatMapLatest` on it, so a lock change hands the screens a new `PagingData` (no manual refresh).
4. **The reveal selection is a DataStore string set `reveal_selection`** in the existing `veil_settings` file. That file is backed up, but the database isn't, so restored IDs only count when a private tag with that ID exists (the intersection in Decision 3). `DeleteTag` also removes the tag from the selection (spec §3.5).
5. **Auto-lock = `MainActivity.onStop` unless `isChangingConfigurations`.**
   - Veil's MediaStore consent dialogs are translucent, so they only pause Veil. The M2 device check confirmed they don't trigger `ON_STOP`. There is no skip-list: if some dialog ever did stop Veil, Veil would lock, which is the safe failure (the user unlocks again).
   - The Sharesheet is also translucent, so leaving through it would only pause Veil. Sharing and "Open in Maps" therefore **lock explicitly when launched** (spec §3.4), through a `LocalOnLeavingApp` hook that Veil provides and Keys leaves as a no-op.
6. **No screenshot blocking (user decision 2026-12-11): no `FLAG_SECURE` in Veil or Veil Keys; `KeysActivity`'s existing `FLAG_SECURE` is removed (Task 10).** Screenshots and the Recents preview work in both apps. Privacy relies on the lock (auto-lock on leaving, Decision 5) and the stale-page guards (Decision 7).
7. **Defence in depth for stale pages.** After a lock, the screens get new pages a moment later. Meanwhile:
   - A `LocalHidePrivate` composition local (true while Veil is locked; always false in Keys) makes grid cells and viewer pages of an item with `hasPrivateTags` draw nothing, and the viewer shows no file name for it.
   - Details shows "Details are not available" for a hidden picture.
   - The lock state is collected with plain `collectAsState()`, so the lock taken in `onStop` reaches the composition before the first frame after coming back.
8. **Lock button in Home's top bar** (all three tabs, before ⋮): 🔒 ↔ 🔓 animated, with a badge counting the revealed tags (spec §6.4).
   - Tap while locked opens BiometricPrompt. Tap while unlocked locks at once.
   - Unlocking with an empty selection says "Turn on private tags in Veil Keys…".
   - Album, Viewer and Search-results bars have no lock button (spec §6.2 puts it in Veil's top bar).
9. **No secure lock screen** (`BiometricManager.canAuthenticate` ≠ success):
   - Veil: the lock button shows "Set a screen lock to use Private tags" and never unlocks.
   - Keys: the gate shows the explanation with "Open security settings" instead of Unlock.
   - Private photos stay hidden either way (spec §3.4, §7).
10. **App-level snackbars.** An `AppMessages` singleton plus one `SnackbarHost` overlay in `VeilNavigation`, 80 dp above the bottom, for messages that outlive the screen that caused them:
    - lock errors;
    - no screen lock;
    - nothing revealed;
    - "Hidden by “Ana”…".
11. **Private tags in Veil's UI** (spec §3.3, §3.4):
    - The tag picker lists all tags (private ones with a lock icon) while unlocked, and regular tags only while locked.
    - Giving a private tag that isn't in the reveal selection hides the photos. The sheet closes and a snackbar names the tag.
    - Private tags are created only in Veil Keys; the picker's inline create stays regular.
    - Search chips = regular tags + revealed private tags. A chip that stops being revealed leaves the selection.
    - Details chips = regular + revealed private tags.
    - A 🔒 badge marks revealed private photos in every grid.
12. **Privacy item (a): a photo whose MediaStore ID changes in a rebuild must not lose its private tag. Recommended: carry tags over by fingerprint (Room v5).** The options considered:
    - **A. Carry over by fingerprint (recommended).** In a verifying context (spec'd in M3: a volume whose cursor doesn't vouch for the version), every row the sync drops first copies its tags into `carried_tags (volumeName, fingerprint, tagId)`. Every row written with an unknown or reused ID then inherits, in the same transaction:
      - the carried tags with its fingerprint;
      - the tags of another indexed row on the same volume with that fingerprint (the old row of a moved ID is still indexed while the scan runs, so the photo is never visible without its tags, even mid-scan).

      Zero-byte rows never match. Carried entries are forgotten once the volume completes a verifying sync under full access (anything still unmatched is gone).
    - **B. "Rebuild lock-down":** after a version change, hide every photo that had a private tag until the user re-confirms. This still needs fingerprints to know which new IDs "were private". It hides nothing reliably if the rebuild also changed sizes, and leaves the user with an unexplained empty gallery. More UX, not less complexity.
    - **C. Accept with a warning:** a private photo becomes visible after a rebuild. That breaks the product's core promise. Rejected.

    **Companion rule (part of A): private tags never leave a reused ID.** A verifying sync can't tell an edit by another app (same picture, new size) from another file reusing the ID. For favorites and regular tags M3 drops the data. For private tags the safe mistake is to keep them, so an unrelated photo may end up hidden: it is visible in Veil Keys → Browse private and can be untagged there.

    Favorites are **not** carried (as in M3). Carrying them needs a second table and isn't a privacy issue.
13. **Privacy item (b): add `VolumeCursor.verified` (recommended).**
    - A verifying sync under partial access can't see rows outside the selection, so it writes `verified = false`. `vouchesFor` requires `verified`, so the next sync (e.g. after "Allow all") verifies again and carries tags (Decision 12).
    - The trash-log guard keeps its version-only rule: Veil only trashes rows it can see, and those were re-read by `refresh`.
    - Persistence: a new key `sync_cursors_v2` holding `volume|version|generation|0/1`. The M3 key is still read once: its cursors count as verified only if the stored access was FULL. Then it is removed on the next write.
14. **Veil Keys** (spec §3.5, §6.2):
    - `KeysActivity` holds a `KeysGateViewModel`. On every start it prompts automatically; Cancel leaves an Unlock button. `onStop` (not a rotation) relocks.
    - While locked, the Keys content is **removed from composition**, so a relock also resets Keys to its first tab.
    - Unlocked content is a Navigation 3 back stack of its own (`KeysNavigation`): `KeysHome { Show in Veil · Browse private · Private tags }` → the shared `ViewerRoute` → `DetailsRoute` / `TagPickerRoute` sheets, in `PrivacyMode.KEYS` (all tags, nothing hidden).
    - Keys never unlocks Veil, and Veil never unlocks Keys.
15. **Show in Veil:** one switch per private tag, built-in "Private" included, with a one-line explanation of the strict rule. **Browse private:** single-select chips "All private" + each private tag (inclusive, spec §3.5), the shared photo grid without date headers, 🔒 badges, a tap opens the shared viewer. All viewer actions work; Share leaves Keys, so Keys relocks.
16. **Private tags (manage):**
    - A "New private tag" row opens a name dialog. Rename uses the same dialog, shared with Veil's Tag manager (`TagNameDialog`).
    - Delete confirms with "It's on N photos. Photos with only this private tag will become visible in Veil."
    - The built-in "Private" has no rename or delete.
    - Counts are inclusive: every shown photo with the tag.
17. **Tests** (spec §8):
    - Domain: both policies (ana + house, inclusive browse), the lock and selection use cases, the gallery use cases' revealed set.
    - Data (Robolectric):
      - strict-rule parity for timeline, positions, albums (counts and covers), bin, tag counts, search and share URIs;
      - inclusive browse parity;
      - `hasPrivateTags`;
      - the reveal-selection DataStore;
      - carry-over in `MediaDao.store` and `MediaSyncer` (rebuild, reuse, partial access, refresh);
      - cursor persistence (v2 and legacy);
      - migration 4 → 5.
    - App: ViewModel tests for Home's lock, the picker (private tags, hide-and-close), Search chips, Details, the grid after an unlock, the Keys gate, Show in Veil, Browse private and Private tags.
    - As in M2/M3, Compose UI tests are replaced by a **short** device checklist (Task 11).
18. **Out of M4:**
    - a lock button in Album/Viewer bars;
    - multi-select in Browse private;
    - creating private tags from Veil's picker;
    - carrying favorites over a rebuild;
    - excluding `reveal_selection` from backup;
    - an "unlock timeout" while Veil stays in the foreground (spec: lock on leaving only).

---

## File map

| Path | Action | Responsibility |
|---|---|---|
| `domain/.../model/Privacy.kt` | Create | `LockState` |
| `domain/.../model/Media.kt` | Modify | `MediaItem.hasPrivateTags`, `MediaFilter.Private` |
| `domain/.../policy/VisibilityPolicy.kt` | Create | `VisibilityPolicy` (strict), `PrivateBrowserPolicy` (inclusive) |
| `domain/.../repository/{LockRepository,RevealSelectionRepository}.kt` | Create | Contracts |
| `domain/.../repository/{MediaRepository,TrashRepository,TagRepository}.kt` | Modify | `revealed` parameters, `privateTagsWithCounts` |
| `domain/.../usecase/privacy/PrivacyUseCases.kt` | Create | Lock, selection, revealed set, picker/search/details tags, hidden check, private media and counts |
| `domain/.../usecase/{media,trash,tag}/*UseCases.kt` | Modify | Pass the revealed set; `DeleteTag` clears the selection |
| `domain/src/testFixtures/.../{FakeLockRepository,FakeRevealSelectionRepository,PrivacyTesting}.kt` | Create | Fakes + `revealedTags()` helper |
| `domain/src/testFixtures/.../{FakeMediaRepository,FakeTrashRepository,FakeTagRepository}.kt` | Modify | New signatures; the fake media repository applies both policies |
| `data/.../db/Visibility.kt` | Modify | `SHOWN`, `NOT_HIDDEN`, `VISIBLE`, `HAS_PRIVATE_TAGS`, `PRIVATE_MATCH` |
| `data/.../db/{Entities,MediaDao,TrashDao,TagDao,VeilDatabase}.kt` | Modify | `:revealedIds` everywhere, private queries, `carried_tags`, Room v5 |
| `data/schemas/.../5.json` | Generated | Room schema (stage it) |
| `data/.../privacy/{InMemoryLockRepository,DataStoreRevealSelectionRepository}.kt` | Create | Lock and selection |
| `data/.../media/{RoomMediaRepository,MediaMappers}.kt`, `trash/RoomTrashRepository.kt`, `tag/RoomTagRepository.kt` | Modify | Revealed sets, private filter |
| `data/.../sync/{SyncPlanner,SyncStateStore,MediaSyncer}.kt` | Modify | `verified`, v2 cursors, carry-over |
| `data/.../di/DataModule.kt` | Modify | Bindings |
| `data/src/test/...` | Create/Modify | Parity, repository, syncer, store, migration tests |
| `gradle/libs.versions.toml`, `app/build.gradle.kts`, `AndroidManifest.xml` | Modify | Biometric dependency and permission |
| `app/src/main/res/values/strings.xml` | Modify | M4 strings |
| `app/.../core/privacy/{DeviceSecurity,UnlockPrompt,PrivacyLocals,PrivacyMode}.kt` | Create | Biometrics, composition locals, mode |
| `app/.../core/ui/AppMessages.kt` | Create | App-level snackbar messages + host |
| `app/.../di/PrivacyModule.kt` | Create | `DeviceSecurity` binding |
| `app/.../designsystem/component/{LockButton,VeilPlaceholder}.kt` | Create/Modify | Lock button; placeholder actions slot |
| `app/.../{MainActivity,AppShellViewModel}.kt`, `core/share/ShareImages.kt`, `core/system/SystemIntents.kt` | Modify | Auto-lock, leave-lock, security settings |
| `app/.../feature/home/*`, `feature/grid/PhotoGrid.kt`, `feature/viewer/ViewerScreen.kt` | Modify | Lock button, badge, stale-page guard |
| `app/.../feature/tags/{TagPicker*,TagNameDialog,TagManagerScreen}.kt` | Modify/Create | Private tags in the picker, shared name dialog |
| `app/.../feature/search/*`, `feature/details/*` | Modify | Revealed private chips; visible tags and hidden state |
| `app/.../keys/{KeysActivity,KeysHome}.kt`, `keys/gate/*`, `keys/reveal/*`, `keys/browse/*`, `keys/manage/*` | Create/Modify | Veil Keys (`KeysActivity` also loses its `FLAG_SECURE`) |
| `app/.../navigation/{VeilKeys,VeilNavigation,KeysNavigation}.kt` | Modify/Create | `AlbumRef.Private`, modes, message host, Keys back stack |
| `app/src/test/...` | Create/Modify | ViewModel tests, fakes |

Phases end with a build and a **user checkpoint**:
- **A** — domain + data, privacy decisions included (Tasks 1–4).
- **B** — Veil lock / unlock and the strict filter in the UI (Tasks 5–7).
- **C** — Veil Keys (Tasks 8–10).
- **D** — verification (Task 11).

---

## Phase A — Domain and data

### Task 1: Domain — lock, policies and private use cases

Pure Kotlin. Nothing here is bound in Hilt yet; the bindings come in Task 2.

**Files:**
- Create: `domain/src/main/kotlin/com/syes/mgalery/domain/model/Privacy.kt`, `domain/.../policy/VisibilityPolicy.kt`, `domain/.../repository/LockRepository.kt`, `domain/.../repository/RevealSelectionRepository.kt`, `domain/.../usecase/privacy/PrivacyUseCases.kt`
- Modify: `domain/.../model/Media.kt`
- Create (fixtures): `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeLockRepository.kt`, `.../FakeRevealSelectionRepository.kt`, `.../PrivacyTesting.kt`
- Test: `domain/src/test/kotlin/com/syes/mgalery/domain/policy/VisibilityPolicyTest.kt`, `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/privacy/PrivacyUseCasesTest.kt`

- [ ] **Step 1: Write the failing policy test** — `domain/src/test/kotlin/com/syes/mgalery/domain/policy/VisibilityPolicyTest.kt`:

```kotlin
package com.syes.mgalery.domain.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisibilityPolicyTest {

    private val ana = 10L
    private val house = 11L

    @Test
    fun `a picture without private tags is always visible`() {
        assertTrue(VisibilityPolicy.isVisible(emptySet(), emptySet()))
        assertTrue(VisibilityPolicy.isVisible(emptySet(), setOf(ana)))
    }

    @Test
    fun `nothing private shows while nothing is revealed`() {
        assertFalse(VisibilityPolicy.isVisible(setOf(ana), emptySet()))
    }

    @Test
    fun `spec example - selection ana shows ana but not ana plus house`() {
        val revealed = setOf(ana)
        assertTrue(VisibilityPolicy.isVisible(setOf(ana), revealed))
        assertFalse(VisibilityPolicy.isVisible(setOf(ana, house), revealed))
    }

    @Test
    fun `every private tag revealed shows the picture`() {
        assertTrue(VisibilityPolicy.isVisible(setOf(ana, house), setOf(ana, house, 12L)))
    }

    @Test
    fun `browsing all private matches any private tag`() {
        assertTrue(PrivateBrowserPolicy.matches(setOf(ana), filterTagId = null))
        assertFalse(PrivateBrowserPolicy.matches(emptySet(), filterTagId = null))
    }

    @Test
    fun `browsing one tag is inclusive of other private tags`() {
        assertTrue(PrivateBrowserPolicy.matches(setOf(ana, house), filterTagId = house))
        assertFalse(PrivateBrowserPolicy.matches(setOf(ana), filterTagId = house))
    }
}
```

- [ ] **Step 2: Run it to see it fail** — Gradle tool: `:domain:test --tests com.syes.mgalery.domain.policy.VisibilityPolicyTest`. Expected: compilation FAILS (`VisibilityPolicy` unresolved).

- [ ] **Step 3: Policies** — create `domain/src/main/kotlin/com/syes/mgalery/domain/policy/VisibilityPolicy.kt`:

```kotlin
package com.syes.mgalery.domain.policy

/**
 * Veil's strict rule (spec §3.4): a picture is visible only when every private tag on it is in the
 * effective revealed set. Pictures without private tags are always visible. The SQL in `:data`
 * (`NOT_HIDDEN`) implements the same rule; DAO tests check the two agree.
 */
object VisibilityPolicy {
    fun isVisible(privateTagIds: Set<Long>, revealedIds: Set<Long>): Boolean =
        revealedIds.containsAll(privateTagIds)
}

/**
 * Veil Keys' inclusive browse (spec §3.5): "All private" ([filterTagId] null) matches any picture
 * with a private tag; one tag matches every picture carrying it, whatever its other private tags.
 */
object PrivateBrowserPolicy {
    fun matches(privateTagIds: Set<Long>, filterTagId: Long?): Boolean =
        if (filterTagId == null) privateTagIds.isNotEmpty() else filterTagId in privateTagIds
}
```

- [ ] **Step 4: Run the policy test** — `:domain:test --tests com.syes.mgalery.domain.policy.VisibilityPolicyTest`. Expected: PASS (6 tests).

- [ ] **Step 5: Model and contracts**

Create `domain/src/main/kotlin/com/syes/mgalery/domain/model/Privacy.kt`:

```kotlin
package com.syes.mgalery.domain.model

/** Whether Veil reveals its reveal selection (spec §3.4). In memory only: every launch is LOCKED. */
enum class LockState { LOCKED, UNLOCKED }
```

In `domain/src/main/kotlin/com/syes/mgalery/domain/model/Media.kt` add the last field of `MediaItem` (after `isFavorite`):

```kotlin
    val isFavorite: Boolean,
    /** Carries at least one private tag (the 🔒 badge; spec §3.4). */
    val hasPrivateTags: Boolean = false,
)
```

Create `domain/src/main/kotlin/com/syes/mgalery/domain/repository/LockRepository.kt`:

```kotlin
package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.LockState
import kotlinx.coroutines.flow.StateFlow

/** Veil's lock (spec §5.3): never persisted, LOCKED at the start of every process. */
interface LockRepository {
    val state: StateFlow<LockState>

    fun set(state: LockState)
}
```

Create `domain/src/main/kotlin/com/syes/mgalery/domain/repository/RevealSelectionRepository.kt`:

```kotlin
package com.syes.mgalery.domain.repository

import kotlinx.coroutines.flow.Flow

/** The private tag IDs Veil may reveal once unlocked (spec §3.4, §5.3); edited only in Veil Keys. */
interface RevealSelectionRepository {
    /** Empty until the user turns a tag on. May hold IDs of tags that no longer exist. */
    val selection: Flow<Set<Long>>

    suspend fun setRevealed(tagId: Long, revealed: Boolean)
}
```

- [ ] **Step 6: Fixtures**

Create `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeLockRepository.kt`:

```kotlin
package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.repository.LockRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class FakeLockRepository(initial: LockState = LockState.LOCKED) : LockRepository {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<LockState> = _state.asStateFlow()

    override fun set(state: LockState) {
        _state.value = state
    }
}
```

Create `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeRevealSelectionRepository.kt`:

```kotlin
package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.repository.RevealSelectionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class FakeRevealSelectionRepository : RevealSelectionRepository {
    val state = MutableStateFlow<Set<Long>>(emptySet())
    override val selection: Flow<Set<Long>> = state

    override suspend fun setRevealed(tagId: Long, revealed: Boolean) =
        state.update { if (revealed) it + tagId else it - tagId }
}
```

Create `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/PrivacyTesting.kt`:

```kotlin
package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.repository.LockRepository
import com.syes.mgalery.domain.repository.RevealSelectionRepository
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealSelection
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags

/** The effective revealed set over fakes; locked and empty by default. */
fun revealedTags(
    lock: LockRepository = FakeLockRepository(),
    selection: RevealSelectionRepository = FakeRevealSelectionRepository(),
    tags: TagRepository = FakeTagRepository(),
) = ObserveRevealedTags(lock, ObserveRevealSelection(selection, tags))
```

- [ ] **Step 7: Write the failing use-case test** — `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/privacy/PrivacyUseCasesTest.kt`:

```kotlin
package com.syes.mgalery.domain.usecase.privacy

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.revealedTags
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyUseCasesTest {

    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val tags = FakeTagRepository()
    private val revealed = revealedTags(lock, selection, tags)

    @Test
    fun `nothing is revealed while locked`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)

        assertEquals(emptySet<Long>(), revealed.current())
    }

    @Test
    fun `unlocking reveals the selection and locking hides it again`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        SetTagRevealed(selection)(ana.id, revealed = true)

        UnlockVeil(lock)()
        assertEquals(LockState.UNLOCKED, ObserveLockState(lock)().value)
        assertEquals(setOf(ana.id), revealed.current())

        LockVeil(lock)()
        assertEquals(emptySet<Long>(), revealed.current())
    }

    @Test
    fun `the selection keeps only private tags that exist`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val beach = tags.add("Beach")
        selection.state.value = setOf(ana.id, beach.id, 99L)

        assertEquals(setOf(ana.id), ObserveRevealSelection(selection, tags)().first())
    }

    @Test
    fun `turning a tag off removes it from the selection`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        SetTagRevealed(selection)(ana.id, revealed = true)
        SetTagRevealed(selection)(ana.id, revealed = false)

        assertEquals(emptySet<Long>(), selection.state.value)
    }

    @Test
    fun `the picker lists private tags only while unlocked`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        val picker = ObservePickerTags(lock, tags)

        assertEquals(listOf(beach), picker().first())

        lock.set(LockState.UNLOCKED)
        assertEquals(
            listOf(ana, beach, FakeTagRepository.PRIVATE_TAG),
            picker().first(),
        )
    }

    @Test
    fun `search offers regular tags and revealed private tags`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        tags.add("House", isPrivate = true)
        selection.state.value = setOf(ana.id)
        val search = ObserveSearchTags(tags, revealed)

        assertEquals(listOf(beach), search().first())

        lock.set(LockState.UNLOCKED)
        assertEquals(listOf(ana, beach), search().first())
    }

    @Test
    fun `a picture's tags and hidden state follow the strict rule`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        val house = tags.add("House", isPrivate = true)
        tags.assign(listOf(1), listOf(beach.id, ana.id))
        tags.assign(listOf(2), listOf(ana.id, house.id))
        selection.state.value = setOf(ana.id)
        val visibleTags = ObserveVisibleMediaTags(tags, revealed)
        val hidden = ObserveMediaHidden(tags, revealed)

        assertEquals(listOf(beach), visibleTags(1).first())
        assertTrue(hidden(1).first())

        lock.set(LockState.UNLOCKED)
        assertEquals(listOf(ana, beach), visibleTags(1).first())
        assertFalse(hidden(1).first())
        // Spec §3.4: selection {ana}, photo {ana, house} stays hidden.
        assertTrue(hidden(2).first())
        assertFalse(hidden(3).first())
    }
}
```

- [ ] **Step 8: Run it to see it fail** — `:domain:test --tests com.syes.mgalery.domain.usecase.privacy.PrivacyUseCasesTest`. Expected: compilation FAILS (use cases unresolved).

- [ ] **Step 9: Use cases** — create `domain/src/main/kotlin/com/syes/mgalery/domain/usecase/privacy/PrivacyUseCases.kt`:

```kotlin
package com.syes.mgalery.domain.usecase.privacy

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.policy.VisibilityPolicy
import com.syes.mgalery.domain.repository.LockRepository
import com.syes.mgalery.domain.repository.RevealSelectionRepository
import com.syes.mgalery.domain.repository.TagRepository
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

class ObserveLockState @Inject constructor(private val lock: LockRepository) {
    operator fun invoke(): StateFlow<LockState> = lock.state
}

class UnlockVeil @Inject constructor(private val lock: LockRepository) {
    /** Only after a successful BiometricPrompt (spec §3.4). */
    operator fun invoke() = lock.set(LockState.UNLOCKED)
}

class LockVeil @Inject constructor(private val lock: LockRepository) {
    operator fun invoke() = lock.set(LockState.LOCKED)
}

class ObserveRevealSelection @Inject constructor(
    private val selection: RevealSelectionRepository,
    private val tags: TagRepository,
) {
    /**
     * The reveal selection, limited to private tags that exist: the selection is backed up but the
     * database isn't, and a deleted tag's ID must never reveal anything.
     */
    operator fun invoke(): Flow<Set<Long>> =
        combine(selection.selection, tags.tags(TagScope.PRIVATE)) { ids, private ->
            val existing = private.mapTo(HashSet()) { it.id }
            ids.filterTo(HashSet()) { it in existing }
        }.distinctUntilChanged()
}

class SetTagRevealed @Inject constructor(private val selection: RevealSelectionRepository) {
    suspend operator fun invoke(tagId: Long, revealed: Boolean) =
        selection.setRevealed(tagId, revealed)
}

/** Spec §3.4: the effective revealed set is the reveal selection while unlocked, else empty. */
class ObserveRevealedTags @Inject constructor(
    private val lock: LockRepository,
    private val observeRevealSelection: ObserveRevealSelection,
) {
    // Locked never reads the selection: nothing can be revealed, whatever DataStore holds.
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<Set<Long>> = lock.state
        .flatMapLatest { state ->
            if (state == LockState.UNLOCKED) observeRevealSelection() else flowOf(emptySet())
        }
        .distinctUntilChanged()

    suspend fun current(): Set<Long> = invoke().first()
}

class ObservePickerTags @Inject constructor(
    private val lock: LockRepository,
    private val tags: TagRepository,
) {
    /** Regular tags; private ones too while Veil is unlocked, so they can be given (spec §3.4). */
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<List<Tag>> = lock.state.flatMapLatest { state ->
        tags.tags(if (state == LockState.UNLOCKED) TagScope.ALL else TagScope.REGULAR)
    }
}

class ObserveSearchTags @Inject constructor(
    private val tags: TagRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Search chips (spec §3.3): regular tags, plus private ones only while revealed. */
    operator fun invoke(): Flow<List<Tag>> =
        combine(tags.tags(TagScope.ALL), revealedTags()) { all, revealed ->
            all.filter { !it.isPrivate || it.id in revealed }
        }
}

class ObserveVisibleMediaTags @Inject constructor(
    private val tags: TagRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** A picture's tags as Veil may show them: regular ones and revealed private ones. */
    operator fun invoke(mediaId: Long): Flow<List<Tag>> =
        combine(tags.tagsOf(mediaId, TagScope.ALL), revealedTags()) { list, revealed ->
            list.filter { !it.isPrivate || it.id in revealed }
        }
}

class ObserveMediaHidden @Inject constructor(
    private val tags: TagRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Whether Veil must hide the picture now ([VisibilityPolicy]). */
    operator fun invoke(mediaId: Long): Flow<Boolean> =
        combine(tags.tagsOf(mediaId, TagScope.PRIVATE), revealedTags()) { private, revealed ->
            !VisibilityPolicy.isVisible(private.mapTo(HashSet()) { it.id }, revealed)
        }.distinctUntilChanged()
}
```

- [ ] **Step 10: Run the domain tests** — `:domain:test`. Expected: all PASS (the existing 42 plus 6 + 7 new).

- [ ] **Step 11: ktlint and staging**
  - Gradle tool: `ktlintFormat`, then `ktlintCheck`. Fix leftovers by hand.
  - Shell (`pty: false`):
    ```
    git add domain/src/main/kotlin/com/syes/mgalery/domain/model/Privacy.kt domain/src/main/kotlin/com/syes/mgalery/domain/policy/VisibilityPolicy.kt domain/src/main/kotlin/com/syes/mgalery/domain/repository/LockRepository.kt domain/src/main/kotlin/com/syes/mgalery/domain/repository/RevealSelectionRepository.kt domain/src/main/kotlin/com/syes/mgalery/domain/usecase/privacy/PrivacyUseCases.kt domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeLockRepository.kt domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeRevealSelectionRepository.kt domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/PrivacyTesting.kt domain/src/test/kotlin/com/syes/mgalery/domain/policy/VisibilityPolicyTest.kt domain/src/test/kotlin/com/syes/mgalery/domain/usecase/privacy/PrivacyUseCasesTest.kt
    ```

### Task 2: Data — in-memory lock, DataStore reveal selection, bindings; `DeleteTag` clears the selection

**Files:**
- Create: `data/src/main/kotlin/com/syes/mgalery/data/privacy/InMemoryLockRepository.kt`, `data/.../privacy/DataStoreRevealSelectionRepository.kt`
- Modify: `data/.../di/DataModule.kt`, `domain/.../usecase/tag/TagUseCases.kt`
- Test: `data/src/test/kotlin/com/syes/mgalery/data/privacy/DataStoreRevealSelectionRepositoryTest.kt`, `data/src/test/kotlin/com/syes/mgalery/data/privacy/InMemoryLockRepositoryTest.kt`
- Test (modify): `domain/src/test/.../usecase/tag/TagUseCasesTest.kt`, `app/src/test/java/com/syes/mgalery/feature/tags/TagManagerViewModelTest.kt`

- [ ] **Step 1: Write the failing data tests**

`data/src/test/kotlin/com/syes/mgalery/data/privacy/DataStoreRevealSelectionRepositoryTest.kt`:

```kotlin
package com.syes.mgalery.data.privacy

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreRevealSelectionRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `nothing is selected by default`() = runTest {
        assertEquals(emptySet<Long>(), repository().selection.first())
    }

    @Test
    fun `turning tags on and off updates the stored selection`() = runTest {
        val repository = repository()
        repository.setRevealed(2, revealed = true)
        repository.setRevealed(3, revealed = true)
        repository.setRevealed(2, revealed = false)
        repository.setRevealed(4, revealed = false)

        assertEquals(setOf(3L), repository.selection.first())
    }

    private fun TestScope.repository() = DataStoreRevealSelectionRepository(
        PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "reveal.preferences_pb") },
        ),
    )
}
```

`data/src/test/kotlin/com/syes/mgalery/data/privacy/InMemoryLockRepositoryTest.kt`:

```kotlin
package com.syes.mgalery.data.privacy

import com.syes.mgalery.domain.model.LockState
import org.junit.Assert.assertEquals
import org.junit.Test

class InMemoryLockRepositoryTest {

    @Test
    fun `every process starts locked`() {
        assertEquals(LockState.LOCKED, InMemoryLockRepository().state.value)
    }

    @Test
    fun `set changes the state`() {
        val lock = InMemoryLockRepository()
        lock.set(LockState.UNLOCKED)
        assertEquals(LockState.UNLOCKED, lock.state.value)
    }
}
```

- [ ] **Step 2: Run them to see them fail** — Gradle tool: `:data:testDebugUnitTest --tests com.syes.mgalery.data.privacy.*`. Expected: compilation FAILS.

- [ ] **Step 3: Implementations**

`data/src/main/kotlin/com/syes/mgalery/data/privacy/InMemoryLockRepository.kt`:

```kotlin
package com.syes.mgalery.data.privacy

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.repository.LockRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Spec §5.3: the lock is never persisted, so a new process (or a crash) always starts locked. */
@Singleton
class InMemoryLockRepository @Inject constructor() : LockRepository {
    private val _state = MutableStateFlow(LockState.LOCKED)
    override val state: StateFlow<LockState> = _state.asStateFlow()

    override fun set(state: LockState) {
        _state.value = state
    }
}
```

`data/src/main/kotlin/com/syes/mgalery/data/privacy/DataStoreRevealSelectionRepository.kt`:

```kotlin
package com.syes.mgalery.data.privacy

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.syes.mgalery.domain.repository.RevealSelectionRepository
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Spec §5.3 `revealSelection`: a set of private tag IDs (as text) in the settings DataStore. */
class DataStoreRevealSelectionRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : RevealSelectionRepository {

    // An unreadable file reveals nothing.
    override val selection: Flow<Set<Long>> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs ->
            prefs[REVEAL_SELECTION].orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }
        }
        .distinctUntilChanged()

    override suspend fun setRevealed(tagId: Long, revealed: Boolean) {
        dataStore.edit { prefs ->
            val current = prefs[REVEAL_SELECTION].orEmpty()
            val id = tagId.toString()
            prefs[REVEAL_SELECTION] = if (revealed) current + id else current - id
        }
    }

    private companion object {
        val REVEAL_SELECTION = stringSetPreferencesKey("reveal_selection")
    }
}
```

- [ ] **Step 4: Bindings** — in `data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt` add the imports

```kotlin
import com.syes.mgalery.data.privacy.DataStoreRevealSelectionRepository
import com.syes.mgalery.data.privacy.InMemoryLockRepository
import com.syes.mgalery.domain.repository.LockRepository
import com.syes.mgalery.domain.repository.RevealSelectionRepository
```

and, inside `RepositoryModule`, after `bindTagRepository`:

```kotlin
    @Binds
    @Singleton
    abstract fun bindLockRepository(impl: InMemoryLockRepository): LockRepository

    @Binds
    abstract fun bindRevealSelectionRepository(
        impl: DataStoreRevealSelectionRepository,
    ): RevealSelectionRepository
```

- [ ] **Step 5: `DeleteTag` failing test** — in `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/tag/TagUseCasesTest.kt`:
  - add `import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository`;
  - below `private val tags = FakeTagRepository()` add `private val selection = FakeRevealSelectionRepository()`;
  - replace both `DeleteTag(tags)` with `DeleteTag(tags, selection)`;
  - append:

```kotlin
    @Test
    fun `deleting a private tag removes it from the reveal selection`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val house = tags.add("House", isPrivate = true)
        selection.state.value = setOf(ana.id, house.id)

        assertTrue(DeleteTag(tags, selection)(ana.id))

        assertEquals(setOf(house.id), selection.state.value)
    }

    @Test
    fun `a refused delete leaves the selection alone`() = runTest {
        selection.state.value = setOf(Tag.PRIVATE_ID)

        assertFalse(DeleteTag(tags, selection)(Tag.PRIVATE_ID))

        assertEquals(setOf(Tag.PRIVATE_ID), selection.state.value)
    }
```

  In `app/src/test/java/com/syes/mgalery/feature/tags/TagManagerViewModelTest.kt` add `import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository` and change the helper to:

```kotlin
    private fun viewModel() = TagManagerViewModel(
        ObserveTagsWithCounts(tags),
        RenameTag(tags),
        DeleteTag(tags, FakeRevealSelectionRepository()),
    )
```

- [ ] **Step 6: `DeleteTag`** — in `domain/src/main/kotlin/com/syes/mgalery/domain/usecase/tag/TagUseCases.kt` add `import com.syes.mgalery.domain.repository.RevealSelectionRepository` and replace the class with:

```kotlin
class DeleteTag @Inject constructor(
    private val repository: TagRepository,
    private val selection: RevealSelectionRepository,
) {
    /**
     * False for the built-in tag (spec §3.3) or a tag that's already gone. A deleted tag leaves the
     * reveal selection too (spec §3.5).
     */
    suspend operator fun invoke(tagId: Long): Boolean {
        val deleted = repository.delete(tagId)
        if (deleted) selection.setRevealed(tagId, revealed = false)
        return deleted
    }
}
```

- [ ] **Step 7: Run the tests** — Gradle tool, one at a time: `:domain:test`, `:data:testDebugUnitTest`, `:app:testDebugUnitTest`. Expected: all PASS. `:app:testDebugUnitTest` also proves the Hilt graph still resolves (`DeleteTag` now needs `RevealSelectionRepository`).

- [ ] **Step 8: ktlint and staging** — `ktlintFormat`, `ktlintCheck`; then
    ```
    git add data/src/main/kotlin/com/syes/mgalery/data/privacy/InMemoryLockRepository.kt data/src/main/kotlin/com/syes/mgalery/data/privacy/DataStoreRevealSelectionRepository.kt data/src/test/kotlin/com/syes/mgalery/data/privacy/DataStoreRevealSelectionRepositoryTest.kt data/src/test/kotlin/com/syes/mgalery/data/privacy/InMemoryLockRepositoryTest.kt
    ```

### Task 3: The strict rule in every query; inclusive private browse; `revealed` through the use cases

One SQL fragment, one parameter, every query that shows, counts, covers or searches pictures. The domain repositories gain `revealed` (default ∅), the gallery use cases pass `ObserveRevealedTags`, and every existing caller and test is updated so the whole build stays green.

**Files:**
- Modify (domain): `model/Media.kt`, `repository/MediaRepository.kt`, `repository/TrashRepository.kt`, `repository/TagRepository.kt`, `usecase/media/MediaUseCases.kt`, `usecase/trash/TrashUseCases.kt`, `usecase/tag/TagUseCases.kt`
- Modify (fixtures): `FakeMediaRepository.kt`, `FakeTrashRepository.kt`, `FakeTagRepository.kt`
- Modify (data): `db/Visibility.kt`, `db/Entities.kt`, `db/MediaDao.kt`, `db/TrashDao.kt`, `db/TagDao.kt`, `media/MediaMappers.kt`, `media/RoomMediaRepository.kt`, `trash/RoomTrashRepository.kt`, `tag/RoomTagRepository.kt`
- Modify (app): `navigation/VeilKeys.kt`, `res/values/strings.xml`
- Test (create): `data/src/test/kotlin/com/syes/mgalery/data/db/PrivateVisibilityTest.kt`, `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/media/PrivateMediaUseCasesTest.kt`
- Test (modify): `data/.../db/{MediaDaoTest,TrashDaoTest,TagSearchTest,TagDaoTest}.kt`, `data/.../media/RoomMediaRepositoryTest.kt`, `domain/.../usecase/media/GetMediaUrisTest.kt`, `app/src/test/.../{testing/TrashTesting,feature/grid/GridViewModelTest,feature/viewer/ViewerViewModelTest,feature/albums/AlbumsViewModelTest,feature/bin/BinViewModelTest,feature/search/SearchViewModelTest,feature/tags/TagManagerViewModelTest}.kt`

- [ ] **Step 1: Write the failing parity test** — `data/src/test/kotlin/com/syes/mgalery/data/db/PrivateVisibilityTest.kt`:

```kotlin
package com.syes.mgalery.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.testing.TestPager
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.policy.PrivateBrowserPolicy
import com.syes.mgalery.domain.policy.VisibilityPolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The SQL rules against the domain policies (spec §4.3, §8), the ana + house case included. */
@RunWith(RobolectricTestRunner::class)
class PrivateVisibilityTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var tagDao: TagDao
    private lateinit var trashDao: TrashDao
    private var ana = 0L
    private var house = 0L
    private var beach = 0L
    private lateinit var tagsOf: Map<Long, Set<Long>>

    // Newest first = highest id (sortKey = id * 1000). 7 and 9 are in the bin, 8 is unavailable.
    private val pictures = (1L..6L).map { mediaEntity(it) } + listOf(
        mediaEntity(7, isTrashed = true),
        mediaEntity(8, isAvailable = false),
        mediaEntity(9, isTrashed = true),
    )

    private val revealSets: List<Set<Long>>
        get() = listOf(emptySet(), setOf(ana), setOf(house), setOf(ana, house))

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        tagDao = db.tagDao()
        trashDao = db.trashDao()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun seed() {
        ana = tagDao.insert(TagEntity(name = "Private ana", isPrivate = true))
        house = tagDao.insert(TagEntity(name = "Private house", isPrivate = true))
        beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagsOf = mapOf(
            1L to emptySet(),
            2L to setOf(ana),
            3L to setOf(ana, house),
            4L to setOf(house),
            5L to setOf(beach),
            6L to setOf(beach, ana),
            7L to setOf(ana),
            8L to setOf(ana),
            9L to emptySet(),
        )
        mediaDao.upsert(pictures)
        tagsOf.forEach { (id, tagIds) ->
            if (tagIds.isNotEmpty()) tagDao.assign(listOf(id), tagIds.toList())
        }
    }

    @Test
    fun `the timeline follows VisibilityPolicy for every reveal set`() = runTest {
        seed()
        for (revealed in revealSets) {
            assertEquals("revealed $revealed", expected(revealed), timeline(revealed))
        }
    }

    @Test
    fun `selection ana shows ana but hides ana plus house`() = runTest {
        seed()
        val shown = timeline(setOf(ana))

        assertTrue(2L in shown)
        assertFalse(3L in shown)
        assertTrue(mediaDao.isVisible(2, listOf(ana)))
        assertFalse(mediaDao.isVisible(3, listOf(ana)))
        assertFalse(mediaDao.isVisible(2, emptyList()))
    }

    @Test
    fun `positions agree with the filtered order`() = runTest {
        seed()
        for (revealed in revealSets) {
            timeline(revealed).forEachIndexed { index, id ->
                val row = checkNotNull(mediaDao.get(id))
                assertEquals(
                    index,
                    mediaDao.countBefore(null, false, row.sortKey, row.id, revealed.toList()),
                )
            }
        }
    }

    @Test
    fun `albums count and cover only visible pictures`() = runTest {
        seed()
        // Locked: 1 and 5 are visible; 6, the newest shown picture, is private.
        val locked = mediaDao.folders(emptyList()).first().single()
        assertEquals(2, locked.count)
        assertEquals(mediaEntity(5).uri, locked.coverUri)
        assertEquals(
            CollectionRow(count = 2, coverUri = mediaEntity(5).uri, latest = 5_000),
            mediaDao.collection(favoritesOnly = false, revealedIds = emptyList()).first(),
        )

        val revealed = mediaDao.folders(listOf(ana)).first().single()
        assertEquals(4, revealed.count)
        assertEquals(mediaEntity(6).uri, revealed.coverUri)
    }

    @Test
    fun `tag counts and tag search hide private pictures`() = runTest {
        seed()
        fun beachCount(revealed: List<Long>) =
            tagDao.tagsWithCounts(includeRegular = true, includePrivate = false, revealed)

        assertEquals(1, beachCount(emptyList()).first().single().count)
        assertEquals(2, beachCount(listOf(ana)).first().single().count)
        assertEquals(listOf(5L), mediaDao.pagedTagged(listOf(beach), 1, emptyList()).ids())
        assertEquals(listOf(6L, 5L), mediaDao.pagedTagged(listOf(beach), 1, listOf(ana)).ids())
        assertFalse(mediaDao.matchesTags(6, listOf(beach), 1, emptyList()))
        assertEquals(
            0,
            mediaDao.countBeforeTagged(listOf(beach), 1, 5_000, 5, emptyList()),
        )
    }

    @Test
    fun `the bin hides private pictures unless revealed`() = runTest {
        seed()

        assertEquals(listOf(9L), trashDao.paged(emptyList()).ids())
        assertEquals(listOf(9L, 7L), trashDao.paged(listOf(ana)).ids())
        assertEquals(1, trashDao.count(emptyList()).first())
        assertEquals(listOf(9L), trashDao.allInBin(emptyList()).map { it.id })
        // A selection the user made and auto-empty are not filtered.
        assertEquals(setOf(7L, 9L), trashDao.inBin(listOf(7, 9)).map { it.id }.toSet())
    }

    @Test
    fun `share uris skip hidden pictures`() = runTest {
        seed()
        assertEquals(
            listOf(mediaEntity(2).uri),
            mediaDao.visibleUris(listOf(2, 3), listOf(ana)),
        )
    }

    @Test
    fun `rows say whether they carry a private tag`() = runTest {
        seed()
        val rows = mediaDao.paged(null, false, listOf(ana, house)).rows()

        assertEquals(
            mapOf(6L to true, 5L to false, 4L to true, 3L to true, 2L to true, 1L to false),
            rows.associate { it.media.id to it.hasPrivateTags },
        )
    }

    @Test
    fun `private browsing is inclusive and follows PrivateBrowserPolicy`() = runTest {
        seed()
        for (filter in listOf(null, ana, house)) {
            val expected = shown()
                .filter { PrivateBrowserPolicy.matches(privateTagsOf(it.id), filter) }
                .map { it.id }
            val order = mediaDao.pagedPrivate(filter).ids()
            assertEquals("filter $filter", expected, order)
            order.forEachIndexed { index, id ->
                val row = checkNotNull(mediaDao.get(id))
                assertEquals(index, mediaDao.countBeforePrivate(filter, row.sortKey, row.id))
                assertTrue(mediaDao.matchesPrivate(id, filter))
            }
        }
        // Spec §3.5: one tag matches whatever other private tags the picture has.
        assertEquals(listOf(4L, 3L), mediaDao.pagedPrivate(house).ids())
        assertFalse(mediaDao.matchesPrivate(7, null)) // in the bin
        assertFalse(mediaDao.matchesPrivate(1, null)) // no private tag
    }

    @Test
    fun `private tag counts are inclusive`() = runTest {
        seed()

        assertEquals(
            listOf("Private" to 0, "Private ana" to 3, "Private house" to 2),
            tagDao.privateTagsWithCounts().first().map { it.tag.name to it.count },
        )
    }

    private fun shown(): List<MediaEntity> = pictures
        .filter { !it.isTrashed && it.isAvailable }
        .sortedWith(compareByDescending<MediaEntity> { it.sortKey }.thenByDescending { it.id })

    private fun privateTagsOf(id: Long): Set<Long> =
        tagsOf.getValue(id).filterTo(HashSet()) { it == ana || it == house }

    private fun expected(revealed: Set<Long>): List<Long> = shown()
        .filter { VisibilityPolicy.isVisible(privateTagsOf(it.id), revealed) }
        .map { it.id }

    private suspend fun timeline(revealed: Set<Long>): List<Long> =
        mediaDao.paged(null, false, revealed.toList()).ids()

    private suspend fun PagingSource<Int, MediaWithFavorite>.rows(): List<MediaWithFavorite> {
        val page = TestPager(PagingConfig(pageSize = 50), this).refresh()
        return (page as PagingSource.LoadResult.Page).data
    }

    private suspend fun PagingSource<Int, MediaWithFavorite>.ids(): List<Long> =
        rows().map { it.media.id }
}
```

- [ ] **Step 2: Run it to see it fail** — `:data:testDebugUnitTest --tests com.syes.mgalery.data.db.PrivateVisibilityTest`. Expected: compilation FAILS (new DAO signatures).

- [ ] **Step 3: The SQL fragments** — replace `data/src/main/kotlin/com/syes/mgalery/data/db/Visibility.kt`:

```kotlin
package com.syes.mgalery.data.db

/** A `media m` row the gallery can show at all: not in the bin, readable now. */
internal const val SHOWN = "m.isTrashed = 0 AND m.isAvailable = 1"

/**
 * Veil's strict private rule (spec §3.4, §5.2): no private tag on the row outside `:revealedIds`.
 * `VisibilityPolicy` in `:domain` is the same rule (PrivateVisibilityTest checks they agree).
 * Every query using it takes `revealedIds: List<Long>`; an empty list reveals nothing.
 */
internal const val NOT_HIDDEN =
    "NOT EXISTS (SELECT 1 FROM media_tags vmt JOIN tags vt ON vt.id = vmt.tagId " +
        "WHERE vmt.mediaId = m.id AND vt.isPrivate = 1 AND vt.id NOT IN (:revealedIds))"

/**
 * The gallery's visibility rule, shared by every query that shows, counts, covers or searches
 * pictures (timeline, albums, tag counts, tag search, positions, share).
 */
internal const val VISIBLE = "$SHOWN AND $NOT_HIDDEN"

/** Whether the row carries any private tag (the 🔒 badge). */
internal const val HAS_PRIVATE_TAGS =
    "EXISTS (SELECT 1 FROM media_tags pmt JOIN tags pt ON pt.id = pmt.tagId " +
        "WHERE pmt.mediaId = m.id AND pt.isPrivate = 1)"

/**
 * Veil Keys' inclusive browse (spec §3.5): any private tag when `:tagId` is null, else that tag,
 * whatever other private tags the row has. `PrivateBrowserPolicy` is the same rule.
 */
internal const val PRIVATE_MATCH =
    "EXISTS (SELECT 1 FROM media_tags bmt JOIN tags bt ON bt.id = bmt.tagId " +
        "WHERE bmt.mediaId = m.id AND bt.isPrivate = 1 AND (:tagId IS NULL OR bt.id = :tagId))"
```

- [ ] **Step 4: Row type** — in `data/.../db/Entities.kt` replace `MediaWithFavorite`:

```kotlin
data class MediaWithFavorite(
    @Embedded val media: MediaEntity,
    val isFavorite: Boolean,
    val hasPrivateTags: Boolean,
)
```

- [ ] **Step 5: `MediaDao`** — replace everything from the top of `data/.../db/MediaDao.kt` down to (and including) the `visibleUris` function, keeping the `// --- Sync.` section and below unchanged:

```kotlin
package com.syes.mgalery.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

private const val FROM_WITH_FAVORITES = "FROM media m LEFT JOIN favorites f ON f.mediaId = m.id"

// A grid row: the picture, its favorite flag and whether it carries a private tag.
private const val ROW_COLUMNS =
    "m.*, (f.mediaId IS NOT NULL) AS isFavorite, $HAS_PRIVATE_TAGS AS hasPrivateTags"

private const val NEWEST_FIRST = "ORDER BY m.sortKey DESC, m.id DESC"

// Ordered before (sortKey, id) in NEWEST_FIRST: counting these gives an item's index.
private const val BEFORE = "(m.sortKey > :sortKey OR (m.sortKey = :sortKey AND m.id > :id))"

// One query serves All (null, 0), Favorites (null, 1) and a folder (bucketId, 0).
private const val FILTER =
    "(:bucketId IS NULL OR m.bucketId = :bucketId) " +
        "AND (:favoritesOnly = 0 OR f.mediaId IS NOT NULL)"

// AND search (spec §5.2): pictures carrying every one of the :tagCount distinct IDs in :tagIds.
private const val HAS_ALL_TAGS =
    "m.id IN (SELECT mediaId FROM media_tags WHERE tagId IN (:tagIds) " +
        "GROUP BY mediaId HAVING COUNT(DISTINCT tagId) = :tagCount)"

/**
 * Every query that shows, counts or searches pictures takes `revealedIds` (the strict private
 * rule, [VISIBLE]); the private browse queries are inclusive and don't.
 */
@Dao
interface MediaDao {

    @Query("SELECT $ROW_COLUMNS $FROM_WITH_FAVORITES WHERE $VISIBLE AND $FILTER $NEWEST_FIRST")
    fun paged(
        bucketId: Long?,
        favoritesOnly: Boolean,
        revealedIds: List<Long>,
    ): PagingSource<Int, MediaWithFavorite>

    /** Number of visible items ordered before (sortKey, id) — the item's index in [paged]. */
    @Query("SELECT COUNT(*) $FROM_WITH_FAVORITES WHERE $VISIBLE AND $FILTER AND $BEFORE")
    suspend fun countBefore(
        bucketId: Long?,
        favoritesOnly: Boolean,
        sortKey: Long,
        id: Long,
        revealedIds: List<Long>,
    ): Int

    /** Tag search, newest first: the same order as every grid. */
    @Query(
        "SELECT $ROW_COLUMNS $FROM_WITH_FAVORITES WHERE $VISIBLE AND $HAS_ALL_TAGS $NEWEST_FIRST",
    )
    fun pagedTagged(
        tagIds: List<Long>,
        tagCount: Int,
        revealedIds: List<Long>,
    ): PagingSource<Int, MediaWithFavorite>

    /** Number of matches ordered before (sortKey, id) — the item's index in [pagedTagged]. */
    @Query("SELECT COUNT(*) FROM media m WHERE $VISIBLE AND $HAS_ALL_TAGS AND $BEFORE")
    suspend fun countBeforeTagged(
        tagIds: List<Long>,
        tagCount: Int,
        sortKey: Long,
        id: Long,
        revealedIds: List<Long>,
    ): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM media m WHERE m.id = :mediaId AND $VISIBLE " +
            "AND $HAS_ALL_TAGS)",
    )
    suspend fun matchesTags(
        mediaId: Long,
        tagIds: List<Long>,
        tagCount: Int,
        revealedIds: List<Long>,
    ): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM media m WHERE m.id = :mediaId AND $VISIBLE)")
    suspend fun isVisible(mediaId: Long, revealedIds: List<Long>): Boolean

    /** Veil Keys' Browse private (spec §3.5): inclusive, newest first. */
    @Query(
        "SELECT $ROW_COLUMNS $FROM_WITH_FAVORITES WHERE $SHOWN AND $PRIVATE_MATCH $NEWEST_FIRST",
    )
    fun pagedPrivate(tagId: Long?): PagingSource<Int, MediaWithFavorite>

    /** The item's index in [pagedPrivate]. */
    @Query("SELECT COUNT(*) FROM media m WHERE $SHOWN AND $PRIVATE_MATCH AND $BEFORE")
    suspend fun countBeforePrivate(tagId: Long?, sortKey: Long, id: Long): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM media m WHERE m.id = :mediaId AND $SHOWN " +
            "AND $PRIVATE_MATCH)",
    )
    suspend fun matchesPrivate(mediaId: Long, tagId: Long?): Boolean

    @Query("SELECT * FROM media WHERE id = :id")
    suspend fun get(id: Long): MediaEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE mediaId = :mediaId)")
    suspend fun isFavorite(mediaId: Long): Boolean

    // SQLite returns the bare columns (bucketName, uri) from the row holding MAX(sortKey):
    // the cover is the newest visible photo.
    @Query(
        "SELECT m.bucketId AS bucketId, m.bucketName AS bucketName, m.uri AS coverUri, " +
            "COUNT(*) AS count, MAX(m.sortKey) AS latest FROM media m WHERE $VISIBLE " +
            "GROUP BY m.bucketId ORDER BY latest DESC",
    )
    fun folders(revealedIds: List<Long>): Flow<List<FolderRow>>

    @Query(
        "SELECT COUNT(*) AS count, m.uri AS coverUri, MAX(m.sortKey) AS latest " +
            "$FROM_WITH_FAVORITES " +
            "WHERE $VISIBLE AND (:favoritesOnly = 0 OR f.mediaId IS NOT NULL)",
    )
    fun collection(favoritesOnly: Boolean, revealedIds: List<Long>): Flow<CollectionRow>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addFavorite(favorite: FavoriteEntity)

    @Query("SELECT COUNT(*) FROM media WHERE id IN (:ids)")
    suspend fun countExisting(ids: List<Long>): Int

    @Query("SELECT COUNT(*) FROM favorites WHERE mediaId IN (:ids)")
    suspend fun countFavorites(ids: List<Long>): Int

    // INSERT … SELECT: IDs that left the index are skipped (OR IGNORE doesn't cover FK failures).
    @Query(
        "INSERT OR IGNORE INTO favorites (mediaId, addedAt) " +
            "SELECT id, :now FROM media WHERE id IN (:ids)",
    )
    suspend fun addFavorites(ids: List<Long>, now: Long)

    @Query("DELETE FROM favorites WHERE mediaId IN (:ids)")
    suspend fun removeFavorites(ids: List<Long>)

    /**
     * Favorites every existing picture in [ids], or removes them all when every one already is.
     * Selections stay far below SQLite's 32,766-parameter limit (API 35+), so no chunking.
     */
    @Transaction
    suspend fun toggleFavorites(ids: List<Long>, now: Long) {
        if (countFavorites(ids) < countExisting(ids)) {
            addFavorites(ids, now)
        } else {
            removeFavorites(ids)
        }
    }

    @Query("SELECT m.uri FROM media m WHERE m.id IN (:ids) AND $VISIBLE $NEWEST_FIRST")
    suspend fun visibleUris(ids: List<Long>, revealedIds: List<Long>): List<String>
```

- [ ] **Step 6: `TrashDao`** — in `data/.../db/TrashDao.kt` replace the `IN_BIN` constant and the five queries that use it:

```kotlin
// In the bin and readable now, private or not (a selection the user made, auto-empty).
private const val IN_BIN_ANY = "m.isTrashed = 1 AND m.isAvailable = 1"

// What the Recycle bin shows: private pictures are hidden there too (spec §3.2, §3.4).
private const val IN_BIN = "$IN_BIN_ANY AND $NOT_HIDDEN"
```

```kotlin
    // MediaStore sets DATE_EXPIRES to trash time + 30 days for every trashed item, whoever trashed
    // it: ordering by it shows the most recently trashed first.
    @Query(
        "SELECT m.*, (f.mediaId IS NOT NULL) AS isFavorite, " +
            "$HAS_PRIVATE_TAGS AS hasPrivateTags " +
            "FROM media m LEFT JOIN favorites f ON f.mediaId = m.id " +
            "WHERE $IN_BIN ORDER BY m.dateExpires DESC, m.id DESC",
    )
    fun paged(revealedIds: List<Long>): PagingSource<Int, MediaWithFavorite>

    @Query("SELECT COUNT(*) FROM media m WHERE $IN_BIN")
    fun count(revealedIds: List<Long>): Flow<Int>
```

```kotlin
    /** Bin pictures among [ids] the user picked (restore / delete forever). */
    @Query("SELECT m.id, m.uri FROM media m WHERE m.id IN (:ids) AND $IN_BIN_ANY")
    suspend fun inBin(ids: List<Long>): List<MediaUri>

    /** Everything the bin shows (Restore all, Empty bin). */
    @Query("SELECT m.id, m.uri FROM media m WHERE $IN_BIN")
    suspend fun allInBin(revealedIds: List<Long>): List<MediaUri>

    /** Auto-empty candidates: in the bin and still in the trash Veil put them in (same expiry). */
    @Query(
        "SELECT m.id, m.uri FROM media m JOIN trash_log t ON t.mediaId = m.id " +
            "WHERE $IN_BIN_ANY AND m.dateExpires IS t.dateExpires",
    )
    suspend fun trashedByVeil(): List<MediaUri>
```

- [ ] **Step 7: `TagDao`** — in `data/.../db/TagDao.kt` replace `tagsWithCounts` and add `privateTagsWithCounts` below it:

```kotlin
    /** Counts only pictures the gallery shows: hidden pictures stay out of counts (spec §3.4). */
    @Query(
        "SELECT t.*, (SELECT COUNT(*) FROM media_tags mt JOIN media m ON m.id = mt.mediaId " +
            "WHERE mt.tagId = t.id AND $VISIBLE) AS count FROM tags t WHERE $IN_SCOPE $BY_NAME",
    )
    fun tagsWithCounts(
        includeRegular: Boolean,
        includePrivate: Boolean,
        revealedIds: List<Long>,
    ): Flow<List<TagCountRow>>

    /** Veil Keys' private tags with inclusive counts: every shown picture carrying each. */
    @Query(
        "SELECT t.*, (SELECT COUNT(*) FROM media_tags mt JOIN media m ON m.id = mt.mediaId " +
            "WHERE mt.tagId = t.id AND $SHOWN) AS count FROM tags t WHERE t.isPrivate = 1 $BY_NAME",
    )
    fun privateTagsWithCounts(): Flow<List<TagCountRow>>
```

- [ ] **Step 8: Domain contracts**

In `domain/.../model/Media.kt` add to `MediaFilter`, after `Tagged`:

```kotlin
    /**
     * Veil Keys' Browse private (spec §3.5), inclusive: every picture with a private tag ([tagId]
     * null) or with [tagId]. Never follows the strict rule.
     */
    data class Private(val tagId: Long?) : MediaFilter
```

Replace `domain/src/main/kotlin/com/syes/mgalery/domain/repository/MediaRepository.kt`:

```kotlin
package com.syes.mgalery.domain.repository

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import kotlinx.coroutines.flow.Flow

/**
 * `revealed` is the effective revealed set (spec §3.4): pictures with a private tag outside it are
 * hidden. The default reveals nothing.
 */
interface MediaRepository {
    /**
     * Visible pictures for [filter], newest first; the first page is loaded around index [startAt].
     * [MediaFilter.Private] is inclusive and ignores [revealed] (spec §3.5).
     */
    fun pagedMedia(
        filter: MediaFilter,
        revealed: Set<Long> = emptySet(),
        startAt: Int = 0,
    ): Flow<PagingData<MediaItem>>

    /** Counts and covers use visible pictures only. */
    fun albums(revealed: Set<Long> = emptySet()): Flow<Albums>

    /** Index of [mediaId] in [filter]'s order, or null when it is no longer visible there. */
    suspend fun positionOf(
        filter: MediaFilter,
        mediaId: Long,
        revealed: Set<Long> = emptySet(),
    ): Int?

    suspend fun details(mediaId: Long): MediaDetails?

    /** Favorites every picture in [mediaIds], or un-favorites them all when every one already is (atomic). */
    suspend fun toggleFavorites(mediaIds: List<Long>)

    /** Content URIs of the visible pictures among [mediaIds], newest first (for sharing). */
    suspend fun urisOf(mediaIds: List<Long>, revealed: Set<Long> = emptySet()): List<String>

    /** Mirrors MediaStore into the local index. Never throws (except cancellation); failures keep the last good index. */
    suspend fun sync()

    /** Emits whenever MediaStore reports an image change. */
    fun externalChanges(): Flow<Unit>
}
```

In `domain/.../repository/TrashRepository.kt` replace the four members:

```kotlin
    /** Pictures in the bin visible with [revealed], most recently trashed first. */
    fun pagedTrash(revealed: Set<Long> = emptySet()): Flow<PagingData<MediaItem>>

    fun trashCount(revealed: Set<Long> = emptySet()): Flow<Int>
```

```kotlin
    /** Restores everything the bin shows ([revealed] as in [pagedTrash]). */
    suspend fun requestRestoreAll(revealed: Set<Long> = emptySet()): ConsentRequest?
```

```kotlin
    /** Permanently deletes everything the bin shows, whoever trashed it. */
    suspend fun requestEmptyTrash(revealed: Set<Long> = emptySet()): ConsentRequest?
```

In `domain/.../repository/TagRepository.kt` replace `tagsWithCounts` and add `privateTagsWithCounts` below it:

```kotlin
    /** Tags in [scope] with how many pictures visible with [revealed] carry each, by name. */
    fun tagsWithCounts(scope: TagScope, revealed: Set<Long> = emptySet()): Flow<List<TagWithCount>>

    /** Private tags with inclusive counts (Veil Keys): every shown picture carrying each. */
    fun privateTagsWithCounts(): Flow<List<TagWithCount>>
```

- [ ] **Step 9: Use cases**

Replace `domain/src/main/kotlin/com/syes/mgalery/domain/usecase/media/MediaUseCases.kt`:

```kotlin
package com.syes.mgalery.domain.usecase.media

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.MediaRepository
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest

/**
 * Album filters follow the strict rule with the effective revealed set; a lock or unlock hands the
 * screen a new PagingData. [MediaFilter.Private] is Veil Keys' inclusive browse.
 */
class ObservePagedMedia @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(filter: MediaFilter, startAt: Int = 0): Flow<PagingData<MediaItem>> =
        if (filter is MediaFilter.Private) {
            repository.pagedMedia(filter, startAt = startAt)
        } else {
            revealedTags().flatMapLatest { repository.pagedMedia(filter, it, startAt) }
        }
}

class ObservePrivateMedia @Inject constructor(private val repository: MediaRepository) {
    /** Every picture with a private tag ([tagId] null) or with [tagId] (spec §3.5). */
    operator fun invoke(tagId: Long?): Flow<PagingData<MediaItem>> =
        repository.pagedMedia(MediaFilter.Private(tagId))
}

class ObserveAlbums @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<Albums> =
        revealedTags().flatMapLatest { repository.albums(it) }
}

class GetMediaPosition @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    suspend operator fun invoke(filter: MediaFilter, mediaId: Long): Int? =
        repository.positionOf(filter, mediaId, revealedTags.current())
}

class GetMediaDetails @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke(mediaId: Long): MediaDetails? = repository.details(mediaId)
}

class ToggleFavorite @Inject constructor(private val repository: MediaRepository) {
    /** Favorites all of [mediaIds], or un-favorites them when all already are. */
    suspend operator fun invoke(mediaIds: Collection<Long>) {
        if (mediaIds.isNotEmpty()) repository.toggleFavorites(mediaIds.toList())
    }
}

class GetMediaUris @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    suspend operator fun invoke(mediaIds: Collection<Long>): List<String> =
        if (mediaIds.isEmpty()) {
            emptyList()
        } else {
            repository.urisOf(mediaIds.toList(), revealedTags.current())
        }
}

class SyncMedia @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke() = repository.sync()
}

class ObserveMediaChanges @Inject constructor(private val repository: MediaRepository) {
    operator fun invoke(): Flow<Unit> = repository.externalChanges()
}
```

In `domain/.../usecase/trash/TrashUseCases.kt` add the imports

```kotlin
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
```

and replace `ObservePagedTrash`, `ObserveTrashCount`, `RequestRestoreAll` and `RequestEmptyTrash`:

```kotlin
class ObservePagedTrash @Inject constructor(
    private val repository: TrashRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<PagingData<MediaItem>> =
        revealedTags().flatMapLatest { repository.pagedTrash(it) }
}

class ObserveTrashCount @Inject constructor(
    private val repository: TrashRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<Int> = revealedTags().flatMapLatest { repository.trashCount(it) }
}
```

```kotlin
class RequestRestoreAll @Inject constructor(
    private val repository: TrashRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Only what the bin shows right now: hidden private pictures stay in the bin. */
    suspend operator fun invoke(): ConsentRequest? =
        repository.requestRestoreAll(revealedTags.current())
}
```

```kotlin
class RequestEmptyTrash @Inject constructor(
    private val repository: TrashRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Spec §3.2: deletes every item *shown* in the bin; hidden private pictures stay. */
    suspend operator fun invoke(): ConsentRequest? =
        repository.requestEmptyTrash(revealedTags.current())
}
```

In `domain/.../usecase/tag/TagUseCases.kt` add the imports

```kotlin
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
```

replace `ObserveTagsWithCounts` and `ObserveTagSearch`, and add `ObservePrivateTagsWithCounts` below `ObserveTagsWithCounts`:

```kotlin
class ObserveTagsWithCounts @Inject constructor(
    private val repository: TagRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Counts only pictures Veil shows right now (spec §3.4). */
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(scope: TagScope): Flow<List<TagWithCount>> =
        revealedTags().flatMapLatest { repository.tagsWithCounts(scope, it) }
}

class ObservePrivateTagsWithCounts @Inject constructor(private val repository: TagRepository) {
    /** Veil Keys: private tags with inclusive counts. */
    operator fun invoke(): Flow<List<TagWithCount>> = repository.privateTagsWithCounts()
}
```

```kotlin
class ObserveTagSearch @Inject constructor(
    private val repository: MediaRepository,
    private val revealedTags: ObserveRevealedTags,
) {
    /** Visible pictures carrying every tag in [tagIds], newest first; nothing for no tags. */
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(tagIds: Set<Long>): Flow<PagingData<MediaItem>> = if (tagIds.isEmpty()) {
        flowOf(PagingData.empty())
    } else {
        revealedTags().flatMapLatest { repository.pagedMedia(MediaFilter.Tagged(tagIds), it) }
    }
}
```

- [ ] **Step 10: Fixtures**

Replace `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeMediaRepository.kt`:

```kotlin
package com.syes.mgalery.domain.testing

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.policy.PrivateBrowserPolicy
import com.syes.mgalery.domain.policy.VisibilityPolicy
import com.syes.mgalery.domain.repository.MediaRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * In-memory repository; [items] are assumed to be in timeline order already. Applies the strict
 * rule ([VisibilityPolicy]) and the inclusive browse ([PrivateBrowserPolicy]) with [mediaTags]
 * and [privateTagIds]. [albums] ignores the revealed set.
 */
class FakeMediaRepository : MediaRepository {
    val items = MutableStateFlow<List<MediaItem>>(emptyList())
    val albumsState = MutableStateFlow(
        Albums(
            all = Album(MediaFilter.All, name = null, coverUri = null, count = 0),
            favorites = Album(MediaFilter.Favorites, name = null, coverUri = null, count = 0),
            folders = emptyList(),
        ),
    )
    val detailsById = mutableMapOf<Long, MediaDetails>()

    /** Tag IDs per picture, for [MediaFilter.Tagged], [MediaFilter.Private] and the private rule. */
    val mediaTags = mutableMapOf<Long, Set<Long>>()

    /** Which tag IDs are private. */
    val privateTagIds = mutableSetOf<Long>()
    val changes = MutableSharedFlow<Unit>()
    var syncCount = 0
        private set

    /** Runs inside [sync] before it counts (e.g. to hold a sync in progress). */
    var onSync: suspend () -> Unit = {}

    override fun pagedMedia(
        filter: MediaFilter,
        revealed: Set<Long>,
        startAt: Int,
    ): Flow<PagingData<MediaItem>> =
        items.map { list -> PagingData.from(list.filter { it.shows(filter, revealed) }) }

    override fun albums(revealed: Set<Long>): Flow<Albums> = albumsState

    override suspend fun positionOf(filter: MediaFilter, mediaId: Long, revealed: Set<Long>): Int? =
        items.value.filter { it.shows(filter, revealed) }
            .indexOfFirst { it.id == mediaId }
            .takeIf { it >= 0 }

    override suspend fun details(mediaId: Long): MediaDetails? = detailsById[mediaId]

    override suspend fun toggleFavorites(mediaIds: List<Long>) {
        items.update { list ->
            val favorite = list.any { it.id in mediaIds && !it.isFavorite }
            list.map { if (it.id in mediaIds) it.copy(isFavorite = favorite) else it }
        }
    }

    override suspend fun urisOf(mediaIds: List<Long>, revealed: Set<Long>): List<String> =
        items.value.filter { it.id in mediaIds && it.shows(MediaFilter.All, revealed) }
            .map { it.uri }

    override suspend fun sync() {
        onSync()
        syncCount++
    }

    override fun externalChanges(): Flow<Unit> = changes

    private fun MediaItem.privateTags(): Set<Long> =
        mediaTags[id].orEmpty().filterTo(HashSet()) { it in privateTagIds }

    private fun MediaItem.shows(filter: MediaFilter, revealed: Set<Long>): Boolean {
        if (filter is MediaFilter.Private) {
            return PrivateBrowserPolicy.matches(privateTags(), filter.tagId)
        }
        if (!VisibilityPolicy.isVisible(privateTags(), revealed)) return false
        return when (filter) {
            MediaFilter.All -> true

            MediaFilter.Favorites -> isFavorite

            is MediaFilter.Folder -> bucketId == filter.bucketId

            is MediaFilter.Tagged ->
                filter.tagIds.isNotEmpty() && mediaTags[id].orEmpty().containsAll(filter.tagIds)

            is MediaFilter.Private -> true
        }
    }
}
```

In `FakeTrashRepository.kt` replace the four members (the fake has no private rule):

```kotlin
    override fun pagedTrash(revealed: Set<Long>): Flow<PagingData<MediaItem>> =
        trashed.map { PagingData.from(it) }

    override fun trashCount(revealed: Set<Long>): Flow<Int> = trashed.map { it.size }
```

```kotlin
    override suspend fun requestRestoreAll(revealed: Set<Long>) =
        request(ConsentKind.RESTORE, binIds())
```

```kotlin
    override suspend fun requestEmptyTrash(revealed: Set<Long>) =
        request(ConsentKind.DELETE, binIds())
```

In `FakeTagRepository.kt` replace `tagsWithCounts` and add `privateTagsWithCounts` below it:

```kotlin
    override fun tagsWithCounts(scope: TagScope, revealed: Set<Long>): Flow<List<TagWithCount>> =
        combine(tagsState, assignments) { tags, pairs ->
            tags.inScope(scope).map { tag ->
                TagWithCount(tag, pairs.count { it.second == tag.id })
            }
        }

    override fun privateTagsWithCounts(): Flow<List<TagWithCount>> =
        tagsWithCounts(TagScope.PRIVATE, emptySet())
```

- [ ] **Step 11: Data repositories**

Replace `data/src/main/kotlin/com/syes/mgalery/data/media/MediaMappers.kt`:

```kotlin
package com.syes.mgalery.data.media

import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.MediaWithFavorite
import com.syes.mgalery.domain.model.MediaItem

internal fun MediaWithFavorite.toDomain(): MediaItem = media.toDomain(isFavorite, hasPrivateTags)

/** Width/height as displayed: MediaStore reports them before the EXIF rotation. */
internal fun MediaEntity.toDomain(
    isFavorite: Boolean,
    hasPrivateTags: Boolean = false,
): MediaItem {
    val rotated = orientation % 180 != 0
    return MediaItem(
        id = id,
        uri = uri,
        name = name,
        takenAt = sortKey,
        size = size,
        width = if (rotated) height else width,
        height = if (rotated) width else height,
        mimeType = mimeType,
        bucketId = bucketId,
        bucketName = bucketName,
        isFavorite = isFavorite,
        hasPrivateTags = hasPrivateTags,
    )
}
```

In `data/.../media/RoomMediaRepository.kt` replace `pagedMedia`, `albums`, `positionOf`, `urisOf`, `pagingSource` and `toQuery`:

```kotlin
    override fun pagedMedia(
        filter: MediaFilter,
        revealed: Set<Long>,
        startAt: Int,
    ): Flow<PagingData<MediaItem>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            enablePlaceholders = true,
            jumpThreshold = PAGE_SIZE * 3,
        ),
        initialKey = startAt,
        pagingSourceFactory = { pagingSource(filter, revealed.toList()) },
    ).flow.map { page -> page.map { it.toDomain() } }

    override fun albums(revealed: Set<Long>): Flow<Albums> {
        val ids = revealed.toList()
        return combine(
            dao.collection(favoritesOnly = false, revealedIds = ids),
            dao.collection(favoritesOnly = true, revealedIds = ids),
            dao.folders(ids),
        ) { all, favorites, folders ->
            Albums(
                all = Album(
                    MediaFilter.All,
                    name = null,
                    coverUri = all.coverUri,
                    count = all.count,
                ),
                favorites = Album(
                    MediaFilter.Favorites,
                    name = null,
                    coverUri = favorites.coverUri,
                    count = favorites.count,
                ),
                folders = folders.map {
                    Album(MediaFilter.Folder(it.bucketId), it.bucketName, it.coverUri, it.count)
                },
            )
        }.distinctUntilChanged()
    }

    override suspend fun positionOf(filter: MediaFilter, mediaId: Long, revealed: Set<Long>): Int? {
        val item = dao.get(mediaId)?.takeIf { !it.isTrashed && it.isAvailable } ?: return null
        val ids = revealed.toList()
        return when (filter) {
            // Veil Keys browses inclusively: the strict rule doesn't apply.
            is MediaFilter.Private ->
                if (dao.matchesPrivate(mediaId, filter.tagId)) {
                    dao.countBeforePrivate(filter.tagId, item.sortKey, item.id)
                } else {
                    null
                }

            is MediaFilter.Tagged -> {
                val tagIds = filter.tagIds.toList()
                if (tagIds.isEmpty() || !dao.matchesTags(mediaId, tagIds, tagIds.size, ids)) {
                    null
                } else {
                    dao.countBeforeTagged(tagIds, tagIds.size, item.sortKey, item.id, ids)
                }
            }

            else -> {
                val query = filter.toQuery()
                when {
                    !dao.isVisible(mediaId, ids) -> null
                    query.bucketId != null && item.bucketId != query.bucketId -> null
                    query.favoritesOnly && !dao.isFavorite(mediaId) -> null
                    else -> dao.countBefore(
                        query.bucketId,
                        query.favoritesOnly,
                        item.sortKey,
                        item.id,
                        ids,
                    )
                }
            }
        }
    }
```

```kotlin
    // One query keeps the newest-first order; selections stay far below SQLite's 32,766-parameter
    // limit (API 35+), as in toggleFavorites.
    override suspend fun urisOf(mediaIds: List<Long>, revealed: Set<Long>): List<String> =
        dao.visibleUris(mediaIds, revealed.toList())
```

```kotlin
    // A tag search passes its distinct IDs and their count (the AND rule's HAVING clause).
    private fun pagingSource(
        filter: MediaFilter,
        revealedIds: List<Long>,
    ): PagingSource<Int, MediaWithFavorite> = when (filter) {
        is MediaFilter.Private -> dao.pagedPrivate(filter.tagId)

        is MediaFilter.Tagged ->
            filter.tagIds.toList().let { dao.pagedTagged(it, it.size, revealedIds) }

        else -> filter.toQuery().let { dao.paged(it.bucketId, it.favoritesOnly, revealedIds) }
    }

    private data class Query(val bucketId: Long?, val favoritesOnly: Boolean)

    /** Album filters only: tag searches and private browsing have their own queries. */
    private fun MediaFilter.toQuery(): Query = when (this) {
        MediaFilter.All -> Query(bucketId = null, favoritesOnly = false)
        MediaFilter.Favorites -> Query(bucketId = null, favoritesOnly = true)
        is MediaFilter.Folder -> Query(bucketId = bucketId, favoritesOnly = false)
        is MediaFilter.Tagged -> throw IllegalArgumentException("Tag searches use pagedTagged")
        is MediaFilter.Private -> throw IllegalArgumentException("Use pagedPrivate")
    }
```

In `data/.../trash/RoomTrashRepository.kt` replace the four members:

```kotlin
    override fun pagedTrash(revealed: Set<Long>): Flow<PagingData<MediaItem>> = Pager(
        config = PagingConfig(pageSize = PAGE_SIZE, enablePlaceholders = true),
        pagingSourceFactory = { trashDao.paged(revealed.toList()) },
    ).flow.map { page -> page.map { it.toDomain() } }

    override fun trashCount(revealed: Set<Long>): Flow<Int> =
        trashDao.count(revealed.toList()).distinctUntilChanged()
```

```kotlin
    override suspend fun requestRestoreAll(revealed: Set<Long>): ConsentRequest? =
        request(ConsentKind.RESTORE, trashDao.allInBin(revealed.toList()))
```

```kotlin
    override suspend fun requestEmptyTrash(revealed: Set<Long>): ConsentRequest? =
        request(ConsentKind.DELETE, trashDao.allInBin(revealed.toList()))
```

In `data/.../tag/RoomTagRepository.kt` replace `tagsWithCounts` and add `privateTagsWithCounts` below it:

```kotlin
    override fun tagsWithCounts(scope: TagScope, revealed: Set<Long>): Flow<List<TagWithCount>> =
        dao.tagsWithCounts(scope.includesRegular, scope.includesPrivate, revealed.toList())
            .map { rows -> rows.map { TagWithCount(it.tag.toDomain(), it.count) } }
            .distinctUntilChanged()

    override fun privateTagsWithCounts(): Flow<List<TagWithCount>> = dao.privateTagsWithCounts()
        .map { rows -> rows.map { TagWithCount(it.tag.toDomain(), it.count) } }
        .distinctUntilChanged()
```

- [ ] **Step 12: App navigation** — in `app/src/main/res/values/strings.xml` add, after `<string name="placeholder_keys_subtitle">…`:

```xml
    <string name="keys_tab_browse">Browse private</string>
```

In `app/src/main/java/com/syes/mgalery/navigation/VeilKeys.kt` add to `AlbumRef`, after `Tagged`:

```kotlin
    /** Veil Keys' Browse private: [tagId] null = every private picture (inclusive). */
    @Serializable
    data class Private(val tagId: Long?) : AlbumRef
```

and add the new branch to each of the three `when`s:

```kotlin
    is AlbumRef.Private -> MediaFilter.Private(tagId)
```

```kotlin
    is MediaFilter.Private -> AlbumRef.Private(albumFilter.tagId)
```

```kotlin
    is AlbumRef.Private -> stringResource(R.string.keys_tab_browse)
```

- [ ] **Step 13: Update existing callers and tests**

Data tests (exact edits):

| File | Old | New |
|---|---|---|
| `data/.../db/MediaDaoTest.kt` (`countBefore matches…`) | `sortKey = row.sortKey,` / `id = row.id,` | add a line `revealedIds = emptyList(),` after `id = row.id,` |
| same | `dao.folders().first()` | `dao.folders(emptyList()).first()` |
| same | `dao.collection(favoritesOnly = false).first()` | `dao.collection(favoritesOnly = false, revealedIds = emptyList()).first()` |
| same | `dao.collection(favoritesOnly = true).first()` | `dao.collection(favoritesOnly = true, revealedIds = emptyList()).first()` |
| same | `dao.visibleUris(listOf(1, 2, 3, 4))` | `dao.visibleUris(listOf(1, 2, 3, 4), emptyList())` |
| same (`pageIds` helper) | `paged(bucketId, favoritesOnly)` | `paged(bucketId, favoritesOnly, emptyList())` |
| `data/.../db/TrashDaoTest.kt` | `trashDao.count().first()` | `trashDao.count(emptyList()).first()` |
| same (2×) | `trashDao.allInBin()` | `trashDao.allInBin(emptyList())` |
| same (`pageIds` helper) | `trashDao.paged()` | `trashDao.paged(emptyList())` |
| `data/.../db/TagSearchTest.kt` | `mediaDao.countBeforeTagged(listOf(a), 1, row.sortKey, row.id)` | `mediaDao.countBeforeTagged(listOf(a), 1, row.sortKey, row.id, emptyList())` |
| same (3×) | `mediaDao.matchesTags(N, listOf(a), 1)` | `mediaDao.matchesTags(N, listOf(a), 1, emptyList())` |
| same | `mediaDao.pagedTagged(tagIds, tagCount)` | `mediaDao.pagedTagged(tagIds, tagCount, emptyList())` |
| `data/.../db/TagDaoTest.kt` | `tagDao.tagsWithCounts(includeRegular = true, includePrivate = false)` | `tagDao.tagsWithCounts(includeRegular = true, includePrivate = false, revealedIds = emptyList())` |

If ktlint wraps any of these past 100 characters, keep its wrapping.

Domain test: in `domain/.../usecase/media/GetMediaUrisTest.kt` add `import com.syes.mgalery.domain.testing.revealedTags` and change the call to `GetMediaUris(repository, revealedTags())(listOf(1L, 3L, 99L))`.

App tests — add `import com.syes.mgalery.domain.testing.revealedTags` to each file and change:

| File | Old | New |
|---|---|---|
| `app/src/test/.../testing/TrashTesting.kt` | `RequestRestoreAll(trash),` / `RequestEmptyTrash(trash),` | `RequestRestoreAll(trash, revealedTags()),` / `RequestEmptyTrash(trash, revealedTags()),` |
| `feature/grid/GridViewModelTest.kt` | `ObservePagedMedia(mediaRepository),` / `GetMediaUris(mediaRepository),` | `ObservePagedMedia(mediaRepository, revealedTags()),` / `GetMediaUris(mediaRepository, revealedTags()),` |
| `feature/viewer/ViewerViewModelTest.kt` | `ObservePagedMedia(media),` / `GetMediaPosition(media),` | `ObservePagedMedia(media, revealedTags()),` / `GetMediaPosition(media, revealedTags()),` |
| `feature/albums/AlbumsViewModelTest.kt` | `AlbumsViewModel(ObserveAlbums(media), ObserveTrashCount(trash))` | `AlbumsViewModel(ObserveAlbums(media, revealedTags()), ObserveTrashCount(trash, revealedTags()))` |
| `feature/bin/BinViewModelTest.kt` | `ObservePagedTrash(trash),` | `ObservePagedTrash(trash, revealedTags()),` |
| `feature/search/SearchViewModelTest.kt` | `ObserveTagSearch(media),` | `ObserveTagSearch(media, revealedTags()),` |
| `feature/tags/TagManagerViewModelTest.kt` | `ObserveTagsWithCounts(tags),` | `ObserveTagsWithCounts(tags, revealedTags(tags = tags)),` |

- [ ] **Step 14: Repository and use-case tests for the private rule**

Append to `data/src/test/kotlin/com/syes/mgalery/data/media/RoomMediaRepositoryTest.kt`:

```kotlin
    @Test
    fun `positionOf hides a private picture until its tag is revealed`() = runTest {
        db.mediaDao().upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 200),
                mediaEntity(3, sortKey = 300),
            ),
        )
        val ana = db.tagDao().insert(TagEntity(name = "Ana", isPrivate = true))
        db.tagDao().assign(listOf(3), listOf(ana))

        assertNull(repository.positionOf(MediaFilter.All, 3))
        assertEquals(1, repository.positionOf(MediaFilter.All, 1))
        assertEquals(0, repository.positionOf(MediaFilter.All, 3, setOf(ana)))
        assertEquals(2, repository.positionOf(MediaFilter.All, 1, setOf(ana)))
    }

    @Test
    fun `private browsing positions are inclusive`() = runTest {
        db.mediaDao().upsert(listOf(mediaEntity(1, sortKey = 100), mediaEntity(2, sortKey = 200)))
        val ana = db.tagDao().insert(TagEntity(name = "Ana", isPrivate = true))
        db.tagDao().assign(listOf(2), listOf(ana))

        assertEquals(0, repository.positionOf(MediaFilter.Private(null), 2))
        assertEquals(0, repository.positionOf(MediaFilter.Private(ana), 2))
        assertNull(repository.positionOf(MediaFilter.Private(null), 1))
    }
```

Create `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/media/PrivateMediaUseCasesTest.kt`:

```kotlin
package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.testing.revealedTags
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrivateMediaUseCasesTest {

    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val tags = FakeTagRepository()
    private val ana = tags.add("Ana", isPrivate = true)
    private val media = FakeMediaRepository().apply {
        items.value = listOf(mediaItem(3), mediaItem(2), mediaItem(1))
        mediaTags[2] = setOf(ana.id)
        privateTagIds += ana.id
    }
    private val revealed = revealedTags(lock, selection, tags)

    @Test
    fun `positions and share uris skip a private picture until unlocked`() = runTest {
        selection.state.value = setOf(ana.id)
        val position = GetMediaPosition(media, revealed)
        val uris = GetMediaUris(media, revealed)

        assertNull(position(MediaFilter.All, 2))
        assertEquals(listOf(mediaItem(3).uri), uris(listOf(3L, 2L)))

        lock.set(LockState.UNLOCKED)
        assertEquals(1, position(MediaFilter.All, 2))
        assertEquals(listOf(mediaItem(3).uri, mediaItem(2).uri), uris(listOf(3L, 2L)))
    }

    @Test
    fun `private browsing ignores the lock`() = runTest {
        assertEquals(0, GetMediaPosition(media, revealed)(MediaFilter.Private(null), 2))
    }
}
```

- [ ] **Step 15: Run everything** — Gradle tool, one at a time: `:domain:test`, `:data:testDebugUnitTest`, `:app:testDebugUnitTest`. Expected: all PASS, `PrivateVisibilityTest` included (10 tests). If Room rejects `NOT IN (:revealedIds)` with an empty list at runtime, stop and report: SQLite allows an empty `IN ()` list and the empty-set rows of the parity test check it.

- [ ] **Step 16: ktlint and staging** — `ktlintFormat`, `ktlintCheck`; then
    ```
    git add data/src/test/kotlin/com/syes/mgalery/data/db/PrivateVisibilityTest.kt domain/src/test/kotlin/com/syes/mgalery/domain/usecase/media/PrivateMediaUseCasesTest.kt
    ```

### Task 4: Rebuild safety — carried tags (Room v5) and verified cursors

Decisions 12 and 13. After this task a private photo whose MediaStore ID changes keeps its private tags, and a partial-access sync can't vouch for rows it never saw.

**Files:**
- Modify: `data/.../db/Entities.kt`, `data/.../db/MediaDao.kt`, `data/.../db/VeilDatabase.kt`, `data/.../sync/SyncPlanner.kt`, `data/.../sync/SyncStateStore.kt`, `data/.../sync/MediaSyncer.kt`
- Generated: `data/schemas/com.syes.mgalery.data.db.VeilDatabase/5.json`
- Test (modify): `data/.../db/MediaDaoTest.kt`, `data/.../sync/MediaSyncerTest.kt`, `data/.../sync/DataStoreSyncStateStoreTest.kt`, `data/.../db/VeilDatabaseMigrationTest.kt`

- [ ] **Step 1: Write the failing DAO tests** — in `data/src/test/kotlin/com/syes/mgalery/data/db/MediaDaoTest.kt` add `import com.syes.mgalery.data.testing.PRIMARY` and append inside the class (before the `pageIds` helper):

```kotlin
    @Test
    fun `store keeps private tags on a reused ID and drops regular ones`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        val ana = tag("Ana", isPrivate = true, listOf(1))
        tag("Beach", isPrivate = false, listOf(1))

        dao.store(listOf(mediaEntity(1, size = 2_000)), verify = true)

        assertEquals(listOf(ana), tagIdsOf(1))
    }

    @Test
    fun `a verifying store carries tags to a later row with the same fingerprint`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        val ana = tag("Ana", isPrivate = true, listOf(1))

        dao.store(listOf(mediaEntity(1, size = 2_000)), verify = true)
        dao.store(listOf(mediaEntity(5)), verify = true)

        assertEquals(listOf(ana), tagIdsOf(5))
        assertEquals(
            listOf(CarriedTagEntity(PRIMARY, mediaFingerprint(1_000, 4_000, 3_000), ana)),
            dao.carriedTags(),
        )
    }

    @Test
    fun `a verifying store gives a new ID the tags of its indexed twin`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        val ana = tag("Ana", isPrivate = true, listOf(1))

        dao.store(listOf(mediaEntity(5)), verify = true)

        assertEquals(listOf(ana), tagIdsOf(5))
    }

    @Test
    fun `only verifying stores inherit, and never for empty files`() = runTest {
        dao.upsert(listOf(mediaEntity(1), mediaEntity(2, size = 0)))
        tag("Ana", isPrivate = true, listOf(1, 2))

        dao.store(listOf(mediaEntity(5)), verify = false)
        dao.store(listOf(mediaEntity(6, size = 0)), verify = true)

        assertEquals(emptyList<Long>(), tagIdsOf(5))
        assertEquals(emptyList<Long>(), tagIdsOf(6))
    }

    @Test
    fun `dropKeepingTags deletes rows and carries their tags`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        val ana = tag("Ana", isPrivate = true, listOf(1))

        dao.dropKeepingTags(listOf(1))

        assertEquals(null, dao.get(1))
        assertEquals(listOf(ana), dao.carriedTags().map { it.tagId })
        dao.forgetCarriedTags(PRIMARY)
        assertEquals(emptyList<CarriedTagEntity>(), dao.carriedTags())
    }

    private suspend fun tag(name: String, isPrivate: Boolean, mediaIds: List<Long>): Long {
        val tagId = db.tagDao().insert(TagEntity(name = name, isPrivate = isPrivate))
        db.tagDao().assign(mediaIds, listOf(tagId))
        return tagId
    }

    private suspend fun tagIdsOf(mediaId: Long): List<Long> =
        db.tagDao().tagsOf(mediaId, includeRegular = true, includePrivate = true).first()
            .map { it.id }
```

- [ ] **Step 2: Run them to see them fail** — `:data:testDebugUnitTest --tests com.syes.mgalery.data.db.MediaDaoTest`. Expected: compilation FAILS (`CarriedTagEntity`, `carriedTags`, `dropKeepingTags` unresolved).

- [ ] **Step 3: Schema v5** — in `data/.../db/Entities.kt` add the index to `MediaEntity`'s `indices` (the twin and carry lookups join on it):

```kotlin
    indices = [
        Index(value = ["isTrashed", "isAvailable", "sortKey"]),
        Index(value = ["bucketId"]),
        Index(value = ["volumeName"]),
        Index(value = ["volumeName", "fingerprint"]),
    ],
```

and append:

```kotlin
/**
 * Tags of a row a verifying sync dropped, kept by (volume, fingerprint) until the picture comes
 * back under another MediaStore ID (a rebuild), so a private photo never loses its private tag.
 * Forgotten once the volume completes a verifying sync with full access.
 */
@Entity(
    tableName = "carried_tags",
    primaryKeys = ["volumeName", "fingerprint", "tagId"],
    foreignKeys = [
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["tagId"])],
)
data class CarriedTagEntity(val volumeName: String, val fingerprint: String, val tagId: Long)
```

In `data/.../db/VeilDatabase.kt` add `CarriedTagEntity::class` to `entities` (after `MediaTagEntity::class`), set `version = 5`, and add to `autoMigrations`:

```kotlin
        AutoMigration(from = 4, to = 5),
```

- [ ] **Step 4: `MediaDao.store` and the carry queries** — in `data/.../db/MediaDao.kt` replace the `store` function (KDoc included) with:

```kotlin
    /**
     * Writes MediaStore rows. A row whose ID is indexed for another volume, or (with [verify])
     * with another fingerprint, may be another picture reusing the ID: the old row is deleted
     * first, so its favorite, trash-log entry and regular tags cascade instead of moving. Its
     * **private** tags stay on the ID: an edit and a reuse look alike, and hiding a picture is the
     * safe mistake.
     *
     * With [verify] (a volume whose cursor doesn't vouch for the MediaStore version) dropped rows'
     * tags are carried first, and every row written under a new or reused ID inherits the tags
     * carried for its fingerprint plus those of another indexed row with its fingerprint on its
     * volume (the old row of a picture whose ID changed, still indexed while the scan runs).
     * [rows] stay within one sync batch (≤ 500), far below SQLite's parameter limit.
     */
    @Transaction
    suspend fun store(rows: List<MediaEntity>, verify: Boolean) {
        if (rows.isEmpty()) return
        val known = identities(rows.map { it.id }).associateBy { it.id }
        val reused = rows.filter { row ->
            val old = known[row.id] ?: return@filter false
            old.volumeName != row.volumeName || (verify && old.fingerprint != row.fingerprint)
        }.map { it.id }
        val keptPrivate = if (reused.isEmpty()) emptyList() else privateTagsOf(reused)
        if (reused.isNotEmpty()) {
            if (verify) carryTags(reused)
            delete(reused)
        }
        upsert(rows)
        if (keptPrivate.isNotEmpty()) insertMediaTags(keptPrivate)
        if (verify) {
            val fresh = rows.filter { it.id !in known }.map { it.id } + reused
            if (fresh.isNotEmpty()) {
                inheritCarriedTags(fresh)
                inheritTwinTags(fresh)
            }
        }
    }

    @Query(
        "SELECT mt.mediaId, mt.tagId FROM media_tags mt JOIN tags t ON t.id = mt.tagId " +
            "WHERE mt.mediaId IN (:ids) AND t.isPrivate = 1",
    )
    suspend fun privateTagsOf(ids: List<Long>): List<MediaTagEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMediaTags(rows: List<MediaTagEntity>)

    // Zero-byte rows (pending or broken files) share one fingerprint: they never carry or inherit.
    @Query(
        "INSERT OR IGNORE INTO carried_tags (volumeName, fingerprint, tagId) " +
            "SELECT m.volumeName, m.fingerprint, mt.tagId FROM media m " +
            "JOIN media_tags mt ON mt.mediaId = m.id WHERE m.id IN (:ids) AND m.size > 0",
    )
    suspend fun carryTags(ids: List<Long>)

    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT n.id, c.tagId " +
            "FROM media n JOIN carried_tags c ON c.volumeName = n.volumeName " +
            "AND c.fingerprint = n.fingerprint WHERE n.id IN (:ids) AND n.size > 0",
    )
    suspend fun inheritCarriedTags(ids: List<Long>)

    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT n.id, mt.tagId " +
            "FROM media n JOIN media d ON d.volumeName = n.volumeName " +
            "AND d.fingerprint = n.fingerprint AND d.id != n.id " +
            "JOIN media_tags mt ON mt.mediaId = d.id WHERE n.id IN (:ids) AND n.size > 0",
    )
    suspend fun inheritTwinTags(ids: List<Long>)

    /** Deletes rows a verifying sync no longer finds, keeping their tags for a later match. */
    @Transaction
    suspend fun dropKeepingTags(ids: List<Long>) {
        carryTags(ids)
        delete(ids)
    }

    @Query("DELETE FROM carried_tags WHERE volumeName = :volume")
    suspend fun forgetCarriedTags(volume: String)

    @Query("SELECT * FROM carried_tags ORDER BY tagId")
    suspend fun carriedTags(): List<CarriedTagEntity>
```

- [ ] **Step 5: Run the DAO tests** — `:data:testDebugUnitTest --tests com.syes.mgalery.data.db.MediaDaoTest`. Expected: PASS. Room generates `data/schemas/com.syes.mgalery.data.db.VeilDatabase/5.json`.

- [ ] **Step 6: Write the failing store and syncer tests**

Replace `data/src/test/kotlin/com/syes/mgalery/data/sync/DataStoreSyncStateStoreTest.kt`:

```kotlin
package com.syes.mgalery.data.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.syes.mgalery.domain.model.MediaAccess
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreSyncStateStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `empty by default`() = runTest {
        assertEquals(
            SyncState(access = null, cursors = emptyMap()),
            DataStoreSyncStateStore(dataStore()).read(),
        )
    }

    @Test
    fun `round-trips access and cursors, even when a version contains the separator`() = runTest {
        val store = DataStoreSyncStateStore(dataStore())
        val state = SyncState(
            access = MediaAccess.PARTIAL,
            cursors = mapOf(
                "external_primary" to VolumeCursor(version = "a|b", generation = 12),
                "1234-5678" to VolumeCursor(version = "x", generation = 3, verified = false),
            ),
        )
        store.write(state)
        assertEquals(state, store.read())
    }

    @Test
    fun `cursors from before M4 count as verified only after a full-access sync`() = runTest {
        val dataStore = dataStore()
        val store = DataStoreSyncStateStore(dataStore)
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("sync_access")] = "PARTIAL"
            prefs[LEGACY] = setOf("external_primary|v1|12")
        }
        assertEquals(
            VolumeCursor("v1", 12, verified = false),
            store.read().cursors["external_primary"],
        )

        dataStore.edit { it[stringPreferencesKey("sync_access")] = "FULL" }
        assertEquals(
            VolumeCursor("v1", 12, verified = true),
            store.read().cursors["external_primary"],
        )

        store.write(store.read())
        assertNull(dataStore.data.first()[LEGACY])
        assertEquals(
            VolumeCursor("v1", 12, verified = true),
            store.read().cursors["external_primary"],
        )
    }

    private fun TestScope.dataStore(): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = backgroundScope,
        produceFile = { File(tmp.root, "sync.preferences_pb") },
    )

    private companion object {
        val LEGACY = stringSetPreferencesKey("sync_cursors")
    }
}
```

In `data/src/test/kotlin/com/syes/mgalery/data/sync/MediaSyncerTest.kt` add the imports

```kotlin
import com.syes.mgalery.data.db.CarriedTagEntity
import com.syes.mgalery.data.db.TagEntity
import kotlinx.coroutines.flow.first
```

and append inside the class:

```kotlin
    @Test
    fun `a private photo whose ID changes in a rebuild keeps its private tag`() = runTest {
        source.add(mediaRow(1), mediaRow(2, size = 2_000))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        // The rebuilt MediaStore gives the same file the ID 7.
        source.mounted[PRIMARY] = "v2"
        source.remove(1)
        source.add(mediaRow(7))

        syncer.sync()

        assertNull(dao.get(1))
        assertEquals(setOf(ana), tagIdsOf(7))
        assertEquals(emptyList<CarriedTagEntity>(), dao.carriedTags())
    }

    @Test
    fun `an ID reused by another file keeps its private tag, and the photo's new ID too`() =
        runTest {
            source.add(mediaRow(1))
            syncer.sync()
            val ana = tag("Ana", isPrivate = true, mediaId = 1)
            val beach = tag("Beach", isPrivate = false, mediaId = 1)
            source.mounted[PRIMARY] = "v2"
            source.add(mediaRow(1, size = 2_000), mediaRow(7))

            syncer.sync()

            // The other file is hidden (the safe mistake); the photo keeps every tag.
            assertEquals(setOf(ana), tagIdsOf(1))
            assertEquals(setOf(ana, beach), tagIdsOf(7))
        }

    @Test
    fun `a partial-access rebuild leaves the cursor unverified until full access`() = runTest {
        source.add(mediaRow(1), mediaRow(2, size = 2_000))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        // ID 1 now holds another file; the photo is 7, outside the partial selection.
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(1, size = 3_000), mediaRow(7))
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(1L, 2L)

        syncer.sync()

        assertEquals(false, stateStore.state.cursors.getValue(PRIMARY).verified)
        assertNull(dao.get(7))

        access.current = MediaAccess.FULL
        source.selected = null
        syncer.sync()

        assertEquals(setOf(ana), tagIdsOf(7))
        assertEquals(true, stateStore.state.cursors.getValue(PRIMARY).verified)
        assertEquals(emptyList<CarriedTagEntity>(), dao.carriedTags())
    }

    @Test
    fun `refresh after a rebuild keeps the tags of a picture that is gone`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val ana = tag("Ana", isPrivate = true, mediaId = 1)
        source.mounted[PRIMARY] = "v2"
        source.remove(1)

        assertTrue(syncer.refresh(listOf(1)))
        assertNull(dao.get(1))

        source.add(mediaRow(7))
        syncer.sync()
        assertEquals(setOf(ana), tagIdsOf(7))
    }

    @Test
    fun `a normal sync never copies tags to a new picture`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        tag("Ana", isPrivate = true, mediaId = 1)
        // Another app copies the file: same size and pixels, new ID.
        source.add(mediaRow(7, generation = 10))

        syncer.sync()

        assertEquals(emptySet<Long>(), tagIdsOf(7))
    }

    private suspend fun tag(name: String, isPrivate: Boolean, mediaId: Long): Long {
        val tagId = db.tagDao().insert(TagEntity(name = name, isPrivate = isPrivate))
        db.tagDao().assign(listOf(mediaId), listOf(tagId))
        return tagId
    }

    private suspend fun tagIdsOf(mediaId: Long): Set<Long> =
        db.tagDao().tagsOf(mediaId, includeRegular = true, includePrivate = true).first()
            .mapTo(HashSet()) { it.id }
```

Append to `data/src/test/kotlin/com/syes/mgalery/data/db/VeilDatabaseMigrationTest.kt` (inside the class, before `withLatest`):

```kotlin
    @Test
    fun `version 4 migrates to 5 with an empty carry-over table`() = runTest {
        createDatabase(version = 4) {
            execSQL(insertMedia(id = 1))
            execSQL("INSERT INTO tags (id, name, isPrivate, isBuiltIn) VALUES (1, 'Private', 1, 1)")
            execSQL("INSERT INTO media_tags (mediaId, tagId) VALUES (1, 1)")
        }

        withLatest { db ->
            val dao = db.mediaDao()
            assertEquals(emptyList<CarriedTagEntity>(), dao.carriedTags())
            assertEquals(
                listOf(1L),
                db.tagDao().tagsOf(1, includeRegular = true, includePrivate = true).first()
                    .map { it.id },
            )
            dao.dropKeepingTags(listOf(1))
            assertEquals(listOf(1L), dao.carriedTags().map { it.tagId })
        }
    }
```

- [ ] **Step 7: Run them to see them fail** — `:data:testDebugUnitTest --tests com.syes.mgalery.data.sync.*`. Expected: compilation FAILS (`VolumeCursor.verified`).

- [ ] **Step 8: `VolumeCursor.verified`** — in `data/.../sync/SyncPlanner.kt` replace `VolumeCursor`:

```kotlin
/**
 * Per-volume progress: the MediaStore version and the highest generation already mirrored.
 * [verified]: every row of the volume was checked against its fingerprint for this version. A
 * verifying sync under partial access can't see rows outside the selection, so it isn't.
 */
data class VolumeCursor(val version: String, val generation: Long, val verified: Boolean = true)
```

- [ ] **Step 9: Cursor persistence** — in `data/.../sync/SyncStateStore.kt` replace `DataStoreSyncStateStore`:

```kotlin
class DataStoreSyncStateStore @Inject constructor(private val dataStore: DataStore<Preferences>) :
    SyncStateStore {

    override suspend fun read(): SyncState {
        val prefs = dataStore.data.first()
        val access = prefs[ACCESS]?.let { name ->
            MediaAccess.entries.firstOrNull { it.name == name }
        }
        val stored = prefs[CURSORS]
        val cursors = if (stored != null) {
            stored.mapNotNull(::decode).toMap()
        } else {
            // M3 cursors have no flag: only a sync with full access could have checked every row.
            prefs[LEGACY_CURSORS].orEmpty().mapNotNull(::decodeLegacy).toMap()
                .mapValues { (_, cursor) -> cursor.copy(verified = access == MediaAccess.FULL) }
        }
        return SyncState(access, cursors)
    }

    override suspend fun write(state: SyncState) {
        dataStore.edit { prefs ->
            val access = state.access
            if (access == null) prefs.remove(ACCESS) else prefs[ACCESS] = access.name
            prefs[CURSORS] =
                state.cursors.map { (volume, cursor) -> encode(volume, cursor) }.toSet()
            prefs.remove(LEGACY_CURSORS)
        }
    }

    private companion object {
        val ACCESS = stringPreferencesKey("sync_access")
        val CURSORS = stringSetPreferencesKey("sync_cursors_v2")
        val LEGACY_CURSORS = stringSetPreferencesKey("sync_cursors")

        // "volume|version|generation|1" (verified) or "…|0".
        fun encode(volume: String, cursor: VolumeCursor) =
            "$volume|${cursor.version}|${cursor.generation}|${if (cursor.verified) 1 else 0}"

        fun decode(raw: String): Pair<String, VolumeCursor>? {
            val flagAt = raw.lastIndexOf('|')
            if (flagAt <= 0) return null
            val verified = when (raw.substring(flagAt + 1)) {
                "1" -> true
                "0" -> false
                else -> return null
            }
            return decodeLegacy(raw.substring(0, flagAt))
                ?.let { (volume, cursor) -> volume to cursor.copy(verified = verified) }
        }

        // "volume|version|generation". Volume names never contain '|'; versions are opaque, so
        // split on the first and last.
        fun decodeLegacy(raw: String): Pair<String, VolumeCursor>? {
            val first = raw.indexOf('|')
            val last = raw.lastIndexOf('|')
            if (first <= 0 || last <= first) return null
            val generation = raw.substring(last + 1).toLongOrNull() ?: return null
            return raw.substring(0, first) to
                VolumeCursor(raw.substring(first + 1, last), generation)
        }
    }
}
```

- [ ] **Step 10: `MediaSyncer`** — in `data/.../sync/MediaSyncer.kt`:

(a) In the class KDoc, replace the bullet that starts with "- Keeps app data on the right picture" with:

```kotlin
 * - Keeps app data on the right picture: an indexed ID that comes back on another volume, or with
 *   another fingerprint on a volume whose cursor doesn't vouch for the MediaStore version, may be
 *   another picture reusing the ID. Its old row is deleted first, so favorites, trash-log entries
 *   and regular tags cascade instead of moving; private tags stay on the ID. Vouched volumes never
 *   compare fingerprints: an edit made by another app keeps the picture's tags.
 * - Keeps private photos private across a MediaStore rebuild: while verifying, dropped rows' tags
 *   are carried by fingerprint and inherited by the picture's new ID (`MediaDao.store`). They are
 *   forgotten once the volume completes a verifying sync with full access, which is also the only
 *   sync that writes a verified cursor.
```

(b) In `sync()`, replace `put(volume, VolumeCursor(version, generation))` with:

```kotlin
                        // Under partial access a verifying sync can't see rows outside the
                        // selection: the next sync verifies again.
                        val verified = !verify || access == MediaAccess.FULL
                        put(volume, VolumeCursor(version, generation, verified))
```

(c) In `refresh()`, replace

```kotlin
                if (access == MediaAccess.FULL) {
                    gone.chunked(SQL_CHUNK).forEach { dao.delete(it) }
```

with

```kotlin
                if (access == MediaAccess.FULL) {
                    // While verifying, a gone row may be a picture whose ID changed: keep its tags.
                    gone.chunked(SQL_CHUNK).forEach {
                        if (verify) dao.dropKeepingTags(it) else dao.delete(it)
                    }
```

(d) In `forgetLogsOfChangedVolumes`, replace `if (!previous.vouchesFor(volume, version))` with `if (!previous.versionMatches(volume, version))`, and replace its KDoc's last sentence with "Only a stored cursor with the current version keeps the log (Veil only trashes rows it can see, and `refresh` re-reads them)."

(e) In `syncVolume`, replace

```kotlin
        if (access == MediaAccess.FULL) {
            // Gone from MediaStore: drop the rows (favorites, trash log and tags cascade).
            missing.chunked(SQL_CHUNK).forEach { dao.delete(it) }
            dao.markVolumeAvailable(volume)
```

with

```kotlin
        if (access == MediaAccess.FULL) {
            // Gone from MediaStore: drop the rows (favorites, trash log and tags cascade). A
            // verifying scan already stored every present row, so a moved picture has inherited.
            missing.chunked(SQL_CHUNK).forEach { dao.delete(it) }
            dao.markVolumeAvailable(volume)
            // Every present row was checked: carried tags nobody matched belong to gone pictures.
            if (verify) dao.forgetCarriedTags(volume)
```

(f) Replace the `vouchesFor` helper at the end with:

```kotlin
    /** A cursor for the current version, verified: fingerprints needn't be compared. */
    private fun SyncState.vouchesFor(volume: String, version: String): Boolean =
        cursors[volume]?.let { it.version == version && it.verified } == true

    private fun SyncState.versionMatches(volume: String, version: String): Boolean =
        cursors[volume]?.version == version
```

- [ ] **Step 11: Run the data tests** — `:data:testDebugUnitTest`. Expected: all PASS (existing syncer tests unchanged: full-access cursors keep `verified = true`, the default).

- [ ] **Step 12: Whole build** — `:domain:test`, then `:app:testDebugUnitTest`. Expected: PASS.

- [ ] **Step 13: ktlint and staging** — `ktlintFormat`, `ktlintCheck`; then
    ```
    git add data/schemas/com.syes.mgalery.data.db.VeilDatabase/5.json
    ```

- [ ] **Checkpoint A (user commits)** — stop. Report the test counts and tell the user Phase A is ready to commit (new files are staged; modified files are not). Suggested message: `feat(m4): strict private visibility, reveal selection and rebuild-safe private tags`.

---

## Phase B — Veil: lock, unlock and the strict filter in the UI

### Task 5: Biometric prompt, device security, privacy locals and app-level messages

Infrastructure only; Task 6 wires it into Veil and Task 10 into Veil Keys.

**Files:**
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/values/strings.xml`
- Create: `app/src/main/java/com/syes/mgalery/core/privacy/DeviceSecurity.kt`, `.../core/privacy/UnlockPrompt.kt`, `.../core/privacy/PrivacyLocals.kt`, `.../core/privacy/PrivacyMode.kt`, `.../core/ui/AppMessages.kt`, `.../di/PrivacyModule.kt`
- Test: `app/src/test/java/com/syes/mgalery/core/privacy/UnlockErrorTest.kt`, `app/src/test/java/com/syes/mgalery/core/ui/AppMessagesTest.kt`

- [ ] **Step 1: Dependency and permission**

In `gradle/libs.versions.toml` add under `[versions]` (after `exifinterface`):

```toml
biometric = "1.4.0"
```

and under `[libraries]` (after `androidx-exifinterface`):

```toml
androidx-biometric = { group = "androidx.biometric", name = "biometric", version.ref = "biometric" }
```

In `app/build.gradle.kts` add after `implementation(libs.androidx.fragment.ktx)`:

```kotlin
    implementation(libs.androidx.biometric)
```

In `app/src/main/AndroidManifest.xml` add after the `ACCESS_MEDIA_LOCATION` permission:

```xml
    <!-- Unlocking Veil and opening Veil Keys (BiometricPrompt, device credential fallback). -->
    <uses-permission android:name="android.permission.USE_BIOMETRIC" />
```

- [ ] **Step 2: Strings** — in `app/src/main/res/values/strings.xml` add before `<!-- Settings -->`:

```xml
    <!-- Private -->
    <string name="private_badge">Private</string>
    <string name="lock_button_locked">Show private photos</string>
    <plurals name="lock_button_unlocked">
        <item quantity="one">Hide private photos (%d tag shown)</item>
        <item quantity="other">Hide private photos (%d tags shown)</item>
    </plurals>
    <string name="unlock_veil_title">Show private photos</string>
    <string name="no_screen_lock">Set a screen lock to use Private tags</string>
    <string name="message_nothing_revealed">Unlocked. Turn on private tags in Veil Keys to show their photos here.</string>
    <string name="message_hidden_by_tag">Hidden by “%1$s”. Turn it on in Veil Keys to see these photos.</string>
```

- [ ] **Step 3: Write the failing tests**

`app/src/test/java/com/syes/mgalery/core/privacy/UnlockErrorTest.kt`:

```kotlin
package com.syes.mgalery.core.privacy

import androidx.biometric.BiometricPrompt
import org.junit.Assert.assertEquals
import org.junit.Test

class UnlockErrorTest {

    @Test
    fun `dismissals are silent`() {
        listOf(
            BiometricPrompt.ERROR_USER_CANCELED,
            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
            BiometricPrompt.ERROR_CANCELED,
        ).forEach { code ->
            assertEquals(UnlockResult.Cancelled, unlockError(code, "Cancelled"))
        }
    }

    @Test
    fun `lockout and other errors show the system message`() {
        assertEquals(
            UnlockResult.Failed("Too many attempts. Try again later."),
            unlockError(BiometricPrompt.ERROR_LOCKOUT, "Too many attempts. Try again later."),
        )
        assertEquals(
            UnlockResult.Failed("No PIN"),
            unlockError(BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL, "No PIN"),
        )
    }
}
```

`app/src/test/java/com/syes/mgalery/core/ui/AppMessagesTest.kt`:

```kotlin
package com.syes.mgalery.core.ui

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class AppMessagesTest {

    @Test
    fun `messages posted before anyone listens are kept in order`() = runTest {
        val messages = AppMessages()
        messages.post(AppMessage.NoScreenLock)
        messages.post(AppMessage.HiddenByPrivateTag("Ana"))

        assertEquals(AppMessage.NoScreenLock, messages.messages.first())
        assertEquals(AppMessage.HiddenByPrivateTag("Ana"), messages.messages.first())
    }
}
```

- [ ] **Step 4: Run them to see them fail** — `:app:testDebugUnitTest --tests com.syes.mgalery.core.privacy.* --tests com.syes.mgalery.core.ui.*`. Expected: compilation FAILS.

- [ ] **Step 5: Privacy core**

`app/src/main/java/com/syes/mgalery/core/privacy/DeviceSecurity.kt`:

```kotlin
package com.syes.mgalery.core.privacy

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Spec §3.6: a strong biometric (fingerprint) first, the device PIN / pattern as fallback. */
const val UNLOCK_AUTHENTICATORS = BIOMETRIC_STRONG or DEVICE_CREDENTIAL

/** Spec §3.4, §7: without a secure lock screen private features stay off. */
fun interface DeviceSecurity {
    fun canUnlock(): Boolean
}

class BiometricDeviceSecurity @Inject constructor(
    @ApplicationContext private val context: Context,
) : DeviceSecurity {
    override fun canUnlock(): Boolean =
        BiometricManager.from(context).canAuthenticate(UNLOCK_AUTHENTICATORS) ==
            BiometricManager.BIOMETRIC_SUCCESS
}
```

`app/src/main/java/com/syes/mgalery/core/privacy/UnlockPrompt.kt`:

```kotlin
package com.syes.mgalery.core.privacy

import androidx.activity.compose.LocalActivity
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

sealed interface UnlockResult {
    data object Success : UnlockResult

    /** Dismissed by the user or the system (e.g. the app left): nothing to say. */
    data object Cancelled : UnlockResult

    /** Lockout or another error; [message] is the system's own text (spec §3.6, §7). */
    data class Failed(val message: String) : UnlockResult
}

/** What a BiometricPrompt error means for the user. */
fun unlockError(errorCode: Int, message: CharSequence): UnlockResult = when (errorCode) {
    BiometricPrompt.ERROR_USER_CANCELED,
    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
    BiometricPrompt.ERROR_CANCELED,
    -> UnlockResult.Cancelled

    else -> UnlockResult.Failed(message.toString())
}

/**
 * Shows BiometricPrompt over this activity (strong biometric or device credential). Built per
 * request: a result lost to a rotation just leaves the app locked. A non-matching finger keeps the
 * prompt open (`onAuthenticationFailed` is not an outcome).
 */
fun FragmentActivity.showUnlockPrompt(title: String, onResult: (UnlockResult) -> Unit) {
    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            onResult(UnlockResult.Success)
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            onResult(unlockError(errorCode, errString))
        }
    }
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setAllowedAuthenticators(UNLOCK_AUTHENTICATORS)
        .build()
    BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback).authenticate(info)
}

/** A launcher for [showUnlockPrompt] on the current (Fragment)activity. */
@Composable
fun rememberUnlockPrompt(title: String, onResult: (UnlockResult) -> Unit): () -> Unit {
    val activity = LocalActivity.current as? FragmentActivity
    val currentOnResult by rememberUpdatedState(onResult)
    return remember(activity, title) {
        { activity?.showUnlockPrompt(title) { currentOnResult(it) } }
    }
}
```

`app/src/main/java/com/syes/mgalery/core/privacy/PrivacyLocals.kt`:

```kotlin
package com.syes.mgalery.core.privacy

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * True while a private photo must never be drawn (Veil locked), even from a page loaded before
 * the lock. `MainActivity` provides Veil's lock; Veil Keys provides false. Safe default: true.
 */
val LocalHidePrivate = compositionLocalOf { true }

/**
 * Called right before the app hands the screen to another app (Sharesheet, Open in Maps). Veil
 * locks there (spec §3.4); Veil Keys relocks in `onStop` anyway, so it keeps the default no-op.
 */
val LocalOnLeavingApp = staticCompositionLocalOf<() -> Unit> { {} }
```

`app/src/main/java/com/syes/mgalery/core/privacy/PrivacyMode.kt`:

```kotlin
package com.syes.mgalery.core.privacy

/** Which app a shared screen runs in. */
enum class PrivacyMode {
    /** Veil: the strict rule, private tags only while unlocked (spec §3.4). */
    VEIL,

    /** Veil Keys: behind its own gate, every tag and every private photo (spec §3.5). */
    KEYS,
}
```

`app/src/main/java/com/syes/mgalery/core/ui/AppMessages.kt`:

```kotlin
package com.syes.mgalery.core.ui

import android.content.res.Resources
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** Messages that outlive the screen that caused them (a sheet that closed, a lock change). */
sealed interface AppMessage {
    data object NoScreenLock : AppMessage

    data object NothingRevealed : AppMessage

    data class UnlockFailed(val message: String) : AppMessage

    data class HiddenByPrivateTag(val tagName: String) : AppMessage
}

@Singleton
class AppMessages @Inject constructor() {
    private val channel = Channel<AppMessage>(Channel.BUFFERED)

    /** One collector at a time: the started activity's [AppMessageHost]. */
    val messages: Flow<AppMessage> = channel.receiveAsFlow()

    fun post(message: AppMessage) {
        channel.trySend(message)
    }
}

/** Shows [messages] as snackbars; the newest replaces the one on screen. */
@Composable
fun AppMessageHost(messages: Flow<AppMessage>, modifier: Modifier = Modifier) {
    val hostState = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    CollectEffects(messages) { message ->
        val text = message.text(resources)
        hostState.currentSnackbarData?.dismiss()
        scope.launch { hostState.showSnackbar(text) }
    }
    SnackbarHost(hostState, modifier)
}

private fun AppMessage.text(resources: Resources): String = when (this) {
    AppMessage.NoScreenLock -> resources.getString(R.string.no_screen_lock)
    AppMessage.NothingRevealed -> resources.getString(R.string.message_nothing_revealed)
    is AppMessage.UnlockFailed -> message
    is AppMessage.HiddenByPrivateTag -> resources.getString(R.string.message_hidden_by_tag, tagName)
}
```

`app/src/main/java/com/syes/mgalery/di/PrivacyModule.kt`:

```kotlin
package com.syes.mgalery.di

import com.syes.mgalery.core.privacy.BiometricDeviceSecurity
import com.syes.mgalery.core.privacy.DeviceSecurity
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class PrivacyModule {
    @Binds
    abstract fun bindDeviceSecurity(impl: BiometricDeviceSecurity): DeviceSecurity
}
```

- [ ] **Step 6: Run the tests and a build** — `:app:testDebugUnitTest`, then `:app:assembleDebug`. Expected: PASS / BUILD SUCCESSFUL (the new library resolves; the unused bindings are fine for Hilt).

- [ ] **Step 7: ktlint and staging** — `ktlintFormat`, `ktlintCheck`; then
    ```
    git add app/src/main/java/com/syes/mgalery/core/privacy/DeviceSecurity.kt app/src/main/java/com/syes/mgalery/core/privacy/UnlockPrompt.kt app/src/main/java/com/syes/mgalery/core/privacy/PrivacyLocals.kt app/src/main/java/com/syes/mgalery/core/privacy/PrivacyMode.kt app/src/main/java/com/syes/mgalery/core/ui/AppMessages.kt app/src/main/java/com/syes/mgalery/di/PrivacyModule.kt app/src/test/java/com/syes/mgalery/core/privacy/UnlockErrorTest.kt app/src/test/java/com/syes/mgalery/core/ui/AppMessagesTest.kt
    ```

### Task 6: Veil's lock — Home lock button, auto-lock, leave-lock, message host

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/designsystem/component/LockButton.kt`
- Modify: `app/.../AppShellViewModel.kt`, `app/.../MainActivity.kt`, `app/.../navigation/VeilNavigation.kt`, `app/.../feature/home/{HomeContract,HomeViewModel,HomeScreen}.kt`, `app/.../core/share/ShareImages.kt`, `app/.../feature/details/DetailsSheet.kt`
- Test (modify): `app/src/test/java/com/syes/mgalery/feature/home/HomeViewModelTest.kt`

- [ ] **Step 1: Write the failing ViewModel tests** — in `HomeViewModelTest.kt`:
  - add the imports

```kotlin
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.privacy.LockVeil
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.privacy.UnlockVeil
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
```

  - replace the `viewModel()` helper with:

```kotlin
    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val tags = FakeTagRepository()
    private val appMessages = AppMessages()
    private var secure = true

    private fun viewModel() = HomeViewModel(
        GetMediaAccess(access),
        SyncMedia(media),
        ObserveLockState(lock),
        revealedTags(lock, selection, tags),
        UnlockVeil(lock),
        LockVeil(lock),
        DeviceSecurity { secure },
        appMessages,
    )
```

  - append:

```kotlin
    @Test
    fun `the lock asks for biometrics on a secure device`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.LockClicked)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }

    @Test
    fun `without a screen lock the lock explains and stays locked`() = runTest {
        secure = false
        viewModel().onIntent(Intent.LockClicked)

        assertEquals(AppMessage.NoScreenLock, appMessages.messages.first())
        assertEquals(LockState.LOCKED, lock.state.value)
    }

    @Test
    fun `a successful unlock reveals the selection and counts it`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))

        assertEquals(LockState.UNLOCKED, lock.state.value)
        assertTrue(viewModel.state.value.unlocked)
        assertEquals(1, viewModel.state.value.revealedCount)
    }

    @Test
    fun `unlocking with nothing selected says where to choose`() = runTest {
        viewModel().onIntent(Intent.UnlockFinished(UnlockResult.Success))

        assertEquals(AppMessage.NothingRevealed, appMessages.messages.first())
    }

    @Test
    fun `a failed unlock shows the system message and stays locked`() = runTest {
        viewModel().onIntent(Intent.UnlockFinished(UnlockResult.Failed("Too many attempts")))

        assertEquals(AppMessage.UnlockFailed("Too many attempts"), appMessages.messages.first())
        assertEquals(LockState.LOCKED, lock.state.value)
    }

    @Test
    fun `a cancelled unlock stays locked`() = runTest {
        viewModel().onIntent(Intent.UnlockFinished(UnlockResult.Cancelled))

        assertEquals(LockState.LOCKED, lock.state.value)
    }

    @Test
    fun `the button locks an unlocked Veil at once`() = runTest {
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.LockClicked)

        assertEquals(LockState.LOCKED, lock.state.value)
        assertFalse(viewModel.state.value.unlocked)
    }
```

- [ ] **Step 2: Run them to see them fail** — `:app:testDebugUnitTest --tests com.syes.mgalery.feature.home.HomeViewModelTest`. Expected: compilation FAILS.

- [ ] **Step 3: Contract and ViewModel**

Replace `app/src/main/java/com/syes/mgalery/feature/home/HomeContract.kt`:

```kotlin
package com.syes.mgalery.feature.home

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.domain.model.MediaAccess

object HomeContract {
    /**
     * [access] is null until the first resume. [unlocked] / [revealedCount]: Veil's lock and how
     * many private tags it shows (the top-bar lock, spec §6.4).
     */
    data class State(
        val access: MediaAccess? = null,
        val permanentlyDenied: Boolean = false,
        val unlocked: Boolean = false,
        val revealedCount: Int = 0,
    ) : UiState

    sealed interface Intent : UiIntent {
        data object Resumed : Intent
        data object GrantAccessClicked : Intent
        data class PermissionResult(val permanentlyDenied: Boolean) : Intent

        /** 🔒 / 🔓 in the top bar. */
        data object LockClicked : Intent

        data class UnlockFinished(val result: UnlockResult) : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestPhotosPermission : Effect
        data object OpenAppSettings : Effect

        /** Show BiometricPrompt (spec §3.4, §3.6). */
        data object RequestUnlock : Effect
    }
}
```

Replace `app/src/main/java/com/syes/mgalery/feature/home/HomeViewModel.kt`:

```kotlin
package com.syes.mgalery.feature.home

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.media.SyncMedia
import com.syes.mgalery.domain.usecase.privacy.LockVeil
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import com.syes.mgalery.domain.usecase.privacy.UnlockVeil
import com.syes.mgalery.feature.home.HomeContract.Effect
import com.syes.mgalery.feature.home.HomeContract.Intent
import com.syes.mgalery.feature.home.HomeContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val getMediaAccess: GetMediaAccess,
    private val syncMedia: SyncMedia,
    observeLockState: ObserveLockState,
    private val observeRevealedTags: ObserveRevealedTags,
    private val unlockVeil: UnlockVeil,
    private val lockVeil: LockVeil,
    private val deviceSecurity: DeviceSecurity,
    private val appMessages: AppMessages,
) : MviViewModel<State, Intent, Effect>(State()) {

    private val lockState = observeLockState()

    init {
        // Read it now: Home is only RESUMED after its enter transition, and must not fade in blank.
        refreshAccess()
        combine(lockState, observeRevealedTags()) { lock, revealed ->
            (lock == LockState.UNLOCKED) to revealed.size
        }
            .onEach { (unlocked, count) ->
                reduce { copy(unlocked = unlocked, revealedCount = count) }
            }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.Resumed -> refreshAccess()

            Intent.GrantAccessClicked ->
                emit(
                    if (currentState.permanentlyDenied) {
                        Effect.OpenAppSettings
                    } else {
                        Effect.RequestPhotosPermission
                    },
                )

            is Intent.PermissionResult -> onPermissionResult(intent.permanentlyDenied)

            Intent.LockClicked -> when {
                lockState.value == LockState.UNLOCKED -> lockVeil()

                // Spec §7: private features need a secure lock screen.
                !deviceSecurity.canUnlock() -> appMessages.post(AppMessage.NoScreenLock)

                else -> emit(Effect.RequestUnlock)
            }

            is Intent.UnlockFinished -> onUnlockFinished(intent.result)
        }
    }

    private fun onUnlockFinished(result: UnlockResult) {
        when (result) {
            UnlockResult.Success -> {
                unlockVeil()
                viewModelScope.launch {
                    if (observeRevealedTags.current().isEmpty()) {
                        appMessages.post(AppMessage.NothingRevealed)
                    }
                }
            }

            UnlockResult.Cancelled -> Unit

            // Lockout or another error: the system's message, and nothing is revealed.
            is UnlockResult.Failed -> appMessages.post(AppMessage.UnlockFailed(result.message))
        }
    }

    /** The dialog or "Select photos" picker may change the selection without changing the level. */
    private fun onPermissionResult(permanentlyDenied: Boolean) {
        val access = getMediaAccess()
        reduce {
            copy(
                access = access,
                permanentlyDenied =
                    permanentlyDenied && access == MediaAccess.NONE,
            )
        }
        if (access != MediaAccess.NONE) viewModelScope.launch { syncMedia() }
    }

    /**
     * Access changes outside the app (Settings, the partial picker): re-read it and re-sync when
     * it changed.
     */
    private fun refreshAccess() {
        val access = getMediaAccess()
        if (access == currentState.access) return
        reduce {
            copy(
                access = access,
                permanentlyDenied = permanentlyDenied && access == MediaAccess.NONE,
            )
        }
        if (access != MediaAccess.NONE) viewModelScope.launch { syncMedia() }
    }
}
```

- [ ] **Step 4: Run the Home tests** — `:app:testDebugUnitTest --tests com.syes.mgalery.feature.home.HomeViewModelTest`. Expected: PASS (existing 7 + 7 new).

- [ ] **Step 5: Lock button** — create `app/src/main/java/com/syes/mgalery/designsystem/component/LockButton.kt`:

```kotlin
package com.syes.mgalery.designsystem.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme

/**
 * Veil's top-bar lock (spec §6.2, §6.4): 🔒 while locked, 🔓 in the primary colour while
 * unlocked, with a badge counting the revealed private tags. The icon morphs on every change.
 */
@Composable
fun LockButton(
    unlocked: Boolean,
    revealedCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = if (unlocked) {
        pluralStringResource(R.plurals.lock_button_unlocked, revealedCount, revealedCount)
    } else {
        stringResource(R.string.lock_button_locked)
    }
    IconButton(onClick = onClick, modifier = modifier) {
        BadgedBox(
            badge = {
                if (unlocked && revealedCount > 0) {
                    // The description already says the count.
                    Badge(Modifier.clearAndSetSemantics {}) { Text("$revealedCount") }
                }
            },
        ) {
            AnimatedContent(
                targetState = unlocked,
                transitionSpec = {
                    (fadeIn() + scaleIn(initialScale = 0.7f)) togetherWith
                        (fadeOut() + scaleOut(targetScale = 0.7f))
                },
                label = "lock",
            ) { open ->
                val tint = if (open) {
                    MaterialTheme.colorScheme.primary
                } else {
                    LocalContentColor.current
                }
                Icon(
                    if (open) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                    contentDescription = description,
                    tint = tint,
                )
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun LockButtonPreview() {
    VeilTheme {
        LockButton(unlocked = true, revealedCount = 2, onClick = {})
    }
}
```

- [ ] **Step 6: Home wiring** — in `app/src/main/java/com/syes/mgalery/feature/home/HomeScreen.kt`:
  - add the imports `com.syes.mgalery.core.privacy.rememberUnlockPrompt` and `com.syes.mgalery.designsystem.component.LockButton`;
  - in `HomeRoute`, replace the `CollectEffects(...) { ... }` block with:

```kotlin
    val unlock = rememberUnlockPrompt(stringResource(R.string.unlock_veil_title)) { result ->
        viewModel.onIntent(Intent.UnlockFinished(result))
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.RequestPhotosPermission -> requestPhotos()
            Effect.OpenAppSettings -> context.openAppSettings()
            Effect.RequestUnlock -> unlock()
        }
    }
```

  - in `HomeScreen`, replace the `menu` lambda with:

```kotlin
                    val menu: @Composable RowScope.() -> Unit = {
                        LockButton(
                            unlocked = state.unlocked,
                            revealedCount = state.revealedCount,
                            onClick = { onIntent(Intent.LockClicked) },
                        )
                        OverflowMenu(onOpenBin, onOpenTags, onOpenSettings)
                    }
```

- [ ] **Step 7: Shell ViewModel** — replace `app/src/main/java/com/syes/mgalery/AppShellViewModel.kt`:

```kotlin
package com.syes.mgalery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.trash.AutoEmptyCoordinator
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.usecase.privacy.LockVeil
import com.syes.mgalery.domain.usecase.privacy.ObserveLockState
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * App-wide state for an activity shell: settings (`null` until loaded, keeps the splash up), the
 * on-open auto-empty request, Veil's lock and the app-level messages.
 */
@HiltViewModel
class AppShellViewModel @Inject constructor(
    observeAppSettings: ObserveAppSettings,
    private val autoEmptyCoordinator: AutoEmptyCoordinator,
    observeLockState: ObserveLockState,
    private val lock: LockVeil,
    appMessages: AppMessages,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = observeAppSettings()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Veil's lock (Veil Keys has its own gate and never reads it). */
    val lockState: StateFlow<LockState> = observeLockState()

    val messages: Flow<AppMessage> = appMessages.messages

    /**
     * Set when Veil came back after the grace period and something Veil trashed is still in the bin.
     */
    val autoEmptyRequest: StateFlow<ConsentRequest?> = autoEmptyCoordinator.pending

    fun takeAutoEmptyRequest(): ConsentRequest? = autoEmptyCoordinator.take()

    fun onAutoEmptyResult(granted: Boolean) = autoEmptyCoordinator.onResult(granted)

    fun lockVeil() = lock()
}
```

- [ ] **Step 8: `MainActivity`** — replace `app/src/main/java/com/syes/mgalery/MainActivity.kt`:

```kotlin
package com.syes.mgalery

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import com.syes.mgalery.core.privacy.LocalHidePrivate
import com.syes.mgalery.core.privacy.LocalOnLeavingApp
import com.syes.mgalery.core.ui.setVeilContent
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.navigation.VeilNavigation
import dagger.hilt.android.AndroidEntryPoint

/** Veil gallery entry point. `FragmentActivity` because BiometricPrompt requires it. */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val shellViewModel: AppShellViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setKeepOnScreenCondition { shellViewModel.settings.value == null }
        setVeilContent(shellViewModel) { settings ->
            // Not lifecycle-aware on purpose: the lock taken in onStop must reach the content
            // before the first frame after coming back.
            val lock by shellViewModel.lockState.collectAsState()
            val onLeaving = remember { { shellViewModel.lockVeil() } }
            CompositionLocalProvider(
                LocalHidePrivate provides (lock == LockState.LOCKED),
                LocalOnLeavingApp provides onLeaving,
            ) {
                VeilNavigation(
                    onboardingDone = settings.onboardingDone,
                    messages = shellViewModel.messages,
                )
            }
        }
    }

    /**
     * Spec §3.4: Veil relocks whenever it leaves the foreground, but not for a rotation. Veil's
     * MediaStore consent dialogs are translucent: they only pause Veil, so they never land here
     * (checked on the device in M2). If one ever did, Veil would lock — the safe failure.
     */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) shellViewModel.lockVeil()
    }
}
```

- [ ] **Step 9: Message host in `VeilNavigation`** — in `app/src/main/java/com/syes/mgalery/navigation/VeilNavigation.kt`:
  - add the imports

```kotlin
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessageHost
import kotlinx.coroutines.flow.Flow
```

  - change the signature to `fun VeilNavigation(onboardingDone: Boolean, messages: Flow<AppMessage>)` and add to its KDoc: "App-level messages ([AppMessageHost]) float above the bottom bars.";
  - wrap the existing `SharedTransitionLayout { … }` in a `Box` and add the host after it:

```kotlin
    Box(Modifier.fillMaxSize()) {
        SharedTransitionLayout {
            // … unchanged …
        }
        AppMessageHost(
            messages = messages,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = AppMessageOffset),
        )
    }
```

  - add below the composable:

```kotlin
/** Above Home's navigation bar and the viewer's action row. */
private val AppMessageOffset = 80.dp
```

- [ ] **Step 10: Leaving locks Veil** — in `app/src/main/java/com/syes/mgalery/core/share/ShareImages.kt` add `import com.syes.mgalery.core.privacy.LocalOnLeavingApp` and replace `rememberImageSharer`:

```kotlin
/**
 * Opens the Sharesheet for content URIs; says so in [snackbarHostState] when there are too many or
 * no app can take them. Opening it leaves the app (spec §3.4: Veil locks).
 */
@Composable
fun rememberImageSharer(snackbarHostState: SnackbarHostState): (List<String>) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val onLeaving = LocalOnLeavingApp.current
    return remember(context, resources, snackbarHostState, scope, onLeaving) {
        { uris ->
            val result = context.shareImages(uris)
            if (result == ShareResult.SHARED) onLeaving()
            val message = when (result) {
                ShareResult.SHARED, ShareResult.NOTHING -> null

                ShareResult.TOO_MANY -> resources.getQuantityString(
                    R.plurals.share_too_many,
                    MAX_SHARE_COUNT,
                    MAX_SHARE_COUNT,
                )

                ShareResult.FAILED -> resources.getString(R.string.share_no_app)
            }
            if (message != null) scope.launch { snackbarHostState.showSnackbar(message) }
        }
    }
}
```

In `app/src/main/java/com/syes/mgalery/feature/details/DetailsSheet.kt` add `import com.syes.mgalery.core.privacy.LocalOnLeavingApp`; in `DetailsRoute` add `val onLeaving = LocalOnLeavingApp.current` below `val noMapsApp = …`, and replace the `OpenMap` branch with:

```kotlin
            is Effect.OpenMap -> if (context.openMap(effect.point)) {
                onLeaving()
            } else {
                Toast.makeText(context, noMapsApp, Toast.LENGTH_SHORT).show()
            }
```

- [ ] **Step 11: Build and tests** — `:app:testDebugUnitTest`, then `:app:assembleDebug`. Expected: PASS / BUILD SUCCESSFUL.

- [ ] **Step 12: ktlint and staging** — `ktlintFormat`, `ktlintCheck`; then
    ```
    git add app/src/main/java/com/syes/mgalery/designsystem/component/LockButton.kt
    ```

### Task 7: Private-aware grid, viewer, tag picker, search and details

**Files:**
- Modify: `app/.../feature/grid/PhotoGrid.kt`, `app/.../feature/viewer/ViewerScreen.kt`, `app/.../feature/tags/{TagPickerContract,TagPickerViewModel,TagPickerSheet}.kt`, `app/.../feature/search/{SearchViewModel,SearchScreen}.kt`, `app/.../feature/details/{DetailsContract,DetailsViewModel,DetailsSheet}.kt`, `app/.../navigation/VeilNavigation.kt`
- Test (modify): `app/src/test/.../feature/{tags/TagPickerViewModelTest,search/SearchViewModelTest,details/DetailsViewModelTest,grid/GridViewModelTest}.kt`

- [ ] **Step 1: Write the failing tests**

`TagPickerViewModelTest.kt` — add the imports

```kotlin
import app.cash.turbine.test
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.LockState
import com.syes.mgalery.domain.testing.FakeLockRepository
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.revealedTags
import com.syes.mgalery.domain.usecase.privacy.ObservePickerTags
import com.syes.mgalery.feature.tags.TagPickerContract.Effect
import kotlinx.coroutines.flow.first
```

replace the helper with

```kotlin
    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val appMessages = AppMessages()

    private fun viewModel(vararg mediaIds: Long, mode: PrivacyMode = PrivacyMode.VEIL) =
        TagPickerViewModel(
            mediaIds.toList(),
            mode,
            ObserveTags(tags),
            ObservePickerTags(lock, tags),
            ObserveTagCounts(tags),
            CreateTag(tags),
            AssignTags(tags),
            RemoveTags(tags),
            revealedTags(lock, selection, tags),
            appMessages,
        )
```

and append:

```kotlin
    @Test
    fun `private tags are listed while Veil is unlocked`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        lock.set(LockState.UNLOCKED)

        assertEquals(
            listOf(ana, beach, FakeTagRepository.PRIVATE_TAG),
            viewModel(1).state.value.rows.map { it.tag },
        )
    }

    @Test
    fun `a private tag outside the selection hides the photos and closes the sheet`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel(1, 2)

        viewModel.effects.test {
            viewModel.onIntent(Intent.TagClicked(Row(ana, TagCheck.NONE)))
            assertEquals(Effect.Close, awaitItem())
        }

        assertEquals(setOf(1L to ana.id, 2L to ana.id), tags.assignments.value)
        assertEquals(AppMessage.HiddenByPrivateTag("Ana"), appMessages.messages.first())
    }

    @Test
    fun `a revealed private tag keeps the sheet open`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel(1)

        viewModel.effects.test {
            viewModel.onIntent(Intent.TagClicked(Row(ana, TagCheck.NONE)))
            expectNoEvents()
        }
        assertEquals(setOf(1L to ana.id), tags.assignments.value)
    }

    @Test
    fun `Veil Keys lists every tag and never closes the sheet`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val viewModel = viewModel(1, mode = PrivacyMode.KEYS)

        assertEquals(
            listOf(ana, FakeTagRepository.PRIVATE_TAG),
            viewModel.state.value.rows.map { it.tag },
        )
        viewModel.effects.test {
            viewModel.onIntent(Intent.TagClicked(viewModel.state.value.rows.first()))
            expectNoEvents()
        }
    }
```

`SearchViewModelTest.kt` — add the imports `com.syes.mgalery.domain.model.LockState`, `com.syes.mgalery.domain.testing.FakeLockRepository`, `com.syes.mgalery.domain.testing.FakeRevealSelectionRepository`, `com.syes.mgalery.domain.testing.revealedTags`, `com.syes.mgalery.domain.usecase.privacy.ObserveSearchTags`; remove the `ObserveTags` import; replace the helper with

```kotlin
    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val revealed = revealedTags(lock, selection, tags)

    private fun viewModel() = SearchViewModel(
        ObserveSearchTags(tags, revealed),
        ObserveTagSearch(media, revealed),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
    )
```

and append:

```kotlin
    @Test
    fun `revealed private tags join the chips and leave the search when Veil locks`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)
        val viewModel = viewModel()
        assertEquals(listOf(ana, beach), viewModel.state.value.chips)
        viewModel.onIntent(Intent.TagToggled(ana.id))

        lock.set(LockState.LOCKED)

        assertEquals(listOf(beach), viewModel.state.value.chips)
        assertEquals(emptySet<Long>(), viewModel.state.value.selected)
    }
```

`DetailsViewModelTest.kt` — add the imports `com.syes.mgalery.core.privacy.PrivacyMode`, `com.syes.mgalery.domain.model.LockState`, `com.syes.mgalery.domain.testing.FakeLockRepository`, `com.syes.mgalery.domain.testing.FakeRevealSelectionRepository`, `com.syes.mgalery.domain.testing.revealedTags`, `com.syes.mgalery.domain.usecase.privacy.ObserveMediaHidden`, `com.syes.mgalery.domain.usecase.privacy.ObserveVisibleMediaTags`, `org.junit.Assert.assertFalse`, `org.junit.Assert.assertTrue`; replace the helper with

```kotlin
    private val lock = FakeLockRepository()
    private val selection = FakeRevealSelectionRepository()
    private val revealed = revealedTags(lock, selection, tags)

    private fun viewModel(mode: PrivacyMode = PrivacyMode.VEIL) = DetailsViewModel(
        5,
        mode,
        GetMediaDetails(media),
        ObserveMediaTags(tags),
        ObserveVisibleMediaTags(tags, revealed),
        ObserveMediaHidden(tags, revealed),
    )
```

and append:

```kotlin
    @Test
    fun `a hidden picture shows nothing until Veil reveals it`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        tags.assign(listOf(5), listOf(ana.id))
        media.detailsById[5] = mediaDetails(location = GeoPoint(1.0, 2.0))
        val viewModel = viewModel()

        assertTrue(viewModel.state.value.hidden)
        viewModel.effects.test {
            viewModel.onIntent(Intent.OpenInMapsClicked)
            expectNoEvents()
        }

        selection.state.value = setOf(ana.id)
        lock.set(LockState.UNLOCKED)
        assertFalse(viewModel.state.value.hidden)
        assertEquals(listOf(ana), viewModel.state.value.tags)
    }

    @Test
    fun `Veil Keys shows every tag and never hides`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        tags.assign(listOf(5), listOf(beach.id, ana.id))

        val state = viewModel(PrivacyMode.KEYS).state.value

        assertFalse(state.hidden)
        assertEquals(listOf(ana, beach), state.tags)
    }
```

`GridViewModelTest.kt` — add the imports `androidx.paging.PagingData`, `androidx.paging.testing.asSnapshot`, `com.syes.mgalery.domain.model.LockState`, `com.syes.mgalery.domain.testing.FakeLockRepository`, `com.syes.mgalery.domain.testing.FakeRevealSelectionRepository`, `com.syes.mgalery.domain.testing.FakeTagRepository`, `com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags`, `kotlinx.coroutines.flow.Flow`, `kotlinx.coroutines.flow.take`; change the helper's signature and its two use-case lines to

```kotlin
    private fun viewModel(
        mediaRepository: MediaRepository = media,
        revealed: ObserveRevealedTags = revealedTags(),
    ) = GridViewModel(
        MediaFilter.All,
        ObservePagedMedia(mediaRepository, revealed),
```

```kotlin
        GetMediaUris(mediaRepository, revealed),
```

and append:

```kotlin
    @Test
    fun `private photos join the grid only once Veil is unlocked`() = runTest {
        val lock = FakeLockRepository()
        val selection = FakeRevealSelectionRepository()
        val tags = FakeTagRepository()
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        media.items.value = listOf(mediaItem(2), mediaItem(1))
        media.mediaTags[2] = setOf(ana.id)
        media.privateTagIds += ana.id
        val viewModel = viewModel(revealed = revealedTags(lock, selection, tags))

        assertEquals(listOf(1L), viewModel.photos.firstSnapshot().photoIds())

        lock.set(LockState.UNLOCKED)
        assertEquals(listOf(2L, 1L), viewModel.photos.firstSnapshot().photoIds())
    }

    // Static fake pages never complete the cached flow, hence take(1) (as in SearchViewModelTest).
    private suspend fun Flow<PagingData<TimelineItem>>.firstSnapshot() = take(1).asSnapshot()

    private fun List<TimelineItem>.photoIds() =
        filterIsInstance<TimelineItem.Photo>().map { it.media.id }
```

- [ ] **Step 2: Run them to see them fail** — `:app:testDebugUnitTest --tests com.syes.mgalery.feature.tags.TagPickerViewModelTest --tests com.syes.mgalery.feature.search.SearchViewModelTest --tests com.syes.mgalery.feature.details.DetailsViewModelTest --tests com.syes.mgalery.feature.grid.GridViewModelTest`. Expected: compilation FAILS (the grid test alone would pass already; the others fail).

- [ ] **Step 3: Tag picker**

In `TagPickerContract.kt` replace the `hasTags` comment with `/** Whether any tag is listed at all (otherwise the "no tags yet" hint shows). */`, replace the `rows` comment with `/** Listed tags containing the cleaned [query], by name (see the ViewModel for private ones). */`, and replace the `Effect` interface with:

```kotlin
    sealed interface Effect : UiEffect {
        /** The photos just got a private tag Veil doesn't show: they're gone, so is the sheet. */
        data object Close : Effect
    }
```

Replace `TagPickerViewModel.kt`:

```kotlin
package com.syes.mgalery.feature.tags

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.core.ui.AppMessage
import com.syes.mgalery.core.ui.AppMessages
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.policy.TagNamePolicy
import com.syes.mgalery.domain.policy.VisibilityPolicy
import com.syes.mgalery.domain.usecase.privacy.ObservePickerTags
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealedTags
import com.syes.mgalery.domain.usecase.tag.AssignTags
import com.syes.mgalery.domain.usecase.tag.CreateTag
import com.syes.mgalery.domain.usecase.tag.ObserveTagCounts
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.domain.usecase.tag.RemoveTags
import com.syes.mgalery.feature.tags.TagPickerContract.Effect
import com.syes.mgalery.feature.tags.TagPickerContract.Intent
import com.syes.mgalery.feature.tags.TagPickerContract.Row
import com.syes.mgalery.feature.tags.TagPickerContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tags for 1..n photos (spec §6.3). Every tap applies at once, because the sheet can be dismissed
 * at any moment: a tag some or none of the photos carry goes to all of them, a tag all of them
 * carry is removed from all. In Veil, private tags are listed while unlocked; giving one Veil
 * doesn't reveal hides the photos, says why and closes the sheet (spec §3.4). Veil Keys lists
 * every tag. Inline create always makes a regular tag.
 */
@HiltViewModel(assistedFactory = TagPickerViewModel.Factory::class)
class TagPickerViewModel @AssistedInject constructor(
    @Assisted private val mediaIds: List<Long>,
    @Assisted private val mode: PrivacyMode,
    observeTags: ObserveTags,
    observePickerTags: ObservePickerTags,
    observeTagCounts: ObserveTagCounts,
    private val createTag: CreateTag,
    private val assignTags: AssignTags,
    private val removeTags: RemoveTags,
    private val observeRevealedTags: ObserveRevealedTags,
    private val appMessages: AppMessages,
) : MviViewModel<State, Intent, Effect>(State(mediaCount = mediaIds.size)) {

    private val query = MutableStateFlow("")

    /** A create in flight: a second tap would only report its own new name as taken. */
    private var creating = false

    init {
        val listed = when (mode) {
            PrivacyMode.VEIL -> observePickerTags()
            PrivacyMode.KEYS -> observeTags(TagScope.ALL)
        }
        combine(
            listed,
            observeTagCounts(mediaIds),
            query,
        ) { tags, counts, text -> listing(tags, counts, TagNamePolicy.clean(text)) }
            .onEach { listing ->
                reduce {
                    copy(
                        rows = listing.rows,
                        hasTags = listing.hasTags,
                        newName = listing.newName,
                        loaded = true,
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.QueryChanged -> {
                reduce { copy(query = intent.query, error = null) }
                query.value = intent.query
            }

            // A repeated tap before the counts update repeats the same, idempotent write.
            is Intent.TagClicked -> viewModelScope.launch { toggle(intent.row) }

            Intent.CreateClicked -> create()
        }
    }

    private suspend fun toggle(row: Row) {
        val tagIds = listOf(row.tag.id)
        if (row.check == TagCheck.ALL) {
            removeTags(mediaIds, tagIds)
            return
        }
        // Decided before writing: it depends on the lock and the selection right now.
        val hides = mode == PrivacyMode.VEIL && row.tag.isPrivate &&
            !VisibilityPolicy.isVisible(setOf(row.tag.id), observeRevealedTags.current())
        assignTags(mediaIds, tagIds)
        if (hides) {
            appMessages.post(AppMessage.HiddenByPrivateTag(row.tag.name))
            emit(Effect.Close)
        }
    }

    private fun create() {
        if (creating) return
        // Only the name on offer: nothing to create for an empty text or an existing tag.
        val name = currentState.newName ?: return
        val submitted = currentState.query
        creating = true
        viewModelScope.launch {
            try {
                // Not cancellable: closing the sheet right after the tap must not leave the new
                // tag unassigned.
                val result = withContext(NonCancellable) {
                    createTag(name, isPrivate = false).also { created ->
                        if (created is TagEditResult.Saved) {
                            assignTags(mediaIds, listOf(created.tag.id))
                        }
                    }
                }
                when (result) {
                    // Text typed since the tap stays.
                    is TagEditResult.Saved -> if (currentState.query == submitted) {
                        reduce { copy(query = "", error = null) }
                        query.value = ""
                    }

                    is TagEditResult.InvalidName -> reduce { copy(error = result.error) }

                    TagEditResult.NotAllowed -> Unit
                }
            } finally {
                creating = false
            }
        }
    }

    private fun listing(tags: List<Tag>, counts: Map<Long, Int>, name: String): Listing {
        val rows = tags
            .filter { name.isEmpty() || it.name.contains(name, ignoreCase = true) }
            .map { Row(it, TagCheck.of(counts[it.id] ?: 0, mediaIds.size)) }
        val exists = tags.any { it.name.equals(name, ignoreCase = true) }
        return Listing(
            rows = rows,
            hasTags = tags.isNotEmpty(),
            newName = name.takeIf { it.isNotEmpty() && !exists },
        )
    }

    private data class Listing(val rows: List<Row>, val hasTags: Boolean, val newName: String?)

    @AssistedFactory
    interface Factory {
        fun create(mediaIds: List<Long>, mode: PrivacyMode): TagPickerViewModel
    }
}
```

(A typed name that matches a hidden private tag is offered as "Create" while locked; `CreateTag` refuses it as a duplicate, so no private tag name ever leaks into the list.)

In `TagPickerSheet.kt`:
  - add the imports `androidx.compose.material.icons.outlined.Lock`, `com.syes.mgalery.core.mvi.CollectEffects`, `com.syes.mgalery.core.privacy.PrivacyMode`, `com.syes.mgalery.feature.tags.TagPickerContract.Effect`;
  - replace `TagPickerRoute` with:

```kotlin
/** Content of the Tag picker sheet entries (the sheet comes from `BottomSheetSceneStrategy`). */
@Composable
fun TagPickerRoute(
    mediaIds: List<Long>,
    mode: PrivacyMode,
    onClose: () -> Unit,
    viewModel: TagPickerViewModel = hiltViewModel<TagPickerViewModel, TagPickerViewModel.Factory> {
        it.create(mediaIds, mode)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.Close -> onClose()
        }
    }
    TagPickerContent(state = state, onIntent = viewModel::onIntent)
}
```

  - in `TagRow`'s `ListItem`, add after `leadingContent = …,`:

```kotlin
        trailingContent = if (row.tag.isPrivate) {
            {
                Icon(
                    Icons.Outlined.Lock,
                    contentDescription = stringResource(R.string.private_badge),
                )
            }
        } else {
            null
        },
```

In `VeilNavigation.kt` add `import com.syes.mgalery.core.privacy.PrivacyMode` and replace the two picker calls:

```kotlin
                        TagPickerRoute(
                            mediaIds = key.mediaIds,
                            mode = PrivacyMode.VEIL,
                            onClose = { backStack.popThrough(key) },
                        )
```

```kotlin
                        TagPickerRoute(
                            mediaIds = listOf(key.mediaId),
                            mode = PrivacyMode.VEIL,
                            onClose = { backStack.popThrough(key) },
                        )
```

(`popThrough` is a no-op if the viewer's stale-sheet check popped the entry first.)

- [ ] **Step 4: Search**

In `SearchViewModel.kt` replace the import `com.syes.mgalery.domain.usecase.tag.ObserveTags` with `com.syes.mgalery.domain.usecase.privacy.ObserveSearchTags`, remove `com.syes.mgalery.domain.model.TagScope`, change the first constructor parameter to `observeSearchTags: ObserveSearchTags,`, change `combine(observeTags(TagScope.REGULAR), query, selected)` to `combine(observeSearchTags(), query, selected)`, and replace the class KDoc with:

```kotlin
/**
 * Spec §3.3 / §6.3: the text filters the chips, the selected chips (AND) list the photos carrying
 * all of them, newest first. Chips are regular tags plus private tags while Veil reveals them; a
 * chip that stops being revealed leaves the selection like a deleted tag. Lives in Home's entry,
 * so it survives tab switches and rotation.
 */
```

In `SearchScreen.kt` add `import androidx.compose.material.icons.outlined.Lock` and, in the `FilterChip`, after the `leadingIcon = …` argument:

```kotlin
                    trailingIcon = if (tag.isPrivate) {
                        {
                            Icon(
                                Icons.Outlined.Lock,
                                contentDescription = stringResource(R.string.private_badge),
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        }
                    } else {
                        null
                    },
```

- [ ] **Step 5: Details**

Replace `DetailsContract.kt`'s `State`:

```kotlin
    /**
     * [tags] are live: in Veil the regular tags and revealed private ones, in Veil Keys all of
     * them. [hidden]: Veil must not show this picture now (a stale sheet after a lock).
     */
    data class State(
        val loading: Boolean = true,
        val details: MediaDetails? = null,
        val tags: List<Tag> = emptyList(),
        val hidden: Boolean = false,
    ) : UiState
```

Replace `DetailsViewModel.kt`:

```kotlin
package com.syes.mgalery.feature.details

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.media.GetMediaDetails
import com.syes.mgalery.domain.usecase.privacy.ObserveMediaHidden
import com.syes.mgalery.domain.usecase.privacy.ObserveVisibleMediaTags
import com.syes.mgalery.domain.usecase.tag.ObserveMediaTags
import com.syes.mgalery.feature.details.DetailsContract.Effect
import com.syes.mgalery.feature.details.DetailsContract.Intent
import com.syes.mgalery.feature.details.DetailsContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = DetailsViewModel.Factory::class)
class DetailsViewModel @AssistedInject constructor(
    @Assisted mediaId: Long,
    @Assisted mode: PrivacyMode,
    getMediaDetails: GetMediaDetails,
    observeMediaTags: ObserveMediaTags,
    observeVisibleMediaTags: ObserveVisibleMediaTags,
    observeMediaHidden: ObserveMediaHidden,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        viewModelScope.launch {
            val details = getMediaDetails(mediaId)
            reduce { copy(loading = false, details = details) }
        }
        val tags = when (mode) {
            PrivacyMode.VEIL -> observeVisibleMediaTags(mediaId)
            PrivacyMode.KEYS -> observeMediaTags(mediaId, TagScope.ALL)
        }
        tags.onEach { list -> reduce { copy(tags = list) } }.launchIn(viewModelScope)
        if (mode == PrivacyMode.VEIL) {
            observeMediaHidden(mediaId)
                .onEach { hidden -> reduce { copy(hidden = hidden) } }
                .launchIn(viewModelScope)
        }
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.OpenInMapsClicked -> {
                if (currentState.hidden) return
                currentState.details?.location?.let { emit(Effect.OpenMap(it)) }
            }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(mediaId: Long, mode: PrivacyMode): DetailsViewModel
    }
}
```

In `DetailsSheet.kt` add `import com.syes.mgalery.core.privacy.PrivacyMode`, change `DetailsRoute`'s parameters to

```kotlin
fun DetailsRoute(
    mediaId: Long,
    mode: PrivacyMode,
    viewModel: DetailsViewModel = hiltViewModel<DetailsViewModel, DetailsViewModel.Factory> {
        it.create(mediaId, mode)
    },
) {
```

and in `DetailsContent` change the `details == null -> Text(` branch condition to `details == null || state.hidden -> Text(` (a hidden picture reads "Details are not available for this picture.").

In `VeilNavigation.kt` change `DetailsRoute(mediaId = key.mediaId)` to `DetailsRoute(mediaId = key.mediaId, mode = PrivacyMode.VEIL)`.

- [ ] **Step 6: Grid badge and stale-page guard** — in `PhotoGrid.kt`:
  - add the imports `androidx.compose.material.icons.filled.Lock` and `com.syes.mgalery.core.privacy.LocalHidePrivate`;
  - at the top of `PhotoCell`, before `val scale by …`:

```kotlin
    // A locked Veil never draws a private photo, even from a page loaded before the lock.
    if (photo.hasPrivateTags && LocalHidePrivate.current) {
        Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant))
        return
    }
```

  - inside `PhotoCell`'s `Box`, after the `if (selecting) { SelectionMark(…) }` block:

```kotlin
        if (photo.hasPrivateTags) {
            PrivateBadge(Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
```

  - add below `SelectionMark`:

```kotlin
/** Spec §3.4: a small lock on revealed private photos (read by TalkBack with the photo's name). */
@Composable
private fun PrivateBadge(modifier: Modifier = Modifier) {
    Icon(
        Icons.Filled.Lock,
        contentDescription = stringResource(R.string.private_badge),
        tint = Color.White,
        modifier = modifier
            .size(20.dp)
            .background(Color.Black.copy(alpha = 0.35f), CircleShape)
            .padding(3.dp),
    )
}
```

- [ ] **Step 7: Viewer guard** — in `ViewerScreen.kt` add `import com.syes.mgalery.core.privacy.LocalHidePrivate`; in `ViewerScreen`, add `val hidePrivate = LocalHidePrivate.current` as the first line of the `Box` content; replace `val media = photos[page]` with

```kotlin
                // Never draw a private photo while Veil is locked (pages loaded before the lock).
                val media = photos[page]?.takeUnless { it.hasPrivateTags && hidePrivate }
```

and `currentMedia = photos.peekOrNull(pagerState.currentPage)` with

```kotlin
            currentMedia = photos.peekOrNull(pagerState.currentPage)
                ?.takeUnless { it.hasPrivateTags && hidePrivate }
```

(so the title bar never shows a hidden file name and its actions disappear).

- [ ] **Step 8: Run the tests and a build** — `:app:testDebugUnitTest`, then `:app:assembleDebug`. Expected: all PASS / BUILD SUCCESSFUL.

- [ ] **Step 9: ktlint** — `ktlintFormat`, `ktlintCheck`. No new files in this task.

- [ ] **Checkpoint B (user commits)** — stop and tell the user Phase B is ready to commit (new files staged). Suggested message: `feat(m4): lock and unlock Veil with the strict private filter`.

---

## Phase C — Veil Keys

Tasks 8 and 9 build the three tab screens as standalone routes with ViewModel tests; Task 10 adds the gate and wires everything into `KeysActivity`.

### Task 8: Show in Veil and Browse private

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/keys/reveal/{RevealContract,RevealViewModel,RevealScreen}.kt`, `app/src/main/java/com/syes/mgalery/keys/browse/{PrivateBrowserContract,PrivateBrowserViewModel,PrivateBrowserScreen}.kt`
- Modify: `app/src/main/res/values/strings.xml`
- Test: `app/src/test/java/com/syes/mgalery/keys/reveal/RevealViewModelTest.kt`, `app/src/test/java/com/syes/mgalery/keys/browse/PrivateBrowserViewModelTest.kt`

- [ ] **Step 1: Write the failing tests**

`app/src/test/java/com/syes/mgalery/keys/reveal/RevealViewModelTest.kt`:

```kotlin
package com.syes.mgalery.keys.reveal

import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealSelection
import com.syes.mgalery.domain.usecase.privacy.SetTagRevealed
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.keys.reveal.RevealContract.Intent
import com.syes.mgalery.keys.reveal.RevealContract.Row
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RevealViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val tags = FakeTagRepository()
    private val selection = FakeRevealSelectionRepository()

    private fun viewModel() = RevealViewModel(
        ObserveTags(tags),
        ObserveRevealSelection(selection, tags),
        SetTagRevealed(selection),
    )

    @Test
    fun `lists every private tag with its switch`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        tags.add("Beach")
        selection.state.value = setOf(ana.id)

        assertEquals(
            listOf(Row(ana, shown = true), Row(FakeTagRepository.PRIVATE_TAG, shown = false)),
            viewModel().state.value.rows,
        )
    }

    @Test
    fun `a switch edits the reveal selection`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.ShownChanged(ana.id, shown = true))
        assertEquals(setOf(ana.id), selection.state.value)
        assertTrue(viewModel.state.value.rows.first { it.tag == ana }.shown)

        viewModel.onIntent(Intent.ShownChanged(ana.id, shown = false))
        assertEquals(emptySet<Long>(), selection.state.value)
    }
}
```

`app/src/test/java/com/syes/mgalery/keys/browse/PrivateBrowserViewModelTest.kt`:

```kotlin
package com.syes.mgalery.keys.browse

import androidx.paging.PagingData
import androidx.paging.testing.asSnapshot
import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.media.ObservePrivateMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Effect
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class PrivateBrowserViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 3))
    private val tags = FakeTagRepository()
    private val ana = tags.add("Ana", isPrivate = true)
    private val house = tags.add("House", isPrivate = true)
    private val media = FakeMediaRepository().apply {
        items.value = listOf(mediaItem(4), mediaItem(3), mediaItem(2), mediaItem(1))
        mediaTags[4] = setOf(house.id)
        mediaTags[3] = setOf(ana.id, house.id)
        mediaTags[2] = setOf(ana.id)
        privateTagIds += setOf(ana.id, house.id)
    }

    private fun viewModel() = PrivateBrowserViewModel(
        ObserveTags(tags),
        ObservePrivateMedia(media),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
    )

    @Test
    fun `chips list private tags only`() = runTest {
        tags.add("Beach")
        val state = viewModel().state.value

        assertEquals(listOf(ana, house, FakeTagRepository.PRIVATE_TAG), state.tags)
        assertNull(state.selectedTagId)
        assertEquals(3, state.columns)
    }

    @Test
    fun `all private lists every photo with a private tag`() = runTest {
        assertEquals(listOf(4L, 3L, 2L), viewModel().photos.firstSnapshot().photoIds())
    }

    @Test
    fun `one tag is inclusive of other private tags`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TagSelected(house.id))

        assertEquals(house.id, viewModel.state.value.selectedTagId)
        assertEquals(listOf(4L, 3L), viewModel.photos.firstSnapshot().photoIds())
    }

    @Test
    fun `a deleted tag falls back to all private`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TagSelected(house.id))

        tags.delete(house.id)

        assertNull(viewModel.state.value.selectedTagId)
    }

    @Test
    fun `a tap opens the viewer within the current chip`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.TagSelected(ana.id))
            viewModel.onIntent(Intent.PhotoClicked(2))
            assertEquals(Effect.OpenViewer(ana.id, 2), awaitItem())
        }
    }

    // Static fake pages never complete the cached flow, hence take(1) (as in SearchViewModelTest).
    private suspend fun Flow<PagingData<TimelineItem>>.firstSnapshot() = take(1).asSnapshot()

    private fun List<TimelineItem>.photoIds() = map { (it as TimelineItem.Photo).media.id }
}
```

- [ ] **Step 2: Run them to see them fail** — `:app:testDebugUnitTest --tests com.syes.mgalery.keys.*`. Expected: compilation FAILS.

- [ ] **Step 3: Strings** — in `strings.xml`, after `<string name="keys_tab_browse">…`:

```xml
    <string name="keys_tab_show">Show in Veil</string>
    <string name="keys_reveal_hint">Veil shows a private photo after you unlock it, and only if every private tag on it is turned on here.</string>
    <string name="keys_browse_all">All private</string>
    <string name="keys_browse_empty">No private photos here</string>
```

- [ ] **Step 4: Show in Veil**

`app/src/main/java/com/syes/mgalery/keys/reveal/RevealContract.kt`:

```kotlin
package com.syes.mgalery.keys.reveal

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag

object RevealContract {
    /** A private tag and whether Veil shows its photos once unlocked. */
    data class Row(val tag: Tag, val shown: Boolean)

    data class State(val loaded: Boolean = false, val rows: List<Row> = emptyList()) : UiState

    sealed interface Intent : UiIntent {
        data class ShownChanged(val tagId: Long, val shown: Boolean) : Intent
    }

    /** No one-off effects: every change shows in the state. */
    sealed interface Effect : UiEffect
}
```

`app/src/main/java/com/syes/mgalery/keys/reveal/RevealViewModel.kt`:

```kotlin
package com.syes.mgalery.keys.reveal

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.privacy.ObserveRevealSelection
import com.syes.mgalery.domain.usecase.privacy.SetTagRevealed
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.keys.reveal.RevealContract.Effect
import com.syes.mgalery.keys.reveal.RevealContract.Intent
import com.syes.mgalery.keys.reveal.RevealContract.Row
import com.syes.mgalery.keys.reveal.RevealContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** Spec §3.5 Show in Veil: one switch per private tag edits the persisted reveal selection. */
@HiltViewModel
class RevealViewModel @Inject constructor(
    observeTags: ObserveTags,
    observeRevealSelection: ObserveRevealSelection,
    private val setTagRevealed: SetTagRevealed,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        combine(observeTags(TagScope.PRIVATE), observeRevealSelection()) { tags, selection ->
            tags.map { Row(it, shown = it.id in selection) }
        }
            .onEach { rows -> reduce { copy(loaded = true, rows = rows) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.ShownChanged ->
                viewModelScope.launch { setTagRevealed(intent.tagId, intent.shown) }
        }
    }
}
```

`app/src/main/java/com/syes/mgalery/keys/reveal/RevealScreen.kt`:

```kotlin
package com.syes.mgalery.keys.reveal

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.keys.reveal.RevealContract.Intent
import com.syes.mgalery.keys.reveal.RevealContract.Row
import com.syes.mgalery.keys.reveal.RevealContract.State

@Composable
fun RevealRoute(modifier: Modifier = Modifier, viewModel: RevealViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    RevealScreen(state = state, onIntent = viewModel::onIntent, modifier = modifier)
}

/** Spec §3.5 Show in Veil: the strict rule in one sentence, then a switch per private tag. */
@Composable
fun RevealScreen(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    LazyColumn(modifier.fillMaxSize()) {
        item(key = "hint") {
            Text(
                stringResource(R.string.keys_reveal_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        items(state.rows, key = { it.tag.id }) { row ->
            // The whole row is the switch (TalkBack: "Ana, switch, on").
            ListItem(
                headlineContent = {
                    Text(row.tag.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingContent = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                trailingContent = { Switch(checked = row.shown, onCheckedChange = null) },
                modifier = Modifier.toggleable(
                    value = row.shown,
                    role = Role.Switch,
                    onValueChange = { onIntent(Intent.ShownChanged(row.tag.id, it)) },
                ),
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun RevealScreenPreview() {
    val rows = listOf(
        Row(Tag(2, "Ana", isPrivate = true, isBuiltIn = false), shown = true),
        Row(Tag(1, "Private", isPrivate = true, isBuiltIn = true), shown = false),
    )
    VeilTheme {
        Surface { RevealScreen(state = State(loaded = true, rows = rows), onIntent = {}) }
    }
}
```

- [ ] **Step 5: Browse private**

`app/src/main/java/com/syes/mgalery/keys/browse/PrivateBrowserContract.kt`:

```kotlin
package com.syes.mgalery.keys.browse

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.policy.GridColumns

object PrivateBrowserContract {
    data class State(
        val columns: Int = GridColumns.DEFAULT,
        /** Private tags by name: the chips after "All private". */
        val tags: List<Tag> = emptyList(),
        /** null = All private. */
        val selectedTagId: Long? = null,
        /** False until the tag list first arrives. */
        val loaded: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data class TagSelected(val tagId: Long?) : Intent
        data class ColumnsChanged(val columns: Int) : Intent
        data class PhotoClicked(val mediaId: Long) : Intent
    }

    sealed interface Effect : UiEffect {
        /** Opens the viewer over the photos of [tagId] (null = All private). */
        data class OpenViewer(val tagId: Long?, val mediaId: Long) : Effect
    }
}
```

`app/src/main/java/com/syes/mgalery/keys/browse/PrivateBrowserViewModel.kt`:

```kotlin
package com.syes.mgalery.keys.browse

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.media.ObservePrivateMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.withoutHeaders
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Effect
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Intent
import com.syes.mgalery.keys.browse.PrivateBrowserContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Spec §3.5 Browse private, inclusive: "All private" = every photo with a private tag; one tag =
 * every photo carrying it, whatever its other private tags. Newest first, no date headers.
 */
@HiltViewModel
class PrivateBrowserViewModel @Inject constructor(
    observeTags: ObserveTags,
    observePrivateMedia: ObservePrivateMedia,
    observeAppSettings: ObserveAppSettings,
    private val setGridColumns: SetGridColumns,
) : MviViewModel<State, Intent, Effect>(State()) {

    private val selected = MutableStateFlow<Long?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val photos: Flow<PagingData<TimelineItem>> = selected
        .flatMapLatest { tagId -> observePrivateMedia(tagId) }
        .map { it.withoutHeaders() }
        .cachedIn(viewModelScope)

    init {
        observeAppSettings()
            .map { it.gridColumns }
            .distinctUntilChanged()
            .onEach { columns -> reduce { copy(columns = columns) } }
            .launchIn(viewModelScope)
        combine(observeTags(TagScope.PRIVATE), selected) { tags, picked ->
            // A tag deleted meanwhile (Private tags tab) falls back to All private.
            val kept = picked?.takeIf { id -> tags.any { it.id == id } }
            if (kept != picked) selected.value = kept
            tags to kept
        }
            .onEach { (tags, kept) ->
                reduce { copy(tags = tags, selectedTagId = kept, loaded = true) }
            }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.TagSelected -> selected.value = intent.tagId

            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }

            is Intent.PhotoClicked -> emit(Effect.OpenViewer(selected.value, intent.mediaId))
        }
    }
}
```

`app/src/main/java/com/syes/mgalery/keys/browse/PrivateBrowserScreen.kt`:

```kotlin
package com.syes.mgalery.keys.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.feature.grid.PhotoGrid
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Effect
import com.syes.mgalery.keys.browse.PrivateBrowserContract.Intent
import com.syes.mgalery.keys.browse.PrivateBrowserContract.State

@Composable
fun PrivateBrowserRoute(
    onOpenPhoto: (tagId: Long?, mediaId: Long) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PrivateBrowserViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenViewer -> onOpenPhoto(effect.tagId, effect.mediaId)
        }
    }
    PrivateBrowserScreen(
        state = state,
        photos = photos,
        onIntent = viewModel::onIntent,
        modifier = modifier,
    )
}

/** Single-select chips (All private + each private tag) over the shared photo grid. */
@Composable
fun PrivateBrowserScreen(
    state: State,
    photos: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "all") {
                BrowseChip(
                    label = stringResource(R.string.keys_browse_all),
                    selected = state.selectedTagId == null,
                    onClick = { onIntent(Intent.TagSelected(null)) },
                )
            }
            items(state.tags, key = { it.id }) { tag ->
                BrowseChip(
                    label = tag.name,
                    selected = tag.id == state.selectedTagId,
                    onClick = { onIntent(Intent.TagSelected(tag.id)) },
                )
            }
        }
        if (photos.isLoadedEmpty) {
            EmptyState(icon = Icons.Outlined.Lock, title = stringResource(R.string.keys_browse_empty))
        } else {
            PhotoGrid(
                items = photos,
                columns = state.columns,
                onColumnsChange = { onIntent(Intent.ColumnsChanged(it)) },
                onPhotoClick = { onIntent(Intent.PhotoClicked(it.id)) },
            )
        }
    }
}

@Composable
private fun BrowseChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = if (selected) {
            {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                )
            }
        } else {
            null
        },
    )
}
```

- [ ] **Step 6: Run the tests** — `:app:testDebugUnitTest --tests com.syes.mgalery.keys.*`. Expected: PASS (2 + 5).

- [ ] **Step 7: ktlint and staging** — `ktlintFormat`, `ktlintCheck`; then
    ```
    git add app/src/main/java/com/syes/mgalery/keys/reveal/RevealContract.kt app/src/main/java/com/syes/mgalery/keys/reveal/RevealViewModel.kt app/src/main/java/com/syes/mgalery/keys/reveal/RevealScreen.kt app/src/main/java/com/syes/mgalery/keys/browse/PrivateBrowserContract.kt app/src/main/java/com/syes/mgalery/keys/browse/PrivateBrowserViewModel.kt app/src/main/java/com/syes/mgalery/keys/browse/PrivateBrowserScreen.kt app/src/test/java/com/syes/mgalery/keys/reveal/RevealViewModelTest.kt app/src/test/java/com/syes/mgalery/keys/browse/PrivateBrowserViewModelTest.kt
    ```

### Task 9: Manage private tags (and the shared name dialog)

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/feature/tags/TagNameDialog.kt`, `app/src/main/java/com/syes/mgalery/keys/manage/{PrivateTagsContract,PrivateTagsViewModel,PrivateTagsScreen}.kt`
- Modify: `app/.../feature/tags/TagManagerScreen.kt`, `app/src/main/res/values/strings.xml`
- Test: `app/src/test/java/com/syes/mgalery/keys/manage/PrivateTagsViewModelTest.kt`

- [ ] **Step 1: Write the failing test** — `app/src/test/java/com/syes/mgalery/keys/manage/PrivateTagsViewModelTest.kt`:

```kotlin
package com.syes.mgalery.keys.manage

import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.testing.FakeRevealSelectionRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.usecase.tag.CreateTag
import com.syes.mgalery.domain.usecase.tag.DeleteTag
import com.syes.mgalery.domain.usecase.tag.ObservePrivateTagsWithCounts
import com.syes.mgalery.domain.usecase.tag.RenameTag
import com.syes.mgalery.keys.manage.PrivateTagsContract.Dialog
import com.syes.mgalery.keys.manage.PrivateTagsContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PrivateTagsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val tags = FakeTagRepository()
    private val selection = FakeRevealSelectionRepository()

    private fun viewModel() = PrivateTagsViewModel(
        ObservePrivateTagsWithCounts(tags),
        CreateTag(tags),
        RenameTag(tags),
        DeleteTag(tags, selection),
    )

    @Test
    fun `lists private tags with their counts`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        tags.add("Beach")
        tags.assign(listOf(1, 2), listOf(ana.id))

        assertEquals(
            listOf(TagWithCount(ana, 2), TagWithCount(FakeTagRepository.PRIVATE_TAG, 0)),
            viewModel().state.value.tags,
        )
    }

    @Test
    fun `create saves a private tag and closes the dialog`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.NameChanged(" House "))
        viewModel.onIntent(Intent.NameConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertTrue(tags.tagsState.value.single { it.name == "House" }.isPrivate)
    }

    @Test
    fun `a taken name keeps the dialog with an inline error until the text changes`() = runTest {
        tags.add("Beach")
        val viewModel = viewModel()
        viewModel.onIntent(Intent.CreateClicked)
        viewModel.onIntent(Intent.NameChanged("beach"))
        viewModel.onIntent(Intent.NameConfirmed)

        assertEquals(Dialog.Create("beach", TagNameError.DUPLICATE), viewModel.state.value.dialog)

        viewModel.onIntent(Intent.NameChanged("beach 2"))
        assertEquals(Dialog.Create("beach 2"), viewModel.state.value.dialog)
    }

    @Test
    fun `rename saves the new name`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        val viewModel = viewModel()
        viewModel.onIntent(Intent.RenameClicked(ana))
        viewModel.onIntent(Intent.NameChanged("Ana M"))
        viewModel.onIntent(Intent.NameConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertEquals("Ana M", tags.tagsState.value.single { it.id == ana.id }.name)
    }

    @Test
    fun `the built-in Private tag offers neither rename nor delete`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.RenameClicked(FakeTagRepository.PRIVATE_TAG))
        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(FakeTagRepository.PRIVATE_TAG, 0)))

        assertNull(viewModel.state.value.dialog)
    }

    @Test
    fun `delete confirms, then removes the tag and its switch`() = runTest {
        val ana = tags.add("Ana", isPrivate = true)
        selection.state.value = setOf(ana.id)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(ana, 3)))
        assertEquals(Dialog.Delete(ana, 3), viewModel.state.value.dialog)
        viewModel.onIntent(Intent.DeleteConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertFalse(ana in tags.tagsState.value)
        assertEquals(emptySet<Long>(), selection.state.value)
    }
}
```

- [ ] **Step 2: Run it to see it fail** — `:app:testDebugUnitTest --tests com.syes.mgalery.keys.manage.*`. Expected: compilation FAILS.

- [ ] **Step 3: Strings** — in `strings.xml`, after `<string name="keys_browse_empty">…`:

```xml
    <string name="keys_tab_manage">Private tags</string>
    <string name="private_tags_new">New private tag</string>
    <string name="private_tags_create">Create</string>
    <plurals name="private_tags_delete_body">
        <item quantity="one">It\'s on %d photo. Photos with only this private tag will become visible in Veil.</item>
        <item quantity="other">It\'s on %d photos. Photos with only this private tag will become visible in Veil.</item>
    </plurals>
```

- [ ] **Step 4: Shared name dialog** — create `app/src/main/java/com/syes/mgalery/feature/tags/TagNameDialog.kt`:

```kotlin
package com.syes.mgalery.feature.tags

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.syes.mgalery.R
import com.syes.mgalery.domain.model.TagNameError

/**
 * A tag-name dialog (create or rename) with an inline error (spec §7). The field owns its text:
 * echoing it back from the ViewModel's state can drop or reorder characters, so [onNameChange]
 * hears every change instead. [textKey] names what is edited, so the text survives rotation.
 */
@Composable
fun TagNameDialog(
    title: String,
    initialName: String,
    textKey: Any,
    error: TagNameError?,
    confirmLabel: String,
    onNameChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            var text by rememberSaveable(textKey) { mutableStateOf(initialName) }
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    onNameChange(it)
                },
                label = { Text(stringResource(R.string.tags_name_label)) },
                singleLine = true,
                isError = error != null,
                supportingText = if (error != null) {
                    { Text(tagNameErrorText(error)) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onConfirm() }),
                modifier = Modifier.focusRequester(focusRequester),
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
```

In `feature/tags/TagManagerScreen.kt` replace the whole `RenameDialog` function with

```kotlin
@Composable
private fun RenameDialog(dialog: Dialog.Rename, onIntent: (Intent) -> Unit) {
    TagNameDialog(
        title = stringResource(R.string.tags_rename_title),
        initialName = dialog.name,
        textKey = dialog.tag.id,
        error = dialog.error,
        confirmLabel = stringResource(R.string.tags_save),
        onNameChange = { onIntent(Intent.NameChanged(it)) },
        onConfirm = { onIntent(Intent.RenameConfirmed) },
        onDismiss = { onIntent(Intent.DialogDismissed) },
    )
}
```

and remove the imports it no longer needs: `KeyboardActions`, `KeyboardOptions`, `OutlinedTextField`, `LaunchedEffect`, `mutableStateOf`, `remember`, `rememberSaveable`, `setValue`, `FocusRequester`, `focusRequester`, `ImeAction`, `KeyboardCapitalization` (`ktlintFormat` also drops unused imports; check with `git diff`).

- [ ] **Step 5: Contract and ViewModel**

`app/src/main/java/com/syes/mgalery/keys/manage/PrivateTagsContract.kt`:

```kotlin
package com.syes.mgalery.keys.manage

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagWithCount

object PrivateTagsContract {
    /** [dialog] lives in the state, so it survives rotation. */
    data class State(
        val loaded: Boolean = false,
        val tags: List<TagWithCount> = emptyList(),
        val dialog: Dialog? = null,
    ) : UiState

    sealed interface Dialog {
        data class Create(val name: String = "", val error: TagNameError? = null) : Dialog

        data class Rename(val tag: Tag, val name: String, val error: TagNameError? = null) :
            Dialog

        data class Delete(val tag: Tag, val count: Int) : Dialog
    }

    sealed interface Intent : UiIntent {
        data object CreateClicked : Intent
        data class RenameClicked(val tag: Tag) : Intent
        data class NameChanged(val name: String) : Intent

        /** Save in the Create or Rename dialog. */
        data object NameConfirmed : Intent

        data class DeleteClicked(val item: TagWithCount) : Intent
        data object DeleteConfirmed : Intent
        data object DialogDismissed : Intent
    }

    /** No one-off effects: every change shows in the state. */
    sealed interface Effect : UiEffect
}
```

`app/src/main/java/com/syes/mgalery/keys/manage/PrivateTagsViewModel.kt`:

```kotlin
package com.syes.mgalery.keys.manage

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.usecase.tag.CreateTag
import com.syes.mgalery.domain.usecase.tag.DeleteTag
import com.syes.mgalery.domain.usecase.tag.ObservePrivateTagsWithCounts
import com.syes.mgalery.domain.usecase.tag.RenameTag
import com.syes.mgalery.keys.manage.PrivateTagsContract.Dialog
import com.syes.mgalery.keys.manage.PrivateTagsContract.Effect
import com.syes.mgalery.keys.manage.PrivateTagsContract.Intent
import com.syes.mgalery.keys.manage.PrivateTagsContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Spec §3.5 Manage private tags: create, rename and delete (confirmed: photos with only that
 * private tag become visible). The built-in "Private" never gets a dialog. Counts are inclusive.
 */
@HiltViewModel
class PrivateTagsViewModel @Inject constructor(
    observePrivateTagsWithCounts: ObservePrivateTagsWithCounts,
    private val createTag: CreateTag,
    private val renameTag: RenameTag,
    private val deleteTag: DeleteTag,
) : MviViewModel<State, Intent, Effect>(State()) {

    /** A save in flight: a double tap on Create / Save must not run it twice. */
    private var saving = false

    init {
        observePrivateTagsWithCounts()
            .onEach { tags -> reduce { copy(loaded = true, tags = tags) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.CreateClicked -> reduce { copy(dialog = Dialog.Create()) }

            is Intent.RenameClicked -> if (!intent.tag.isBuiltIn) {
                reduce { copy(dialog = Dialog.Rename(intent.tag, intent.tag.name)) }
            }

            is Intent.NameChanged -> reduce {
                val edited = when (val open = dialog) {
                    is Dialog.Create -> open.copy(name = intent.name, error = null)
                    is Dialog.Rename -> open.copy(name = intent.name, error = null)
                    else -> open
                }
                copy(dialog = edited)
            }

            Intent.NameConfirmed -> save()

            is Intent.DeleteClicked -> if (!intent.item.tag.isBuiltIn) {
                reduce { copy(dialog = Dialog.Delete(intent.item.tag, intent.item.count)) }
            }

            Intent.DeleteConfirmed -> {
                val delete = currentState.dialog as? Dialog.Delete ?: return
                reduce { copy(dialog = null) }
                // DeleteTag also turns the tag's Show in Veil switch off.
                viewModelScope.launch { deleteTag(delete.tag.id) }
            }

            Intent.DialogDismissed -> reduce { copy(dialog = null) }
        }
    }

    private fun save() {
        val open = currentState.dialog
        if (saving || (open !is Dialog.Create && open !is Dialog.Rename)) return
        saving = true
        viewModelScope.launch {
            try {
                val result = when (open) {
                    is Dialog.Create -> createTag(open.name, isPrivate = true)
                    is Dialog.Rename -> renameTag(open.tag.id, open.name)
                    else -> return@launch
                }
                when (result) {
                    is TagEditResult.InvalidName ->
                        reduce { copy(dialog = dialog.withError(result.error)) }

                    // Saved, or NotAllowed (deleted meanwhile): nothing left to edit.
                    else -> reduce { copy(dialog = null) }
                }
            } finally {
                saving = false
            }
        }
    }

    private fun Dialog?.withError(error: TagNameError): Dialog? = when (this) {
        is Dialog.Create -> copy(error = error)
        is Dialog.Rename -> copy(error = error)
        else -> this
    }
}
```

- [ ] **Step 6: Screen** — `app/src/main/java/com/syes/mgalery/keys/manage/PrivateTagsScreen.kt`:

```kotlin
package com.syes.mgalery.keys.manage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.feature.tags.TagNameDialog
import com.syes.mgalery.keys.manage.PrivateTagsContract.Dialog
import com.syes.mgalery.keys.manage.PrivateTagsContract.Intent
import com.syes.mgalery.keys.manage.PrivateTagsContract.State

@Composable
fun PrivateTagsRoute(
    modifier: Modifier = Modifier,
    viewModel: PrivateTagsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    PrivateTagsScreen(state = state, onIntent = viewModel::onIntent, modifier = modifier)
}

/** "New private tag", then every private tag with its count, rename and delete. */
@Composable
fun PrivateTagsScreen(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    LazyColumn(modifier.fillMaxSize()) {
        item(key = "new") {
            ListItem(
                headlineContent = { Text(stringResource(R.string.private_tags_new)) },
                leadingContent = { Icon(Icons.Outlined.Add, contentDescription = null) },
                modifier = Modifier.clickable(role = Role.Button) {
                    onIntent(Intent.CreateClicked)
                },
            )
        }
        items(state.tags, key = { it.tag.id }) { item -> PrivateTagRow(item, onIntent) }
    }
    when (val dialog = state.dialog) {
        is Dialog.Create -> TagNameDialog(
            title = stringResource(R.string.private_tags_new),
            initialName = dialog.name,
            textKey = "create",
            error = dialog.error,
            confirmLabel = stringResource(R.string.private_tags_create),
            onNameChange = { onIntent(Intent.NameChanged(it)) },
            onConfirm = { onIntent(Intent.NameConfirmed) },
            onDismiss = { onIntent(Intent.DialogDismissed) },
        )

        is Dialog.Rename -> TagNameDialog(
            title = stringResource(R.string.tags_rename_title),
            initialName = dialog.name,
            textKey = dialog.tag.id,
            error = dialog.error,
            confirmLabel = stringResource(R.string.tags_save),
            onNameChange = { onIntent(Intent.NameChanged(it)) },
            onConfirm = { onIntent(Intent.NameConfirmed) },
            onDismiss = { onIntent(Intent.DialogDismissed) },
        )

        is Dialog.Delete -> DeleteDialog(dialog, onIntent)

        null -> Unit
    }
}

@Composable
private fun PrivateTagRow(item: TagWithCount, onIntent: (Intent) -> Unit) {
    ListItem(
        headlineContent = {
            Text(item.tag.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            Text(pluralStringResource(R.plurals.album_count, item.count, item.count))
        },
        leadingContent = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        trailingContent = if (item.tag.isBuiltIn) {
            null
        } else {
            {
                Row {
                    IconButton(onClick = { onIntent(Intent.RenameClicked(item.tag)) }) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription =
                                stringResource(R.string.tags_rename_named, item.tag.name),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.DeleteClicked(item)) }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription =
                                stringResource(R.string.tags_delete_named, item.tag.name),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun DeleteDialog(dialog: Dialog.Delete, onIntent: (Intent) -> Unit) {
    AlertDialog(
        onDismissRequest = { onIntent(Intent.DialogDismissed) },
        title = { Text(stringResource(R.string.tags_delete_title, dialog.tag.name)) },
        text = {
            Text(
                pluralStringResource(R.plurals.private_tags_delete_body, dialog.count, dialog.count),
            )
        },
        confirmButton = {
            TextButton(onClick = { onIntent(Intent.DeleteConfirmed) }) {
                Text(stringResource(R.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = { onIntent(Intent.DialogDismissed) }) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@PreviewLightDark
@Composable
private fun PrivateTagsPreview() {
    val tags = listOf(
        TagWithCount(Tag(2, "Ana", isPrivate = true, isBuiltIn = false), 12),
        TagWithCount(Tag(1, "Private", isPrivate = true, isBuiltIn = true), 0),
    )
    VeilTheme {
        Surface { PrivateTagsScreen(state = State(loaded = true, tags = tags), onIntent = {}) }
    }
}
```

- [ ] **Step 7: Run the tests** — `:app:testDebugUnitTest`. Expected: all PASS (the Tag manager tests too: its dialog only moved).

- [ ] **Step 8: ktlint and staging** — `ktlintFormat`, `ktlintCheck`; then
    ```
    git add app/src/main/java/com/syes/mgalery/feature/tags/TagNameDialog.kt app/src/main/java/com/syes/mgalery/keys/manage/PrivateTagsContract.kt app/src/main/java/com/syes/mgalery/keys/manage/PrivateTagsViewModel.kt app/src/main/java/com/syes/mgalery/keys/manage/PrivateTagsScreen.kt app/src/test/java/com/syes/mgalery/keys/manage/PrivateTagsViewModelTest.kt
    ```

### Task 10: The Keys gate, its navigation and `KeysActivity`

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/keys/gate/{KeysGateContract,KeysGateViewModel,KeysGateScreen}.kt`, `app/src/main/java/com/syes/mgalery/keys/KeysHome.kt`, `app/src/main/java/com/syes/mgalery/navigation/KeysNavigation.kt`
- Modify: `app/.../keys/KeysActivity.kt` (gate wiring; its existing `FLAG_SECURE` is removed), `app/.../navigation/VeilNavigation.kt`, `app/.../designsystem/component/VeilPlaceholder.kt`, `app/.../core/system/SystemIntents.kt`, `app/src/main/res/values/strings.xml`
- Test: `app/src/test/java/com/syes/mgalery/keys/gate/KeysGateViewModelTest.kt`

- [ ] **Step 1: Write the failing test** — `app/src/test/java/com/syes/mgalery/keys/gate/KeysGateViewModelTest.kt`:

```kotlin
package com.syes.mgalery.keys.gate

import app.cash.turbine.test
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.keys.gate.KeysGateContract.Effect
import com.syes.mgalery.keys.gate.KeysGateContract.Gate
import com.syes.mgalery.keys.gate.KeysGateContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class KeysGateViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private var secure = true

    private fun viewModel() = KeysGateViewModel(DeviceSecurity { secure })

    @Test
    fun `every start asks for the prompt, and a stop relocks`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Success))
            assertEquals(Gate.UNLOCKED, viewModel.state.value.gate)

            viewModel.onIntent(Intent.Stopped)
            assertEquals(Gate.LOCKED, viewModel.state.value.gate)
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }

    @Test
    fun `a start while the prompt is up doesn't ask twice`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.Stopped)
            viewModel.onIntent(Intent.Started)
            expectNoEvents()
        }
    }

    @Test
    fun `a cancelled prompt leaves the unlock button`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            assertEquals(Effect.RequestUnlock, awaitItem())
            viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Cancelled))
            assertEquals(Gate.LOCKED, viewModel.state.value.gate)

            viewModel.onIntent(Intent.UnlockClicked)
            assertEquals(Effect.RequestUnlock, awaitItem())
        }
    }

    @Test
    fun `a failure shows the system message and stays locked`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.UnlockFinished(UnlockResult.Failed("Too many attempts")))

        assertEquals(Gate.LOCKED, viewModel.state.value.gate)
        assertEquals("Too many attempts", viewModel.state.value.error)
    }

    @Test
    fun `without a screen lock the gate explains and never prompts`() = runTest {
        secure = false
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.Started)
            viewModel.onIntent(Intent.UnlockClicked)
            expectNoEvents()
        }
        assertEquals(Gate.NO_SCREEN_LOCK, viewModel.state.value.gate)
    }
}
```

- [ ] **Step 2: Run it to see it fail** — `:app:testDebugUnitTest --tests com.syes.mgalery.keys.gate.*`. Expected: compilation FAILS.

- [ ] **Step 3: Strings** — in `strings.xml`:
  - remove `<string name="placeholder_keys_subtitle">…</string>` (its only user, the M0 placeholder, goes away in Step 7);
  - add after `<string name="private_tags_create">…`:

```xml
    <string name="keys_locked_title">Veil Keys is locked</string>
    <string name="keys_locked_body">Unlock to choose which private tags Veil can show.</string>
    <string name="keys_unlock">Unlock</string>
    <string name="keys_unlock_title">Open Veil Keys</string>
    <string name="no_screen_lock_body">Private photos stay hidden until this phone has a PIN, pattern or password.</string>
    <string name="action_open_security_settings">Open security settings</string>
```

- [ ] **Step 4: Gate contract and ViewModel**

`app/src/main/java/com/syes/mgalery/keys/gate/KeysGateContract.kt`:

```kotlin
package com.syes.mgalery.keys.gate

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.privacy.UnlockResult

object KeysGateContract {
    enum class Gate { LOCKED, UNLOCKED, NO_SCREEN_LOCK }

    /** [error] is the system's message after a failed prompt (lockout included). */
    data class State(val gate: Gate = Gate.LOCKED, val error: String? = null) : UiState

    sealed interface Intent : UiIntent {
        /** `KeysActivity.onStart`: every foreground asks again (spec §3.5). */
        data object Started : Intent

        /** `KeysActivity.onStop`, not for a rotation: relock. */
        data object Stopped : Intent

        data object UnlockClicked : Intent
        data class UnlockFinished(val result: UnlockResult) : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestUnlock : Effect
    }
}
```

`app/src/main/java/com/syes/mgalery/keys/gate/KeysGateViewModel.kt`:

```kotlin
package com.syes.mgalery.keys.gate

import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.privacy.DeviceSecurity
import com.syes.mgalery.core.privacy.UnlockResult
import com.syes.mgalery.keys.gate.KeysGateContract.Effect
import com.syes.mgalery.keys.gate.KeysGateContract.Gate
import com.syes.mgalery.keys.gate.KeysGateContract.Intent
import com.syes.mgalery.keys.gate.KeysGateContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/**
 * Veil Keys' own lock (spec §3.5): BiometricPrompt on every start, relock on every stop. It never
 * touches Veil's lock. Activity-scoped, so a rotation keeps it open.
 */
@HiltViewModel
class KeysGateViewModel @Inject constructor(
    private val deviceSecurity: DeviceSecurity,
) : MviViewModel<State, Intent, Effect>(State()) {

    /**
     * A prompt is up. If the system's credential screen ever stops and restarts Keys, that must
     * neither relock under it nor ask a second time. A result lost to a rotation leaves the
     * Unlock button, which always asks.
     */
    private var prompting = false

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.Started ->
                if (currentState.gate != Gate.UNLOCKED && !prompting) requestUnlock()

            Intent.Stopped ->
                if (!prompting) reduce { copy(gate = Gate.LOCKED, error = null) }

            Intent.UnlockClicked -> requestUnlock()

            is Intent.UnlockFinished -> {
                prompting = false
                when (val result = intent.result) {
                    UnlockResult.Success -> reduce { copy(gate = Gate.UNLOCKED, error = null) }
                    UnlockResult.Cancelled -> Unit
                    is UnlockResult.Failed -> reduce { copy(error = result.message) }
                }
            }
        }
    }

    private fun requestUnlock() {
        // Spec §3.4, §7: no secure lock screen, no private features.
        if (!deviceSecurity.canUnlock()) {
            reduce { copy(gate = Gate.NO_SCREEN_LOCK) }
            return
        }
        reduce { copy(gate = Gate.LOCKED) }
        prompting = true
        emit(Effect.RequestUnlock)
    }
}
```

- [ ] **Step 5: Run the gate test** — `:app:testDebugUnitTest --tests com.syes.mgalery.keys.gate.*`. Expected: PASS (5 tests).

- [ ] **Step 6: Gate screen and placeholder slot**

In `designsystem/component/VeilPlaceholder.kt` add `import androidx.compose.foundation.layout.ColumnScope`, add a last parameter `actions: @Composable ColumnScope.() -> Unit = {},` after `markRes`, document it in the KDoc ("[actions] go under the subtitle."), and after the subtitle `Text(…)` add:

```kotlin
            Spacer(Modifier.height(24.dp))
            actions()
```

In `core/system/SystemIntents.kt` append:

```kotlin
/** The screen-lock settings (spec §7: private features need one). False when unavailable. */
fun Context.openSecuritySettings(): Boolean = try {
    startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
    true
} catch (e: ActivityNotFoundException) {
    false
}
```

Create `app/src/main/java/com/syes/mgalery/keys/gate/KeysGateScreen.kt`:

```kotlin
package com.syes.mgalery.keys.gate

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.syes.mgalery.R
import com.syes.mgalery.core.system.openSecuritySettings
import com.syes.mgalery.designsystem.component.VeilPlaceholder
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.keys.gate.KeysGateContract.Gate
import com.syes.mgalery.keys.gate.KeysGateContract.Intent
import com.syes.mgalery.keys.gate.KeysGateContract.State

/** What Veil Keys shows while locked: Unlock, or why it can't (no screen lock). */
@Composable
fun KeysGateScreen(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val noScreenLock = state.gate == Gate.NO_SCREEN_LOCK
    VeilPlaceholder(
        title = stringResource(
            if (noScreenLock) R.string.no_screen_lock else R.string.keys_locked_title,
        ),
        subtitle = state.error ?: stringResource(
            if (noScreenLock) R.string.no_screen_lock_body else R.string.keys_locked_body,
        ),
        modifier = modifier,
        markRes = R.drawable.ic_keys_foreground,
    ) {
        if (noScreenLock) {
            Button(onClick = { context.openSecuritySettings() }) {
                Text(stringResource(R.string.action_open_security_settings))
            }
        } else {
            Button(onClick = { onIntent(Intent.UnlockClicked) }) {
                Text(stringResource(R.string.keys_unlock))
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun KeysGatePreview() {
    VeilTheme { KeysGateScreen(state = State(), onIntent = {}) }
}
```

- [ ] **Step 7: Keys home, navigation and activity**

In `navigation/VeilNavigation.kt` change `private fun rememberNavigationGuard(` to `internal fun rememberNavigationGuard(` (Keys uses it too).

Create `app/src/main/java/com/syes/mgalery/keys/KeysHome.kt`:

```kotlin
package com.syes.mgalery.keys

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.syes.mgalery.R
import com.syes.mgalery.keys.browse.PrivateBrowserRoute
import com.syes.mgalery.keys.manage.PrivateTagsRoute
import com.syes.mgalery.keys.reveal.RevealRoute

private enum class KeysTab(val icon: ImageVector, @StringRes val label: Int) {
    SHOW(Icons.Outlined.Visibility, R.string.keys_tab_show),
    BROWSE(Icons.Outlined.PhotoLibrary, R.string.keys_tab_browse),
    MANAGE(Icons.Outlined.LocalOffer, R.string.keys_tab_manage),
}

/** Spec §6.2 KeysHome { Show in Veil | Browse private | Manage private tags }. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeysHome(onOpenPhoto: (tagId: Long?, mediaId: Long) -> Unit, modifier: Modifier = Modifier) {
    var tab by rememberSaveable { mutableStateOf(KeysTab.SHOW) }
    val tabStates = rememberSaveableStateHolder()
    Scaffold(
        modifier = modifier,
        topBar = { TopAppBar(title = { Text(stringResource(tab.label)) }) },
        bottomBar = {
            NavigationBar {
                KeysTab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = { Icon(entry.icon, contentDescription = null) },
                        label = { Text(stringResource(entry.label)) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            tabStates.SaveableStateProvider(tab) {
                when (tab) {
                    KeysTab.SHOW -> RevealRoute()
                    KeysTab.BROWSE -> PrivateBrowserRoute(onOpenPhoto = onOpenPhoto)
                    KeysTab.MANAGE -> PrivateTagsRoute()
                }
            }
        }
    }
}
```

Create `app/src/main/java/com/syes/mgalery/navigation/KeysNavigation.kt`:

```kotlin
package com.syes.mgalery.navigation

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.syes.mgalery.core.privacy.PrivacyMode
import com.syes.mgalery.core.ui.LocalSharedTransitionScope
import com.syes.mgalery.feature.details.DetailsRoute
import com.syes.mgalery.feature.tags.TagPickerRoute
import com.syes.mgalery.feature.viewer.ViewerRoute
import com.syes.mgalery.keys.KeysHome
import kotlinx.serialization.Serializable

@Serializable
data object KeysHomeKey : NavKey

/**
 * Veil Keys' back stack (spec §6.2): KeysHome → Viewer (inclusive private browse) → Details or
 * Tags sheet, all in [PrivacyMode.KEYS]. Composed only while the gate is open, so a relock starts
 * over from the first tab.
 */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
@Composable
fun KeysNavigation() {
    val backStack = rememberNavBackStack(KeysHomeKey)
    val bottomSheetStrategy = remember { BottomSheetSceneStrategy<NavKey>() }
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    // Over the black viewer: light status-bar icons; the nav bar sits over the sheet surface.
    val overViewer = BottomSheetSceneStrategy.bottomSheet(
        ModalBottomSheetProperties(
            isAppearanceLightStatusBars = false,
            isAppearanceLightNavigationBars = !darkTheme,
        ),
    )
    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
            NavDisplay(
                backStack = backStack,
                onBack = { backStack.removeLastOrNull() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                sceneStrategies = listOf(bottomSheetStrategy),
                entryProvider = entryProvider {
                    entry<KeysHomeKey> {
                        val guard = rememberNavigationGuard(backStack, KeysHomeKey)
                        KeysHome(
                            onOpenPhoto = { tagId, mediaId ->
                                val album = AlbumRef.Private(tagId)
                                guard { backStack.push(ViewerKey(album, mediaId)) }
                            },
                        )
                    }
                    entry<ViewerKey> { key ->
                        val guard = rememberNavigationGuard(backStack, key)
                        ViewerRoute(
                            filter = key.album.toFilter(),
                            mediaId = key.mediaId,
                            onBack = { backStack.popThrough(key) },
                            onOpenDetails = { mediaId ->
                                guard { backStack.push(DetailsKey(mediaId)) }
                            },
                            onOpenTags = { mediaId ->
                                guard { backStack.push(ViewerTagsKey(mediaId)) }
                            },
                            onCurrentMediaChanged = { mediaId ->
                                val top = backStack.lastOrNull()
                                if (top != null && sheetIsStale(top, mediaId)) {
                                    backStack.popThrough(top)
                                }
                            },
                        )
                    }
                    entry<DetailsKey>(metadata = overViewer) { key ->
                        DetailsRoute(mediaId = key.mediaId, mode = PrivacyMode.KEYS)
                    }
                    entry<ViewerTagsKey>(metadata = overViewer) { key ->
                        TagPickerRoute(
                            mediaIds = listOf(key.mediaId),
                            mode = PrivacyMode.KEYS,
                            onClose = { backStack.popThrough(key) },
                        )
                    }
                },
            )
        }
    }
}
```

Replace `app/src/main/java/com/syes/mgalery/keys/KeysActivity.kt`. This also **removes the screenshot blocking** (Decision 6): delete the existing `window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)` line in `onCreate` and its now-unused `import android.view.WindowManager`, and drop "Screenshots and the Recents preview are always blocked" from the class KDoc. The replacement below already has none of them:

```kotlin
package com.syes.mgalery.keys

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import com.syes.mgalery.AppShellViewModel
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.privacy.LocalHidePrivate
import com.syes.mgalery.core.privacy.rememberUnlockPrompt
import com.syes.mgalery.core.ui.setVeilContent
import com.syes.mgalery.keys.gate.KeysGateContract.Effect
import com.syes.mgalery.keys.gate.KeysGateContract.Gate
import com.syes.mgalery.keys.gate.KeysGateContract.Intent
import com.syes.mgalery.keys.gate.KeysGateScreen
import com.syes.mgalery.keys.gate.KeysGateViewModel
import com.syes.mgalery.navigation.KeysNavigation
import dagger.hilt.android.AndroidEntryPoint

/**
 * "Veil Keys": a second launcher entry (own icon, label and task) that manages which private tags
 * Veil may reveal (spec §3.5). BiometricPrompt on every start, relock on every stop.
 */
@AndroidEntryPoint
class KeysActivity : FragmentActivity() {

    private val shellViewModel: AppShellViewModel by viewModels()
    private val gateViewModel: KeysGateViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setKeepOnScreenCondition { shellViewModel.settings.value == null }
        setVeilContent(shellViewModel) {
            CompositionLocalProvider(LocalHidePrivate provides false) {
                KeysRoot(gateViewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        gateViewModel.onIntent(Intent.Started)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) gateViewModel.onIntent(Intent.Stopped)
    }
}

@Composable
private fun KeysRoot(viewModel: KeysGateViewModel) {
    // Not lifecycle-aware on purpose: the relock taken in onStop must reach the content before
    // the first frame after coming back.
    val state by viewModel.state.collectAsState()
    val unlock = rememberUnlockPrompt(stringResource(R.string.keys_unlock_title)) { result ->
        viewModel.onIntent(Intent.UnlockFinished(result))
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.RequestUnlock -> unlock()
        }
    }
    if (state.gate == Gate.UNLOCKED) {
        KeysNavigation()
    } else {
        KeysGateScreen(state = state, onIntent = viewModel::onIntent)
    }
}
```

- [ ] **Step 8: Run everything** — `:app:testDebugUnitTest`, `:app:lintDebug` (no new errors; `UnusedResources` must not list M4 strings), `:app:assembleDebug`. Expected: PASS / no new errors / BUILD SUCCESSFUL.

- [ ] **Step 9: ktlint and staging** — `ktlintFormat`, `ktlintCheck`; then
    ```
    git add app/src/main/java/com/syes/mgalery/keys/gate/KeysGateContract.kt app/src/main/java/com/syes/mgalery/keys/gate/KeysGateViewModel.kt app/src/main/java/com/syes/mgalery/keys/gate/KeysGateScreen.kt app/src/main/java/com/syes/mgalery/keys/KeysHome.kt app/src/main/java/com/syes/mgalery/navigation/KeysNavigation.kt app/src/test/java/com/syes/mgalery/keys/gate/KeysGateViewModelTest.kt
    ```

- [ ] **Checkpoint C (user commits)** — stop and tell the user Phase C is ready to commit (new files staged). Suggested message: `feat(m4): Veil Keys with gate, Show in Veil, Browse private and private tags`.

---

## Phase D — Verification

### Task 11: Full check and a short device run

The user prefers minimal adb testing: rows 1–10 are the high-value checks, 11–12 are optional.

- [ ] **Step 1: Static checks and tests** — Gradle tool, one at a time:
  - `ktlintFormat ktlintCheck` — clean.
  - `:domain:test :data:testDebugUnitTest :app:testDebugUnitTest` — all PASS.
  - `:app:lintDebug` — no new errors.
  - `:app:assembleDebug` — BUILD SUCCESSFUL.

- [ ] **Step 2: Device run on the API 37 emulator** (`emulator-5554`).
  - Install over the M3 build with Gradle tool `:app:installDebug`, which keeps the data.
  - Shell commands run with `pty: false`. If adb hangs, wait and retry.
  - Start without a screen lock (`adb shell locksettings clear --old 1234` if one is set). Row 2 sets one with `adb shell locksettings set-pin 1234`.
  - At the BiometricPrompt, type the PIN with `adb shell input text 1234` and then `adb shell input keyevent 66`.

| # | Check | Expected |
|---|---|---|
| 1 | Open Veil over M3 | Opens locked (🔒 left of ⋮ on all three Home tabs). Photos, favorites, tags and the bin are intact (Room 4 → 5) |
| 2 | No screen lock: tap 🔒; open Veil Keys | Veil: snackbar "Set a screen lock to use Private tags", stays locked. Keys: the gate explains it, with "Open security settings". Then run `locksettings set-pin 1234` |
| 3 | Open Veil Keys | The prompt appears by itself. Back leaves the gate with Unlock, and Unlock + PIN opens the tabs. In Private tags, create "Ana" and "House"; "Private" has no rename or delete. In Show in Veil, turn Ana on |
| 4 | Veil: 🔒 → PIN | 🔓 with a badge "1". The picker for photo A lists Ana, House and Private with lock icons. A gets Ana and stays, with a 🔒 badge. Photo B gets Ana (stays), then House: B disappears, the sheet closes, snackbar "Hidden by “House”…" |
| 5 | While unlocked: `adb exec-out screencap -p > /tmp/veil_m4.png`; same in Veil Keys (unlocked) | Screenshots work in Veil and Veil Keys: both images show the content, not a black frame (no screenshot blocking, Decision 6) |
| 6 | Home button, reopen Veil | 🔒, and no frame with A. A is gone from Photos, the folder count/cover, Search chips (Ana) and the viewer |
| 7 | Unlock; rotate; trash a photo with the consent dialog (MANAGE_MEDIA off) and approve | Still unlocked after rotation and after the dialog |
| 8 | Unlocked: open A in the viewer → Share → dismiss the Sharesheet | Veil is locked when the sheet closes, and A is gone |
| 9 | Veil Keys → Browse private | All private shows A and B. The House chip shows B only (inclusive). B in the viewer → Details lists Ana and House. Delete House in Private tags: the dialog says "…Photos with only this private tag will become visible in Veil." Then in Veil, unlocked, B is visible with 🔒 |
| 10 | Leave Keys (Home), come back from Recents | The prompt again, then the first tab |
| 11 | Optional: wrong PIN until lockout | The system's message shows as a snackbar (Veil) or under the gate title (Keys), and nothing unlocks |
| 12 | Optional, resets the media index: `adb shell pm clear com.android.providers.media.module`, reboot, open Veil | No crash. Locked: A and B stay hidden (carried tags). Unlocked: A shows with 🔒 |

- [ ] **Checkpoint D (user commits)** — record the results in a "Device verification" section at the end of this plan, then stop and tell the user it's ready to commit. Suggested message: `feat(m4): private tags and Veil Keys verified on device`. Update memory:
  - `veil-project-status.md`: M4 done; v1 complete.
  - `veil-deferred-review-items.md`: remove the two privacy items (decided in Decisions 12 and 13), and add anything new from the M4 reviews.

---

## Self-review

**Spec coverage (M4 row of §9 and the sections it depends on):**

| Requirement | Task |
|---|---|
| Veil always opens locked; `LockState` in memory, never persisted (§3.4, §5.3) | 1, 2 |
| Strict rule: hidden everywhere — grid, albums, counts, covers, search, viewer, bin (§3.4, §5.2) | 3 (SQL + parity), 7 (UI guards) |
| ana + house example (§3.4, §8) | 1 (policy), 3 (DAO parity), 7 (details) |
| Reveal selection persisted (DataStore), edited only in Veil Keys (§3.4, §5.3) | 2, 8 |
| Unlock with BiometricPrompt, `BIOMETRIC_STRONG or DEVICE_CREDENTIAL`; lockout / errors show the system message (§3.6, §7) | 5, 6, 10 |
| Effective revealed set = selection while unlocked (§3.4, §4.4 "use cases combine LockState + RevealSelection") | 1, 3 |
| Auto-lock on `onStop`, not on rotation or Veil's consent dialogs; Sharesheet and Maps relock (§3.4) | 6 |
| 🔒 badge on revealed private photos (§3.4) | 3 (`hasPrivateTags`), 7 |
| Picker lists private tags while unlocked; a hiding private tag → disappears + snackbar (§3.4, §6.3) | 1, 7 |
| Search chips: private only while unlocked and in the selection (§3.3) | 1, 7 |
| No screenshot blocking (user decision 2026-12-11): no `FLAG_SECURE` in Veil; Keys' existing one removed (§3.4, §3.5) | 10 (removal), 11 (device row 5) |
| No secure lock screen → private features off, explained (§3.4, §7) | 5, 6, 10 |
| Keys: own task (existing), BiometricPrompt on every foreground, relock on `onStop` (§3.5) | 10 |
| Show in Veil switches (§3.5, §6.3) | 8 |
| Browse private, inclusive; same viewer/details (§3.5, §6.3) | 3 (queries), 8, 10 |
| Manage private tags; built-in protected; delete confirmation; deleted tags leave the selection (§3.5, §7) | 2, 9 |
| `VisibilityPolicy`, `PrivateBrowserPolicy` (§4.3); private use cases (§4.4) | 1, 3 |
| Top-bar 🔒/🔓 with revealed count, animated (§6.2, §6.4) | 6 |
| KeysActivity flow `BiometricGate → KeysHome { … } → Private viewer → Details` (§6.2) | 10 |
| Deferred privacy items: tag carry-over after a rebuild; `verified` cursor | 4 |
| Tests (§8): policies, use cases, visibility SQL, album counts/covers, reveal-selection persistence, lock/unlock, Keys switches | 1–10 |

**Deliberate deviations:**
- `MediaDetails` doesn't gain tags (as in M3); Details observes them.
- The lock button lives on Home's tabs only (Decision 8).
- Auto-empty and per-item bin lookups ignore the strict rule (Decision 2).
- Compose UI tests are replaced by the device checklist (as in M2/M3).
- `UnlockVeil` doesn't re-check the device: it is only called after a successful prompt.

**Placeholder scan:** every step has its code or an exact edit with its anchor. The edit tables in Task 3 Step 13 name each old and new expression. The only conditional instruction is the named fallback in Task 3 Step 15 (stop and report if Room rejects an empty list).

**Type consistency:**
- `LockState { LOCKED, UNLOCKED }`; `LockRepository.state/set`; `RevealSelectionRepository.selection/setRevealed`.
- Use cases:
  - `ObserveRevealedTags()` / `.current()` is used by `ObservePagedMedia`, `ObserveAlbums`, `GetMediaPosition`, `GetMediaUris`, `ObservePagedTrash`, `ObserveTrashCount`, `RequestRestoreAll`, `RequestEmptyTrash`, `ObserveTagsWithCounts`, `ObserveTagSearch`, `ObserveSearchTags`, `ObserveVisibleMediaTags`, `ObserveMediaHidden`, `HomeViewModel` and `TagPickerViewModel`.
  - The test helper is `revealedTags(lock, selection, tags)`.
- Repository signatures:
  - `MediaRepository.pagedMedia(filter, revealed, startAt)`, `albums(revealed)`, `positionOf(filter, mediaId, revealed)`, `urisOf(mediaIds, revealed)`.
  - `TrashRepository.pagedTrash/trashCount/requestRestoreAll/requestEmptyTrash(revealed)`.
  - `TagRepository.tagsWithCounts(scope, revealed)` and `privateTagsWithCounts()`.
  - All of them are implemented by the Room repositories and the three fakes.
- DAO parameters always come last as `revealedIds: List<Long>`. The SQL uses `:revealedIds` only inside `NOT_HIDDEN`, and `PRIVATE_MATCH` uses `:tagId` (`pagedPrivate`, `countBeforePrivate`, `matchesPrivate`).
- `MediaWithFavorite.hasPrivateTags` is selected as `hasPrivateTags` by `MediaDao.paged`, `pagedTagged`, `pagedPrivate` and `TrashDao.paged`, and mapped to `MediaItem.hasPrivateTags`.
- `MediaFilter.Private(tagId)` ↔ `AlbumRef.Private(tagId)`.
- `VolumeCursor(version, generation, verified = true)` is written by `MediaSyncer`; `SyncStateStore` uses the v2 key `sync_cursors_v2` and the legacy key `sync_cursors`.
- `CarriedTagEntity(volumeName, fingerprint, tagId)` is used by `carryTags`, `inheritCarriedTags`, `dropKeepingTags`, `forgetCarriedTags` and `carriedTags`.
- `PrivacyMode { VEIL, KEYS }` goes into `TagPickerViewModel.Factory.create(mediaIds, mode)`, `DetailsViewModel.Factory.create(mediaId, mode)`, `TagPickerRoute(mediaIds, mode, onClose)` and `DetailsRoute(mediaId, mode)`. Each is wired in `VeilNavigation` (VEIL) and `KeysNavigation` (KEYS).
- `UnlockResult { Success, Cancelled, Failed(message) }` is produced by `unlockError` and `showUnlockPrompt`, and consumed by `HomeContract.Intent.UnlockFinished` and `KeysGateContract.Intent.UnlockFinished`.
- `AppMessage { NoScreenLock, NothingRevealed, UnlockFailed, HiddenByPrivateTag }` is posted by `HomeViewModel` and `TagPickerViewModel`, and shown by `AppMessageHost` in `VeilNavigation`.
- `DeviceSecurity.canUnlock()` is used by `HomeViewModel` and `KeysGateViewModel` (a `fun interface`: tests pass a lambda).
- `DeleteTag(repository, selection)` is used by the Tag manager, Private tags and the tests.

**Known risks to watch while executing**
- **BiometricPrompt built per request** (not in `onCreate`):
  - A rotation while the prompt is up drops its callback, so the app stays locked (safe).
  - If 1.4.0 refuses a prompt built after `onCreate`, or deprecates this constructor, keep the warning. If it refuses, build one `BiometricPrompt` per activity in `onCreate` and pass the callback through a field.
- **Device-credential UI and the lifecycle.** If the PIN screen stops the activity:
  - Veil: it would "lock" an already locked Veil, then unlock on success.
  - Keys: the `prompting` flag stops a relock or re-prompt loop.
  - Device rows 3 and 4 check this.
- **Empty `NOT IN ()`:** SQLite accepts an empty list. The parity test's empty reveal set proves Room passes it through (Task 3 Step 15).
- **Query cost:**
  - `NOT_HIDDEN` and `HAS_PRIVATE_TAGS` are correlated subqueries per row, served by the `media_tags` primary key (`mediaId` first).
  - Twin inheritance joins on the new `(volumeName, fingerprint)` index, and only for new IDs in verifying syncs.
  - Watch the first grid load on a large library.
- **Privacy trade-offs of Decision 12:**
  - A reused ID keeps private tags, so an unrelated photo may be hidden (findable in Browse private).
  - During a verifying sync, a byte-identical copy of a tagged photo inherits its tags (regular ones too).
  - Carried tags of a volume only clear after a full-access verifying sync.
  - `MediaStore.getVersion` also changes on MediaProvider updates, so verifying syncs happen more often than real rebuilds.
- **Name uniqueness leaks existence.** While locked, creating a regular tag named like a hidden private tag says "A tag with this name already exists". Names are unique across both kinds (spec §3.3); the name itself is never listed.
- **First frame after returning:** the lock is collected with `collectAsState` and every private cell checks `LocalHidePrivate`. Device row 6 confirms no flash.
- **No screenshot blocking (Decision 6, accepted by the user):** screenshots and screen recordings capture revealed private photos, and the Recents card taken when leaving Veil or Keys unlocked can show them until the app is reopened.
- **Coil's memory cache** keeps private thumbnails in RAM after a lock. They are never drawn while locked, and the disk cache is off since M0.
- **Snackbar overlap:** the app-level host can coincide with a screen's own snackbar (e.g. Undo). Both stay readable at different heights in the viewer; on Home the offset clears the navigation bar.
- **Keys back stack after a relock:** the content leaves composition, so the user restarts at the first tab. Entry ViewModels might be kept by the decorator's store, so a chip choice could survive; that's harmless.
- **`asSnapshot` after a lock change** (Grid, Browse tests): if `take(1)` returns the old page, assert through `GetMediaUris` / `GetMediaPosition` instead and keep the ViewModel test for state.
- **KSP snapshot error:** "Number of loaded files in snapshots differs" → delete `<module>/build/kspCaches` and `<module>/build/generated/ksp`, rerun.

**Deferred (not in M4):**
- A lock button in Album / Viewer / Search-result bars.
- Multi-select in Browse private.
- Inline creation of private tags in Veil's picker.
- Carrying favorites over a rebuild.
- Excluding `reveal_selection` from backup.
- An idle timeout that locks Veil while it stays in the foreground.
- The M1–M3 deferred items not touched here.

---

## Amendments from the Phase A code review (applied 2026-12-11)

The Phase A code differs from Tasks 1–4 in these reviewed ways (the code is the source of truth). The SQL visibility rule was reviewed as leak-free. The fixes are all in rebuild safety, where the review found real leaks (a private photo becoming visible while locked):

- **Private tags are never lost when a row drops.**
  - Every path that removes rows carries their private tags into `carried_tags`. A verifying sync uses `dropKeepingTags` (all tags). A normal sync, `refresh` and reused IDs use `dropKeepingPrivateTags`.
  - Before deleting, `sharePrivateTagsWithTwins` also gives those private tags to every other indexed row with the same fingerprint, on any volume. This covers a move whose copy and delete land in different sync passes.
  - Carried private entries are never auto-forgotten. `forgetCarriedRegularTags` only clears regular ones, after a full verified sync. Private entries go when their tag is deleted (cascade) or are removed by hand.
- **Private tags are always inherited.** In every sync, new IDs and re-fingerprinted IDs (a file first indexed with size 0 or 0×0) inherit carried private tags by fingerprint alone, on any volume, and the private tags of an unavailable same-fingerprint row (a photo moved under partial access and picked later). Twin and regular-tag inheritance stay verify-only.
- **Partial access:** a partial verifying sync writes `verified = false`. While the version matches, only rows indexed as unavailable are re-checked (`trustAvailable`), so in-place edits keep favorites and regular tags. A later full sync verifies everything.
- **Legacy cursors:** M3 cursors (`sync_cursors`) are migrated as unverified, and `SyncState.fromLegacy` forces one full verifying scan.
- **Tag changes:**
  - `CreateTag` for a private tag calls `setRevealed(id, false)`, because a restored reveal selection could reuse the ID.
  - `TagDao.remove` is one transaction that also forgets the matching carried private entries, so a deliberate un-hide isn't undone.
- **Schema (still v5):** `Index(["fingerprint"])` on `carried_tags`. `store` skips carried-tag inheritance when none exist.
- **Extra tests (MediaSyncerTest):**
  - late re-index after a rebuild, in a normal and a verifying sync;
  - delete then re-add;
  - a move within one pass and a move across volumes;
  - a move split across two passes, on the same volume and across volumes;
  - a copy first indexed empty or 0×0;
  - partial access: an edit keeps data, an unseen row is verified, a moved photo picked later inherits;
  - a legacy cursor under partial access;
  - a hand-removed private tag isn't given back.
  - Also: `MediaDaoTest` carry/inherit cases, `DataStoreSyncStateStoreTest` legacy handling, `TagUseCasesTest` (a new private tag starts hidden).
- **Accepted trade-offs (over-hiding, the safe direction):**
  - Copies of once-private photos get hidden.
  - A real-size 0×0 row can match on size alone.
  - Carried private entries accumulate until their tag is deleted.
  - A photo un-hidden by hand can be re-hidden by an identical copy that still carries the tag.
- **Residual risks:**
  - Under partial access, if a copy is picked while the original still exists and the original is deleted later, the copy stays untagged (needs three user/app steps in order).
  - `sharePrivateTagsWithTwins` joins `media.fingerprint` without a dedicated index. Profile on a large library; add `Index(["fingerprint"])` on `MediaEntity` before v5 ships if needed.
- **For Phase B (from the first review):**
  - Route Veil screens only through `ObserveVisibleMediaTags` / `ObserveMediaHidden` (domain use cases like `GetMediaDetails`, `ObserveMediaTags(scope)` and `ObserveTagCounts` have no lock guard). A guard in `GetMediaDetails` is cheap.
  - Clear the bin's selection on lock (bin per-item lookups are unfiltered by design).

## Amendments from the Phase B code review (applied 2026-12-11)

- **The grid selection never outlives a lock.** `GridViewModel` clears the selection (and `clearSelectionOnApproval`) on every LOCKED. Delete, Favorite and Tag act only on IDs that pass the new domain `FilterVisible` (`MediaRepository.visibleIds` → `MediaDao.visibleIds` with `$VISIBLE`); Share was already filtered by `GetMediaUris`. As planned, `BinViewModel` clears its selection and its pending delete-selected confirmation on lock.
- **Details never shows a hidden photo.** In Veil, `State.hidden` is a `Boolean?` that starts `null`. Details load only once it is `false`, and are cancelled and dropped when it turns `true`. The sheet shows the spinner while it is `null` and "unavailable" when `true`. Maps requires `false`. No guard in domain `GetMediaDetails`, because Keys needs it while Veil is locked.
- **The tag picker stops on hidden photos.** The new domain `ObserveAnyMediaHidden(mediaIds)` drives it. In Veil, the picker starts blocked (`anyHidden = true`) until the first emission. It closes once any photo is hidden and ignores toggles and inline create after that. `close()` fires once.
- **Album covers:** `ObserveAlbums` uses `transformLatest`. When the revealed set shrinks, it emits the albums without covers (names and counts kept) before the new query answers.
- **Messages:** `AppShellViewModel` filters `HiddenByPrivateTag` at delivery time with the live lock (`AppMessage.mayShow`). `AppMessageHost` also drops or dismisses one when the lock engages.
- **Unlock requests:**
  - The new `LockRepository.lockCount` (counts every lock, including no-ops) and `GetLockCount` back the request token. `HomeViewModel` ignores a `Success` that arrives after any lock, including the `onStop` lock.
  - A `promptPending` flag stops a double prompt. `Intent.Resumed` and any result clear the flag, so a result lost to a rotation doesn't leave the 🔒 button dead. `Resumed` doesn't invalidate the token, so a real `Success` that arrives after a resume still unlocks.
- **Extra tests:**
  - Grid: lock clears the selection; Delete approved after a lock keeps the new selection; actions skip hidden IDs; an all-hidden selection opens nothing.
  - Details: nothing loads before visibility is known; a lock drops the details.
  - Picker: a lock closes it; no edits before the first check.
  - Albums: a lock drops covers at once.
  - `AppMessages`, plus a new `AppShellViewModelTest` for the private name dropped on delivery.
  - Home: late unlock ignored, an unrequested unlock ignored, a second tap asks once, a rotation doesn't kill the lock button, a success after resume still unlocks.
  - Domain and data: `FilterVisible`, any-hidden, covers drop, `visibleIds` parity, `lockCount`.
- **Task 11 device checks added by the review:**
  1. No private flash anywhere on cold start, after process death with Viewer, Details or Tags on a private photo, or after returning from Home or Recents. Check grid cells, the viewer, covers, search chips and the bin.
  2. A selection including a private photo is gone after leaving and returning. Re-done with the lock button, actions touch only visible photos, and the trash dialog never shows a private thumbnail (with and without MANAGE_MEDIA).
  3. Albums tab: unlock, then tap 🔒. Covers turn to placeholders at once.
  4. Biometric prompt:
     - fingerprint and PIN both unlock, and the PIN screen doesn't stop the activity (OEM device too if available);
     - cancel is silent and a lockout shows the system message;
     - with no screen lock, the "Set a screen lock" snackbar appears;
     - rotating during the prompt leaves the button working;
     - leaving with the prompt up returns still locked;
     - a double tap opens one prompt.
  5. Auto-lock:
     - rotation and multi-window don't lock;
     - the consent dialogs don't lock;
     - the Sharesheet and Open in Maps lock;
     - the photo picker under partial access may lock (the safe failure).
  6. Picker:
     - an unrevealed private tag closes the sheet with "Hidden by “X”";
     - leaving right after that doesn't show the name when you return locked;
     - an open picker closes on lock;
     - private tags show only while unlocked, with a lock icon.
  7. Details open when Veil locks shows "not available" or closes, and Maps is disabled.
  8. Search: private chips appear only while revealed and drop out on lock.
  9. The app-level snackbar placement is readable (Home navigation bar, viewer action row, overlap with Undo).
  10. Screenshots work in Veil and Veil Keys.
- **Deferred:**
  - The cover-less albums emission can land one frame after a manual lock.
  - "Set a screen lock" is shown for any `canAuthenticate` failure (safe, sometimes misleading).
  - Coil's RAM cache still holds private thumbnails after a lock (never drawn).

## Amendments from the Phase C code review

- **Keys gate session key:** `KeysGateContract.State.session` is set to a new random value on every Success, and `KeysActivity` composes `key(state.session) { KeysNavigation() }`. After process death the first unlock no longer restores the old back stack or tab, so Decision 14 holds. A rotation keeps the same key.
- **Keys gate `inForeground`:** `Started` sets it and `Stopped` clears it. A Success that arrives while Keys is in the background is dropped, and the next `Started` prompts again. `Stopped` still leaves the gate alone while a prompt is up.
- **Keys gate `Intent.Recreated`:** `KeysActivity.onCreate` sends it when `savedInstanceState != null`. It clears `prompting`, so a prompt lost to a rotation is asked again. `UnlockClicked` does nothing while a prompt is up.
- **`PrivateTagsViewModel.dialogSerial`:** a save ignores its result if the dialog was closed or replaced in the meantime. Text edits don't bump the serial.
- **Device checks for Task 11:**
  - rotating the phone with the Keys prompt up shows a single prompt, and unlocking afterwards works;
  - after the process is killed, reopening Keys and unlocking lands on the first tab.
- **Deferred:**
  - After process death, Compose keeps re-saving the old Keys navigation state (private media and tag ids, plus any typed tag name) in the app's own saved-instance bundle. Nothing reads it back.
  - An `InvalidName` result can land on text typed after the save started; this is cosmetic.
  - `saving` is not reset when the dialog changes.

## Device verification (Task 11, 2026-12-11)

**Static checks (all green):**
- `ktlintFormat` and `ktlintCheck`: clean.
- Tests: domain 64, data 148, app 203, with 0 failures.
- `:app:lintDebug`: only the existing `AndroidGradlePluginVersion` warning.
- `:app:assembleDebug`: BUILD SUCCESSFUL.

**Device run:** short, on the API 37 emulator (`emulator-5554`), installed over the M3/M4-B build. The user prefers minimal adb testing.

| # | Check | Result |
|---|---|---|
| 1 | Open Veil over the previous build | ✅ Opens locked (🔒 left of ⋮); photos intact after the Room 4 → 5 migration |
| 2 | No screen lock → Veil Keys | ✅ Gate shows "Set a screen lock to use Private tags" with "Open security settings" |
| 3 | PIN set → open Veil Keys | ✅ The prompt appears by itself; the PIN opens the three tabs on Show in Veil. Private tags lists "Private" (0 photos) with no rename or delete. (The first reopen right after `set-pin` still showed the gate; the next start prompted. This is a timing artefact of setting the PIN while Keys was in front.) |
| 4 | Veil: 🔒 → PIN | ✅ 🔓, with the "Unlocked. Turn on private tags in Veil Keys…" hint (nothing revealed yet) |
| 5 | Screenshots | ✅ `screencap` captures Veil and unlocked Veil Keys. Only the system's own credential screen is black, which is Android's doing, not the app's |
| 10 | Leave Keys on Private tags (Home), reopen | ✅ The prompt again, then the first tab |
| C | Process killed (`am kill`) while Keys was on Private tags, reopen and unlock | ✅ First tab (session key) |

**Not run (user preference for minimal adb):**
- Rows 4b and 6–9: create Ana/House, tag photos, hide while locked, Share relock, inclusive Browse.
- Rows 11–12: lockout, MediaStore reset.
- Phase B review checks 1–9.
- Rotating while the Keys prompt is up.

These behaviours are covered by unit tests only.
