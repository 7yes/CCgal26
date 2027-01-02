# Veil M2 — Select, Share & Recycle Bin Implementation Plan

> **For agentic workers:** Use `mobiai-mobile-executing-plans-with-subagents` (recommended) or `mobiai-mobile-executing-plans` to implement this plan task-by-task. Steps use checkbox syntax for tracking. **Never run `git commit`/`git push`** — at each checkpoint, stop and tell the user the changes are ready for them to commit. New files are staged with `git add <exact paths>` (never `git add -A`); modified tracked files are not staged. After every task run `./gradlew ktlintFormat` then `./gradlew ktlintCheck` and fix leftovers by hand (never suppress rules or edit `.editorconfig`).

**Goal:** Multi-select (long-press + drag) with batch Share · Favorite · Delete, the system Sharesheet, trash with Undo, the Recycle bin screen (restore, restore all, delete forever, empty bin), the Albums bin tile, and auto-empty after the user leaves Veil (5-minute grace period, background worker with MANAGE_MEDIA, on-open fallback without it).

**Architecture:** `:domain` gets the opaque `ConsentRequest`, `AutoEmptyPolicy`, `TrashRepository` / `AutoEmptyRepository` / `AutoEmptyScheduler` contracts and their use cases. `:data` adds a `trash_log` table (Room v2, auto-migration), a `TrashDao`, a targeted MediaStore re-read after every approved request, MediaStore request builders, a DataStore `leftAt`, and a Hilt `AutoEmptyWorker` scheduled through WorkManager. `:app` moves the sync to an app-wide scope, adds an `AutoEmptyCoordinator` on `ProcessLifecycleOwner`, a consent launcher, Sharesheet intents, a shared `TrashActions` round trip with snackbar Undo, drag-to-select in `PhotoGrid`, and the Recycle bin screen.

**Tech Stack:** Kotlin 2.5.0, AGP 9.5.3, KSP 2.3.15, Hilt 2.61 + androidx.hilt 1.4.0 (`hilt-work`, `hilt-compiler`), WorkManager 2.12.0 (+ `work-testing`), Room 2.8.5, Paging 3.5.3, Compose BOM 2026.12.00 / Material 3 1.5.0, Navigation 3 1.2.2, DataStore 1.3.0, Robolectric 4.18.1 (now also in `:app` unit tests).

**Platform:** Android (minSdk 35, target 37, compileSdk 37.1)

**Spec:** `docs/designs/2026-12-09-veil-gallery-design.md` (M2 row of §9; §3.2, §4.3–4.4, §5.2–5.4, §6.1, §6.3, §6.6, §7, §8)

---

## Decisions that need your OK before execution

1. **Veil re-reads exactly the touched pictures after every approved request.** Approval → `MediaSyncer.refresh(ids)` re-reads those IDs from MediaStore (upsert / delete), *then* `trash_log` is written only for rows MediaStore reports as trashed. No optimistic guesses: a partly applied request can't leave the index wrong, and the grid updates immediately instead of waiting for the 500 ms observer debounce.
2. **Auto-empty never trusts a stale index.** Before building the auto-empty delete request (worker *and* on-open path), Veil re-reads every logged ID: a picture restored by another app while Veil was away is never deleted. Without photo access, nothing is auto-emptied.
3. **`trash_log` safety against MediaStore ID reuse:** when a volume's MediaStore version changes, its `trash_log` rows are cleared (otherwise a reused ID could make auto-empty delete a picture another app trashed). The full per-row fingerprint stays planned for M3, before tags.
4. **Bin order = MediaStore's `DATE_EXPIRES` descending** (MediaStore sets it to trash time + 30 days for every trashed item, whoever trashed it), so the bin is "most recently trashed first" without a per-item countdown. The spec's `TrashedItem` model is not introduced yet: the bin pages `MediaItem`s and no screen needs `trashedAt` / `trashedByVeil` in M2.
5. **On-open auto-empty is launched as the first thing when Veil (or Veil Keys) comes back**, over the restored screen; the UI isn't blanked while it runs. The request is handed to exactly one started activity.
6. **The worker sends the delete request with the background-start opt-in** (`MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS` on API 36+, the spike's `MODE_BACKGROUND_ACTIVITY_START_ALLOWED` on API 35), waits up to 10 s for MediaStore's change notification, re-reads, and returns `Result.retry()` if anything Veil trashed is still there (a blocked launch is silent). `leftAt` is cleared only when nothing is left.
7. **In-app confirmation for permanent deletes only** (Delete forever, Empty bin): with MANAGE_MEDIA the system doesn't ask, and these can't be undone. Moving to the bin has no confirmation; it gets a snackbar with **Undo** (a restore request).
8. **Batch Favorite:** favorites every selected picture, or un-favorites them all when every one already is, in one Room transaction. The viewer's single toggle uses the same path, which also fixes the deferred "stale `isFavorite`" toggle.
9. **Selection lifecycle:** it ends after Share, Favorite and an approved Delete. It is kept when the consent dialog is declined ("Cancelled"), and survives rotation (ViewModel) but not process death. While selecting, a tap toggles; a long press on a photo starts selection; dragging selects the range and auto-scrolls near the edges. TalkBack gets a "Select" long-click action.
10. **Folds in deferred items:** app-scoped sync (leaving the app no longer cancels an in-flight sync) and the atomic favorite toggle. Still deferred: fingerprint (M3), sync hardening items, an accessible alternative to pinch for grid density, shared-element overlay fade, scroll-to-last-viewed, the deprecated sheet state, the Gradle bump.
11. **Tests:** ViewModel tests + pure gesture-math tests + Robolectric DAO / migration / repository / WorkManager tests replace the spec's instrumented Compose UI tests for multi-select and bin restore. The emulator is flaky for `androidTest`, and the gestures are covered by the device checklist (Task 15).
12. **New dependencies:** `androidx.hilt:hilt-work` / `hilt-compiler` 1.4.0, `androidx.work:work-testing` 2.12.0, Robolectric + `androidx.test:core-ktx` for `:app` unit tests. **Manifest:** WorkManager's default initializer is removed (Hilt worker factory), and the duplicated `uses-permission` block from M1 is removed.
13. **Out of M2:** the Tag action in the selection bar and viewer (M3), private-tag filtering of the bin (M4).

---

## File map

| Path | Action | Responsibility |
|---|---|---|
| `gradle/libs.versions.toml`, `data/build.gradle.kts`, `app/build.gradle.kts` | Modify | hilt-work, androidx hilt-compiler, work-testing, Robolectric in `:app` |
| `app/src/test/resources/robolectric.properties` | Create | `sdk=35` |
| `domain/.../model/Trash.kt` | Create | `ConsentKind`, `ConsentRequest` |
| `domain/.../policy/AutoEmptyPolicy.kt` | Create | 5-minute grace rule |
| `domain/.../repository/{TrashRepository,AutoEmptyRepository,AutoEmptyScheduler}.kt` | Create | Contracts |
| `domain/.../repository/MediaRepository.kt` | Modify | `toggleFavorites`, `urisOf` replace `setFavorite` |
| `domain/.../usecase/trash/{TrashUseCases,AutoEmptyUseCases}.kt` | Create | Trash + lifecycle use cases |
| `domain/.../usecase/media/MediaUseCases.kt` | Modify | Batch `ToggleFavorite`, `GetMediaUris` |
| `domain/src/testFixtures/.../testing/{FakeTrashRepository,FakeAutoEmpty,TestClock}.kt` | Create | Shared fakes |
| `domain/src/testFixtures/.../testing/FakeMediaRepository.kt` | Modify | New contract, `onSync` hook |
| `data/.../db/{Entities,VeilDatabase,MediaDao}.kt` | Modify | `trash_log`, v2 auto-migration, favorites batch, URIs, volumes |
| `data/.../db/TrashDao.kt` | Create | Bin queries + trash log |
| `data/schemas/.../2.json` | Generated | Room schema v2 (stage it) |
| `data/.../sync/MediaSyncer.kt` | Modify | `refresh(ids)`, log pruning, version-change safety |
| `data/.../media/RoomMediaRepository.kt` | Modify | Batch favorites, URIs |
| `data/.../trash/*.kt` | Create | Consent requests, `RoomTrashRepository`, `leftAt` store, scheduler, silent sender, `AutoEmptyWorker` |
| `data/.../di/DataModule.kt` | Modify | `TrashDao` + bindings |
| `data/src/test/.../testing/FakeMediaStoreSource.kt` | Create | Extracted from `MediaSyncerTest` |
| `data/src/test/...` | Create/Modify | DAO, migration, syncer, repository, store, scheduler, worker tests |
| `app/.../di/{ApplicationScope,AppModule}.kt` | Create/Modify | App-wide `CoroutineScope` |
| `app/.../core/sync/MediaSyncObserver.kt` | Modify | App-scoped sync |
| `app/.../core/trash/{AutoEmptyCoordinator,AutoEmptyEffect,TrashActions,TrashMessage}.kt` | Create | Auto-empty lifecycle, consent round trip, snackbar texts |
| `app/.../core/consent/ConsentLauncher.kt` | Create | `StartIntentSenderForResult` wrapper |
| `app/.../core/share/ShareImages.kt` | Create | Sharesheet intent |
| `app/.../VeilApp.kt`, `AppShellViewModel.kt`, `core/ui/VeilActivityContent.kt`, `AndroidManifest.xml` | Modify | WorkManager config, observers, on-open auto-empty |
| `app/src/main/res/values/strings.xml` | Modify | M2 strings |
| `app/.../designsystem/component/{SelectionTopBar,OverflowMenu}.kt` | Create/Modify | Contextual bar, Recycle bin menu item |
| `app/.../feature/grid/{DragToSelect,PhotoGrid,GridContract,GridViewModel,GridScreen,TimelineItem}.kt` | Create/Modify | Selection + actions |
| `app/.../feature/viewer/{ViewerContract,ViewerViewModel,ViewerScreen}.kt` | Modify | Share, Delete, Undo |
| `app/.../feature/bin/{BinContract,BinViewModel,BinScreen}.kt` | Create | Recycle bin |
| `app/.../feature/albums/{AlbumsContract,AlbumsViewModel,AlbumsScreen}.kt`, `feature/home/HomeScreen.kt` | Modify | Bin tile, menu wiring |
| `app/.../navigation/{VeilKeys,VeilNavigation}.kt` | Modify | `BinKey` |
| `app/src/test/...` | Create/Modify | ViewModel, coordinator, observer, share, drag-math tests |

Phases end with a build and a **user checkpoint**: A (domain + data, Tasks 1–7) → B (app infrastructure, Tasks 8–9) → C (screens + navigation, Tasks 10–14) → D (verification, Task 15).

---

## Phase A — Domain and data

### Task 1: Dependencies

**Files:** Modify `gradle/libs.versions.toml`, `data/build.gradle.kts`, `app/build.gradle.kts`; create `app/src/test/resources/robolectric.properties`

- [ ] **Step 1: `gradle/libs.versions.toml`** — add to `[libraries]` (versions already exist: `androidxHilt = "1.4.0"`, `work = "2.12.0"`):

```toml
androidx-hilt-work = { group = "androidx.hilt", name = "hilt-work", version.ref = "androidxHilt" }
androidx-hilt-compiler = { group = "androidx.hilt", name = "hilt-compiler", version.ref = "androidxHilt" }
androidx-work-testing = { group = "androidx.work", name = "work-testing", version.ref = "work" }
```

- [ ] **Step 2: `data/build.gradle.kts`** — add to `dependencies { }` (after the Room lines):

```kotlin
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
```

and with the other test dependencies:

```kotlin
    testImplementation(libs.androidx.work.testing)
```

- [ ] **Step 3: `app/build.gradle.kts`** — add after `implementation(libs.androidx.work.runtime.ktx)`:

```kotlin
    implementation(libs.androidx.hilt.work)
```

and with the other test dependencies:

```kotlin
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
```

- [ ] **Step 4: `app/src/test/resources/robolectric.properties`**

```properties
sdk=35
```

- [ ] **Step 5: Resolve** — Run: `./gradlew :data:dependencies --configuration debugRuntimeClasspath -q > /dev/null && ./gradlew :app:dependencies --configuration debugUnitTestRuntimeClasspath -q > /dev/null && echo OK`
Expected: `OK`.

- [ ] **Step 6: Stage** — `git add app/src/test/resources/robolectric.properties`

### Task 2: Domain — consent requests, auto-empty policy, trash contracts and use cases

**Files:**
- Create: `domain/src/main/kotlin/com/syes/mgalery/domain/model/Trash.kt`, `domain/.../policy/AutoEmptyPolicy.kt`, `domain/.../repository/TrashRepository.kt`, `domain/.../repository/AutoEmptyRepository.kt`, `domain/.../repository/AutoEmptyScheduler.kt`, `domain/.../usecase/trash/TrashUseCases.kt`, `domain/.../usecase/trash/AutoEmptyUseCases.kt`
- Create (fixtures): `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/{FakeTrashRepository,FakeAutoEmpty,TestClock}.kt`
- Test: `domain/src/test/kotlin/com/syes/mgalery/domain/policy/AutoEmptyPolicyTest.kt`, `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/trash/AutoEmptyUseCasesTest.kt`

- [ ] **Step 1: Write the failing tests**

`domain/src/test/kotlin/com/syes/mgalery/domain/policy/AutoEmptyPolicyTest.kt`
```kotlin
package com.syes.mgalery.domain.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEmptyPolicyTest {

    private val leftAt = 1_000_000L

    @Test
    fun `coming back within the grace period keeps the bin`() {
        assertFalse(
            AutoEmptyPolicy.shouldEmpty(leftAt, leftAt + AutoEmptyPolicy.GRACE_PERIOD_MILLIS - 1),
        )
    }

    @Test
    fun `exactly five minutes away empties it`() {
        assertTrue(AutoEmptyPolicy.shouldEmpty(leftAt, leftAt + 5 * 60 * 1_000))
    }

    @Test
    fun `a clock moved backwards never empties it`() {
        assertFalse(AutoEmptyPolicy.shouldEmpty(leftAt, leftAt - 10 * 60 * 1_000))
    }
}
```

`domain/src/test/kotlin/com/syes/mgalery/domain/usecase/trash/AutoEmptyUseCasesTest.kt`
```kotlin
package com.syes.mgalery.domain.usecase.trash

import com.syes.mgalery.domain.policy.AutoEmptyPolicy
import com.syes.mgalery.domain.testing.FakeAutoEmptyRepository
import com.syes.mgalery.domain.testing.FakeAutoEmptyScheduler
import com.syes.mgalery.domain.testing.TestClock
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEmptyUseCasesTest {

    private val store = FakeAutoEmptyRepository()
    private val scheduler = FakeAutoEmptyScheduler()
    private val clock = TestClock(Instant.parse("2026-12-10T10:00:00Z"))
    private val backgrounded = OnAppBackgrounded(store, scheduler, clock)
    private val foregrounded = OnAppForegrounded(store, scheduler, clock)

    @Test
    fun `leaving stores the time and schedules the background empty`() = runTest {
        backgrounded()

        assertEquals(clock.millis(), store.stored)
        assertEquals(AutoEmptyPolicy.GRACE_PERIOD_MILLIS, scheduler.scheduledDelay)
    }

    @Test
    fun `coming back within the grace period cancels everything`() = runTest {
        backgrounded()
        clock.advanceBy(4 * 60 * 1_000)

        assertFalse(foregrounded())
        assertNull(store.stored)
        assertNull(scheduler.scheduledDelay)
        assertEquals(1, scheduler.cancelCount)
    }

    @Test
    fun `coming back after the grace period asks to empty the bin`() = runTest {
        backgrounded()
        clock.advanceBy(6 * 60 * 1_000)

        assertTrue(foregrounded())
        assertNull(store.stored)
    }

    @Test
    fun `a first launch has nothing to empty`() = runTest {
        assertFalse(foregrounded())
        assertEquals(1, scheduler.cancelCount)
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew :domain:test --tests "com.syes.mgalery.domain.policy.AutoEmptyPolicyTest" --tests "com.syes.mgalery.domain.usecase.trash.AutoEmptyUseCasesTest"`
Expected: FAIL — compilation errors (`AutoEmptyPolicy`, `OnAppBackgrounded`, fakes unresolved).

- [ ] **Step 3: Models, policy and contracts**

`domain/src/main/kotlin/com/syes/mgalery/domain/model/Trash.kt`
```kotlin
package com.syes.mgalery.domain.model

/** What a [ConsentRequest] does once approved. */
enum class ConsentKind { TRASH, RESTORE, DELETE }

/**
 * A MediaStore write that needs the user's approval (MANAGE_MEDIA approves it silently).
 * Opaque to the domain: `:data` wraps the system request and the UI launches it.
 */
interface ConsentRequest {
    val kind: ConsentKind
    val mediaIds: List<Long>
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/policy/AutoEmptyPolicy.kt`
```kotlin
package com.syes.mgalery.domain.policy

/** Spec §3.2: the bin is auto-emptied once the app has been away for the whole grace period. */
object AutoEmptyPolicy {
    const val GRACE_PERIOD_MILLIS: Long = 5 * 60 * 1_000L

    /** True when [now] is at least the grace period after [leftAt]; a clock moved backwards never empties. */
    fun shouldEmpty(leftAt: Long, now: Long): Boolean = now - leftAt >= GRACE_PERIOD_MILLIS
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/repository/TrashRepository.kt`
```kotlin
package com.syes.mgalery.domain.repository

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import kotlinx.coroutines.flow.Flow

/**
 * The Recycle bin (MediaStore trash). Every change goes through a [ConsentRequest]: never direct
 * resolver writes (spec §5.4). The `request*` functions return null when no picture qualifies.
 */
interface TrashRepository {
    /** Pictures in the bin, most recently trashed first. */
    fun pagedTrash(): Flow<PagingData<MediaItem>>

    fun trashCount(): Flow<Int>

    /** Moves visible pictures to the bin. */
    suspend fun requestTrash(mediaIds: List<Long>): ConsentRequest?

    suspend fun requestRestore(mediaIds: List<Long>): ConsentRequest?

    suspend fun requestRestoreAll(): ConsentRequest?

    /** Permanently deletes pictures that are in the bin. */
    suspend fun requestDelete(mediaIds: List<Long>): ConsentRequest?

    /** Permanently deletes everything shown in the bin, whoever trashed it. */
    suspend fun requestEmptyTrash(): ConsentRequest?

    /** Permanently deletes only what Veil trashed, after re-checking it against MediaStore. */
    suspend fun requestAutoEmpty(): ConsentRequest?

    /** Records the outcome; on approval re-reads the pictures and updates the trash log. Never throws (except cancellation). */
    suspend fun complete(request: ConsentRequest, granted: Boolean)
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/repository/AutoEmptyRepository.kt`
```kotlin
package com.syes.mgalery.domain.repository

/** When the app last left the foreground (spec §5.3 `leftAt`, epoch millis). */
interface AutoEmptyRepository {
    suspend fun leftAt(): Long?

    suspend fun setLeftAt(epochMillis: Long)

    suspend fun clearLeftAt()
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/repository/AutoEmptyScheduler.kt`
```kotlin
package com.syes.mgalery.domain.repository

/** The background auto-empty job (one at a time; scheduling again replaces it). */
interface AutoEmptyScheduler {
    fun schedule(delayMillis: Long)

    fun cancel()
}
```

- [ ] **Step 4: Use cases**

`domain/src/main/kotlin/com/syes/mgalery/domain/usecase/trash/TrashUseCases.kt`
```kotlin
package com.syes.mgalery.domain.usecase.trash

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.TrashRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

class ObservePagedTrash @Inject constructor(private val repository: TrashRepository) {
    operator fun invoke(): Flow<PagingData<MediaItem>> = repository.pagedTrash()
}

class ObserveTrashCount @Inject constructor(private val repository: TrashRepository) {
    operator fun invoke(): Flow<Int> = repository.trashCount()
}

class RequestMoveToTrash @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>): ConsentRequest? =
        if (mediaIds.isEmpty()) null else repository.requestTrash(mediaIds.toList())
}

class RequestRestore @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>): ConsentRequest? =
        if (mediaIds.isEmpty()) null else repository.requestRestore(mediaIds.toList())
}

class RequestRestoreAll @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(): ConsentRequest? = repository.requestRestoreAll()
}

class RequestDeleteForever @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>): ConsentRequest? =
        if (mediaIds.isEmpty()) null else repository.requestDelete(mediaIds.toList())
}

class RequestEmptyTrash @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(): ConsentRequest? = repository.requestEmptyTrash()
}

class RequestAutoEmpty @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(): ConsentRequest? = repository.requestAutoEmpty()
}

class CompleteConsent @Inject constructor(private val repository: TrashRepository) {
    suspend operator fun invoke(request: ConsentRequest, granted: Boolean) =
        repository.complete(request, granted)
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/usecase/trash/AutoEmptyUseCases.kt`
```kotlin
package com.syes.mgalery.domain.usecase.trash

import com.syes.mgalery.domain.policy.AutoEmptyPolicy
import com.syes.mgalery.domain.repository.AutoEmptyRepository
import com.syes.mgalery.domain.repository.AutoEmptyScheduler
import java.time.Clock
import javax.inject.Inject

/** The app left the foreground: start the grace period (spec §5.4 step 1). */
class OnAppBackgrounded @Inject constructor(
    private val repository: AutoEmptyRepository,
    private val scheduler: AutoEmptyScheduler,
    private val clock: Clock,
) {
    suspend operator fun invoke() {
        repository.setLeftAt(clock.millis())
        scheduler.schedule(AutoEmptyPolicy.GRACE_PERIOD_MILLIS)
    }
}

/**
 * The app came back (spec §5.4 step 2): cancels the background job and returns true when the
 * grace period has passed, i.e. the bin must be auto-emptied now.
 */
class OnAppForegrounded @Inject constructor(
    private val repository: AutoEmptyRepository,
    private val scheduler: AutoEmptyScheduler,
    private val clock: Clock,
) {
    suspend operator fun invoke(): Boolean {
        scheduler.cancel()
        val leftAt = repository.leftAt() ?: return false
        repository.clearLeftAt()
        return AutoEmptyPolicy.shouldEmpty(leftAt, clock.millis())
    }
}
```

- [ ] **Step 5: Shared fakes**

`domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeTrashRepository.kt`
```kotlin
package com.syes.mgalery.domain.testing

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.TrashRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

data class FakeConsentRequest(
    override val kind: ConsentKind,
    override val mediaIds: List<Long>,
) : ConsentRequest

/**
 * In-memory bin. Requests are built for the IDs passed in (null when there are none);
 * [completed] records every outcome.
 */
class FakeTrashRepository : TrashRepository {
    /** The bin's content, most recently trashed first. */
    val trashed = MutableStateFlow<List<MediaItem>>(emptyList())

    /** IDs Veil trashed itself: the only auto-empty candidates. */
    val trashedByVeil = mutableSetOf<Long>()

    val completed = mutableListOf<Pair<ConsentRequest, Boolean>>()

    override fun pagedTrash(): Flow<PagingData<MediaItem>> = trashed.map { PagingData.from(it) }

    override fun trashCount(): Flow<Int> = trashed.map { it.size }

    override suspend fun requestTrash(mediaIds: List<Long>) = request(ConsentKind.TRASH, mediaIds)

    override suspend fun requestRestore(mediaIds: List<Long>) =
        request(ConsentKind.RESTORE, mediaIds)

    override suspend fun requestRestoreAll() = request(ConsentKind.RESTORE, binIds())

    override suspend fun requestDelete(mediaIds: List<Long>) = request(ConsentKind.DELETE, mediaIds)

    override suspend fun requestEmptyTrash() = request(ConsentKind.DELETE, binIds())

    override suspend fun requestAutoEmpty() =
        request(ConsentKind.DELETE, binIds().filter { it in trashedByVeil })

    override suspend fun complete(request: ConsentRequest, granted: Boolean) {
        completed += request to granted
    }

    private fun binIds(): List<Long> = trashed.value.map { it.id }

    private fun request(kind: ConsentKind, mediaIds: List<Long>): ConsentRequest? =
        if (mediaIds.isEmpty()) null else FakeConsentRequest(kind, mediaIds)
}
```

`domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeAutoEmpty.kt`
```kotlin
package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.repository.AutoEmptyRepository
import com.syes.mgalery.domain.repository.AutoEmptyScheduler

class FakeAutoEmptyRepository : AutoEmptyRepository {
    var stored: Long? = null

    override suspend fun leftAt(): Long? = stored

    override suspend fun setLeftAt(epochMillis: Long) {
        stored = epochMillis
    }

    override suspend fun clearLeftAt() {
        stored = null
    }
}

class FakeAutoEmptyScheduler : AutoEmptyScheduler {
    var scheduledDelay: Long? = null
        private set
    var cancelCount = 0
        private set

    override fun schedule(delayMillis: Long) {
        scheduledDelay = delayMillis
    }

    override fun cancel() {
        cancelCount++
        scheduledDelay = null
    }
}
```

`domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/TestClock.kt`
```kotlin
package com.syes.mgalery.domain.testing

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** A settable UTC clock for tests. */
class TestClock(var now: Instant = Instant.EPOCH) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now

    fun advanceBy(millis: Long) {
        now = now.plusMillis(millis)
    }
}
```

- [ ] **Step 6: Run the tests** — same command as Step 2. Expected: PASS (7 tests).

- [ ] **Step 7: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; then `git add` the 12 new files above.

### Task 3: Batch favorites and share URIs (domain → data → viewer call site)

Replaces `MediaRepository.setFavorite(id, favorite)` (which flipped a possibly stale `isFavorite`) with an atomic batch toggle, and adds the URI lookup used by Share.

**Files:**
- Modify: `domain/.../repository/MediaRepository.kt`, `domain/.../usecase/media/MediaUseCases.kt`, `domain/src/testFixtures/.../testing/FakeMediaRepository.kt`, `data/.../db/MediaDao.kt`, `data/.../media/RoomMediaRepository.kt`, `app/.../feature/viewer/ViewerViewModel.kt:57`
- Test: `domain/src/test/.../usecase/media/ToggleFavoriteTest.kt` (rewrite), `data/src/test/.../db/MediaDaoTest.kt` (add)

- [ ] **Step 1: Write the failing tests**

Replace `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/media/ToggleFavoriteTest.kt`:
```kotlin
package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ToggleFavoriteTest {

    @Test
    fun `favorites every picture unless all of them already are`() = runTest {
        val repository = FakeMediaRepository().apply {
            items.value = listOf(mediaItem(1, isFavorite = true), mediaItem(2))
        }
        val toggle = ToggleFavorite(repository)

        toggle(listOf(1L, 2L))
        assertEquals(listOf(true, true), repository.items.value.map { it.isFavorite })

        toggle(listOf(1L, 2L))
        assertEquals(listOf(false, false), repository.items.value.map { it.isFavorite })
    }
}
```

Create `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/media/GetMediaUrisTest.kt`:
```kotlin
package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class GetMediaUrisTest {

    @Test
    fun `returns the uris of the pictures asked for that still exist`() = runTest {
        val repository = FakeMediaRepository().apply {
            items.value = listOf(mediaItem(1), mediaItem(2), mediaItem(3))
        }

        assertEquals(
            listOf(mediaItem(1).uri, mediaItem(3).uri),
            GetMediaUris(repository)(listOf(1L, 3L, 99L)),
        )
    }
}
```

Add to `data/src/test/kotlin/com/syes/mgalery/data/db/MediaDaoTest.kt` (before the private `pageIds` helper):
```kotlin
    @Test
    fun `toggleFavorites favorites all unless all already are`() = runTest {
        dao.upsert(listOf(mediaEntity(1), mediaEntity(2)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.toggleFavorites(listOf(1, 2), now = 5)
        assertTrue(dao.isFavorite(1))
        assertTrue(dao.isFavorite(2))

        dao.toggleFavorites(listOf(1, 2), now = 6)
        assertFalse(dao.isFavorite(1))
        assertFalse(dao.isFavorite(2))
    }

    @Test
    fun `toggleFavorites ignores pictures that left the index`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))

        dao.toggleFavorites(listOf(1, 99), now = 5)

        assertTrue(dao.isFavorite(1))
        assertFalse(dao.isFavorite(99))
    }

    @Test
    fun `visibleUris skips trashed and unavailable pictures, newest first`() = runTest {
        dao.upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 200),
                mediaEntity(3, isTrashed = true),
                mediaEntity(4, isAvailable = false),
            ),
        )

        assertEquals(
            listOf(mediaEntity(2).uri, mediaEntity(1).uri),
            dao.visibleUris(listOf(1, 2, 3, 4)),
        )
    }
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew :domain:test --tests "com.syes.mgalery.domain.usecase.media.ToggleFavoriteTest"`
Expected: FAIL — `ToggleFavorite` doesn't accept a list; `GetMediaUris` unresolved.

- [ ] **Step 3: Domain contract and use cases**

In `domain/src/main/kotlin/com/syes/mgalery/domain/repository/MediaRepository.kt` replace

```kotlin
    suspend fun setFavorite(mediaId: Long, favorite: Boolean)
```

with

```kotlin
    /** Favorites every picture in [mediaIds], or un-favorites them all when every one already is (atomic). */
    suspend fun toggleFavorites(mediaIds: List<Long>)

    /** Content URIs of the visible pictures among [mediaIds], newest first (for sharing). */
    suspend fun urisOf(mediaIds: List<Long>): List<String>
```

In `domain/src/main/kotlin/com/syes/mgalery/domain/usecase/media/MediaUseCases.kt` replace the `ToggleFavorite` class with

```kotlin
class ToggleFavorite @Inject constructor(private val repository: MediaRepository) {
    /** Favorites all of [mediaIds], or un-favorites them when all already are. */
    suspend operator fun invoke(mediaIds: Collection<Long>) {
        if (mediaIds.isNotEmpty()) repository.toggleFavorites(mediaIds.toList())
    }
}

class GetMediaUris @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>): List<String> =
        if (mediaIds.isEmpty()) emptyList() else repository.urisOf(mediaIds.toList())
}
```

and remove the now-unused `import com.syes.mgalery.domain.model.MediaItem` only if ktlint/compiler reports it unused (`ObservePagedMedia` still uses it, so it normally stays).

In `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeMediaRepository.kt` replace the whole `setFavorite` override with

```kotlin
    override suspend fun toggleFavorites(mediaIds: List<Long>) {
        items.update { list ->
            val favorite = list.any { it.id in mediaIds && !it.isFavorite }
            list.map { if (it.id in mediaIds) it.copy(isFavorite = favorite) else it }
        }
    }

    override suspend fun urisOf(mediaIds: List<Long>): List<String> =
        items.value.filter { it.id in mediaIds }.map { it.uri }
```

- [ ] **Step 4: DAO** — in `data/src/main/kotlin/com/syes/mgalery/data/db/MediaDao.kt` add `import androidx.room.Transaction`, replace

```kotlin
    @Query("DELETE FROM favorites WHERE mediaId = :mediaId")
    suspend fun removeFavorite(mediaId: Long)
```

with

```kotlin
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
        if (countFavorites(ids) < countExisting(ids)) addFavorites(ids, now) else removeFavorites(ids)
    }

    @Query(
        "SELECT m.uri FROM media m WHERE m.id IN (:ids) AND $VISIBLE " +
            "ORDER BY m.sortKey DESC, m.id DESC",
    )
    suspend fun visibleUris(ids: List<Long>): List<String>
```

- [ ] **Step 5: Repository** — in `data/src/main/kotlin/com/syes/mgalery/data/media/RoomMediaRepository.kt` replace the whole `setFavorite` override with

```kotlin
    override suspend fun toggleFavorites(mediaIds: List<Long>) {
        if (mediaIds.isNotEmpty()) dao.toggleFavorites(mediaIds, System.currentTimeMillis())
    }

    override suspend fun urisOf(mediaIds: List<Long>): List<String> =
        mediaIds.chunked(SQL_CHUNK).flatMap { dao.visibleUris(it) }
```

add `const val SQL_CHUNK = 500` (with the KDoc `/** Stays far below SQLite's bound-parameter limit. */`) to the companion object, and delete the now-unused imports `android.database.sqlite.SQLiteConstraintException` and `com.syes.mgalery.data.db.FavoriteEntity`.

- [ ] **Step 6: Viewer call site** — in `app/src/main/java/com/syes/mgalery/feature/viewer/ViewerViewModel.kt` replace

```kotlin
            is Intent.ToggleFavorite -> viewModelScope.launch { toggleFavorite(intent.media) }
```

with

```kotlin
            is Intent.ToggleFavorite ->
                viewModelScope.launch { toggleFavorite(listOf(intent.media.id)) }
```

- [ ] **Step 7: Run the tests**

Run: `./gradlew :domain:test :data:testDebugUnitTest --tests "com.syes.mgalery.data.db.MediaDaoTest" :app:testDebugUnitTest --tests "com.syes.mgalery.feature.viewer.ViewerViewModelTest"`
Expected: PASS (the viewer's existing `favorite toggles the current picture` still passes).

- [ ] **Step 8: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; `git add domain/src/test/kotlin/com/syes/mgalery/domain/usecase/media/GetMediaUrisTest.kt`.

### Task 4: Room v2 — `trash_log`, `TrashDao` and the 1 → 2 migration

**Files:**
- Modify: `data/src/main/kotlin/com/syes/mgalery/data/db/Entities.kt`, `data/.../db/VeilDatabase.kt`, `data/.../di/DataModule.kt`
- Create: `data/src/main/kotlin/com/syes/mgalery/data/db/TrashDao.kt`
- Generated: `data/schemas/com.syes.mgalery.data.db.VeilDatabase/2.json`
- Test: `data/src/test/kotlin/com/syes/mgalery/data/db/TrashDaoTest.kt`, `data/src/test/kotlin/com/syes/mgalery/data/db/VeilDatabaseMigrationTest.kt`

- [ ] **Step 1: Write the failing tests**

`data/src/test/kotlin/com/syes/mgalery/data/db/TrashDaoTest.kt`
```kotlin
package com.syes.mgalery.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.testing.TestPager
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrashDaoTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var trashDao: TrashDao

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        trashDao = db.trashDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `the bin shows readable trashed pictures, most recently trashed first`() = runTest {
        mediaDao.upsert(
            listOf(
                mediaEntity(1, isTrashed = true).copy(dateExpires = 100),
                mediaEntity(2, isTrashed = true).copy(dateExpires = 300),
                mediaEntity(3),
                mediaEntity(4, isTrashed = true, isAvailable = false).copy(dateExpires = 900),
            ),
        )

        assertEquals(listOf(2L, 1L), pageIds())
        assertEquals(2, trashDao.count().first())
    }

    @Test
    fun `lookups pick only pictures in the right state`() = runTest {
        mediaDao.upsert(
            listOf(
                mediaEntity(1),
                mediaEntity(2, isTrashed = true),
                mediaEntity(3, isAvailable = false),
            ),
        )

        assertEquals(listOf(1L), trashDao.trashable(listOf(1, 2, 3)).map { it.id })
        assertEquals(listOf(2L), trashDao.inBin(listOf(1, 2, 3)).map { it.id })
        assertEquals(listOf(2L), trashDao.allInBin().map { it.id })
        assertEquals(mediaEntity(2).uri, trashDao.allInBin().single().uri)
    }

    @Test
    fun `the log keeps only pictures MediaStore really trashed`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true), mediaEntity(2)))

        trashDao.log(listOf(1, 2, 99), now = 7)

        assertEquals(listOf(1L), trashDao.loggedIds())
        assertEquals(listOf(1L), trashDao.trashedByVeil().map { it.id })
    }

    @Test
    fun `restored pictures leave the log and deleted ones cascade`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true), mediaEntity(2, isTrashed = true)))
        trashDao.log(listOf(1, 2), now = 7)

        mediaDao.upsert(listOf(mediaEntity(1))) // restored by another app
        trashDao.pruneRestored()
        mediaDao.delete(listOf(2))

        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `forgetting a volume clears only its log entries`() = runTest {
        mediaDao.upsert(
            listOf(
                mediaEntity(1, isTrashed = true),
                mediaEntity(2, isTrashed = true, volumeName = "1234-5678"),
            ),
        )
        trashDao.log(listOf(1, 2), now = 7)

        trashDao.forgetVolume(PRIMARY)

        assertEquals(listOf(2L), trashDao.loggedIds())
    }

    private suspend fun pageIds(): List<Long> {
        val page = TestPager(PagingConfig(pageSize = 50), trashDao.paged()).refresh()
        return (page as PagingSource.LoadResult.Page).data.map { it.media.id }
    }
}
```

`data/src/test/kotlin/com/syes/mgalery/data/db/VeilDatabaseMigrationTest.kt` — builds the exported v1 schema by hand (what `MigrationTestHelper` would do from assets, which local Robolectric tests don't get), then lets Room run the real auto-migration and validate the result:
```kotlin
package com.syes.mgalery.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.testing.mediaEntity
import java.io.File
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VeilDatabaseMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        context.deleteDatabase(NAME)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(NAME)
    }

    @Test
    fun `version 1 migrates to 2 keeping pictures and favorites`() = runTest {
        createVersion1()

        val db = Room.databaseBuilder(context, VeilDatabase::class.java, NAME)
            .allowMainThreadQueries()
            .build()
        try {
            assertNotNull(db.mediaDao().get(1))
            assertTrue(db.mediaDao().isFavorite(1))
            db.mediaDao().upsert(listOf(mediaEntity(2, isTrashed = true)))
            db.trashDao().log(listOf(2), now = 1)
            assertEquals(listOf(2L), db.trashDao().loggedIds())
        } finally {
            db.close()
        }
    }

    /** Creates the database exactly as exported in schemas/…/1.json, with one favorite picture. */
    private fun createVersion1() {
        val file = context.getDatabasePath(NAME)
        file.parentFile?.mkdirs()
        // Unit tests run with the module directory as the working directory.
        val schema = JSONObject(File(SCHEMA_V1).readText()).getJSONObject("database")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace(TABLE_PLACEHOLDER, table))
                val indices = entity.optJSONArray("indices")
                if (indices != null) {
                    for (j in 0 until indices.length()) {
                        val createIndex = indices.getJSONObject(j).getString("createSql")
                        db.execSQL(createIndex.replace(TABLE_PLACEHOLDER, table))
                    }
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL(
                "INSERT INTO media (id, volumeName, uri, name, dateTaken, dateAdded, sortKey, size, " +
                    "width, height, mimeType, bucketId, bucketName, relativePath, orientation, " +
                    "isTrashed, dateExpires, isAvailable) VALUES (1, 'external_primary', " +
                    "'content://media/external_primary/images/media/1', 'IMG_1.jpg', 1000, 1, 1000, " +
                    "1000, 4000, 3000, 'image/jpeg', 1, 'Camera', 'DCIM/Camera/', 0, 0, NULL, 1)",
            )
            db.execSQL("INSERT INTO favorites (mediaId, addedAt) VALUES (1, 0)")
            db.version = 1
        }
    }

    private companion object {
        const val NAME = "migration-test.db"
        const val SCHEMA_V1 = "schemas/com.syes.mgalery.data.db.VeilDatabase/1.json"
        const val TABLE_PLACEHOLDER = "\${TABLE_NAME}"
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.db.TrashDaoTest" --tests "com.syes.mgalery.data.db.VeilDatabaseMigrationTest"`
Expected: FAIL — `trashDao()` / `TrashDao` unresolved.

- [ ] **Step 3: Entities** — append to `data/src/main/kotlin/com/syes/mgalery/data/db/Entities.kt`:

```kotlin
/**
 * Pictures Veil itself moved to the bin: the only ones auto-empty may delete (spec §3.2).
 * Written after MediaStore confirms the trash, pruned once a picture leaves the bin.
 */
@Entity(
    tableName = "trash_log",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TrashLogEntity(@PrimaryKey val mediaId: Long, val trashedAt: Long)

data class MediaUri(val id: Long, val uri: String)

data class MediaVolume(val id: Long, val volumeName: String)
```

- [ ] **Step 4: `data/src/main/kotlin/com/syes/mgalery/data/db/TrashDao.kt`**

```kotlin
package com.syes.mgalery.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

// What the Recycle bin shows: trashed pictures Veil can read now (M4 adds the private-tag rule here).
private const val IN_BIN = "m.isTrashed = 1 AND m.isAvailable = 1"

@Dao
interface TrashDao {

    // MediaStore sets DATE_EXPIRES to trash time + 30 days for every trashed item, whoever trashed
    // it: ordering by it shows the most recently trashed first.
    @Query(
        "SELECT m.*, (f.mediaId IS NOT NULL) AS isFavorite " +
            "FROM media m LEFT JOIN favorites f ON f.mediaId = m.id " +
            "WHERE $IN_BIN ORDER BY m.dateExpires DESC, m.id DESC",
    )
    fun paged(): PagingSource<Int, MediaWithFavorite>

    @Query("SELECT COUNT(*) FROM media m WHERE $IN_BIN")
    fun count(): Flow<Int>

    /** Pictures among [ids] that are in the timeline (can be moved to the bin). */
    @Query("SELECT id, uri FROM media WHERE id IN (:ids) AND isTrashed = 0 AND isAvailable = 1")
    suspend fun trashable(ids: List<Long>): List<MediaUri>

    @Query("SELECT m.id, m.uri FROM media m WHERE m.id IN (:ids) AND $IN_BIN")
    suspend fun inBin(ids: List<Long>): List<MediaUri>

    @Query("SELECT m.id, m.uri FROM media m WHERE $IN_BIN")
    suspend fun allInBin(): List<MediaUri>

    /** Auto-empty candidates: in the bin and trashed by Veil. */
    @Query("SELECT m.id, m.uri FROM media m JOIN trash_log t ON t.mediaId = m.id WHERE $IN_BIN")
    suspend fun trashedByVeil(): List<MediaUri>

    @Query("SELECT mediaId FROM trash_log ORDER BY mediaId")
    suspend fun loggedIds(): List<Long>

    /** Logs pictures Veil trashed, keeping only those MediaStore reports as trashed. */
    @Query(
        "INSERT OR IGNORE INTO trash_log (mediaId, trashedAt) " +
            "SELECT id, :now FROM media WHERE id IN (:ids) AND isTrashed = 1",
    )
    suspend fun log(ids: List<Long>, now: Long)

    /** Forgets pictures that left the bin (restored here or elsewhere); deleted ones cascade. */
    @Query("DELETE FROM trash_log WHERE mediaId IN (SELECT id FROM media WHERE isTrashed = 0)")
    suspend fun pruneRestored()

    /** A new MediaStore version may reuse IDs: drop the volume's entries so none points at another picture. */
    @Query(
        "DELETE FROM trash_log WHERE mediaId IN (SELECT id FROM media WHERE volumeName = :volume)",
    )
    suspend fun forgetVolume(volume: String)
}
```

- [ ] **Step 5: Database v2** — replace `data/src/main/kotlin/com/syes/mgalery/data/db/VeilDatabase.kt`:

```kotlin
package com.syes.mgalery.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [MediaEntity::class, FavoriteEntity::class, TrashLogEntity::class],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class VeilDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    abstract fun trashDao(): TrashDao
}
```

- [ ] **Step 6: DI** — in `data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt`, add to `StorageModule` (and `import com.syes.mgalery.data.db.TrashDao`):

```kotlin
    @Provides
    fun provideTrashDao(database: VeilDatabase): TrashDao = database.trashDao()
```

- [ ] **Step 7: Run the tests** — same command as Step 2. Expected: PASS (6 tests). If KSP fails with "Number of loaded files in snapshots differs", delete `data/build/kspCaches` and `data/build/generated/ksp` and rerun.

- [ ] **Step 8: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; `git add data/src/main/kotlin/com/syes/mgalery/data/db/TrashDao.kt data/src/test/kotlin/com/syes/mgalery/data/db/TrashDaoTest.kt data/src/test/kotlin/com/syes/mgalery/data/db/VeilDatabaseMigrationTest.kt data/schemas/com.syes.mgalery.data.db.VeilDatabase/2.json`.

### Task 5: Syncer — targeted refresh and trash-log upkeep

**Files:**
- Modify: `data/src/main/kotlin/com/syes/mgalery/data/db/MediaDao.kt`, `data/.../sync/MediaSyncer.kt`, `data/src/test/.../sync/MediaSyncerTest.kt`
- Create: `data/src/test/kotlin/com/syes/mgalery/data/testing/FakeMediaStoreSource.kt` (moved out of `MediaSyncerTest`, reused by Task 6)

- [ ] **Step 1: Move the test doubles** — create `data/src/test/kotlin/com/syes/mgalery/data/testing/FakeMediaStoreSource.kt` with the two classes currently private at the bottom of `MediaSyncerTest` (same bodies, now public), then delete them from `MediaSyncerTest`:

```kotlin
package com.syes.mgalery.data.testing

import com.syes.mgalery.data.sync.MediaRow
import com.syes.mgalery.data.sync.MediaStoreSource
import com.syes.mgalery.data.sync.SyncState
import com.syes.mgalery.data.sync.SyncStateStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** MediaStore in memory: [add] replaces a row with the same ID, [selected] simulates partial access. */
class FakeMediaStoreSource : MediaStoreSource {
    val mounted = mutableMapOf(PRIMARY to "v1")
    var selected: Set<Long>? = null
    var skippedInScan: Set<Long> = emptySet()
    var failIds = false
    val scans = mutableListOf<Pair<String, Long?>>()
    val scannedIds = mutableListOf<Collection<Long>>()
    private val rows = linkedMapOf<Long, MediaRow>()

    fun add(vararg added: MediaRow) = added.forEach { rows[it.id] = it }

    fun remove(id: Long) {
        rows.remove(id)
    }

    private fun visible(volume: String) =
        rows.values.filter { it.volumeName == volume && selected?.contains(it.id) != false }

    override fun volumes(): Map<String, String> = mounted.toMap()

    override suspend fun scan(
        volume: String,
        sinceGeneration: Long?,
        onBatch: suspend (List<MediaRow>) -> Unit,
    ) {
        scans += volume to sinceGeneration
        visible(volume)
            .filter { it.id !in skippedInScan }
            .filter { sinceGeneration == null || it.generation > sinceGeneration }
            .chunked(2)
            .forEach { onBatch(it) }
    }

    override fun generation(volume: String): Long =
        rows.values.filter { it.volumeName == volume }.maxOfOrNull { it.generation } ?: 0L

    override suspend fun scanIds(
        volume: String,
        ids: Collection<Long>,
        onBatch: suspend (List<MediaRow>) -> Unit,
    ) {
        scannedIds += ids
        val wanted = visible(volume).filter { it.id in ids }
        if (wanted.isNotEmpty()) onBatch(wanted)
    }

    override fun ids(volume: String): Set<Long> {
        check(!failIds) { "ids failed" }
        return visible(volume).map { it.id }.toSet()
    }

    override fun changes(): Flow<Unit> = emptyFlow()
}

class InMemorySyncStateStore : SyncStateStore {
    var state = SyncState(access = null, cursors = emptyMap())

    override suspend fun read(): SyncState = state

    override suspend fun write(state: SyncState) {
        this.state = state
    }
}
```

In `MediaSyncerTest`: import `com.syes.mgalery.data.testing.FakeMediaStoreSource` and `com.syes.mgalery.data.testing.InMemorySyncStateStore`, add a `private lateinit var trashDao: TrashDao` (import `com.syes.mgalery.data.db.TrashDao`), and change `setUp()` to

```kotlin
    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.mediaDao()
        trashDao = db.trashDao()
        syncer = MediaSyncer(source, dao, stateStore, access, trashDao)
    }
```

- [ ] **Step 2: Write the failing tests** — add to `MediaSyncerTest`:

```kotlin
    @Test
    fun `refresh re-reads changed pictures and drops deleted ones`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        // Same generation on purpose: only a targeted re-read can see this change.
        source.add(mediaRow(1, generation = 1, isTrashed = true))
        source.remove(2)

        assertTrue(syncer.refresh(listOf(1, 2)))

        assertEquals(true, dao.get(1)?.isTrashed)
        assertNull(dao.get(2))
    }

    @Test
    fun `refresh does nothing without photo access`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        access.current = MediaAccess.NONE
        source.remove(1)

        assertFalse(syncer.refresh(listOf(1)))
        assertNotNull(dao.get(1))
    }

    @Test
    fun `sync forgets the trash log of pictures restored elsewhere`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        source.add(mediaRow(1, generation = 10))

        syncer.sync()

        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `a new MediaStore version clears the volume's trash log`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        source.mounted[PRIMARY] = "v2"

        syncer.sync()

        assertEquals(true, dao.get(1)?.isTrashed)
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }
```

- [ ] **Step 3: Run them to verify they fail**

Run: `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.sync.MediaSyncerTest"`
Expected: FAIL — `MediaSyncer` has no 5-argument constructor / no `refresh`.

- [ ] **Step 4: DAO** — add to `MediaDao` (sync section):

```kotlin
    @Query("SELECT id, volumeName FROM media WHERE id IN (:ids)")
    suspend fun volumesOf(ids: List<Long>): List<MediaVolume>
```

- [ ] **Step 5: Replace `data/src/main/kotlin/com/syes/mgalery/data/sync/MediaSyncer.kt`**

```kotlin
package com.syes.mgalery.data.sync

import android.util.Log
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Mirrors MediaStore into Room, one volume at a time.
 *
 * - Never runs without photo access: a revoked grant must not wipe favorites (or, later, private tags).
 * - Reads the volume's generation before scanning, so changes made during the scan are re-read next time.
 * - Presence always comes from the compact ID query, never from the scan (a long cross-process cursor is not a
 *   snapshot and can skip rows); rows Room lacks are re-read by ID.
 * - Deletes only what MediaStore no longer has under full access; rows outside a partial selection or on an
 *   unmounted volume are marked unavailable instead.
 * - A volume that fails keeps its rows and gets no cursor (full scan next time); other volumes still sync.
 * - Keeps `trash_log` honest: entries of restored pictures are pruned, and a volume's entries are dropped when
 *   its MediaStore version changes (IDs may be reused).
 */
@Singleton
class MediaSyncer @Inject constructor(
    private val source: MediaStoreSource,
    private val dao: MediaDao,
    private val stateStore: SyncStateStore,
    private val accessRepository: MediaAccessRepository,
    private val trashDao: TrashDao,
) {
    private val mutex = Mutex()

    suspend fun sync() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val access = accessRepository.access()
            if (access == MediaAccess.NONE) return@withLock
            val previous = stateStore.read()
            val mounted = source.volumes()
            // Nothing readable right now: leave the index as it is.
            if (mounted.isEmpty()) return@withLock
            dao.markOtherVolumesUnavailable(mounted.keys.toList())
            val cursors = buildMap {
                for ((volume, version) in mounted) {
                    val cursor = previous.cursors[volume]
                    if (cursor != null && cursor.version != version) trashDao.forgetVolume(volume)
                    val plan = SyncPlanner.plan(access, previous.access, cursor, version)
                    try {
                        put(volume, VolumeCursor(version, syncVolume(volume, plan, access)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // No cursor for this volume: it gets a full scan next time. Other volumes still sync.
                        Log.w(TAG, "Sync failed for volume $volume", e)
                    }
                }
            }
            trashDao.pruneRestored()
            stateStore.write(SyncState(access, cursors))
        }
    }

    /**
     * Re-reads [ids] right after Veil changed them (trash, restore, delete), so the index doesn't wait
     * for MediaStore's change notification. Returns false when MediaStore can't be read (no access).
     * Throws if a MediaStore query fails.
     */
    suspend fun refresh(ids: Collection<Long>): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val access = accessRepository.access()
            if (access == MediaAccess.NONE) return@withLock false
            val mounted = source.volumes().keys
            val byVolume = ids.toList().chunked(SQL_CHUNK)
                .flatMap { dao.volumesOf(it) }
                .groupBy(keySelector = { it.volumeName }, valueTransform = { it.id })
            for ((volume, volumeIds) in byVolume) {
                if (volume !in mounted) continue
                val found = HashSet<Long>()
                source.scanIds(volume, volumeIds) { rows ->
                    rows.forEach { found += it.id }
                    dao.upsert(rows.map { it.toEntity() })
                }
                val gone = volumeIds.filterNot { it in found }
                if (access == MediaAccess.FULL) {
                    gone.chunked(SQL_CHUNK).forEach { dao.delete(it) }
                } else {
                    gone.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
                }
            }
            trashDao.pruneRestored()
            true
        }
    }

    /** Returns the generation to resume from for [volume]. */
    private suspend fun syncVolume(volume: String, plan: ScanPlan, access: MediaAccess): Long {
        // Snapshot first: anything that changes while we scan gets a higher generation and is re-read next time.
        val generation = source.generation(volume)
        source.scan(volume, (plan as? ScanPlan.Incremental)?.sinceGeneration) { rows ->
            dao.upsert(rows.map { it.toEntity() })
        }
        // A long scan is not a snapshot, so presence always comes from the compact ID query.
        val present = source.ids(volume)
        val indexed = dao.idsIn(volume).toHashSet()
        // In MediaStore but not in Room: skipped by the scan, or the index was reset while cursors survived.
        val notIndexed = present.filterNot { it in indexed }
        if (notIndexed.isNotEmpty()) {
            source.scanIds(volume, notIndexed) { rows -> dao.upsert(rows.map { it.toEntity() }) }
        }
        val missing = indexed.filterNot { it in present }
        if (access == MediaAccess.FULL) {
            // Gone from MediaStore: drop the rows (favorites and trash log cascade).
            missing.chunked(SQL_CHUNK).forEach { dao.delete(it) }
            dao.markVolumeAvailable(volume)
        } else {
            // Outside the user's selection: hide but keep, so favorites survive a later "Allow all".
            missing.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
        }
        return generation
    }

    private companion object {
        const val TAG = "MediaSyncer"

        /** Stays far below SQLite's bound-parameter limit. */
        const val SQL_CHUNK = 500
    }
}
```

- [ ] **Step 6: Run the tests** — same command as Step 3. Expected: PASS (16 tests). Then `./gradlew :data:testDebugUnitTest` — all PASS.

- [ ] **Step 7: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; `git add data/src/test/kotlin/com/syes/mgalery/data/testing/FakeMediaStoreSource.kt`.

### Task 6: MediaStore consent requests and `RoomTrashRepository`

**Files:**
- Create: `data/src/main/kotlin/com/syes/mgalery/data/trash/ConsentRequests.kt`, `data/src/main/kotlin/com/syes/mgalery/data/trash/RoomTrashRepository.kt`
- Modify: `data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt`
- Test: `data/src/test/kotlin/com/syes/mgalery/data/trash/RoomTrashRepositoryTest.kt`

- [ ] **Step 1: Write the failing test**

`data/src/test/kotlin/com/syes/mgalery/data/trash/RoomTrashRepositoryTest.kt`
```kotlin
package com.syes.mgalery.data.trash

import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomTrashRepositoryTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var trashDao: TrashDao
    private lateinit var syncer: MediaSyncer
    private lateinit var repository: RoomTrashRepository
    private val source = FakeMediaStoreSource()
    private val access = FakeMediaAccessRepository()

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        trashDao = db.trashDao()
        syncer = MediaSyncer(source, mediaDao, InMemorySyncStateStore(), access, trashDao)
        repository = RoomTrashRepository(
            trashDao = trashDao,
            syncer = syncer,
            requests = { kind, items -> FakeConsentRequest(kind, items.map { it.id }) },
            clock = Clock.fixed(Instant.ofEpochMilli(42), ZoneOffset.UTC),
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `trash requests only pictures still in the timeline`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1), mediaEntity(2, isTrashed = true)))

        assertEquals(
            FakeConsentRequest(ConsentKind.TRASH, listOf(1)),
            repository.requestTrash(listOf(1, 2, 99)),
        )
        assertNull(repository.requestTrash(listOf(2)))
    }

    @Test
    fun `empty bin deletes everything in the bin`() = runTest {
        mediaDao.upsert(
            listOf(mediaEntity(1, isTrashed = true), mediaEntity(2, isTrashed = true), mediaEntity(3)),
        )

        assertEquals(setOf(1L, 2L), repository.requestEmptyTrash()?.mediaIds?.toSet())
        assertEquals(ConsentKind.DELETE, repository.requestEmptyTrash()?.kind)
    }

    @Test
    fun `an approved trash re-reads the pictures and logs them`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val request = checkNotNull(repository.requestTrash(listOf(1)))
        source.add(mediaRow(1, generation = 1, isTrashed = true)) // what MediaStore does once approved

        repository.complete(request, granted = true)

        assertEquals(true, mediaDao.get(1)?.isTrashed)
        assertEquals(listOf(1L), trashDao.loggedIds())
    }

    @Test
    fun `a declined request changes nothing`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        val request = checkNotNull(repository.requestTrash(listOf(1)))

        repository.complete(request, granted = false)

        assertEquals(false, mediaDao.get(1)?.isTrashed)
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `auto-empty deletes only what Veil trashed and is still in the bin`() = runTest {
        source.add(
            mediaRow(1, isTrashed = true),
            mediaRow(2, isTrashed = true),
            mediaRow(3, isTrashed = true),
        )
        syncer.sync()
        trashDao.log(listOf(1, 2), now = 0) // 3 was trashed by another app
        // Restored elsewhere while Veil was away; same generation, so only the re-read sees it.
        source.add(mediaRow(2, generation = 2))

        assertEquals(FakeConsentRequest(ConsentKind.DELETE, listOf(1)), repository.requestAutoEmpty())
    }

    @Test
    fun `auto-empty does nothing without photo access`() = runTest {
        source.add(mediaRow(1, isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        access.current = MediaAccess.NONE

        assertNull(repository.requestAutoEmpty())
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.trash.RoomTrashRepositoryTest"`
Expected: FAIL — `RoomTrashRepository` unresolved.

- [ ] **Step 3: `data/src/main/kotlin/com/syes/mgalery/data/trash/ConsentRequests.kt`**

```kotlin
package com.syes.mgalery.data.trash

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.syes.mgalery.data.db.MediaUri
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** A [ConsentRequest] backed by MediaStore's PendingIntent; the UI launches its IntentSender. */
class PendingIntentConsentRequest(
    override val kind: ConsentKind,
    override val mediaIds: List<Long>,
    val pendingIntent: PendingIntent,
) : ConsentRequest

/** Builds MediaStore write requests (faked in tests: Robolectric has no MediaProvider). */
fun interface ConsentRequestFactory {
    fun create(kind: ConsentKind, items: List<MediaUri>): ConsentRequest
}

/** Spec §5.4: trash / restore / delete only ever go through MediaStore's request APIs. */
class MediaStoreConsentRequestFactory @Inject constructor(
    @ApplicationContext private val context: Context,
) : ConsentRequestFactory {

    override fun create(kind: ConsentKind, items: List<MediaUri>): ConsentRequest {
        val resolver = context.contentResolver
        val uris = items.map { Uri.parse(it.uri) }
        val pendingIntent = when (kind) {
            ConsentKind.TRASH -> MediaStore.createTrashRequest(resolver, uris, true)
            ConsentKind.RESTORE -> MediaStore.createTrashRequest(resolver, uris, false)
            ConsentKind.DELETE -> MediaStore.createDeleteRequest(resolver, uris)
        }
        return PendingIntentConsentRequest(kind, items.map { it.id }, pendingIntent)
    }
}
```

- [ ] **Step 4: `data/src/main/kotlin/com/syes/mgalery/data/trash/RoomTrashRepository.kt`**

```kotlin
package com.syes.mgalery.data.trash

import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import com.syes.mgalery.data.db.MediaUri
import com.syes.mgalery.data.db.TrashDao
import com.syes.mgalery.data.media.toDomain
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.TrashRepository
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Singleton
class RoomTrashRepository @Inject constructor(
    private val trashDao: TrashDao,
    private val syncer: MediaSyncer,
    private val requests: ConsentRequestFactory,
    private val clock: Clock,
) : TrashRepository {

    override fun pagedTrash(): Flow<PagingData<MediaItem>> = Pager(
        config = PagingConfig(pageSize = PAGE_SIZE, enablePlaceholders = true),
        pagingSourceFactory = { trashDao.paged() },
    ).flow.map { page -> page.map { it.toDomain() } }

    override fun trashCount(): Flow<Int> = trashDao.count().distinctUntilChanged()

    override suspend fun requestTrash(mediaIds: List<Long>): ConsentRequest? =
        request(ConsentKind.TRASH, mediaIds.lookup { trashDao.trashable(it) })

    override suspend fun requestRestore(mediaIds: List<Long>): ConsentRequest? =
        request(ConsentKind.RESTORE, mediaIds.lookup { trashDao.inBin(it) })

    override suspend fun requestRestoreAll(): ConsentRequest? =
        request(ConsentKind.RESTORE, trashDao.allInBin())

    override suspend fun requestDelete(mediaIds: List<Long>): ConsentRequest? =
        request(ConsentKind.DELETE, mediaIds.lookup { trashDao.inBin(it) })

    override suspend fun requestEmptyTrash(): ConsentRequest? =
        request(ConsentKind.DELETE, trashDao.allInBin())

    override suspend fun requestAutoEmpty(): ConsentRequest? {
        val logged = trashDao.loggedIds()
        if (logged.isEmpty()) return null
        // The index may be stale (Veil was in the background): a picture restored elsewhere must
        // never be deleted, so re-read every candidate first.
        if (!refresh(logged)) return null
        return request(ConsentKind.DELETE, trashDao.trashedByVeil())
    }

    override suspend fun complete(request: ConsentRequest, granted: Boolean) {
        if (!granted) return
        if (!refresh(request.mediaIds)) return
        if (request.kind == ConsentKind.TRASH) {
            val now = clock.millis()
            request.mediaIds.chunked(SQL_CHUNK).forEach { trashDao.log(it, now) }
        }
    }

    /** False when MediaStore couldn't be read; the next sync reconciles the index. */
    private suspend fun refresh(ids: List<Long>): Boolean = try {
        syncer.refresh(ids)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't re-read ${ids.size} pictures from MediaStore", e)
        false
    }

    private suspend fun List<Long>.lookup(
        query: suspend (List<Long>) -> List<MediaUri>,
    ): List<MediaUri> = chunked(SQL_CHUNK).flatMap { query(it) }

    private fun request(kind: ConsentKind, items: List<MediaUri>): ConsentRequest? =
        if (items.isEmpty()) null else requests.create(kind, items)

    private companion object {
        const val TAG = "RoomTrashRepository"
        const val PAGE_SIZE = 60

        /** Stays far below SQLite's bound-parameter limit. */
        const val SQL_CHUNK = 500
    }
}
```

- [ ] **Step 5: DI** — in `RepositoryModule` (`DataModule.kt`) add, with imports `com.syes.mgalery.data.trash.ConsentRequestFactory`, `com.syes.mgalery.data.trash.MediaStoreConsentRequestFactory`, `com.syes.mgalery.data.trash.RoomTrashRepository`, `com.syes.mgalery.domain.repository.TrashRepository`:

```kotlin
    @Binds
    @Singleton
    abstract fun bindTrashRepository(impl: RoomTrashRepository): TrashRepository

    @Binds
    abstract fun bindConsentRequestFactory(
        impl: MediaStoreConsentRequestFactory,
    ): ConsentRequestFactory
```

`java.time.Clock` is already provided app-wide by `:app`'s `AppModule`.

- [ ] **Step 6: Run the test** — same command as Step 2. Expected: PASS (6 tests).

- [ ] **Step 7: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; `git add data/src/main/kotlin/com/syes/mgalery/data/trash/ConsentRequests.kt data/src/main/kotlin/com/syes/mgalery/data/trash/RoomTrashRepository.kt data/src/test/kotlin/com/syes/mgalery/data/trash/RoomTrashRepositoryTest.kt`.

### Task 7: Auto-empty in `:data` — `leftAt`, the WorkManager job and the worker

**Files:**
- Create: `data/src/main/kotlin/com/syes/mgalery/data/trash/{DataStoreAutoEmptyRepository,WorkManagerAutoEmptyScheduler,SilentConsentSender,AutoEmptyWorker}.kt`
- Modify: `data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt`
- Test: `data/src/test/kotlin/com/syes/mgalery/data/trash/{DataStoreAutoEmptyRepositoryTest,WorkManagerAutoEmptySchedulerTest,AutoEmptyWorkerTest}.kt`

- [ ] **Step 1: Write the failing tests**

`data/src/test/kotlin/com/syes/mgalery/data/trash/DataStoreAutoEmptyRepositoryTest.kt`
```kotlin
package com.syes.mgalery.data.trash

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreAutoEmptyRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `stores and clears when the app left`() = runTest {
        val repository = repository()
        assertNull(repository.leftAt())

        repository.setLeftAt(1_234)
        assertEquals(1_234L, repository.leftAt())

        repository.clearLeftAt()
        assertNull(repository.leftAt())
    }

    private fun TestScope.repository() = DataStoreAutoEmptyRepository(
        PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "auto_empty.preferences_pb") },
        ),
    )
}
```

`data/src/test/kotlin/com/syes/mgalery/data/trash/WorkManagerAutoEmptySchedulerTest.kt`
```kotlin
package com.syes.mgalery.data.trash

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.syes.mgalery.domain.policy.AutoEmptyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WorkManagerAutoEmptySchedulerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    @Test
    fun `keeps one delayed job and cancels it`() {
        val scheduler = WorkManagerAutoEmptyScheduler(context)

        scheduler.schedule(AutoEmptyPolicy.GRACE_PERIOD_MILLIS)
        scheduler.schedule(AutoEmptyPolicy.GRACE_PERIOD_MILLIS)
        assertEquals(1, infos().count { it.state == WorkInfo.State.ENQUEUED })

        scheduler.cancel()
        assertTrue(infos().all { it.state == WorkInfo.State.CANCELLED })
    }

    private fun infos(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(AUTO_EMPTY_WORK).get()
}
```

`data/src/test/kotlin/com/syes/mgalery/data/trash/AutoEmptyWorkerTest.kt`
```kotlin
package com.syes.mgalery.data.trash

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.testing.FakeAutoEmptyRepository
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AutoEmptyWorkerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val access = FakeMediaAccessRepository(canManage = true)
    private val autoEmpty = FakeAutoEmptyRepository().apply { stored = 1L }
    private val trash = FakeTrashRepository().apply {
        trashed.value = listOf(mediaItem(1), mediaItem(2))
        trashedByVeil += 1L
    }
    private val sent = mutableListOf<ConsentRequest>()

    /** When true, sending deletes what was asked (what MediaStore does with MANAGE_MEDIA). */
    private var deletes = true
    private val sender = SilentConsentSender { request ->
        sent += request
        if (deletes) trash.trashed.value = trash.trashed.value.filterNot { it.id in request.mediaIds }
        true
    }

    private fun worker() = TestListenableWorkerBuilder<AutoEmptyWorker>(context)
        .setWorkerFactory(
            object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ) = AutoEmptyWorker(appContext, workerParameters, access, trash, autoEmpty, sender)
            },
        )
        .build()

    @Test
    fun `without media management it leaves the job to the next open`() = runTest {
        access.canManage = false

        assertEquals(ListenableWorker.Result.success(), worker().doWork())
        assertTrue(sent.isEmpty())
        assertEquals(1L, autoEmpty.stored)
    }

    @Test
    fun `deletes only what Veil trashed, then forgets when Veil left`() = runTest {
        assertEquals(ListenableWorker.Result.success(), worker().doWork())

        assertEquals(listOf(FakeConsentRequest(ConsentKind.DELETE, listOf(1L))), sent)
        assertEquals(FakeConsentRequest(ConsentKind.DELETE, listOf(1L)) to true, trash.completed.single())
        assertNull(autoEmpty.stored)
    }

    @Test
    fun `retries while the pictures are still there`() = runTest {
        deletes = false

        assertEquals(ListenableWorker.Result.retry(), worker().doWork())
        assertEquals(1L, autoEmpty.stored)
    }

    @Test
    fun `nothing to empty just forgets when Veil left`() = runTest {
        trash.trashedByVeil.clear()

        assertEquals(ListenableWorker.Result.success(), worker().doWork())
        assertTrue(sent.isEmpty())
        assertNull(autoEmpty.stored)
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.trash.*"`
Expected: FAIL — the new classes are unresolved.

- [ ] **Step 3: `DataStoreAutoEmptyRepository.kt`**

```kotlin
package com.syes.mgalery.data.trash

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import com.syes.mgalery.domain.repository.AutoEmptyRepository
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

class DataStoreAutoEmptyRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : AutoEmptyRepository {

    override suspend fun leftAt(): Long? = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .first()[LEFT_AT]

    override suspend fun setLeftAt(epochMillis: Long) {
        dataStore.edit { it[LEFT_AT] = epochMillis }
    }

    override suspend fun clearLeftAt() {
        dataStore.edit { it.remove(LEFT_AT) }
    }

    private companion object {
        val LEFT_AT = longPreferencesKey("auto_empty_left_at")
    }
}
```

- [ ] **Step 4: `WorkManagerAutoEmptyScheduler.kt`**

```kotlin
package com.syes.mgalery.data.trash

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.syes.mgalery.domain.repository.AutoEmptyScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

internal const val AUTO_EMPTY_WORK = "veil-auto-empty"

/** One unique job: leaving the app again replaces the pending one (spec §5.4 step 1). */
class WorkManagerAutoEmptyScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : AutoEmptyScheduler {

    override fun schedule(delayMillis: Long) {
        val request = OneTimeWorkRequestBuilder<AutoEmptyWorker>()
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(AUTO_EMPTY_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    override fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(AUTO_EMPTY_WORK)
    }
}
```

- [ ] **Step 5: `SilentConsentSender.kt`**

```kotlin
package com.syes.mgalery.data.trash

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import com.syes.mgalery.domain.model.ConsentRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sends a consent request without any UI. Only valid with MANAGE_MEDIA: otherwise the system would
 * show its dialog over whatever app is open (M0 spike, spec §5.4).
 */
fun interface SilentConsentSender {
    /** Returns false when the system refused to send it. */
    suspend fun send(request: ConsentRequest): Boolean
}

class PendingIntentSilentSender @Inject constructor(
    @ApplicationContext private val context: Context,
) : SilentConsentSender {

    override suspend fun send(request: ConsentRequest): Boolean {
        val pendingIntent = (request as PendingIntentConsentRequest).pendingIntent
        val changed = CompletableDeferred<Unit>()
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                changed.complete(Unit)
            }
        }
        val resolver = context.contentResolver
        // Registered before sending, so the change can't slip past.
        resolver.registerContentObserver(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            true,
            observer,
        )
        return try {
            pendingIntent.send(context, 0, null, null, null, null, backgroundStartOptions())
            // MediaProvider applies the change asynchronously: wait for it so the re-read sees it.
            withTimeoutOrNull(CONFIRM_TIMEOUT_MILLIS) { changed.await() }
            true
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "The auto-empty request was cancelled", e)
            false
        } finally {
            resolver.unregisterContentObserver(observer)
        }
    }

    /** Veil is in the background here: the sender must opt in to start MediaProvider's activity. */
    private fun backgroundStartOptions(): Bundle {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
        } else {
            @Suppress("DEPRECATION")
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        }
        return ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(mode)
            .toBundle()
    }

    private companion object {
        const val TAG = "SilentConsentSender"
        const val CONFIRM_TIMEOUT_MILLIS = 10_000L
    }
}
```

(If `MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS` doesn't resolve against compileSdk 37.1, use `MODE_BACKGROUND_ACTIVITY_START_ALLOWED` for every API level — the mode the M0 spike verified on API 37.)

- [ ] **Step 6: `AutoEmptyWorker.kt`**

```kotlin
package com.syes.mgalery.data.trash

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.syes.mgalery.domain.repository.AutoEmptyRepository
import com.syes.mgalery.domain.repository.MediaAccessRepository
import com.syes.mgalery.domain.repository.TrashRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Empties what Veil trashed once the grace period is over (spec §5.4 step 3). Runs only with
 * MANAGE_MEDIA; without it the next open of Veil does the job, so no dialog ever pops over another
 * app. A blocked launch is silent, so the result is re-checked and retried.
 */
@HiltWorker
class AutoEmptyWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val accessRepository: MediaAccessRepository,
    private val trashRepository: TrashRepository,
    private val autoEmptyRepository: AutoEmptyRepository,
    private val sender: SilentConsentSender,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!accessRepository.canManageMedia()) return Result.success()
        val request = trashRepository.requestAutoEmpty() ?: return finished()
        if (!sender.send(request)) return Result.retry()
        trashRepository.complete(request, granted = true)
        // Something Veil trashed is still there: retry later; the next open covers it too.
        return if (trashRepository.requestAutoEmpty() == null) finished() else Result.retry()
    }

    private suspend fun finished(): Result {
        autoEmptyRepository.clearLeftAt()
        return Result.success()
    }
}
```

- [ ] **Step 7: DI** — add to `RepositoryModule` (imports from `com.syes.mgalery.data.trash` and `com.syes.mgalery.domain.repository`):

```kotlin
    @Binds
    abstract fun bindAutoEmptyRepository(impl: DataStoreAutoEmptyRepository): AutoEmptyRepository

    @Binds
    abstract fun bindAutoEmptyScheduler(impl: WorkManagerAutoEmptyScheduler): AutoEmptyScheduler

    @Binds
    abstract fun bindSilentConsentSender(impl: PendingIntentSilentSender): SilentConsentSender
```

- [ ] **Step 8: Run the tests** — same command as Step 2. Expected: PASS (6 + 1 + 1 + 4 = 12 tests in `data.trash`). Then the whole module: `./gradlew :data:testDebugUnitTest` — all PASS.

- [ ] **Step 9: Build** — `./gradlew :app:assembleDebug` — BUILD SUCCESSFUL (Hilt resolves `Clock`, the worker module and every new binding).

- [ ] **Step 10: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; `git add` the 4 new main files and 3 new test files of this task.

- [ ] **Checkpoint A (user commits)** — stop and report. Suggested message: `feat(m2): trash data layer — trash_log (room v2), consent requests, targeted refresh, auto-empty worker`. Include `data/schemas/…/2.json`.

---

## Phase B — App infrastructure

### Task 8: App lifecycle — app-scoped sync, auto-empty coordinator, WorkManager with Hilt

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/di/ApplicationScope.kt`, `app/src/main/java/com/syes/mgalery/core/trash/AutoEmptyCoordinator.kt`
- Modify: `app/src/main/java/com/syes/mgalery/di/AppModule.kt`, `app/.../core/sync/MediaSyncObserver.kt`, `app/.../VeilApp.kt`, `app/src/main/AndroidManifest.xml`, `domain/src/testFixtures/.../testing/FakeMediaRepository.kt`
- Test: `app/src/test/java/com/syes/mgalery/core/sync/MediaSyncObserverTest.kt`, `app/src/test/java/com/syes/mgalery/core/trash/AutoEmptyCoordinatorTest.kt`

- [ ] **Step 1: Let the fake hold a sync** — in `FakeMediaRepository`, add below `syncCount`:

```kotlin
    /** Runs inside [sync] before it counts (e.g. to hold a sync in progress). */
    var onSync: suspend () -> Unit = {}
```

and change the override to

```kotlin
    override suspend fun sync() {
        onSync()
        syncCount++
    }
```

- [ ] **Step 2: Write the failing tests**

`app/src/test/java/com/syes/mgalery/core/sync/MediaSyncObserverTest.kt`
```kotlin
package com.syes.mgalery.core.sync

import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.usecase.media.ObserveMediaChanges
import com.syes.mgalery.domain.usecase.media.SyncMedia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaSyncObserverTest {

    private val media = FakeMediaRepository()

    private fun TestScope.observer() =
        MediaSyncObserver(SyncMedia(media), ObserveMediaChanges(media), backgroundScope)

    @Test
    fun `syncs when the app comes to the foreground`() = runTest {
        observer().start()
        runCurrent()

        assertEquals(1, media.syncCount)
    }

    @Test
    fun `a MediaStore change syncs again after the debounce`() = runTest {
        observer().start()
        runCurrent()

        media.changes.emit(Unit)
        advanceTimeBy(501)
        runCurrent()

        assertEquals(2, media.syncCount)
    }

    @Test
    fun `leaving the app doesn't cancel a sync in progress`() = runTest {
        val gate = CompletableDeferred<Unit>()
        media.onSync = { gate.await() }
        val observer = observer()
        observer.start()
        runCurrent()

        observer.stop()
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, media.syncCount)
    }
}
```

`app/src/test/java/com/syes/mgalery/core/trash/AutoEmptyCoordinatorTest.kt`
```kotlin
package com.syes.mgalery.core.trash

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.policy.AutoEmptyPolicy
import com.syes.mgalery.domain.testing.FakeAutoEmptyRepository
import com.syes.mgalery.domain.testing.FakeAutoEmptyScheduler
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.TestClock
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.trash.CompleteConsent
import com.syes.mgalery.domain.usecase.trash.OnAppBackgrounded
import com.syes.mgalery.domain.usecase.trash.OnAppForegrounded
import com.syes.mgalery.domain.usecase.trash.RequestAutoEmpty
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutoEmptyCoordinatorTest {

    private val store = FakeAutoEmptyRepository()
    private val scheduler = FakeAutoEmptyScheduler()
    private val clock = TestClock(Instant.parse("2026-12-10T10:00:00Z"))
    private val trash = FakeTrashRepository().apply {
        trashed.value = listOf(mediaItem(1), mediaItem(2))
        trashedByVeil += 1L
    }
    private val veilTrashed = FakeConsentRequest(ConsentKind.DELETE, listOf(1L))

    private fun TestScope.coordinator() = AutoEmptyCoordinator(
        OnAppBackgrounded(store, scheduler, clock),
        OnAppForegrounded(store, scheduler, clock),
        RequestAutoEmpty(trash),
        CompleteConsent(trash),
        backgroundScope,
    )

    /** Opens the app, leaves it for [awayMillis], comes back. */
    private fun TestScope.leaveAndReturn(coordinator: AutoEmptyCoordinator, awayMillis: Long) {
        coordinator.onForeground()
        runCurrent()
        coordinator.onBackground()
        runCurrent()
        clock.advanceBy(awayMillis)
        coordinator.onForeground()
        runCurrent()
    }

    @Test
    fun `a quick return keeps the bin`() = runTest {
        val coordinator = coordinator()

        leaveAndReturn(coordinator, awayMillis = 60_000)

        assertNull(coordinator.pending.value)
        assertNull(store.stored)
    }

    @Test
    fun `after the grace period the request is handed out once`() = runTest {
        val coordinator = coordinator()

        leaveAndReturn(coordinator, AutoEmptyPolicy.GRACE_PERIOD_MILLIS)

        assertEquals(veilTrashed, coordinator.take())
        assertNull(coordinator.take())
    }

    @Test
    fun `the launch result completes the request`() = runTest {
        val coordinator = coordinator()
        leaveAndReturn(coordinator, AutoEmptyPolicy.GRACE_PERIOD_MILLIS)
        coordinator.take()

        coordinator.onResult(granted = true)
        runCurrent()

        assertEquals(listOf(veilTrashed to true), trash.completed)
    }

    @Test
    fun `leaving drops a request nobody launched`() = runTest {
        val coordinator = coordinator()
        leaveAndReturn(coordinator, AutoEmptyPolicy.GRACE_PERIOD_MILLIS)

        coordinator.onBackground()

        assertNull(coordinator.pending.value)
    }
}
```

- [ ] **Step 3: Run them to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.core.*"`
Expected: FAIL — `MediaSyncObserver` has no scope parameter / `start()`; `AutoEmptyCoordinator` unresolved.

- [ ] **Step 4: App scope**

`app/src/main/java/com/syes/mgalery/di/ApplicationScope.kt`
```kotlin
package com.syes.mgalery.di

import javax.inject.Qualifier

/** Process-wide scope for work that must outlive any screen (sync, auto-empty bookkeeping). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope
```

Replace `app/src/main/java/com/syes/mgalery/di/AppModule.kt`:
```kotlin
package com.syes.mgalery.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    fun provideClock(): Clock = SystemZoneClock

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

/** Like Clock.systemDefaultZone(), but follows time-zone changes made while the app runs. */
private object SystemZoneClock : Clock() {
    override fun getZone(): ZoneId = ZoneId.systemDefault()

    override fun withZone(zone: ZoneId): Clock = system(zone)

    override fun instant(): Instant = Instant.now()
}
```

- [ ] **Step 5: Replace `app/src/main/java/com/syes/mgalery/core/sync/MediaSyncObserver.kt`**

```kotlin
package com.syes.mgalery.core.sync

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.syes.mgalery.di.ApplicationScope
import com.syes.mgalery.domain.usecase.media.ObserveMediaChanges
import com.syes.mgalery.domain.usecase.media.SyncMedia
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * Registered on `ProcessLifecycleOwner`, so it covers both Veil and Veil Keys: syncs when the app
 * comes to the foreground, then after every MediaStore change (debounced) until it leaves.
 * Leaving stops listening but never cancels a sync halfway: a large first index would otherwise
 * restart its full scan every time the user stepped out (e.g. to grant a permission).
 */
@Singleton
class MediaSyncObserver @Inject constructor(
    private val syncMedia: SyncMedia,
    private val observeMediaChanges: ObserveMediaChanges,
    @ApplicationScope private val scope: CoroutineScope,
) : DefaultLifecycleObserver {

    private var changesJob: Job? = null

    override fun onStart(owner: LifecycleOwner) = start()

    override fun onStop(owner: LifecycleOwner) = stop()

    @OptIn(FlowPreview::class)
    fun start() {
        changesJob?.cancel()
        changesJob = scope.launch {
            merge(flowOf(Unit), observeMediaChanges().debounce(CHANGE_DEBOUNCE_MS))
                .conflate()
                // Each sync is its own app-scoped job: cancelling this collector doesn't cancel it.
                .collect { scope.launch { syncMedia() }.join() } // never throws: failures keep the last good index
        }
    }

    fun stop() {
        changesJob?.cancel()
        changesJob = null
    }

    private companion object {
        const val CHANGE_DEBOUNCE_MS = 500L
    }
}
```

- [ ] **Step 6: `app/src/main/java/com/syes/mgalery/core/trash/AutoEmptyCoordinator.kt`**

```kotlin
package com.syes.mgalery.core.trash

import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.syes.mgalery.di.ApplicationScope
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.usecase.trash.CompleteConsent
import com.syes.mgalery.domain.usecase.trash.OnAppBackgrounded
import com.syes.mgalery.domain.usecase.trash.OnAppForegrounded
import com.syes.mgalery.domain.usecase.trash.RequestAutoEmpty
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch

/**
 * Registered on `ProcessLifecycleOwner`, so it covers Veil and Veil Keys (spec §5.4). Leaving starts
 * the 5-minute grace period; coming back cancels it or, once it has passed, publishes an auto-empty
 * request in [pending] for the visible activity to launch. Transitions are handled one at a time,
 * in order, so a quick leave-and-return can't race.
 */
@Singleton
class AutoEmptyCoordinator @Inject constructor(
    private val onAppBackgrounded: OnAppBackgrounded,
    private val onAppForegrounded: OnAppForegrounded,
    private val requestAutoEmpty: RequestAutoEmpty,
    private val completeConsent: CompleteConsent,
    @ApplicationScope private val scope: CoroutineScope,
) : DefaultLifecycleObserver {

    /** true = came to the foreground, false = left it. */
    private val transitions = Channel<Boolean>(Channel.UNLIMITED)
    private val _pending = MutableStateFlow<ConsentRequest?>(null)

    @Volatile
    private var foreground = false

    /** Main thread only ([take] and [onResult] are called from composition). */
    private var inFlight: ConsentRequest? = null

    /** An auto-empty delete waiting for the visible activity to launch it. */
    val pending: StateFlow<ConsentRequest?> = _pending.asStateFlow()

    init {
        scope.launch {
            for (cameBack in transitions) {
                try {
                    if (cameBack) checkOnOpen() else onAppBackgrounded()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Auto-empty bookkeeping failed", e)
                }
            }
        }
    }

    override fun onStart(owner: LifecycleOwner) = onForeground()

    override fun onStop(owner: LifecycleOwner) = onBackground()

    fun onForeground() {
        foreground = true
        transitions.trySend(true)
    }

    fun onBackground() {
        foreground = false
        // Nobody launched it; leaving restarts the grace period anyway.
        _pending.value = null
        transitions.trySend(false)
    }

    /** Hands the pending request to exactly one launcher (two activities can be started at once). */
    fun take(): ConsentRequest? = _pending.getAndUpdate { null }?.also { inFlight = it }

    fun onResult(granted: Boolean) {
        val request = inFlight ?: return
        inFlight = null
        scope.launch { completeConsent(request, granted) }
    }

    private suspend fun checkOnOpen() {
        if (!onAppForegrounded()) return
        val request = requestAutoEmpty()
        // The user may have left again while MediaStore was being re-read.
        if (foreground) _pending.value = request
    }

    private companion object {
        const val TAG = "AutoEmptyCoordinator"
    }
}
```

- [ ] **Step 7: Replace `app/src/main/java/com/syes/mgalery/VeilApp.kt`**

```kotlin
package com.syes.mgalery

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import com.syes.mgalery.core.image.MediaThumbnailFetcher
import com.syes.mgalery.core.image.MediaThumbnailKeyer
import com.syes.mgalery.core.sync.MediaSyncObserver
import com.syes.mgalery.core.trash.AutoEmptyCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class VeilApp :
    Application(),
    SingletonImageLoader.Factory,
    Configuration.Provider {

    @Inject
    lateinit var mediaSyncObserver: MediaSyncObserver

    @Inject
    lateinit var autoEmptyCoordinator: AutoEmptyCoordinator

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /** WorkManager is initialized on demand with Hilt's factory (the default initializer is removed in the manifest). */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        ProcessLifecycleOwner.get().lifecycle.run {
            addObserver(mediaSyncObserver)
            addObserver(autoEmptyCoordinator)
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(MediaThumbnailKeyer())
                add(MediaThumbnailFetcher.Factory())
            }
            // Private photos must never be copied into the app's cache dir (spec 3.4);
            // thumbnails come from MediaStore and the memory cache.
            .diskCache(null)
            .crossfade(true)
            .build()
}
```

- [ ] **Step 8: Replace `app/src/main/AndroidManifest.xml`** — removes the duplicated permission block and WorkManager's default initializer (`ProcessLifecycleInitializer` in the same provider stays):

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:tools="http://schemas.android.com/tools">

    <uses-permission android:name="android.permission.READ_MEDIA_IMAGES" />
    <!-- Android 14+ partial access ("Select photos"). -->
    <uses-permission android:name="android.permission.READ_MEDIA_VISUAL_USER_SELECTED" />
    <!-- GPS in the Details sheet (EXIF of the original file). -->
    <uses-permission android:name="android.permission.ACCESS_MEDIA_LOCATION" />
    <!-- Trash / delete without a dialog per batch (granted by the user in Settings). -->
    <uses-permission
        android:name="android.permission.MANAGE_MEDIA"
        tools:ignore="ProtectedPermissions" />

    <application
        android:name=".VeilApp"
        android:allowBackup="true"
        android:dataExtractionRules="@xml/data_extraction_rules"
        android:fullBackupContent="@xml/backup_rules"
        android:icon="@mipmap/ic_launcher"
        android:label="@string/app_name"
        android:roundIcon="@mipmap/ic_launcher_round"
        android:supportsRtl="true"
        android:theme="@style/Theme.Veil">

        <!-- Veil: the gallery. -->
        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:theme="@style/Theme.Veil.Starting"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <!-- Veil Keys: second launcher entry with its own icon, label and task (separate Recents card). -->
        <activity
            android:name=".keys.KeysActivity"
            android:exported="true"
            android:icon="@mipmap/ic_keys_launcher"
            android:label="@string/keys_app_name"
            android:roundIcon="@mipmap/ic_keys_launcher_round"
            android:taskAffinity="com.syes.mgalery.keys"
            android:theme="@style/Theme.VeilKeys.Starting">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <!-- WorkManager starts on demand with Hilt's worker factory (VeilApp.workManagerConfiguration). -->
        <provider
            android:name="androidx.startup.InitializationProvider"
            android:authorities="${applicationId}.androidx-startup"
            android:exported="false"
            tools:node="merge">
            <meta-data
                android:name="androidx.work.WorkManagerInitializer"
                android:value="androidx.startup"
                tools:node="remove" />
        </provider>
    </application>

</manifest>
```

- [ ] **Step 9: Run the tests** — same command as Step 3. Expected: PASS (7 tests).

- [ ] **Step 10: Build** — `./gradlew :app:assembleDebug` — BUILD SUCCESSFUL. Check the merged manifest has no `WorkManagerInitializer`: `grep -c WorkManagerInitializer app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml` → `0` (if the path differs under AGP 9, search `app/build/intermediates` for the merged `AndroidManifest.xml`).

- [ ] **Step 11: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; `git add app/src/main/java/com/syes/mgalery/di/ApplicationScope.kt app/src/main/java/com/syes/mgalery/core/trash/AutoEmptyCoordinator.kt app/src/test/java/com/syes/mgalery/core/sync/MediaSyncObserverTest.kt app/src/test/java/com/syes/mgalery/core/trash/AutoEmptyCoordinatorTest.kt`.

### Task 9: Consent launcher, Sharesheet, trash messages, `TrashActions`, on-open auto-empty, strings

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/core/consent/ConsentLauncher.kt`, `app/.../core/share/ShareImages.kt`, `app/.../core/trash/{TrashMessage,TrashActions,AutoEmptyEffect}.kt`
- Modify: `app/.../AppShellViewModel.kt`, `app/.../core/ui/VeilActivityContent.kt`, `app/src/main/res/values/strings.xml`
- Test: `app/src/test/java/com/syes/mgalery/testing/TrashTesting.kt`, `app/src/test/java/com/syes/mgalery/core/trash/TrashActionsTest.kt`, `app/src/test/java/com/syes/mgalery/core/share/ShareImagesTest.kt`

- [ ] **Step 1: Write the failing tests**

`app/src/test/java/com/syes/mgalery/testing/TrashTesting.kt`
```kotlin
package com.syes.mgalery.testing

import com.syes.mgalery.core.trash.TrashActions
import com.syes.mgalery.domain.repository.TrashRepository
import com.syes.mgalery.domain.usecase.trash.CompleteConsent
import com.syes.mgalery.domain.usecase.trash.RequestDeleteForever
import com.syes.mgalery.domain.usecase.trash.RequestEmptyTrash
import com.syes.mgalery.domain.usecase.trash.RequestMoveToTrash
import com.syes.mgalery.domain.usecase.trash.RequestRestore
import com.syes.mgalery.domain.usecase.trash.RequestRestoreAll

fun trashActions(trash: TrashRepository) = TrashActions(
    RequestMoveToTrash(trash),
    RequestRestore(trash),
    RequestRestoreAll(trash),
    RequestDeleteForever(trash),
    RequestEmptyTrash(trash),
    CompleteConsent(trash),
)
```

`app/src/test/java/com/syes/mgalery/core/trash/TrashActionsTest.kt`
```kotlin
package com.syes.mgalery.core.trash

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.testing.trashActions
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrashActionsTest {

    private val trash = FakeTrashRepository()
    private val actions = trashActions(trash)

    @Test
    fun `an approved trash reports what moved, for undo`() = runTest {
        assertEquals(
            FakeConsentRequest(ConsentKind.TRASH, listOf(1L, 2L)),
            actions.moveToTrash(listOf(1L, 2L)),
        )

        assertEquals(TrashMessage.MovedToBin(listOf(1L, 2L)), actions.onResult(granted = true))
        assertEquals(true, trash.completed.single().second)
    }

    @Test
    fun `a declined request reports Cancelled`() = runTest {
        actions.deleteForever(listOf(3L))

        assertEquals(TrashMessage.Cancelled, actions.onResult(granted = false))
        assertEquals(false, trash.completed.single().second)
    }

    @Test
    fun `a second request waits for the first result`() = runTest {
        actions.moveToTrash(listOf(1L))

        assertNull(actions.moveToTrash(listOf(2L)))
        actions.onResult(granted = true)
        assertNotNull(actions.moveToTrash(listOf(2L)))
    }

    @Test
    fun `a result with nothing in flight is ignored`() = runTest {
        assertNull(actions.onResult(granted = true))
    }
}
```

`app/src/test/java/com/syes/mgalery/core/share/ShareImagesTest.kt` (Robolectric: `Intent`, `Uri` and `ClipData` are framework classes; the plain `Application` avoids starting Hilt):
```kotlin
package com.syes.mgalery.core.share

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ShareImagesTest {

    private val first = "content://media/external_primary/images/media/1".toUri()
    private val second = "content://media/external_primary/images/media/2".toUri()

    @Test
    fun `one picture uses ACTION_SEND with a read grant`() {
        val send = shareImagesIntent(listOf(first)).target()

        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("image/*", send.type)
        assertEquals(first, send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun `several pictures use ACTION_SEND_MULTIPLE with every uri in the clip`() {
        val send = shareImagesIntent(listOf(first, second)).target()

        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertEquals(
            listOf(first, second),
            send.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java),
        )
        assertEquals(2, send.clipData?.itemCount)
    }

    /** The Sharesheet wraps the real intent. */
    private fun Intent.target(): Intent {
        assertEquals(Intent.ACTION_CHOOSER, action)
        return checkNotNull(getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.core.trash.TrashActionsTest" --tests "com.syes.mgalery.core.share.ShareImagesTest"`
Expected: FAIL — `TrashActions`, `TrashMessage`, `shareImagesIntent` unresolved.

- [ ] **Step 3: Strings** — add to `app/src/main/res/values/strings.xml`: under `<!-- Common -->`

```xml
    <string name="action_share">Share</string>
    <string name="action_favorite">Favorite</string>
    <string name="action_delete">Delete</string>
    <string name="action_undo">Undo</string>
    <string name="action_cancel">Cancel</string>
    <string name="action_select">Select</string>
    <string name="action_deselect">Deselect</string>
    <string name="action_clear_selection">Clear selection</string>
    <plurals name="selection_count">
        <item quantity="one">%d selected</item>
        <item quantity="other">%d selected</item>
    </plurals>
    <string name="share_no_app">No app can share these photos.</string>
```

under `<!-- Viewer -->`

```xml
    <string name="viewer_delete">Move to the Recycle bin</string>
```

and a new block before `<!-- Settings -->`

```xml
    <!-- Trash -->
    <plurals name="trash_moved">
        <item quantity="one">%d photo moved to the Recycle bin</item>
        <item quantity="other">%d photos moved to the Recycle bin</item>
    </plurals>
    <plurals name="trash_restored">
        <item quantity="one">%d photo restored</item>
        <item quantity="other">%d photos restored</item>
    </plurals>
    <plurals name="trash_deleted">
        <item quantity="one">%d photo deleted forever</item>
        <item quantity="other">%d photos deleted forever</item>
    </plurals>
    <string name="trash_cancelled">Cancelled</string>

    <!-- Recycle bin -->
    <string name="bin_title">Recycle bin</string>
    <string name="bin_hint">Emptied when you leave Veil</string>
    <string name="bin_empty">The Recycle bin is empty</string>
    <string name="bin_restore">Restore</string>
    <string name="bin_restore_all">Restore all</string>
    <string name="bin_delete_forever">Delete forever</string>
    <string name="bin_empty_bin">Empty bin</string>
    <plurals name="bin_confirm_delete_title">
        <item quantity="one">Delete %d photo forever?</item>
        <item quantity="other">Delete %d photos forever?</item>
    </plurals>
    <string name="bin_confirm_empty_title">Empty the Recycle bin?</string>
    <string name="bin_confirm_body">This can\'t be undone.</string>
    <string name="bin_confirm_empty">Empty</string>
```

- [ ] **Step 4: `app/src/main/java/com/syes/mgalery/core/consent/ConsentLauncher.kt`**

```kotlin
package com.syes.mgalery.core.consent

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.syes.mgalery.data.trash.PendingIntentConsentRequest
import com.syes.mgalery.domain.model.ConsentRequest

/**
 * Launches MediaStore consent requests (trash / restore / delete) and reports whether they were
 * approved. With MANAGE_MEDIA the system approves without showing anything. The result reaches the
 * new callback after a rotation, so keep the in-flight request in the ViewModel.
 */
@Composable
fun rememberConsentLauncher(onResult: (granted: Boolean) -> Unit): (ConsentRequest) -> Unit {
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result -> currentOnResult(result.resultCode == Activity.RESULT_OK) }
    return remember(launcher) {
        { request ->
            // Every ConsentRequest in the app comes from :data's MediaStore factory.
            val sender = (request as PendingIntentConsentRequest).pendingIntent.intentSender
            launcher.launch(IntentSenderRequest.Builder(sender).build())
        }
    }
}
```

- [ ] **Step 5: `app/src/main/java/com/syes/mgalery/core/share/ShareImages.kt`**

```kotlin
package com.syes.mgalery.core.share

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.net.toUri
import com.syes.mgalery.R
import kotlinx.coroutines.launch

/** The system Sharesheet for one or many pictures (spec §6.6). */
fun shareImagesIntent(uris: List<Uri>): Intent {
    require(uris.isNotEmpty()) { "Nothing to share" }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.type = "image/*"
    // ClipData carries the read grant to whichever app the user picks.
    send.clipData = ClipData.newRawUri(null, uris.first()).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return Intent.createChooser(send, null)
}

/** Returns false when there was nothing to share or no app can receive it. */
fun Context.shareImages(uris: List<String>): Boolean {
    if (uris.isEmpty()) return false
    return try {
        startActivity(shareImagesIntent(uris.map { it.toUri() }))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** Opens the Sharesheet for content URIs; says so in [snackbarHostState] when no app can take them. */
@Composable
fun rememberImageSharer(snackbarHostState: SnackbarHostState): (List<String>) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    return remember(context, resources, snackbarHostState, scope) {
        { uris ->
            if (!context.shareImages(uris)) {
                scope.launch {
                    snackbarHostState.showSnackbar(resources.getString(R.string.share_no_app))
                }
            }
        }
    }
}
```

- [ ] **Step 6: `app/src/main/java/com/syes/mgalery/core/trash/TrashMessage.kt`**

```kotlin
package com.syes.mgalery.core.trash

import android.content.res.Resources
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalResources
import com.syes.mgalery.R
import kotlinx.coroutines.launch

/** What to tell the user after a consent round trip (spec §7: "Cancelled" when declined). */
sealed interface TrashMessage {
    /** Carries the IDs so the snackbar's Undo can restore them. */
    data class MovedToBin(val mediaIds: List<Long>) : TrashMessage

    data class Restored(val count: Int) : TrashMessage

    data class Deleted(val count: Int) : TrashMessage

    data object Cancelled : TrashMessage
}

/** Shows [message] in place of the current one; returns true when the user tapped Undo. */
suspend fun SnackbarHostState.showTrashMessage(
    resources: Resources,
    message: TrashMessage,
): Boolean {
    val text = when (message) {
        is TrashMessage.MovedToBin -> resources.getQuantityString(
            R.plurals.trash_moved,
            message.mediaIds.size,
            message.mediaIds.size,
        )

        is TrashMessage.Restored ->
            resources.getQuantityString(R.plurals.trash_restored, message.count, message.count)

        is TrashMessage.Deleted ->
            resources.getQuantityString(R.plurals.trash_deleted, message.count, message.count)

        TrashMessage.Cancelled -> resources.getString(R.string.trash_cancelled)
    }
    val undo = if (message is TrashMessage.MovedToBin) resources.getString(R.string.action_undo) else null
    currentSnackbarData?.dismiss()
    val result = showSnackbar(
        message = text,
        actionLabel = undo,
        duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
    )
    return result == SnackbarResult.ActionPerformed
}

/**
 * Shows trash feedback in [snackbarHostState] without blocking the caller (an effect collector must
 * not wait for a snackbar); [onUndo] gets the moved IDs when the user taps Undo.
 */
@Composable
fun rememberTrashMessages(
    snackbarHostState: SnackbarHostState,
    onUndo: (mediaIds: List<Long>) -> Unit = {},
): (TrashMessage) -> Unit {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val currentOnUndo by rememberUpdatedState(onUndo)
    return remember(resources, snackbarHostState, scope) {
        { message ->
            scope.launch {
                val undo = snackbarHostState.showTrashMessage(resources, message)
                if (undo && message is TrashMessage.MovedToBin) currentOnUndo(message.mediaIds)
            }
        }
    }
}
```

- [ ] **Step 7: `app/src/main/java/com/syes/mgalery/core/trash/TrashActions.kt`**

```kotlin
package com.syes.mgalery.core.trash

import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.usecase.trash.CompleteConsent
import com.syes.mgalery.domain.usecase.trash.RequestDeleteForever
import com.syes.mgalery.domain.usecase.trash.RequestEmptyTrash
import com.syes.mgalery.domain.usecase.trash.RequestMoveToTrash
import com.syes.mgalery.domain.usecase.trash.RequestRestore
import com.syes.mgalery.domain.usecase.trash.RequestRestoreAll
import javax.inject.Inject

/**
 * The consent round trip shared by the grid, the viewer and the bin: builds a MediaStore request
 * for the Route to launch, then finishes it with the result and says what to tell the user.
 * One instance per ViewModel (unscoped), so a rotation while the system dialog is up keeps the
 * in-flight request. A second request is refused until the first one has its result.
 * Main thread only.
 */
class TrashActions @Inject constructor(
    private val requestMoveToTrash: RequestMoveToTrash,
    private val requestRestore: RequestRestore,
    private val requestRestoreAll: RequestRestoreAll,
    private val requestDeleteForever: RequestDeleteForever,
    private val requestEmptyTrash: RequestEmptyTrash,
    private val completeConsent: CompleteConsent,
) {
    private var busy = false
    private var inFlight: ConsentRequest? = null

    suspend fun moveToTrash(mediaIds: Collection<Long>): ConsentRequest? =
        start { requestMoveToTrash(mediaIds) }

    suspend fun restore(mediaIds: Collection<Long>): ConsentRequest? =
        start { requestRestore(mediaIds) }

    suspend fun restoreAll(): ConsentRequest? = start { requestRestoreAll() }

    suspend fun deleteForever(mediaIds: Collection<Long>): ConsentRequest? =
        start { requestDeleteForever(mediaIds) }

    suspend fun emptyTrash(): ConsentRequest? = start { requestEmptyTrash() }

    /** Finishes the in-flight request; null when nothing was in flight. */
    suspend fun onResult(granted: Boolean): TrashMessage? {
        val request = inFlight ?: return null
        inFlight = null
        busy = false
        completeConsent(request, granted)
        if (!granted) return TrashMessage.Cancelled
        return when (request.kind) {
            ConsentKind.TRASH -> TrashMessage.MovedToBin(request.mediaIds)
            ConsentKind.RESTORE -> TrashMessage.Restored(request.mediaIds.size)
            ConsentKind.DELETE -> TrashMessage.Deleted(request.mediaIds.size)
        }
    }

    private suspend fun start(build: suspend () -> ConsentRequest?): ConsentRequest? {
        if (busy) return null
        busy = true
        var request: ConsentRequest? = null
        try {
            request = build()
            inFlight = request
            return request
        } finally {
            if (request == null) busy = false
        }
    }
}
```

- [ ] **Step 8: On-open auto-empty** — replace `app/src/main/java/com/syes/mgalery/AppShellViewModel.kt`:

```kotlin
package com.syes.mgalery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.trash.AutoEmptyCoordinator
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * App-wide state for an activity shell: settings (`null` until loaded, keeps the splash up) and
 * the on-open auto-empty request.
 */
@HiltViewModel
class AppShellViewModel @Inject constructor(
    observeAppSettings: ObserveAppSettings,
    private val autoEmptyCoordinator: AutoEmptyCoordinator,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = observeAppSettings()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Set when Veil came back after the grace period and something Veil trashed is still in the bin. */
    val autoEmptyRequest: StateFlow<ConsentRequest?> = autoEmptyCoordinator.pending

    fun takeAutoEmptyRequest(): ConsentRequest? = autoEmptyCoordinator.take()

    fun onAutoEmptyResult(granted: Boolean) = autoEmptyCoordinator.onResult(granted)
}
```

`app/src/main/java/com/syes/mgalery/core/trash/AutoEmptyEffect.kt`
```kotlin
package com.syes.mgalery.core.trash

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.AppShellViewModel
import com.syes.mgalery.core.consent.rememberConsentLauncher

/**
 * Launches the on-open auto-empty request (spec §5.4 step 2) from whichever activity is started:
 * silent with MANAGE_MEDIA, one system dialog otherwise (declining keeps the bin).
 */
@Composable
fun AutoEmptyEffect(shellViewModel: AppShellViewModel) {
    val pending by shellViewModel.autoEmptyRequest.collectAsStateWithLifecycle()
    val launch = rememberConsentLauncher { granted -> shellViewModel.onAutoEmptyResult(granted) }
    LaunchedEffect(pending) {
        if (pending != null) shellViewModel.takeAutoEmptyRequest()?.let(launch)
    }
}
```

In `app/src/main/java/com/syes/mgalery/core/ui/VeilActivityContent.kt`: import `com.syes.mgalery.core.trash.AutoEmptyEffect`, remove the duplicated KDoc line ("Content is composed only once settings are loaded…" appears twice), add the line "Also launches the on-open auto-empty request." to the KDoc, and replace

```kotlin
            VeilTheme(darkTheme = dark, dynamicColor = loaded.dynamicColor) { content(loaded) }
```

with

```kotlin
            VeilTheme(darkTheme = dark, dynamicColor = loaded.dynamicColor) {
                AutoEmptyEffect(shellViewModel)
                content(loaded)
            }
```

- [ ] **Step 9: Run the tests** — same command as Step 2. Expected: PASS (6 tests). Then `./gradlew :app:testDebugUnitTest` — all PASS.

- [ ] **Step 10: Build** — `./gradlew :app:assembleDebug` — BUILD SUCCESSFUL.

- [ ] **Step 11: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; `git add` the 5 new main files and 3 new test files of this task.

- [ ] **Checkpoint B (user commits)** — suggested message: `feat(m2): app infrastructure — app-scoped sync, auto-empty coordinator, consent launcher, share, trash actions`.

---

## Phase C — Screens and navigation

### Task 10: Drag-to-select, selectable cells and the selection top bar

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/feature/grid/DragToSelect.kt`, `app/src/main/java/com/syes/mgalery/designsystem/component/SelectionTopBar.kt`
- Modify: `app/src/main/java/com/syes/mgalery/feature/grid/PhotoGrid.kt` (replace)
- Test: `app/src/test/java/com/syes/mgalery/feature/grid/DragToSelectTest.kt`

- [ ] **Step 1: Write the failing test** (the gesture's maths; the gesture itself is checked on device in Task 15)

`app/src/test/java/com/syes/mgalery/feature/grid/DragToSelectTest.kt`
```kotlin
package com.syes.mgalery.feature.grid

import org.junit.Assert.assertEquals
import org.junit.Test

class DragToSelectTest {

    // Index 0 is a header; photos 10, 11, 12 sit at indices 1..3; index 4 is a placeholder.
    private val ids = mapOf(1 to 10L, 2 to 11L, 3 to 12L)
    private val photoIdAt: (Int) -> Long? = { ids[it] }

    @Test
    fun `dragging down selects the range and keeps the earlier selection`() {
        assertEquals(
            setOf(99L, 10L, 11L, 12L),
            dragSelection(setOf(99L), anchor = 1, current = 4, photoIdAt = photoIdAt),
        )
    }

    @Test
    fun `dragging back up shrinks the range to the anchor`() {
        assertEquals(setOf(11L, 12L), dragSelection(emptySet(), anchor = 3, current = 2, photoIdAt))
        assertEquals(setOf(12L), dragSelection(emptySet(), anchor = 3, current = 3, photoIdAt))
    }

    @Test
    fun `headers and placeholders are skipped`() {
        assertEquals(setOf(10L), dragSelection(emptySet(), anchor = 1, current = 0, photoIdAt))
    }

    @Test
    fun `auto-scroll speeds up towards the edges and stops in the middle`() {
        val step = { y: Float -> autoScrollStep(y, viewportHeight = 1_000f, edge = 100f, maxStep = 20f) }

        assertEquals(0f, step(500f), 0f)
        assertEquals(-20f, step(0f), 0f)
        assertEquals(-20f, step(-50f), 0f) // above the grid: capped
        assertEquals(10f, step(950f), 0f)
        assertEquals(20f, step(1_200f), 0f) // below the grid: capped
    }

    @Test
    fun `toggling adds and removes one id`() {
        assertEquals(setOf(1L, 2L), setOf(1L).toggled(2L))
        assertEquals(setOf(1L), setOf(1L, 2L).toggled(2L))
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.grid.DragToSelectTest"`
Expected: FAIL — `dragSelection`, `autoScrollStep`, `toggled` unresolved.

- [ ] **Step 3: `app/src/main/java/com/syes/mgalery/feature/grid/DragToSelect.kt`**

```kotlin
package com.syes.mgalery.feature.grid

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.paging.compose.LazyPagingItems
import com.syes.mgalery.core.paging.peekOrNull
import kotlinx.coroutines.flow.collectLatest

private val AUTO_SCROLL_EDGE = 64.dp
private val AUTO_SCROLL_MAX_STEP = 16.dp

/** The selection while dragging from grid index [anchor] to [current]: what was selected before plus every photo in between. */
internal fun dragSelection(
    base: Set<Long>,
    anchor: Int,
    current: Int,
    photoIdAt: (Int) -> Long?,
): Set<Long> {
    val range = if (anchor <= current) anchor..current else current..anchor
    return base + range.mapNotNull(photoIdAt)
}

/** Auto-scroll step in px per frame: negative in the top [edge] band, positive in the bottom one, faster closer to the edge. */
internal fun autoScrollStep(y: Float, viewportHeight: Float, edge: Float, maxStep: Float): Float =
    when {
        y < edge -> -maxStep * ((edge - y) / edge).coerceAtMost(1f)
        y > viewportHeight - edge -> maxStep * ((y - (viewportHeight - edge)) / edge).coerceAtMost(1f)
        else -> 0f
    }

internal fun Set<Long>.toggled(id: Long): Set<Long> = if (id in this) this - id else this + id

/** One drag-to-select session, shared by the gesture and the auto-scroll loop. */
@Stable
internal class DragSelectState(private val gridState: LazyGridState) {
    /** Px per frame; 0 when the finger is away from the edges or nothing is being dragged. */
    var autoScrollStep by mutableFloatStateOf(0f)
        private set

    var photoIdAt: (Int) -> Long? = { null }
    var onSelectionChange: (Set<Long>) -> Unit = {}
    var onStep: () -> Unit = {}

    private var anchor = NONE
    private var current = NONE
    private var base: Set<Long> = emptySet()
    private var pointer: Offset? = null

    /** Starts on the photo under [position]; false when there is none (header, placeholder, gutter). */
    fun start(position: Offset, selection: Set<Long>): Boolean {
        val index = gridState.indexAt(position) ?: return false
        val id = photoIdAt(index) ?: return false
        anchor = index
        current = index
        base = selection
        pointer = position
        onSelectionChange(base + id)
        return true
    }

    fun drag(position: Offset, step: Float) {
        pointer = position
        autoScrollStep = step
        refresh()
    }

    /** Re-reads the item under the finger; also called after each auto-scroll step (items move, the finger doesn't). */
    fun refresh() {
        val position = pointer ?: return
        val index = gridState.indexAt(position) ?: return
        if (index == current) return
        current = index
        onStep()
        onSelectionChange(dragSelection(base, anchor, index, photoIdAt))
    }

    fun end() {
        anchor = NONE
        current = NONE
        pointer = null
        autoScrollStep = 0f
    }

    private companion object {
        const val NONE = -1
    }
}

private fun LazyGridState.indexAt(position: Offset): Int? {
    val point = position.round()
    return layoutInfo.visibleItemsInfo
        .firstOrNull { item -> IntRect(item.offset, item.size).contains(point) }
        ?.index
}

/**
 * Long press + drag selection for [PhotoGrid] (spec §6.3): a long press selects the photo under
 * the finger, dragging selects the range from it, and holding near the top or bottom edge
 * auto-scrolls. While the finger is down, its events are consumed in the Initial pass, before the
 * grid and the cells see them: the grid doesn't scroll and lifting the finger doesn't click.
 */
@Composable
internal fun rememberDragToSelect(
    gridState: LazyGridState,
    items: LazyPagingItems<TimelineItem>,
    selection: Set<Long>,
    onSelectionChange: (Set<Long>) -> Unit,
): Modifier {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val edgePx = with(density) { AUTO_SCROLL_EDGE.toPx() }
    val maxStepPx = with(density) { AUTO_SCROLL_MAX_STEP.toPx() }
    val dragState = remember(gridState) { DragSelectState(gridState) }
    val currentSelection by rememberUpdatedState(selection)
    SideEffect {
        dragState.photoIdAt = { index ->
            (items.peekOrNull(index) as? TimelineItem.Photo)?.media?.id
        }
        dragState.onSelectionChange = onSelectionChange
        dragState.onStep = { haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
    }
    LaunchedEffect(dragState) {
        snapshotFlow { dragState.autoScrollStep != 0f }.collectLatest { scrolling ->
            if (!scrolling) return@collectLatest
            while (true) {
                withFrameNanos { }
                gridState.scrollBy(dragState.autoScrollStep)
                dragState.refresh()
            }
        }
    }
    return Modifier.pointerInput(dragState, edgePx, maxStepPx) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            if (!dragState.start(longPress.position, currentSelection)) return@awaitEachGesture
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == longPress.id } ?: break
                    change.consume()
                    if (!change.pressed) break
                    val step = autoScrollStep(change.position.y, size.height.toFloat(), edgePx, maxStepPx)
                    dragState.drag(change.position, step)
                }
            } finally {
                dragState.end()
            }
        }
    }
}
```

- [ ] **Step 4: `app/src/main/java/com/syes/mgalery/designsystem/component/SelectionTopBar.kt`**

```kotlin
package com.syes.mgalery.designsystem.component

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme

/** Contextual top bar while photos are selected: close, "N selected" and the batch [actions]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionTopBar(
    count: Int,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit,
) {
    TopAppBar(
        title = { Text(pluralStringResource(R.plurals.selection_count, count, count)) },
        modifier = modifier,
        navigationIcon = {
            IconButton(onClick = onClear) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.action_clear_selection),
                )
            }
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    )
}

@PreviewLightDark
@Composable
private fun SelectionTopBarPreview() {
    VeilTheme { SelectionTopBar(count = 3, onClear = {}) {} }
}
```

- [ ] **Step 5: Replace `app/src/main/java/com/syes/mgalery/feature/grid/PhotoGrid.kt`** (`DateHeader` and `pinchToChangeColumns` are unchanged)

```kotlin
package com.syes.mgalery.feature.grid

import android.text.format.DateFormat
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import com.syes.mgalery.R
import com.syes.mgalery.core.image.thumbnailCacheKey
import com.syes.mgalery.core.paging.peekOrNull
import com.syes.mgalery.core.ui.sharedMediaElement
import com.syes.mgalery.designsystem.component.MediaThumbnailImage
import com.syes.mgalery.designsystem.component.ShimmerBox
import com.syes.mgalery.designsystem.component.rememberShimmerAlpha
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.policy.GridColumns
import com.syes.mgalery.domain.policy.TimelineGroup
import java.time.format.DateTimeFormatter

private val GUTTER = 2.dp
private const val PINCH_STEP = 1.3f
private const val SELECTED_SCALE = 0.85f
private val IdleShimmerAlpha: State<Float> = mutableFloatStateOf(0.45f)

/**
 * Timeline grid: square crops, 2 dp gutters, sticky date headers, shimmer cells for unloaded pages.
 * A two-finger pinch changes the column count one step per gesture; one-finger drags still scroll.
 * With [onSelectionChange], a long press starts selecting and a drag extends it (spec §6.3); taps
 * always go to [onPhotoClick] (the caller decides between opening and toggling).
 */
@Composable
fun PhotoGrid(
    items: LazyPagingItems<TimelineItem>,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    onPhotoClick: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    selection: Set<Long> = emptySet(),
    onSelectionChange: ((Set<Long>) -> Unit)? = null,
    state: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(),
) {
    val currentOnColumnsChange = rememberUpdatedState(onColumnsChange)
    // One shimmer animation for the whole grid, running only while a placeholder is on screen
    // (an infinite transition otherwise keeps waking the main thread on every frame).
    val placeholderVisible by remember(state, items) {
        derivedStateOf {
            state.layoutInfo.visibleItemsInfo.any { items.peekOrNull(it.index) == null }
        }
    }
    val shimmerAlpha = if (placeholderVisible) rememberShimmerAlpha() else IdleShimmerAlpha
    val openLabel = stringResource(R.string.action_open)
    val selectLabel = stringResource(R.string.action_select)
    val deselectLabel = stringResource(R.string.action_deselect)
    val selecting = selection.isNotEmpty()
    val selectModifier = if (onSelectionChange != null) {
        rememberDragToSelect(state, items, selection, onSelectionChange)
    } else {
        Modifier
    }
    val keyOf = items.itemKey { item ->
        when (item) {
            is TimelineItem.Header -> "header-${item.firstMediaId}"
            is TimelineItem.Photo -> item.media.id
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = modifier
            .pinchToChangeColumns(columns, currentOnColumnsChange)
            .then(selectModifier),
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(GUTTER),
        verticalArrangement = Arrangement.spacedBy(GUTTER),
    ) {
        // One interval per header and per run of photos (not one per item): this builder re-runs
        // on every page load, and with placeholders itemCount is the whole library.
        val count = items.itemCount
        var start = 0
        while (start < count) {
            val first = items.peek(start)
            if (first is TimelineItem.Header) {
                val group = first.group
                stickyHeader(key = keyOf(start), contentType = "header") { DateHeader(group) }
                start++
                continue
            }
            var end = start + 1
            while (end < count && items.peek(end) !is TimelineItem.Header) end++
            val offset = start
            items(count = end - offset, key = {
                keyOf(offset + it)
            }, contentType = { "photo" }) { i ->
                // items[index] (not peek) tells Paging this position is visible.
                when (val item = items[offset + i]) {
                    is TimelineItem.Photo -> {
                        val photo = item.media
                        val selected = photo.id in selection
                        PhotoCell(
                            photo = photo,
                            selecting = selecting,
                            selected = selected,
                            clickLabel = when {
                                !selecting -> openLabel
                                selected -> deselectLabel
                                else -> selectLabel
                            },
                            selectLabel = selectLabel,
                            onClick = { onPhotoClick(photo) },
                            // TalkBack's long-press action; a touch long press is handled by the grid.
                            onSelect = if (onSelectionChange != null && !selecting) {
                                { onSelectionChange(selection + photo.id) }
                            } else {
                                null
                            },
                        )
                    }

                    else -> ShimmerBox(alpha = shimmerAlpha, modifier = Modifier.aspectRatio(1f))
                }
            }
            start = end
        }
    }
}

/** A square photo; while selecting it shows a check mark and shrinks to 0.85 when selected (spec §6.4). */
@Composable
private fun PhotoCell(
    photo: MediaItem,
    selecting: Boolean,
    selected: Boolean,
    clickLabel: String,
    selectLabel: String,
    onClick: () -> Unit,
    onSelect: (() -> Unit)?,
) {
    val scale by animateFloatAsState(
        targetValue = if (selected) SELECTED_SCALE else 1f,
        label = "selectedScale",
    )
    Box(
        Modifier
            .aspectRatio(1f)
            .semantics {
                if (selecting) this.selected = selected
                if (onSelect != null) {
                    onLongClick(label = selectLabel) {
                        onSelect()
                        true
                    }
                }
            }
            .clickable(onClickLabel = clickLabel, onClick = onClick),
    ) {
        MediaThumbnailImage(
            uri = photo.uri,
            contentDescription = photo.name,
            memoryCacheKey = thumbnailCacheKey(photo.id),
            modifier = Modifier
                .fillMaxSize()
                .sharedMediaElement(photo.id)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
        )
        if (selecting) {
            SelectionMark(selected, Modifier.align(Alignment.TopStart).padding(6.dp))
        }
    }
}

@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Crossfade(targetState = selected, modifier = modifier, label = "selectionMark") { isSelected ->
        if (isSelected) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(24.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape),
            )
        } else {
            Icon(
                Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun DateHeader(group: TimelineGroup) {
    val locale = LocalConfiguration.current.locales[0]
    val label = when (group) {
        TimelineGroup.Today -> stringResource(R.string.timeline_today)

        TimelineGroup.Yesterday -> stringResource(R.string.timeline_yesterday)

        is TimelineGroup.Month -> remember(group, locale) {
            val pattern = DateFormat.getBestDateTimePattern(locale, "MMMMyyyy")
            group.month
                .format(DateTimeFormatter.ofPattern(pattern, locale))
                .replaceFirstChar { it.titlecase(locale) }
        }
    }
    Text(
        text = label,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

private fun Modifier.pinchToChangeColumns(columns: Int, onChange: State<(Int) -> Unit>): Modifier =
    pointerInput(columns) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var zoom = 1f
            do {
                // Initial pass: see two-finger moves before the grid turns them into a scroll.
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } < 2) continue
                zoom *= event.calculateZoom()
                event.changes.forEach { it.consume() }
                val target = GridColumns.clamp(
                    when {
                        // fingers apart: bigger cells
                        zoom > PINCH_STEP -> columns - 1

                        // fingers together: denser grid
                        zoom < 1f / PINCH_STEP -> columns + 1

                        else -> columns
                    },
                )
                if (target != columns) {
                    onChange.value(target)
                    break
                }
            } while (event.changes.any { it.pressed })
        }
    }
```

- [ ] **Step 6: Run the test** — same command as Step 2. Expected: PASS (5 tests). Then `./gradlew :app:assembleDebug` — BUILD SUCCESSFUL (`GridScreen` still compiles: the new parameters have defaults). If `HapticFeedbackType.SegmentFrequentTick` doesn't resolve, use `HapticFeedbackType.TextHandleMove`.

- [ ] **Step 7: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; `git add app/src/main/java/com/syes/mgalery/feature/grid/DragToSelect.kt app/src/main/java/com/syes/mgalery/designsystem/component/SelectionTopBar.kt app/src/test/java/com/syes/mgalery/feature/grid/DragToSelectTest.kt`.

### Task 11: Grid — selection mode with Share · Favorite · Delete and Undo

**Files:**
- Modify (replace): `app/src/main/java/com/syes/mgalery/feature/grid/{GridContract,GridViewModel,GridScreen}.kt`
- Test (replace): `app/src/test/java/com/syes/mgalery/feature/grid/GridViewModelTest.kt`

- [ ] **Step 1: Write the failing tests** — replace `GridViewModelTest.kt` (the first five tests are the existing ones):

```kotlin
package com.syes.mgalery.feature.grid

import app.cash.turbine.test
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.media.GetMediaUris
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.media.ToggleFavorite
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import com.syes.mgalery.testing.trashActions
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GridViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 3))
    private val media = FakeMediaRepository()
    private val trash = FakeTrashRepository()
    private val clock = MutableClock(Instant.parse("2026-12-09T12:00:00Z"))

    private fun viewModel() = GridViewModel(
        MediaFilter.All,
        ObservePagedMedia(media),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
        ToggleFavorite(media),
        GetMediaUris(media),
        trashActions(trash),
        clock,
    )

    @Test
    fun `columns follow the saved setting`() = runTest {
        assertEquals(3, viewModel().state.value.columns)
    }

    @Test
    fun `pinch saves the clamped column count`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.ColumnsChanged(9))
        assertEquals(6, settings.state.value.gridColumns)
        assertEquals(6, viewModel.state.value.columns)
    }

    @Test
    fun `photo click opens the viewer`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotoClicked(42))
            assertEquals(Effect.OpenViewer(42), awaitItem())
        }
    }

    @Test
    fun `resuming on a new day refreshes the date headers`() = runTest {
        val viewModel = viewModel()
        clock.now = Instant.parse("2026-12-10T08:00:00Z")
        viewModel.effects.test {
            viewModel.onIntent(Intent.Resumed)
            assertEquals(Effect.RefreshPhotos, awaitItem())
        }
    }

    @Test
    fun `resuming on the same day keeps the headers`() = runTest {
        val viewModel = viewModel()
        clock.now = Instant.parse("2026-12-09T23:00:00Z")
        viewModel.effects.test {
            viewModel.onIntent(Intent.Resumed)
            expectNoEvents()
        }
    }

    @Test
    fun `while selecting, a tap toggles instead of opening`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotoClicked(2))
            assertEquals(setOf(1L, 2L), viewModel.state.value.selection)
            viewModel.onIntent(Intent.PhotoClicked(1))
            assertEquals(setOf(2L), viewModel.state.value.selection)
            expectNoEvents()
        }
    }

    @Test
    fun `back clears the selection`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        viewModel.onIntent(Intent.ClearSelection)

        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `share sends the selected pictures and ends the selection`() = runTest {
        media.items.value = listOf(mediaItem(1), mediaItem(2), mediaItem(3))
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 3L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareSelected)
            assertEquals(Effect.Share(listOf(mediaItem(1).uri, mediaItem(3).uri)), awaitItem())
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `favorite toggles the whole selection`() = runTest {
        media.items.value = listOf(mediaItem(1), mediaItem(2, isFavorite = true))
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        viewModel.onIntent(Intent.FavoriteSelected)

        assertEquals(listOf(true, true), media.items.value.map { it.isFavorite })
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `delete asks for consent, then offers undo`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 2L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(1L, 2L))),
                awaitItem(),
            )
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertEquals(Effect.ShowMessage(TrashMessage.MovedToBin(listOf(1L, 2L))), awaitItem())
            viewModel.onIntent(Intent.UndoTrash(listOf(1L, 2L)))
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.RESTORE, listOf(1L, 2L))),
                awaitItem(),
            )
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `a declined delete keeps the selection`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteSelected)
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = false))
            assertEquals(Effect.ShowMessage(TrashMessage.Cancelled), awaitItem())
        }
        assertEquals(setOf(1L), viewModel.state.value.selection)
    }

    private class MutableClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.grid.GridViewModelTest"`
Expected: FAIL — the new constructor parameters and intents don't exist.

- [ ] **Step 3: Replace `GridContract.kt`**

```kotlin
package com.syes.mgalery.feature.grid

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.policy.GridColumns

object GridContract {
    data class State(
        val columns: Int = GridColumns.DEFAULT,
        /** Selected media IDs; selection mode is on while it isn't empty. */
        val selection: Set<Long> = emptySet(),
    ) : UiState {
        val selecting: Boolean get() = selection.isNotEmpty()
    }

    sealed interface Intent : UiIntent {
        data class ColumnsChanged(val columns: Int) : Intent

        /** Opens the photo, or toggles it while selecting. */
        data class PhotoClicked(val mediaId: Long) : Intent

        /** A long press or a drag changed the selection. */
        data class SelectionChanged(val mediaIds: Set<Long>) : Intent

        data object ClearSelection : Intent
        data object ShareSelected : Intent
        data object FavoriteSelected : Intent
        data object DeleteSelected : Intent

        /** The system consent dialog (or MANAGE_MEDIA) answered. */
        data class ConsentResult(val granted: Boolean) : Intent

        data class UndoTrash(val mediaIds: List<Long>) : Intent
        data object Resumed : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenViewer(val mediaId: Long) : Effect

        /** The day changed since the date headers were built (Today / Yesterday are stale). */
        data object RefreshPhotos : Effect

        data class Share(val uris: List<String>) : Effect
        data class LaunchConsent(val request: ConsentRequest) : Effect
        data class ShowMessage(val message: TrashMessage) : Effect
    }
}
```

- [ ] **Step 4: Replace `GridViewModel.kt`**

```kotlin
package com.syes.mgalery.feature.grid

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.trash.TrashActions
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.usecase.media.GetMediaUris
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.media.ToggleFavorite
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.feature.grid.GridContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = GridViewModel.Factory::class)
class GridViewModel @AssistedInject constructor(
    @Assisted filter: MediaFilter,
    observePagedMedia: ObservePagedMedia,
    observeAppSettings: ObserveAppSettings,
    private val setGridColumns: SetGridColumns,
    private val toggleFavorite: ToggleFavorite,
    private val getMediaUris: GetMediaUris,
    private val trashActions: TrashActions,
    private val clock: Clock,
) : MviViewModel<State, Intent, Effect>(State()) {

    /** The day the current date headers were built for. */
    @Volatile
    private var headersDate: LocalDate = LocalDate.now(clock)

    val photos: Flow<PagingData<TimelineItem>> = observePagedMedia(filter)
        .map { page ->
            val today = LocalDate.now(clock)
            headersDate = today
            page.withDateHeaders(today, clock.zone)
        }
        .cachedIn(viewModelScope)

    init {
        observeAppSettings()
            .map { it.gridColumns }
            .distinctUntilChanged()
            .onEach { columns -> reduce { copy(columns = columns) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }

            is Intent.PhotoClicked ->
                if (currentState.selecting) {
                    reduce { copy(selection = selection.toggled(intent.mediaId)) }
                } else {
                    emit(Effect.OpenViewer(intent.mediaId))
                }

            is Intent.SelectionChanged -> reduce { copy(selection = intent.mediaIds) }

            Intent.ClearSelection -> clearSelection()

            Intent.ShareSelected -> viewModelScope.launch {
                val uris = getMediaUris(currentState.selection)
                clearSelection()
                if (uris.isNotEmpty()) emit(Effect.Share(uris))
            }

            Intent.FavoriteSelected -> viewModelScope.launch {
                toggleFavorite(currentState.selection)
                clearSelection()
            }

            Intent.DeleteSelected -> launchConsent { trashActions.moveToTrash(currentState.selection) }

            is Intent.ConsentResult -> viewModelScope.launch {
                val message = trashActions.onResult(intent.granted) ?: return@launch
                // A declined request keeps the selection, so the user can try again.
                if (message != TrashMessage.Cancelled) clearSelection()
                emit(Effect.ShowMessage(message))
            }

            is Intent.UndoTrash -> launchConsent { trashActions.restore(intent.mediaIds) }

            // The app may have sat in the background past midnight.
            Intent.Resumed -> if (LocalDate.now(clock) != headersDate) emit(Effect.RefreshPhotos)
        }
    }

    private fun clearSelection() = reduce { copy(selection = emptySet()) }

    private fun launchConsent(request: suspend () -> ConsentRequest?) {
        viewModelScope.launch { request()?.let { emit(Effect.LaunchConsent(it)) } }
    }

    @AssistedFactory
    interface Factory {
        fun create(filter: MediaFilter): GridViewModel
    }
}
```

- [ ] **Step 5: Replace `GridScreen.kt`**

```kotlin
package com.syes.mgalery.feature.grid

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.core.consent.rememberConsentLauncher
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.core.share.rememberImageSharer
import com.syes.mgalery.core.trash.rememberTrashMessages
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.designsystem.component.SelectionTopBar
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.policy.TimelineGroup
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.feature.grid.GridContract.State
import kotlinx.coroutines.flow.flowOf

@Composable
fun GridRoute(
    filter: MediaFilter,
    title: String,
    onOpenViewer: (Long) -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    viewModel: GridViewModel = hiltViewModel<GridViewModel, GridViewModel.Factory>(
        key = filter.toString(),
    ) {
        it.create(filter)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    val snackbarHostState = remember { SnackbarHostState() }
    val share = rememberImageSharer(snackbarHostState)
    val showMessage = rememberTrashMessages(snackbarHostState) { mediaIds ->
        viewModel.onIntent(Intent.UndoTrash(mediaIds))
    }
    val launchConsent = rememberConsentLauncher { granted ->
        viewModel.onIntent(Intent.ConsentResult(granted))
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.onIntent(Intent.Resumed)
        onPauseOrDispose { }
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenViewer -> onOpenViewer(effect.mediaId)
            Effect.RefreshPhotos -> photos.refresh()
            is Effect.Share -> share(effect.uris)
            is Effect.LaunchConsent -> launchConsent(effect.request)
            is Effect.ShowMessage -> showMessage(effect.message)
        }
    }
    GridScreen(
        title = title,
        state = state,
        photos = photos,
        onIntent = viewModel::onIntent,
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        banner = banner,
        contentWindowInsets = contentWindowInsets,
        snackbarHostState = snackbarHostState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GridScreen(
    title: String,
    state: State,
    photos: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    BackHandler(enabled = state.selecting) { onIntent(Intent.ClearSelection) }
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            if (state.selecting) {
                SelectionTopBar(
                    count = state.selection.size,
                    onClear = { onIntent(Intent.ClearSelection) },
                ) {
                    IconButton(onClick = { onIntent(Intent.ShareSelected) }) {
                        Icon(
                            Icons.Outlined.Share,
                            contentDescription = stringResource(R.string.action_share),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.FavoriteSelected) }) {
                        Icon(
                            Icons.Outlined.FavoriteBorder,
                            contentDescription = stringResource(R.string.action_favorite),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.DeleteSelected) }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.action_delete),
                        )
                    }
                }
            } else {
                LargeTopAppBar(
                    title = { Text(title) },
                    navigationIcon = navigationIcon,
                    actions = actions,
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        Column(Modifier.padding(padding)) {
            banner()
            if (photos.isLoadedEmpty) {
                EmptyState(
                    icon = Icons.Outlined.PhotoLibrary,
                    title = stringResource(R.string.grid_empty),
                )
            } else {
                PhotoGrid(
                    items = photos,
                    columns = state.columns,
                    onColumnsChange = { onIntent(Intent.ColumnsChanged(it)) },
                    onPhotoClick = { onIntent(Intent.PhotoClicked(it.id)) },
                    selection = state.selection,
                    onSelectionChange = { onIntent(Intent.SelectionChanged(it)) },
                )
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun GridScreenPreview() {
    val photos = flowOf(
        PagingData.from(
            listOf<TimelineItem>(
                TimelineItem.Header(TimelineGroup.Today, 1),
                TimelineItem.Header(TimelineGroup.Yesterday, 2),
            ),
        ),
    ).collectAsLazyPagingItems()
    VeilTheme {
        GridScreen(title = "Photos", state = State(columns = 3), photos = photos, onIntent = {})
    }
}

@PreviewLightDark
@Composable
private fun GridSelectionPreview() {
    val photos = flowOf(
        PagingData.from(
            listOf<TimelineItem>(
                TimelineItem.Header(TimelineGroup.Today, 1),
                TimelineItem.Photo(previewPhoto(1)),
                TimelineItem.Photo(previewPhoto(2)),
                TimelineItem.Photo(previewPhoto(3)),
            ),
        ),
    ).collectAsLazyPagingItems()
    VeilTheme {
        GridScreen(
            title = "Photos",
            state = State(columns = 3, selection = setOf(1L, 3L)),
            photos = photos,
            onIntent = {},
        )
    }
}

/** `:domain`'s `mediaItem` builder is a test fixture, invisible to main code. */
internal fun previewPhoto(id: Long) = MediaItem(
    id = id,
    uri = "content://media/external_primary/images/media/$id",
    name = "IMG_$id.jpg",
    takenAt = 0,
    size = 0,
    width = 4_000,
    height = 3_000,
    mimeType = "image/jpeg",
    bucketId = 1,
    bucketName = "Camera",
    isFavorite = false,
)
```

- [ ] **Step 6: Run the tests** — same command as Step 2. Expected: PASS (11 tests). Then `./gradlew :app:assembleDebug` — BUILD SUCCESSFUL.

- [ ] **Step 7: ktlint** — `./gradlew ktlintFormat ktlintCheck`.

### Task 12: Viewer — Share, Delete and Undo

**Files:**
- Modify (replace): `app/src/main/java/com/syes/mgalery/feature/viewer/{ViewerContract,ViewerViewModel,ViewerScreen}.kt`
- Test: `app/src/test/java/com/syes/mgalery/feature/viewer/ViewerViewModelTest.kt`

- [ ] **Step 1: Write the failing tests** — in `ViewerViewModelTest`, add `private val trash = FakeTrashRepository()`, pass `trashActions(trash)` as the last constructor argument in `viewModel(mediaId)`, and add (imports: `com.syes.mgalery.core.trash.TrashMessage`, `com.syes.mgalery.domain.model.ConsentKind`, `com.syes.mgalery.domain.testing.FakeConsentRequest`, `com.syes.mgalery.domain.testing.FakeTrashRepository`, `com.syes.mgalery.testing.trashActions`):

```kotlin
    @Test
    fun `share sends the current picture`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.ShareClicked(media.items.value[1]))
            assertEquals(Effect.Share(listOf(media.items.value[1].uri)), awaitItem())
        }
    }

    @Test
    fun `delete moves the picture to the bin with undo`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteClicked(media.items.value[1]))
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.TRASH, listOf(2L))),
                awaitItem(),
            )
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertEquals(Effect.ShowMessage(TrashMessage.MovedToBin(listOf(2L))), awaitItem())
            viewModel.onIntent(Intent.UndoTrash(listOf(2L)))
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.RESTORE, listOf(2L))),
                awaitItem(),
            )
        }
    }

    @Test
    fun `a declined delete says Cancelled`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.DeleteClicked(media.items.value[1]))
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = false))
            assertEquals(Effect.ShowMessage(TrashMessage.Cancelled), awaitItem())
        }
    }
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.viewer.ViewerViewModelTest"`
Expected: FAIL — new intents / constructor parameter missing.

- [ ] **Step 3: Replace `ViewerContract.kt`**

```kotlin
package com.syes.mgalery.feature.viewer

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaItem

object ViewerContract {
    /** [initialPage] is null until the opened picture's position is known. */
    data class State(val initialPage: Int? = null, val chromeVisible: Boolean = true) : UiState

    sealed interface Intent : UiIntent {
        data object ToggleChrome : Intent
        data class ToggleFavorite(val media: MediaItem) : Intent
        data class ShareClicked(val media: MediaItem) : Intent
        data class DetailsClicked(val media: MediaItem) : Intent
        data class DeleteClicked(val media: MediaItem) : Intent

        /** The system consent dialog (or MANAGE_MEDIA) answered. */
        data class ConsentResult(val granted: Boolean) : Intent

        data class UndoTrash(val mediaIds: List<Long>) : Intent

        /** Every picture of the album disappeared (deleted elsewhere). */
        data object ListEmptied : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenDetails(val mediaId: Long) : Effect
        data class Share(val uris: List<String>) : Effect
        data class LaunchConsent(val request: ConsentRequest) : Effect
        data class ShowMessage(val message: TrashMessage) : Effect
        data object Close : Effect
    }
}
```

- [ ] **Step 4: Replace `ViewerViewModel.kt`**

```kotlin
package com.syes.mgalery.feature.viewer

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.trash.TrashActions
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.usecase.media.GetMediaPosition
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.media.ToggleFavorite
import com.syes.mgalery.feature.viewer.ViewerContract.Effect
import com.syes.mgalery.feature.viewer.ViewerContract.Intent
import com.syes.mgalery.feature.viewer.ViewerContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = ViewerViewModel.Factory::class)
class ViewerViewModel @AssistedInject constructor(
    @Assisted filter: MediaFilter,
    @Assisted mediaId: Long,
    observePagedMedia: ObservePagedMedia,
    getMediaPosition: GetMediaPosition,
    private val toggleFavorite: ToggleFavorite,
    private val trashActions: TrashActions,
) : MviViewModel<State, Intent, Effect>(State()) {

    /** Same order as the grid; the first page loads around the opened picture. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val photos: Flow<PagingData<MediaItem>> = state
        .map { it.initialPage }
        .filterNotNull()
        .distinctUntilChanged()
        .flatMapLatest { position -> observePagedMedia(filter, startAt = position) }
        .cachedIn(viewModelScope)

    init {
        viewModelScope.launch {
            val position = getMediaPosition(filter, mediaId)
            if (position == null) emit(Effect.Close) else reduce { copy(initialPage = position) }
        }
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.ToggleChrome -> reduce { copy(chromeVisible = !chromeVisible) }

            is Intent.ToggleFavorite ->
                viewModelScope.launch { toggleFavorite(listOf(intent.media.id)) }

            is Intent.ShareClicked -> emit(Effect.Share(listOf(intent.media.uri)))

            is Intent.DetailsClicked -> emit(Effect.OpenDetails(intent.media.id))

            // The pager drops the picture when Room invalidates; the last one closes the viewer.
            is Intent.DeleteClicked ->
                launchConsent { trashActions.moveToTrash(listOf(intent.media.id)) }

            is Intent.ConsentResult -> viewModelScope.launch {
                trashActions.onResult(intent.granted)?.let { emit(Effect.ShowMessage(it)) }
            }

            is Intent.UndoTrash -> launchConsent { trashActions.restore(intent.mediaIds) }

            Intent.ListEmptied -> emit(Effect.Close)
        }
    }

    private fun launchConsent(request: suspend () -> ConsentRequest?) {
        viewModelScope.launch { request()?.let { emit(Effect.LaunchConsent(it)) } }
    }

    @AssistedFactory
    interface Factory {
        fun create(filter: MediaFilter, mediaId: Long): ViewerViewModel
    }
}
```

- [ ] **Step 5: Replace `ViewerScreen.kt`** (`ImmersiveSystemBars` is unchanged; the pager is unchanged)

```kotlin
package com.syes.mgalery.feature.viewer

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import com.syes.mgalery.R
import com.syes.mgalery.core.consent.rememberConsentLauncher
import com.syes.mgalery.core.image.thumbnailCacheKey
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.core.paging.peekOrNull
import com.syes.mgalery.core.share.rememberImageSharer
import com.syes.mgalery.core.trash.rememberTrashMessages
import com.syes.mgalery.core.ui.sharedMediaElement
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.feature.viewer.ViewerContract.Effect
import com.syes.mgalery.feature.viewer.ViewerContract.Intent
import com.syes.mgalery.feature.viewer.ViewerContract.State
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage

private val ScrimColor = Color.Black.copy(alpha = 0.45f)

/** The bottom action row's height (48 dp buttons + 2 × 8 dp padding): the snackbar sits above it. */
private val BottomBarHeight = 64.dp

@Composable
fun ViewerRoute(
    filter: MediaFilter,
    mediaId: Long,
    onBack: () -> Unit,
    onOpenDetails: (Long) -> Unit,
    viewModel: ViewerViewModel =
        hiltViewModel<ViewerViewModel, ViewerViewModel.Factory> { it.create(filter, mediaId) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    val snackbarHostState = remember { SnackbarHostState() }
    val share = rememberImageSharer(snackbarHostState)
    val showMessage = rememberTrashMessages(snackbarHostState) { mediaIds ->
        viewModel.onIntent(Intent.UndoTrash(mediaIds))
    }
    val launchConsent = rememberConsentLauncher { granted ->
        viewModel.onIntent(Intent.ConsentResult(granted))
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenDetails -> onOpenDetails(effect.mediaId)
            is Effect.Share -> share(effect.uris)
            is Effect.LaunchConsent -> launchConsent(effect.request)
            is Effect.ShowMessage -> showMessage(effect.message)
            Effect.Close -> onBack()
        }
    }
    val emptied = photos.isLoadedEmpty
    LaunchedEffect(emptied) {
        if (emptied) viewModel.onIntent(Intent.ListEmptied)
    }
    ImmersiveSystemBars(visible = state.chromeVisible)
    ViewerScreen(
        state = state,
        photos = photos,
        onIntent = viewModel::onIntent,
        onBack = onBack,
        snackbarHostState = snackbarHostState,
    )
}

/**
 * Black full-screen pager; pinch / double-tap zoom come from Telephoto. A tap toggles the chrome.
 * Pictures deleted elsewhere (or moved to the bin here) drop out when Room invalidates the page.
 */
@Composable
fun ViewerScreen(
    state: State,
    photos: LazyPagingItems<MediaItem>,
    onIntent: (Intent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    Box(modifier.fillMaxSize().background(Color.Black)) {
        val initialPage = state.initialPage
        var currentMedia: MediaItem? = null
        if (initialPage != null && photos.itemCount > 0) {
            val pagerState = rememberPagerState(
                initialPage = initialPage.coerceAtMost(photos.itemCount - 1),
            ) {
                photos.itemCount
            }
            HorizontalPager(
                state = pagerState,
                key = photos.itemKey { it.id },
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val media = photos[page]
                if (media != null) {
                    val context = LocalPlatformContext.current
                    // The grid thumbnail shows right away while the full image loads, so the
                    // shared-element morph never starts from an empty box.
                    val model = remember(media.id, media.uri) {
                        ImageRequest.Builder(context)
                            .data(media.uri)
                            .placeholderMemoryCacheKey(thumbnailCacheKey(media.id))
                            .build()
                    }
                    ZoomableAsyncImage(
                        model = model,
                        contentDescription = media.name,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (page == pagerState.settledPage) {
                                    Modifier.sharedMediaElement(media.id)
                                } else {
                                    Modifier
                                },
                            ),
                        onClick = { onIntent(Intent.ToggleChrome) },
                    )
                }
            }
            currentMedia = photos.peekOrNull(pagerState.currentPage)
        }
        ViewerChrome(
            visible = state.chromeVisible,
            media = currentMedia,
            onBack = onBack,
            onIntent = onIntent,
        )
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(bottom = BottomBarHeight),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.ViewerChrome(
    visible: Boolean,
    media: MediaItem?,
    onBack: () -> Unit,
    onIntent: (Intent) -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter),
    ) {
        TopAppBar(
            title = { Text(media?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                    )
                }
            },
            // Fixed insets (bars hiding don't resize it); horizontal too, for side nav bars and cutouts.
            windowInsets = WindowInsets.systemBarsIgnoringVisibility
                .union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = ScrimColor,
                titleContentColor = Color.White,
                navigationIconContentColor = Color.White,
            ),
        )
    }
    AnimatedVisibility(
        visible = visible && media != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ScrimColor)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            if (media != null) {
                // Spec §6.3 order: Favorite · Share · Tags (M3) · Details · Delete.
                val favoriteIcon =
                    if (media.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder
                val favoriteLabel =
                    if (media.isFavorite) R.string.viewer_unfavorite else R.string.viewer_favorite
                IconButton(onClick = { onIntent(Intent.ToggleFavorite(media)) }) {
                    Icon(
                        favoriteIcon,
                        contentDescription = stringResource(favoriteLabel),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { onIntent(Intent.ShareClicked(media)) }) {
                    Icon(
                        Icons.Outlined.Share,
                        contentDescription = stringResource(R.string.action_share),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { onIntent(Intent.DetailsClicked(media)) }) {
                    Icon(
                        Icons.Outlined.Info,
                        contentDescription = stringResource(R.string.viewer_details),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { onIntent(Intent.DeleteClicked(media)) }) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.viewer_delete),
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

/** White system-bar icons over the black viewer; bars hide with the chrome and come back on leave. */
@Composable
private fun ImmersiveSystemBars(visible: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val lightBars by rememberUpdatedState(MaterialTheme.colorScheme.background.luminance() > 0.5f)
    val currentVisible by rememberUpdatedState(visible)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LifecycleStartEffect(window, view) {
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (currentVisible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onStopOrDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = lightBars
            controller.isAppearanceLightNavigationBars = lightBars
        }
    }
    LaunchedEffect(window, view, visible) {
        // A tap on the closing viewer must not hide the bars again after onStop restored them.
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
```

- [ ] **Step 6: Run the tests** — same command as Step 2. Expected: PASS (9 tests). Then `./gradlew :app:assembleDebug` — BUILD SUCCESSFUL.

- [ ] **Step 7: ktlint** — `./gradlew ktlintFormat ktlintCheck`.

### Task 13: Recycle bin screen

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/feature/bin/{BinContract,BinViewModel,BinScreen}.kt`
- Modify: `app/src/main/java/com/syes/mgalery/feature/grid/TimelineItem.kt`
- Test: `app/src/test/java/com/syes/mgalery/feature/bin/BinViewModelTest.kt`

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/syes/mgalery/feature/bin/BinViewModelTest.kt`
```kotlin
package com.syes.mgalery.feature.bin

import app.cash.turbine.test
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ConsentKind
import com.syes.mgalery.domain.testing.FakeConsentRequest
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.trash.ObservePagedTrash
import com.syes.mgalery.feature.bin.BinContract.Confirm
import com.syes.mgalery.feature.bin.BinContract.Effect
import com.syes.mgalery.feature.bin.BinContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import com.syes.mgalery.testing.trashActions
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BinViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 4))
    private val trash = FakeTrashRepository().apply {
        trashed.value = listOf(mediaItem(1), mediaItem(2))
    }

    private fun viewModel() = BinViewModel(
        ObservePagedTrash(trash),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
        trashActions(trash),
    )

    @Test
    fun `columns follow the saved setting`() = runTest {
        assertEquals(4, viewModel().state.value.columns)
    }

    @Test
    fun `a tap selects and deselects (the bin has no viewer)`() = runTest {
        val viewModel = viewModel()

        viewModel.onIntent(Intent.PhotoClicked(1))
        assertEquals(setOf(1L), viewModel.state.value.selection)

        viewModel.onIntent(Intent.PhotoClicked(1))
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `restore asks for consent and reports the result`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.RestoreSelected)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.RESTORE, listOf(1L))),
                awaitItem(),
            )
            viewModel.onIntent(Intent.ConsentResult(granted = true))
            assertEquals(Effect.ShowMessage(TrashMessage.Restored(1)), awaitItem())
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }

    @Test
    fun `restore all brings everything back`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.RestoreAll)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.RESTORE, listOf(1L, 2L))),
                awaitItem(),
            )
        }
    }

    @Test
    fun `delete forever is confirmed first`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(2L)))

        viewModel.onIntent(Intent.DeleteSelected)
        assertEquals(Confirm.DeleteSelected(1), viewModel.state.value.confirm)

        viewModel.effects.test {
            viewModel.onIntent(Intent.Confirmed)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.DELETE, listOf(2L))),
                awaitItem(),
            )
        }
        assertNull(viewModel.state.value.confirm)
    }

    @Test
    fun `empty bin deletes everything once confirmed`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.EmptyBin)
        assertEquals(Confirm.EmptyBin, viewModel.state.value.confirm)

        viewModel.effects.test {
            viewModel.onIntent(Intent.Confirmed)
            assertEquals(
                Effect.LaunchConsent(FakeConsentRequest(ConsentKind.DELETE, listOf(1L, 2L))),
                awaitItem(),
            )
        }
    }

    @Test
    fun `dismissing the confirmation deletes nothing`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.EmptyBin)

        viewModel.effects.test {
            viewModel.onIntent(Intent.ConfirmDismissed)
            expectNoEvents()
        }
        assertNull(viewModel.state.value.confirm)
    }

    @Test
    fun `a declined request keeps the selection`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.RestoreSelected)
            awaitItem()
            viewModel.onIntent(Intent.ConsentResult(granted = false))
            assertEquals(Effect.ShowMessage(TrashMessage.Cancelled), awaitItem())
        }
        assertEquals(setOf(1L), viewModel.state.value.selection)
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.bin.BinViewModelTest"`
Expected: FAIL — `BinViewModel` unresolved.

- [ ] **Step 3: Headerless timeline** — append to `app/src/main/java/com/syes/mgalery/feature/grid/TimelineItem.kt`:

```kotlin
/** Photos only, for grids without date headers (the Recycle bin). */
fun PagingData<MediaItem>.withoutHeaders(): PagingData<TimelineItem> = map { TimelineItem.Photo(it) }
```

- [ ] **Step 4: `app/src/main/java/com/syes/mgalery/feature/bin/BinContract.kt`**

```kotlin
package com.syes.mgalery.feature.bin

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.policy.GridColumns

object BinContract {
    data class State(
        val columns: Int = GridColumns.DEFAULT,
        val selection: Set<Long> = emptySet(),
        /** A permanent delete waiting for the user's in-app confirmation. */
        val confirm: Confirm? = null,
    ) : UiState {
        val selecting: Boolean get() = selection.isNotEmpty()
    }

    /** Permanent deletes are confirmed in-app: with MANAGE_MEDIA the system doesn't ask. */
    sealed interface Confirm {
        data class DeleteSelected(val count: Int) : Confirm
        data object EmptyBin : Confirm
    }

    sealed interface Intent : UiIntent {
        data class ColumnsChanged(val columns: Int) : Intent

        /** Toggles the photo: the bin has no viewer. */
        data class PhotoClicked(val mediaId: Long) : Intent

        data class SelectionChanged(val mediaIds: Set<Long>) : Intent
        data object ClearSelection : Intent
        data object RestoreSelected : Intent
        data object RestoreAll : Intent
        data object DeleteSelected : Intent
        data object EmptyBin : Intent
        data object Confirmed : Intent
        data object ConfirmDismissed : Intent
        data class ConsentResult(val granted: Boolean) : Intent
    }

    sealed interface Effect : UiEffect {
        data class LaunchConsent(val request: ConsentRequest) : Effect
        data class ShowMessage(val message: TrashMessage) : Effect
    }
}
```

- [ ] **Step 5: `app/src/main/java/com/syes/mgalery/feature/bin/BinViewModel.kt`**

```kotlin
package com.syes.mgalery.feature.bin

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.core.trash.TrashActions
import com.syes.mgalery.core.trash.TrashMessage
import com.syes.mgalery.domain.model.ConsentRequest
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.trash.ObservePagedTrash
import com.syes.mgalery.feature.bin.BinContract.Confirm
import com.syes.mgalery.feature.bin.BinContract.Effect
import com.syes.mgalery.feature.bin.BinContract.Intent
import com.syes.mgalery.feature.bin.BinContract.State
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.toggled
import com.syes.mgalery.feature.grid.withoutHeaders
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel
class BinViewModel @Inject constructor(
    observePagedTrash: ObservePagedTrash,
    observeAppSettings: ObserveAppSettings,
    private val setGridColumns: SetGridColumns,
    private val trashActions: TrashActions,
) : MviViewModel<State, Intent, Effect>(State()) {

    val photos: Flow<PagingData<TimelineItem>> = observePagedTrash()
        .map { it.withoutHeaders() }
        .cachedIn(viewModelScope)

    init {
        observeAppSettings()
            .map { it.gridColumns }
            .distinctUntilChanged()
            .onEach { columns -> reduce { copy(columns = columns) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }

            is Intent.PhotoClicked -> reduce { copy(selection = selection.toggled(intent.mediaId)) }

            is Intent.SelectionChanged -> reduce { copy(selection = intent.mediaIds) }

            Intent.ClearSelection -> reduce { copy(selection = emptySet()) }

            Intent.RestoreSelected -> launchConsent { trashActions.restore(currentState.selection) }

            Intent.RestoreAll -> launchConsent { trashActions.restoreAll() }

            Intent.DeleteSelected ->
                reduce { copy(confirm = Confirm.DeleteSelected(selection.size)) }

            Intent.EmptyBin -> reduce { copy(confirm = Confirm.EmptyBin) }

            Intent.ConfirmDismissed -> reduce { copy(confirm = null) }

            Intent.Confirmed -> {
                val confirm = currentState.confirm ?: return
                reduce { copy(confirm = null) }
                when (confirm) {
                    is Confirm.DeleteSelected ->
                        launchConsent { trashActions.deleteForever(currentState.selection) }

                    Confirm.EmptyBin -> launchConsent { trashActions.emptyTrash() }
                }
            }

            is Intent.ConsentResult -> viewModelScope.launch {
                val message = trashActions.onResult(intent.granted) ?: return@launch
                // A declined request keeps the selection, so the user can try again.
                if (message != TrashMessage.Cancelled) reduce { copy(selection = emptySet()) }
                emit(Effect.ShowMessage(message))
            }
        }
    }

    private fun launchConsent(request: suspend () -> ConsentRequest?) {
        viewModelScope.launch { request()?.let { emit(Effect.LaunchConsent(it)) } }
    }
}
```

- [ ] **Step 6: `app/src/main/java/com/syes/mgalery/feature/bin/BinScreen.kt`**

```kotlin
package com.syes.mgalery.feature.bin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.core.consent.rememberConsentLauncher
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.core.trash.rememberTrashMessages
import com.syes.mgalery.designsystem.component.BackButton
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.designsystem.component.SelectionTopBar
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.feature.bin.BinContract.Confirm
import com.syes.mgalery.feature.bin.BinContract.Effect
import com.syes.mgalery.feature.bin.BinContract.Intent
import com.syes.mgalery.feature.bin.BinContract.State
import com.syes.mgalery.feature.grid.PhotoGrid
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.previewPhoto
import kotlinx.coroutines.flow.flowOf

@Composable
fun BinRoute(onBack: () -> Unit, viewModel: BinViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    val snackbarHostState = remember { SnackbarHostState() }
    val showMessage = rememberTrashMessages(snackbarHostState)
    val launchConsent = rememberConsentLauncher { granted ->
        viewModel.onIntent(Intent.ConsentResult(granted))
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.LaunchConsent -> launchConsent(effect.request)
            is Effect.ShowMessage -> showMessage(effect.message)
        }
    }
    BinScreen(
        state = state,
        photos = photos,
        onIntent = viewModel::onIntent,
        onBack = onBack,
        snackbarHostState = snackbarHostState,
    )
}

/**
 * Spec §6.3: hint "Emptied when you leave Veil", tap or long-press + drag to select, then Restore
 * or Delete forever; Restore all and Empty bin in the top bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BinScreen(
    state: State,
    photos: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    BackHandler(enabled = state.selecting) { onIntent(Intent.ClearSelection) }
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            if (state.selecting) {
                SelectionTopBar(
                    count = state.selection.size,
                    onClear = { onIntent(Intent.ClearSelection) },
                ) {
                    IconButton(onClick = { onIntent(Intent.RestoreSelected) }) {
                        Icon(
                            Icons.Outlined.RestoreFromTrash,
                            contentDescription = stringResource(R.string.bin_restore),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.DeleteSelected) }) {
                        Icon(
                            Icons.Outlined.DeleteForever,
                            contentDescription = stringResource(R.string.bin_delete_forever),
                        )
                    }
                }
            } else {
                LargeTopAppBar(
                    title = { Text(stringResource(R.string.bin_title)) },
                    navigationIcon = { BackButton(onClick = onBack) },
                    actions = {
                        if (photos.itemCount > 0) {
                            TextButton(onClick = { onIntent(Intent.RestoreAll) }) {
                                Text(stringResource(R.string.bin_restore_all))
                            }
                            TextButton(onClick = { onIntent(Intent.EmptyBin) }) {
                                Text(stringResource(R.string.bin_empty_bin))
                            }
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            Text(
                stringResource(R.string.bin_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (photos.isLoadedEmpty) {
                EmptyState(icon = Icons.Outlined.Delete, title = stringResource(R.string.bin_empty))
            } else {
                PhotoGrid(
                    items = photos,
                    columns = state.columns,
                    onColumnsChange = { onIntent(Intent.ColumnsChanged(it)) },
                    onPhotoClick = { onIntent(Intent.PhotoClicked(it.id)) },
                    selection = state.selection,
                    onSelectionChange = { onIntent(Intent.SelectionChanged(it)) },
                )
            }
        }
    }
    state.confirm?.let { confirm ->
        ConfirmDeleteDialog(
            confirm = confirm,
            onConfirm = { onIntent(Intent.Confirmed) },
            onDismiss = { onIntent(Intent.ConfirmDismissed) },
        )
    }
}

@Composable
private fun ConfirmDeleteDialog(confirm: Confirm, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val title = when (confirm) {
        is Confirm.DeleteSelected ->
            pluralStringResource(R.plurals.bin_confirm_delete_title, confirm.count, confirm.count)

        Confirm.EmptyBin -> stringResource(R.string.bin_confirm_empty_title)
    }
    val action = when (confirm) {
        is Confirm.DeleteSelected -> R.string.bin_delete_forever
        Confirm.EmptyBin -> R.string.bin_confirm_empty
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(stringResource(R.string.bin_confirm_body)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(action)) } },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@PreviewLightDark
@Composable
private fun BinScreenPreview() {
    val photos = flowOf(
        PagingData.from(
            listOf<TimelineItem>(
                TimelineItem.Photo(previewPhoto(1)),
                TimelineItem.Photo(previewPhoto(2)),
            ),
        ),
    ).collectAsLazyPagingItems()
    VeilTheme { BinScreen(state = State(columns = 3), photos = photos, onIntent = {}, onBack = {}) }
}

@PreviewLightDark
@Composable
private fun BinConfirmPreview() {
    val photos = flowOf(PagingData.from(listOf<TimelineItem>(TimelineItem.Photo(previewPhoto(1)))))
        .collectAsLazyPagingItems()
    VeilTheme {
        BinScreen(
            state = State(columns = 3, confirm = Confirm.EmptyBin),
            photos = photos,
            onIntent = {},
            onBack = {},
        )
    }
}
```

- [ ] **Step 7: Run the test** — same command as Step 2. Expected: PASS (8 tests). Then `./gradlew :app:assembleDebug` — BUILD SUCCESSFUL (`BinRoute` isn't reachable until Task 14).

- [ ] **Step 8: ktlint + stage** — `./gradlew ktlintFormat ktlintCheck`; `git add app/src/main/java/com/syes/mgalery/feature/bin/BinContract.kt app/src/main/java/com/syes/mgalery/feature/bin/BinViewModel.kt app/src/main/java/com/syes/mgalery/feature/bin/BinScreen.kt app/src/test/java/com/syes/mgalery/feature/bin/BinViewModelTest.kt`.

### Task 14: Albums bin tile, ⋮ Recycle bin and navigation

**Files:**
- Modify (replace): `app/src/main/java/com/syes/mgalery/feature/albums/{AlbumsContract,AlbumsViewModel,AlbumsScreen}.kt`, `app/.../designsystem/component/OverflowMenu.kt`
- Modify: `app/.../feature/home/HomeScreen.kt`, `app/.../navigation/VeilKeys.kt`, `app/.../navigation/VeilNavigation.kt`
- Test (replace): `app/src/test/java/com/syes/mgalery/feature/albums/AlbumsViewModelTest.kt`

- [ ] **Step 1: Write the failing tests** — replace `AlbumsViewModelTest.kt`:

```kotlin
package com.syes.mgalery.feature.albums

import app.cash.turbine.test
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeTrashRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.media.ObserveAlbums
import com.syes.mgalery.domain.usecase.trash.ObserveTrashCount
import com.syes.mgalery.feature.albums.AlbumsContract.Effect
import com.syes.mgalery.feature.albums.AlbumsContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AlbumsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val media = FakeMediaRepository()
    private val trash = FakeTrashRepository()
    private val whatsApp = Album(
        MediaFilter.Folder(7),
        name = "WhatsApp",
        coverUri = "content://media/7",
        count = 3,
    )

    private fun viewModel() = AlbumsViewModel(ObserveAlbums(media), ObserveTrashCount(trash))

    @Test
    fun `state mirrors the albums`() = runTest {
        media.albumsState.update { it.copy(folders = listOf(whatsApp)) }
        assertEquals(listOf(whatsApp), viewModel().state.value.albums?.folders)
    }

    @Test
    fun `clicking an album opens it`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.AlbumClicked(whatsApp))
            assertEquals(Effect.OpenAlbum(whatsApp), awaitItem())
        }
    }

    @Test
    fun `the bin tile counts what is in the bin`() = runTest {
        trash.trashed.value = listOf(mediaItem(1), mediaItem(2))
        assertEquals(2, viewModel().state.value.binCount)
    }

    @Test
    fun `clicking the bin opens it`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.BinClicked)
            assertEquals(Effect.OpenBin, awaitItem())
        }
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.albums.AlbumsViewModelTest"`
Expected: FAIL — `binCount`, `BinClicked`, `OpenBin` and the 2-argument constructor don't exist.

- [ ] **Step 3: Replace `AlbumsContract.kt`**

```kotlin
package com.syes.mgalery.feature.albums

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums

object AlbumsContract {
    /** [albums] is null until the first load; [binCount] feeds the Recycle bin tile's badge. */
    data class State(val albums: Albums? = null, val binCount: Int = 0) : UiState

    sealed interface Intent : UiIntent {
        data class AlbumClicked(val album: Album) : Intent
        data object BinClicked : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenAlbum(val album: Album) : Effect
        data object OpenBin : Effect
    }
}
```

- [ ] **Step 4: Replace `AlbumsViewModel.kt`**

```kotlin
package com.syes.mgalery.feature.albums

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.usecase.media.ObserveAlbums
import com.syes.mgalery.domain.usecase.trash.ObserveTrashCount
import com.syes.mgalery.feature.albums.AlbumsContract.Effect
import com.syes.mgalery.feature.albums.AlbumsContract.Intent
import com.syes.mgalery.feature.albums.AlbumsContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

@HiltViewModel
class AlbumsViewModel @Inject constructor(
    observeAlbums: ObserveAlbums,
    observeTrashCount: ObserveTrashCount,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        combine(observeAlbums(), observeTrashCount()) { albums, binCount -> State(albums, binCount) }
            .onEach { loaded -> reduce { loaded } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.AlbumClicked -> emit(Effect.OpenAlbum(intent.album))
            Intent.BinClicked -> emit(Effect.OpenBin)
        }
    }
}
```

- [ ] **Step 5: Replace `AlbumsScreen.kt`** — the cards share one `AlbumTile`; the bin tile shows an icon with a count badge:

```kotlin
package com.syes.mgalery.feature.albums

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.designsystem.component.MediaThumbnailImage
import com.syes.mgalery.designsystem.component.SectionTitle
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.feature.albums.AlbumsContract.Effect
import com.syes.mgalery.feature.albums.AlbumsContract.Intent
import com.syes.mgalery.feature.albums.AlbumsContract.State

@Composable
fun AlbumsRoute(
    onOpenAlbum: (Album) -> Unit,
    onOpenBin: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
    viewModel: AlbumsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenAlbum -> onOpenAlbum(effect.album)
            Effect.OpenBin -> onOpenBin()
        }
    }
    AlbumsScreen(
        state = state,
        onIntent = viewModel::onIntent,
        modifier = modifier,
        actions = actions,
        banner = banner,
        contentWindowInsets = contentWindowInsets,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumsScreen(
    state: State,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.tab_albums)) },
                actions = actions,
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        Column(Modifier.padding(padding)) {
            banner()
            state.albums?.let { albums -> AlbumsGrid(albums, state.binCount, onIntent) }
        }
    }
}

@Composable
private fun AlbumsGrid(albums: Albums, binCount: Int, onIntent: (Intent) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 150.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        fullWidth { SectionTitle(stringResource(R.string.albums_collections)) }
        item(key = "all") {
            AlbumCard(stringResource(R.string.album_all), albums.all) {
                onIntent(Intent.AlbumClicked(albums.all))
            }
        }
        item(key = "favorites") {
            AlbumCard(stringResource(R.string.album_favorites), albums.favorites) {
                onIntent(Intent.AlbumClicked(albums.favorites))
            }
        }
        item(key = "bin") { BinCard(binCount) { onIntent(Intent.BinClicked) } }
        fullWidth { SectionTitle(stringResource(R.string.albums_folders)) }
        if (albums.folders.isEmpty()) {
            fullWidth {
                Text(
                    stringResource(R.string.albums_no_folders),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(albums.folders, key = { it.filter.toString() }) { album ->
            AlbumCard(album.name.orEmpty(), album) { onIntent(Intent.AlbumClicked(album)) }
        }
    }
}

private fun LazyGridScope.fullWidth(content: @Composable LazyGridItemScope.() -> Unit) =
    item(span = { GridItemSpan(maxLineSpan) }, content = content)

@Composable
private fun AlbumCard(title: String, album: Album, onClick: () -> Unit) {
    AlbumTile(title = title, count = album.count, onClick = onClick) {
        val cover = album.coverUri
        if (cover != null) {
            MediaThumbnailImage(
                uri = cover,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant))
        }
    }
}

/** Recycle bin collection (spec §6.3): an icon with a badge counting what is in the bin. */
@Composable
private fun BinCard(count: Int, onClick: () -> Unit) {
    AlbumTile(title = stringResource(R.string.bin_title), count = null, onClick = onClick) {
        Box(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            BadgedBox(badge = { if (count > 0) Badge { Text(count.toString()) } }) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
    }
}

/** 16 dp card: [cover] with a bottom scrim holding the name and, when given, the count (spec §6.4). */
@Composable
private fun AlbumTile(
    title: String,
    count: Int?,
    onClick: () -> Unit,
    cover: @Composable () -> Unit,
) {
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.large)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        cover()
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)),
                    ),
                )
                .padding(12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (count != null) {
                Text(
                    pluralStringResource(R.plurals.album_count, count, count),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                )
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun AlbumsScreenPreview() {
    val albums = Albums(
        all = Album(MediaFilter.All, name = null, coverUri = null, count = 1_204),
        favorites = Album(MediaFilter.Favorites, name = null, coverUri = null, count = 12),
        folders = listOf(
            Album(MediaFilter.Folder(1), name = "Camera", coverUri = null, count = 980),
            Album(MediaFilter.Folder(2), name = "WhatsApp Images", coverUri = null, count = 224),
        ),
    )
    VeilTheme { AlbumsScreen(state = State(albums, binCount = 3), onIntent = {}) }
}
```

- [ ] **Step 6: Replace `app/src/main/java/com/syes/mgalery/designsystem/component/OverflowMenu.kt`**

```kotlin
package com.syes.mgalery.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.syes.mgalery.R

/** Top-bar ⋮ menu: Recycle bin and Settings. M3 adds Tag manager. */
@Composable
fun OverflowMenu(onOpenBin: () -> Unit, onOpenSettings: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.bin_title)) },
                onClick = {
                    expanded = false
                    onOpenBin()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_settings)) },
                onClick = {
                    expanded = false
                    onOpenSettings()
                },
            )
        }
    }
}
```

- [ ] **Step 7: Home** — in `app/src/main/java/com/syes/mgalery/feature/home/HomeScreen.kt`:
  1. `HomeRoute`: add the parameter `onOpenBin: () -> Unit,` after `onOpenAlbum`, and pass `onOpenBin = onOpenBin,` to `HomeScreen(...)`.
  2. `HomeScreen`: add the parameter `onOpenBin: () -> Unit,` after `onOpenAlbum`.
  3. Replace `val menu: @Composable RowScope.() -> Unit = { OverflowMenu(onOpenSettings) }` with `val menu: @Composable RowScope.() -> Unit = { OverflowMenu(onOpenBin, onOpenSettings) }`.
  4. In `Tab.ALBUMS -> AlbumsRoute(`, add `onOpenBin = onOpenBin,` after `onOpenAlbum = onOpenAlbum,`.

- [ ] **Step 8: Navigation**

In `app/src/main/java/com/syes/mgalery/navigation/VeilKeys.kt` add after `SettingsKey`:

```kotlin
@Serializable
data object BinKey : NavKey
```

In `app/src/main/java/com/syes/mgalery/navigation/VeilNavigation.kt`:
  1. Import `com.syes.mgalery.feature.bin.BinRoute`.
  2. KDoc: replace "Viewer -> Details sheet, plus Settings." with "Viewer -> Details sheet, plus Settings and the Recycle bin."
  3. In `entry<HomeKey>`, add to `HomeRoute(...)` after `onOpenAlbum`:

```kotlin
                            onOpenBin = { guard { backStack.push(BinKey) } },
```

  4. Add after `entry<SettingsKey> { ... }`:

```kotlin
                    entry<BinKey> {
                        BinRoute(onBack = { backStack.popThrough(BinKey) })
                    }
```

- [ ] **Step 9: Run the tests** — same command as Step 2. Expected: PASS (4 tests). Then `./gradlew :app:testDebugUnitTest` (all PASS) and `./gradlew :app:assembleDebug` (BUILD SUCCESSFUL).

- [ ] **Step 10: ktlint** — `./gradlew ktlintFormat ktlintCheck`.

- [ ] **Checkpoint C (user commits)** — suggested message: `feat(m2): multi-select with share, favorite and delete, viewer actions, recycle bin screen`.

---

## Phase D — Verification

### Task 15: Full check and device run

- [ ] **Step 1: Static checks and tests** — run (Gradle in a background session if the IDE shell times out):
  - `./gradlew ktlintFormat ktlintCheck` — clean.
  - `./gradlew :domain:test :data:testDebugUnitTest :app:testDebugUnitTest` — all PASS.
  - `./gradlew :app:lintDebug` — no new errors.
  - `./gradlew :app:assembleDebug` — BUILD SUCCESSFUL.

- [ ] **Step 2: Device run on the API 37 emulator** — first install the **M1** build and add a favorite, then `./gradlew :app:installDebug` over it (keeps data; flaky adb → wait and retry). Seed pictures if needed: `adb shell mkdir -p /sdcard/Pictures/VeilTest && for i in 1 2 3 4 5 6; do adb shell screencap -p /sdcard/Pictures/VeilTest/s$i.png; done`. Use `adb shell appops set com.syes.mgalery MANAGE_MEDIA allow|deny` (or Settings → Media management) to switch MANAGE_MEDIA.

| # | Check | Expected |
|---|---|---|
| 1 | Launch over the M1 install | Opens normally; the M1 favorite is still there (Room 1 → 2 migration) |
| 2 | Long-press a photo | Haptic; "1 selected" bar with Share / Favorite / Delete; cell shrinks with a check mark |
| 3 | Keep holding, drag across rows; drag back; hold near the bottom edge | Range selects with ticks; shrinks when dragging back; auto-scrolls and keeps selecting |
| 4 | Tap photos while selecting; then Back (gesture) and X | Taps toggle; Back / X clear the selection instead of leaving the screen |
| 5 | Share 1 photo, then 3 photos, to Messages / Drive | Sharesheet with previews; the target receives every picture |
| 6 | Select 2 (one already favorite) → Favorite; again | Both favorites; then both un-favorited |
| 7 | MANAGE_MEDIA denied: select 2 → Delete → Deny | System dialog; snackbar "Cancelled"; selection kept |
| 8 | Delete → Allow → Undo | Photos disappear at once; "2 photos moved to the Recycle bin · Undo"; Undo (restore dialog) puts them back |
| 9 | MANAGE_MEDIA allowed: Delete | No dialog at all |
| 10 | Viewer: Share, Delete + Undo; delete the only photo of a folder | Pager moves to the next photo; the last one closes the viewer |
| 11 | Albums tab; ⋮ → Recycle bin | Bin tile badge matches the bin; both open the Recycle bin |
| 12 | Bin: hint, thumbnails, tap to select → Restore | "Emptied when you leave Veil"; trashed thumbnails render (see risks); restored photo is back in its folder at its date |
| 13 | Bin: Delete forever; Empty bin; Restore all | In-app confirmation first, then gone / all back; "Cancelled" if the system dialog is declined |
| 14 | Trash a photo with the Files app | It appears in the bin; auto-empty never removes it (rows 15–16) |
| 15 | MANAGE_MEDIA allowed: trash 2 photos in Veil, go Home. Force the worker: `adb shell dumpsys jobscheduler \| grep -B2 -A2 com.syes.mgalery` (job id), then `adb shell cmd jobscheduler run -f com.syes.mgalery <id>` | Photos permanently deleted with no UI; the Files-trashed one stays; `adb logcat -s ActivityTaskManager SilentConsentSender` shows no "Background activity launch blocked" |
| 16 | MANAGE_MEDIA denied: trash in Veil, leave ≥ 5 min, reopen | System delete dialog right away; Deny keeps the bin; Allow empties only Veil's items |
| 17 | Trash, share a photo to another app, come back within 5 min | Bin untouched; the worker was cancelled (App Inspection → Background Task Inspector) |
| 18 | Rotate while the consent dialog is up, then Allow | The result still applies (photos gone, snackbar shown) |
| 19 | Leave ≥ 5 min with Veil-trashed items, come back through **Veil Keys** | The auto-empty request runs from Veil Keys too |
| 20 | TalkBack: long-press action on a photo | "Select" action enters selection mode |

- [ ] **Checkpoint D (user commits)** — suggested message: `feat(m2): select, share and recycle bin verified on device`. Then update memory: `veil-project-status.md` (M2 done; next is the M3 plan, fingerprint first) and `veil-deferred-review-items.md` (remove the app-scoped sync and atomic favorite items; add anything new from the M2 reviews).

---

## Self-review

**Spec coverage (M2 row of §9 and the sections it depends on):**

| Requirement | Task |
|---|---|
| Multi-select: long-press + drag, auto-scroll, count, haptics, contextual bar (§6.3) | 10, 11 |
| Batch Share · Favorite · Delete (Tag → M3) | 3, 9, 11 |
| Share via Sharesheet, single and multiple, `EXTRA_STREAM` + `ClipData` + read grant (§6.6) | 9, 11, 12 |
| Trash / restore / delete only via MediaStore requests; UI launches them; MANAGE_MEDIA silent (§5.4) | 6, 9 |
| Undo after moving to the bin | 9, 11, 12 |
| Viewer bottom bar Favorite · Share · Details · Delete (Tags → M3) | 12 |
| Recycle bin: hint, select → Restore / Delete forever, Restore all, Empty bin (§3.2, §6.3) | 6, 13 |
| Albums collections row with the Recycle bin tile + badge; ⋮ → Recycle bin (§6.2, §6.3) | 14 |
| `trash_log` written on confirmed trash, removed on restore, cascades on delete (§5.2) | 4, 5, 6 |
| Auto-empty: `leftAt` + unique delayed work on ON_STOP; cancel / empty on ON_START; worker only with MANAGE_MEDIA; on-open fallback; only Veil-trashed items (§3.2, §5.4) | 2, 6, 7, 8, 9 |
| `AutoEmptyPolicy` 5-minute boundary (§4.3, §8) | 2 |
| Consent cancelled → "Cancelled", no state change; worker failure → `Result.retry()` (§7) | 7, 9, 11–13 |
| Room schema change with migration + test | 4 |
| Tests (§8): policy boundary, trash_log lifecycle, bin VM restore, multi-select VM + gesture maths, worker, scheduler | 2, 4–14 |

**Placeholder scan:** every step has its code or exact edit; the only conditional instructions are named fallbacks for two API constants (`MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS`, `HapticFeedbackType.SegmentFrequentTick`).

**Type consistency:** `ConsentRequest(kind, mediaIds)` / `ConsentKind` (domain) → `PendingIntentConsentRequest` (data) → `rememberConsentLauncher` / `PendingIntentSilentSender` (cast back). `TrashActions` returns `ConsentRequest?` and `TrashMessage?`; every ViewModel maps them to `Effect.LaunchConsent` / `Effect.ShowMessage`, and every Route uses `rememberConsentLauncher`, `rememberTrashMessages` and (grid, viewer) `rememberImageSharer`. `MediaSyncer(source, dao, stateStore, accessRepository, trashDao)` is the constructor order in every test. `FakeTrashRepository.trashed` / `trashedByVeil` / `completed` are the fixtures used by the data, coordinator and ViewModel tests.

**Known risks to watch while executing**
- **Trashed thumbnails:** `loadThumbnail` on a trashed item's URI is expected to work for the app that can see it (direct ID access), but if the bin shows broken-image icons on the device, raise it at Checkpoint D rather than working around it.
- **Huge bins:** Restore all / Empty bin build one request with every URI. Thousands of URIs could exceed Binder limits. Splitting would mean one system dialog per chunk without MANAGE_MEDIA, so it isn't done in M2.
- **Room `@Transaction` default method in an interface DAO** (`toggleFavorites`): Room's KSP processor supports it. If it doesn't compile, move just that method into an `abstract class FavoritesDao` with `@Transaction open suspend fun`.
- **BackHandler under NavDisplay:** the selection's `BackHandler` is registered after NavDisplay's handler and should win. Device check row 4 confirms it.
- **WorkManager timing:** Doze can delay the worker well past 5 minutes; that's accepted by the spec, and the on-open path covers it.
- **KSP snapshot error:** "Number of loaded files in snapshots differs" → delete `<module>/build/kspCaches` and `<module>/build/generated/ksp`, rerun.

---

## Amendments from the Phase A code review (applied 2026-12-10)

The Phase A code differs from Tasks 3–7 above in these reviewed ways (the code is the source of truth):

- **The ID-reuse guard covers every path that can delete.** `MediaSyncer.forgetLogsOfChangedVolumes(mounted, previous)` runs first in both `sync()` and `refresh()`. For each mounted volume whose stored cursor is missing or has another version, it forgets that volume's `trash_log` entries. Without this, a worker in a fresh process, where no `sync()` had run, could auto-empty a reused ID after a MediaStore rebuild. `refresh()` reads the sync state but never writes it.
- **`refresh()` hides rows on volumes that aren't mounted** (`isAvailable = 0`). They used to be skipped, which left them in the bin queries.
- **`RoomTrashRepository.complete()` runs under `NonCancellable`** and never throws (re-read and log are both guarded). An approved request has already changed MediaStore, so a cleared ViewModel must not skip its bookkeeping. **`request()` returns null when MediaStore refuses to build the request** (logged), and the `TrashRepository` KDoc says so.
- **`AutoEmptyWorker` gives up after 3 attempts** (`Result.success()` without clearing `leftAt`). A silently blocked launch no longer retries forever, and the on-open path finishes the job.
- **`RoomMediaRepository.urisOf`** is one query (newest first across the whole selection), the same parameter-limit assumption as `toggleFavorites`.
- **Extra tests:**
  - `MediaSyncerTest`: refresh after a version change, a volume without a cursor, an unmounted volume, partial access keeping favorites.
  - `RoomTrashRepositoryTest`: approved restore and delete, a failed re-read, a failed request build.
  - `AutoEmptyWorkerTest`: a refused send, the attempt cap.
  - `WorkManagerAutoEmptySchedulerTest`: checks the initial delay.
- **Deferred:**
  - `requestAutoEmpty()` returns null both for "nothing to empty" and "couldn't check". The worker then clears `leftAt`, so that round is dropped (safe).
  - A picture Veil trashed, then restored and re-trashed elsewhere while Veil was away, stays logged. This goes with the M3 fingerprint.
  - Log rows on an SD card that is unmounted during a MediaStore rebuild escape the guard (needs unmount + rebuild + ID collision). The M3 fingerprint covers this too.
  - A volume whose sync keeps failing never gets a cursor, so its log is cleared every time. This is safe and goes with "keep the old cursor after a transient failure".
  - Dedupe the `SQL_CHUNK` / `PAGE_SIZE` constants.
  - `Clock` in `toggleFavorites`.
  - `MediaDao.addFavorite` is now only used by tests.
- **For Phase B:** `complete()` and `requestAutoEmpty()` take the syncer mutex, so they can wait behind a long first scan. Never block the UI on them.

## Amendments from the Phase B code review (applied 2026-12-10)

- **Share is capped and can't crash.** `Context.shareImages` returns `ShareResult { SHARED, NOTHING, TOO_MANY, FAILED }`:
  - An empty list starts nothing.
  - More than `MAX_SHARE_COUNT` (500) pictures are refused before the Sharesheet. Every URI travels three times in one Binder transaction, so thousands of them would throw `TransactionTooLargeException`.
  - `ActivityNotFoundException` and any other `RuntimeException` are logged and turn into `FAILED`.
  - `rememberImageSharer` shows the new `share_too_many` plural or `share_no_app`.
  - The ClipData is labelled `image/*` (not `text/uri-list`).
- **`TrashActions` stays busy until `completeConsent` has finished** (`busy` is reset in a `finally`). Completion can wait behind the syncer mutex, and until then a second tap must not build a duplicate request.
- **`AutoEmptyCoordinator` guards `foreground` and the publish of `pending` with one lock.** If the app left between "still in the foreground?" and the publish, a stale request could launch on the next return without a fresh re-read.
- **Extra tests:**
  - `ShareImagesTest`: clip MIME, nothing, too many, shared, failed.
  - `TrashActionsTest`: restore and delete messages, waiting for completion, a null build frees busy.
  - `AutoEmptyCoordinatorTest`: declined, a result without `take`, leaving during the re-read, the scheduler wiring.
  - `MediaSyncObserverTest`: stop stops listening.
  - `FakeTrashRepository` gained `onRequestAutoEmpty` / `onComplete` hooks.
- **For Phase C (applied in Tasks 11–13):** clear the selection as soon as `ConsentResult(granted = true)` arrives. The message still waits for completion, because Undo needs the re-read state.
- **Deferred:**
  - Two auto-empty dialogs can stack (leave with the dialog up, return after 5 minutes). Overwriting `inFlight` is benign. Refusing instead could block auto-empty for the rest of the process if a result were never delivered.
  - The on-open auto-empty dialog can stack on a user's own trash dialog. Watch for it in the device check.
  - Process death while a dialog is up loses the snackbar and `complete()`. The ON_START sync reconciles the index.
  - Back-to-back ON_STARTs queue cheap incremental syncs behind a long one.
  - ProcessLifecycleOwner's ON_STOP comes about 700 ms after pause, so swiping Veil away instantly may not record `leftAt` (safe: the bin is kept).
  - Snackbars and their Undo are cancelled by rotation or navigation (Route scope).
  - Undo is ignored while another request is in flight.
  - A `LaunchConsent` buffered while its Route isn't composed launches when it comes back.

## Amendments from the Phase C code review (applied 2026-12-10)

The Phase C code differs from Tasks 10–14 above in these reviewed ways (the code is the source of truth):

- **The selection bar keeps the title bar's height.** `SelectionTopBar` is a `LargeTopAppBar` that takes the screen's `scrollBehavior`, and Grid and Bin pass the same one to both bars. Swapping the 152 dp large bar for a 64 dp bar moved the grid 88 dp under the finger, so one long press selected about a row more. The gesture also ignores moves until the finger has gone past `touchSlop`.
- **The drag hit-tests photo cells only.** `DragSelectState(indexAt: (Offset, photosOnly) -> Int?)`: `start()` uses all items, `refresh()` only `contentType == PHOTO_CONTENT_TYPE`. A pinned date header has a lower index than the photos under it and used to pull in its whole section. `rememberDragToSelect` became `rememberDragSelectState(...)` plus a plain `Modifier.dragToSelect(...)`, which clears the lint warning `ModifierFactoryExtensionFunction`.
- **`PhotoGrid` no longer rebuilds every interval on each selection change.** `keyOf` is remembered, and selection and callbacks are read through `rememberUpdatedState` inside the cells. The unused `contentPadding` was removed. A new `tapSelects` parameter gives Bin photos Select/Deselect labels.
- **Grid selection rules:**
  - Share keeps the selection when it is over `MAX_SHARE_COUNT`.
  - Favorite and Share capture the IDs and clear synchronously, so a double tap is a no-op.
  - An approved consent clears the selection only when it came from Delete (`clearSelectionOnApproval`), so an approved Undo never clears a new selection.
- **Bin tile:** shows its count under the title like the other tiles. The badge is decorative (`clearAndSetSemantics`) and capped at "999+". The unchecked selection mark has a scrim.
- **Extra tests:**
  - `DragToSelectTest`: header long press, drag range, pinned header, `end()`.
  - `GridViewModelTest`: share over the cap, double Favorite, double Delete, selection cleared before completion, Undo keeps a new selection.
  - `BinViewModelTest`: approved delete forever.
- **Deferred:**
  - A stale selection (photos deleted elsewhere) isn't pruned. A request on only-gone IDs is silently a no-op.
  - Deleting the last photo in the viewer closes it before Undo is usable.
  - Selection survives switching Home tabs.
  - Placeholder rows passed during fast auto-scroll aren't added.
  - The auto-scroll loop keeps requesting frames at the list ends.
  - No `PhotoCell` preview.
  - A double tap on viewer Share opens two Sharesheets.
  - Share over the cap still queries every URI just to show the cap message.
- **Extra device checks for Task 15:**
  - Long-press at the top of Photos with the title expanded: the grid doesn't move and exactly 1 photo is selected.
  - Drag up over the pinned date header: rows are added one at a time.
  - A drag with auto-scroll stays smooth on a large library.
  - Back while selecting clears the selection.
  - Deleting the last photo in the viewer closes it (Undo isn't reachable; known).

## Device verification (Task 15, 2026-12-10, emulator-5554, API 37)

- **Static checks:** `ktlintCheck`, `:domain:test` (16), `:data:testDebugUnitTest` (63), `:app:testDebugUnitTest` (108), `:app:lintDebug` (0 errors, 1 warning: newer Gradle available) and `:app:assembleDebug` are all green.
- **Device table:**
  - Rows 1–19 pass, row 20 (TalkBack "Select" action) is partial, and nothing failed. There were no crashes, ANRs or "Background activity launch blocked" messages.
  - The M1 → M2 install migrated the database (1 → 2) and kept the favorite.
  - Auto-empty only ever deleted Veil-trashed items. The worker ran silently with MANAGE_MEDIA. The on-open dialog appeared from both Veil and Veil Keys.
  - All of the Phase C extra checks pass.
- **Phase B checks:**
  - Launching the system consent dialog doesn't trigger ON_STOP: no job is enqueued and `leftAt` stays unset.
  - The on-open auto-empty dialog does stack on a user's own pending trash dialog. Each resolves independently and correctly (deferred, cosmetic).
- **Corrections to the checklist:**
  - Row 14 used `adb shell content update … --bind is_trashed:i:1`, because the Files app had no trash action.
  - Row 15's forced run needs the namespace on API 37: `adb shell cmd jobscheduler run -f -n androidx.work.systemjobscheduler com.syes.mgalery <jobId>`.
- **Not verified:**
  - Row 20 needs a manual TalkBack check (adb can't drive TalkBack's actions menu).
  - Drive delivery in row 5 (no account on the emulator). Messages received 1 and 3 images.
- **Observations, deferred:**
  - Batch Favorite gives no feedback (no snackbar or icon change), so un-favoriting an all-favorite selection is invisible.
  - The bin hint "Emptied when you leave Veil" also shows when the bin only holds other apps' items, which are never auto-emptied.
  - Deleting the last photo of a folder in the viewer lands on the empty folder instead of Albums.
  - Restore all has no in-app confirmation, by design (it's undoable), and also restores items other apps trashed.
  - The first drag with auto-scroll over uncached thumbnails janks on the emulator (38 % janky frames vs 3 % when cached), most likely thumbnail decoding.

