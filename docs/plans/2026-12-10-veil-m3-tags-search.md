# Veil M3 — Tags & Search Implementation Plan

> **For agentic workers:** Use `mobiai-mobile-executing-plans-with-subagents` (recommended) or `mobiai-mobile-executing-plans` to implement this plan task-by-task. Steps use checkbox syntax for tracking. **Never run `git commit`/`git push`** — at each checkpoint, stop and tell the user the changes are ready for them to commit. New files are staged with `git add <exact paths>` (never `git add -A`); modified tracked files are not staged. After every task run `./gradlew ktlintFormat` then `./gradlew ktlintCheck` and fix leftovers by hand (never suppress rules or edit `.editorconfig`; code lines stay within 100 characters).
>
> **Tooling in this environment:** run Gradle through the `mcp__ide-tools__studio_gradle_build` tool (`commandLine` = the tasks below, without `./gradlew`); `./gradlew` from the IDE shell times out. Run plain shell commands (git, rm, adb) with `pty: false`. If KSP fails with "Number of loaded files in snapshots differs", delete `<module>/build/kspCaches` and `<module>/build/generated/ksp` and rerun; if that doesn't help, run `:<module>:clean` or one build with `-Pksp.incremental=false`.

**Goal:** Per-row fingerprints so app-local data can never attach to another picture (and the two M2 auto-empty gaps close), then regular tags end to end: the Tag picker sheet for 1..n photos with inline create, the Tag action in the selection bar and the viewer, tag chips in Details, the Search tab (AND, newest first) and the Tag manager.

**Architecture:** `:data` gets a `fingerprint` column and a fingerprint-aware `MediaDao.store()` that the syncer uses (Room v3), a trash-log expiry check, then `tags` / `media_tags` with the seeded built-in "Private" tag (Room v4), a `TagDao`, `RoomTagRepository`, and the AND search query behind a new `MediaFilter.Tagged`. `:domain` gets the `Tag` model, the pure `TagNamePolicy`, `TagCheck` (all / some / none), `TagRepository` and the tag use cases. `:app` adds the Tag picker bottom-sheet entries, the Search tab in Home, the Tag manager screen, and the Tag / Tags entry points in Grid, Viewer and Details.

**Tech Stack:** Kotlin 2.5.0, AGP 9.5.3, KSP 2.3.15, Hilt 2.61, Room 2.8.5 (AutoMigration + `AutoMigrationSpec`), Paging 3.5.3, Compose BOM 2026.12.00 / Material 3 1.5.0, Navigation 3 1.2.2, Robolectric 4.18.1. **No new dependencies.**

**Platform:** Android (minSdk 35, target 37, compileSdk 37.1)

**Spec:** `docs/designs/2026-12-09-veil-gallery-design.md` (M3 row of §9; §3.3, §3.4 for schema constraints, §4.2–4.4, §5.2, §6.2–6.3, §7, §8). Deferred items: `veil-deferred-review-items` memory (fingerprint before M3, two M2 auto-empty gaps).

---

## Decisions that need your OK before execution

1. **Fingerprint = `"<size>:<width>x<height>"` of the file, stored per `media` row.** What MediaStore exposes was checked against each candidate:
   - `RELATIVE_PATH` / `DISPLAY_NAME` change on every rename or move, and moving to the bin renames the file (`.trashed-…`).
   - `DATE_TAKEN` is re-derived from EXIF by the scanner after a rebuild, so it can differ from what the inserting app wrote (screenshots, app saves). It is also null for many files.
   - `DATE_ADDED` / `DATE_MODIFIED` are reset or re-read when MediaStore rebuilds.
   - `DOCUMENT_ID` / `INSTANCE_ID` come from XMP metadata and are null for most camera photos and screenshots.
   - `OWNER_PACKAGE_NAME` doesn't identify a file and is lost on a rebuild.

   Size and pixel dimensions come from the file's bytes, so they survive renames, moves, trash/restore and a rebuild, and two different photos almost never share all three. No new MediaStore column is read: `MediaRow` already has them.
2. **The fingerprint is only compared when the IDs can't be trusted.** That is a volume whose stored cursor doesn't have the current MediaStore version: rebuilt, never synced, or last sync failed. This is the same rule M2 uses for the trash log. There, an indexed ID with another fingerprint is **delete-then-insert**, so favorites, trash-log entries and tags cascade instead of moving to the new picture. Normal syncs never compare: an edit made by another app (crop, rotate) keeps the picture's tags. An ID that comes back **on another volume** is always another picture, so it is delete-then-insert on every sync.
3. **Both M2 auto-empty gaps close:**
   - **Re-trashed elsewhere while Veil was away.** `trash_log` now stores the `DATE_EXPIRES` seen when Veil logged the trash. MediaStore sets a new expiry on every trash, so `pruneStale()` drops entries whose picture has another expiry, and `trashedByVeil()` also requires the match.
   - **SD card unmounted during a rebuild.** The row that reuses the ID on the primary volume has another volume, so the old row (and its log entry) is deleted before the new picture is written.

   M2's "forget a volume's log on a version change" stays as a second, conservative guard.
4. **No carry-over after a rebuild (flagged for M4).** A picture whose `_ID` changes in a MediaStore rebuild loses its favorite and tags, as it does today: the old ID is gone, and the new one is indexed fresh. Matching new IDs to old rows by fingerprint is left out of M3. In M4 it matters, because a private photo would lose its private tag and become visible. M4's plan must decide on carry-over or a "rebuild happened" lock-down. minSdk 35 MediaStore also backs up the next row ID and restores IDs, which makes reuse rare.
5. **Two schema versions in this milestone.** v3 holds the fingerprint and the trash-log expiry (Task 1, before any tag table exists). v4 holds `tags`, `media_tags` and the seeded built-in "Private" tag, `id = 1` (Task 3).
   - Both are Room `AutoMigration`s whose `AutoMigrationSpec.onPostMigrate` fills the fingerprints, copies expiries and seeds the tag.
   - A fresh database is seeded by a `RoomDatabase.Callback` (`VeilDatabase.SeedCallback`) that every builder adds.
   - On a device the upgrade is 2 → 3 → 4 in one launch. Migration tests build v1, v2 and v3 from the exported JSON.
6. **Tag names (`TagNamePolicy`).**
   - Names are trimmed and must be 1–40 Unicode code points.
   - Names are unique ignoring case, checked against **all** tags (private included) plus the reserved "Private".
   - The `UNIQUE … COLLATE NOCASE` index is the safety net: it only folds ASCII, and the policy is stricter. A create or rename that loses a race to the index reports "already exists".
7. **M3 is regular-tags-only in the UI.** The picker, Search chips and the Tag manager list `TagScope.REGULAR`. The built-in "Private" exists but isn't shown, and assigning or filtering private tags is M4.
   - Every query that shows, counts or searches pictures uses the shared `VISIBLE` fragment, now in `db/Visibility.kt`, so M4 adds the strict private rule in one place.
   - Tag counts and search use it too.
8. **Tag picker = tri-state rows for 1..n photos, applied on tap.** Each regular tag shows ☑ (all selected photos have it), ▣ (some) or ☐ (none).
   - A tap on ▣ or ☐ gives the tag to every photo. A tap on ☑ removes it from every photo.
   - Each tap is one Room statement, and there is no Apply button: the sheet can be dismissed at any moment (swipe, Back, scrim), and staged edits would then be silently lost or silently saved.
   - Inline create: typing filters the list. When no listed tag matches exactly, a "Create “name”" row appears (IME Done does the same). It creates a regular tag and assigns it to every photo.
   - Invalid or duplicate names show an inline error under the field (spec §7) that clears when the text changes.
9. **Entry points.**
   - The selection bar gains **Tag** (order Share · Tag · Favorite · Delete). It ends the selection and opens the picker sheet, like Share and Favorite end it: every tap in the sheet is already applied.
   - The viewer bar gains **Tags** (order Favorite · Share · Tags · Details · Delete).
   - The picker is a Nav3 bottom-sheet entry like Details. There are two keys so the status-bar icons suit what's underneath: `TagPickerKey(mediaIds)` over the grid, `ViewerTagsKey(mediaId)` over the black viewer.
   - The **Details sheet shows read-only tag chips**. Editing stays on the viewer's Tags action, so no sheet opens on top of another.
10. **Search is Home's third tab.**
    - A filter field narrows the chips (case-insensitive "contains"). Selected chips stay visible and come first.
    - Chips are multi-select with AND. Results are newest first, in the shared photo grid without date headers.
    - A tap opens the viewer **over the search results** (`AlbumRef.Tagged` → `MediaFilter.Tagged`), so swipe, delete, favorite and tags work there. A photo that loses a selected tag drops out live.
    - A tag deleted in the Tag manager leaves the selection.
    - Search results have no multi-select in M3. The search state survives tab switches and rotation, but not process death.
11. **Tag manager from ⋮ "Tags"** (menu order Recycle bin · Tags · Settings).
    - It lists regular tags with their visible-photo counts.
    - **Rename** opens a dialog with an inline error; a case-only rename is allowed.
    - **Delete** confirms with the count. The photos stay; only the tag goes.
    - Built-in tags never offer rename or delete: refused in the domain, in SQL (`isBuiltIn = 0`) and in the UI (spec §7).
    - No "New tag" button: creating lives in the picker (spec §6.3 lists rename, delete and counts only).
12. **Tests** (spec §8):
    - Domain: `TagNamePolicy`, `TagCheck` and the tag use cases.
    - Data (Robolectric): fingerprint store, syncer reuse cases, both auto-empty gaps, `TagDao`, `RoomTagRepository`, an AND-search parity test against a Kotlin reference of the rule, `positionOf` in a search, and migrations 2 → 3 and 3 → 4 (plus 1 → latest).
    - App: ViewModel tests for the picker, Search, the Tag manager, the Grid Tag action, the Viewer Tags action and the Details chips.
    - As in M2, Compose UI tests are replaced by the device checklist (Task 10).
13. **Out of M3:** private tags in any UI, lock / unlock and the strict filter, Veil Keys (M4), carry-over after a rebuild (Decision 4), multi-select in search results, and creating a tag from the Tag manager.

---

## File map

| Path | Action | Responsibility |
|---|---|---|
| `data/.../db/Entities.kt` | Modify | `fingerprint`, `MediaIdentity`, `mediaFingerprint()`, trash-log expiry, `TagEntity`, `MediaTagEntity`, count rows |
| `data/.../db/Visibility.kt` | Create | Shared `VISIBLE` fragment (M4 extends it) |
| `data/.../db/MediaDao.kt` | Modify | `identities`, fingerprint-aware `store`, AND search, `countBeforeTagged`, `matchesTags` |
| `data/.../db/TrashDao.kt` | Modify | Expiry-checked `log`, `trashedByVeil`, `pruneStale` |
| `data/.../db/TagDao.kt` | Create | Tags, counts, assignments |
| `data/.../db/VeilDatabase.kt` | Modify | v3 and v4 auto-migrations, specs, seed callback |
| `data/schemas/.../3.json`, `4.json` | Generated | Room schemas (stage them) |
| `data/.../sync/MediaStoreSource.kt`, `sync/MediaSyncer.kt` | Modify | Fingerprint on rows; verify untrusted volumes |
| `data/.../tag/RoomTagRepository.kt` | Create | `TagRepository` over `TagDao` |
| `data/.../media/RoomMediaRepository.kt` | Modify | `MediaFilter.Tagged` paging and position |
| `data/.../di/DataModule.kt` | Modify | Seed callback, `TagDao`, `TagRepository` binding |
| `data/src/test/...` | Create/Modify | Fixtures, DAO, syncer, migration, tag, search, repository tests |
| `domain/.../model/Tag.kt` | Create | `Tag`, `TagWithCount`, `TagScope`, `TagCheck`, `TagNameError`, `TagEditResult` |
| `domain/.../model/Media.kt` | Modify | `MediaFilter.Tagged` |
| `domain/.../policy/TagNamePolicy.kt` | Create | Name rules |
| `domain/.../repository/TagRepository.kt` | Create | Contract |
| `domain/.../usecase/tag/TagUseCases.kt` | Create | Observe / create / rename / delete / assign / remove / search |
| `domain/src/testFixtures/.../FakeTagRepository.kt` | Create | Shared fake |
| `domain/src/testFixtures/.../FakeMediaRepository.kt` | Modify | `Tagged` filter |
| `domain/src/test/...` | Create | Policy, `TagCheck`, use-case tests |
| `app/src/main/res/values/strings.xml` | Modify | M3 strings |
| `app/.../designsystem/component/{TagLabel,OverflowMenu}.kt` | Create/Modify | Read-only tag label; ⋮ Tags |
| `app/.../feature/tags/{TagNameErrorText,TagPickerContract,TagPickerViewModel,TagPickerSheet}.kt` | Create | Tag picker sheet |
| `app/.../feature/tags/{TagManagerContract,TagManagerViewModel,TagManagerScreen}.kt` | Create | Tag manager |
| `app/.../feature/search/{SearchContract,SearchViewModel,SearchScreen}.kt` | Create | Search tab |
| `app/.../feature/grid/{GridContract,GridViewModel,GridScreen}.kt` | Modify | Tag action |
| `app/.../feature/viewer/{ViewerContract,ViewerViewModel,ViewerScreen}.kt` | Modify | Tags action |
| `app/.../feature/details/{DetailsContract,DetailsViewModel,DetailsSheet}.kt` | Modify | Tag chips |
| `app/.../feature/home/HomeScreen.kt` | Modify | Search tab, menu and picker wiring |
| `app/.../navigation/{VeilKeys,VeilNavigation}.kt` | Modify | `AlbumRef.Tagged`, `TagPickerKey`, `ViewerTagsKey`, `TagsKey` |
| `app/src/test/...` | Create/Modify | ViewModel tests |

Phases end with a build and a **user checkpoint**:
- **A** — data + domain, fingerprint first (Tasks 1–4).
- **B** — screens + navigation (Tasks 5–9).
- **C** — verification (Task 10).

There is no app-infrastructure phase: M3 needs no lifecycle, consent or DI work in `:app`, and the shared tag UI pieces are created in Task 5 with their first user.

---

## Phase A — Data and domain

### Task 1: Per-row fingerprint and trash identity (Room v3)

Lands before any tag table. Closes the deferred "per-row fingerprint" item and both M2 auto-empty gaps.

**Files:**
- Modify: `data/src/main/kotlin/com/syes/mgalery/data/db/Entities.kt`, `data/.../db/MediaDao.kt`, `data/.../db/TrashDao.kt`, `data/.../db/VeilDatabase.kt`, `data/.../sync/MediaStoreSource.kt`, `data/.../sync/MediaSyncer.kt`
- Generated: `data/schemas/com.syes.mgalery.data.db.VeilDatabase/3.json`
- Test (modify): `data/src/test/kotlin/com/syes/mgalery/data/testing/Fixtures.kt`, `data/src/test/.../db/MediaDaoTest.kt`, `data/src/test/.../db/TrashDaoTest.kt`, `data/src/test/.../sync/MediaSyncerTest.kt`, `data/src/test/.../db/VeilDatabaseMigrationTest.kt`

- [ ] **Step 1: Fixtures** — in `data/src/test/kotlin/com/syes/mgalery/data/testing/Fixtures.kt` replace `mediaEntity` and `mediaRow` (add `import com.syes.mgalery.data.db.mediaFingerprint`):

```kotlin
fun mediaEntity(
    id: Long,
    sortKey: Long = id * 1_000,
    bucketId: Long = 1,
    bucketName: String = "Camera",
    isTrashed: Boolean = false,
    isAvailable: Boolean = true,
    volumeName: String = PRIMARY,
    size: Long = 1_000,
) = MediaEntity(
    id = id,
    volumeName = volumeName,
    uri = "content://media/$volumeName/images/media/$id",
    name = "IMG_$id.jpg",
    dateTaken = sortKey,
    dateAdded = sortKey / 1_000,
    sortKey = sortKey,
    size = size,
    width = 4_000,
    height = 3_000,
    mimeType = "image/jpeg",
    bucketId = bucketId,
    bucketName = bucketName,
    relativePath = "DCIM/Camera/",
    orientation = 0,
    isTrashed = isTrashed,
    dateExpires = null,
    isAvailable = isAvailable,
    fingerprint = mediaFingerprint(size, 4_000, 3_000),
)

fun mediaRow(
    id: Long,
    generation: Long = id,
    volumeName: String = PRIMARY,
    isTrashed: Boolean = false,
    size: Long = 1_000,
    dateExpires: Long? = null,
) = MediaRow(
    id = id,
    volumeName = volumeName,
    uri = "content://media/$volumeName/images/media/$id",
    name = "IMG_$id.jpg",
    dateTaken = id * 1_000,
    dateAdded = id,
    size = size,
    width = 4_000,
    height = 3_000,
    mimeType = "image/jpeg",
    bucketId = 1,
    bucketName = "Camera",
    relativePath = "DCIM/Camera/",
    orientation = 0,
    isTrashed = isTrashed,
    dateExpires = dateExpires,
    generation = generation,
)
```

- [ ] **Step 2: Write the failing tests**

Append to `MediaDaoTest` (`mediaFingerprint` is in the same package; no new imports):

```kotlin
    @Test
    fun `store replaces a reused ID with another fingerprint and drops its favorite`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.store(listOf(mediaEntity(1, size = 2_000)), verify = true)

        assertFalse(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `store keeps the app data of the same picture`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.store(
            listOf(mediaEntity(1, isTrashed = true).copy(name = "renamed.jpg")),
            verify = true,
        )

        assertTrue(dao.isFavorite(1))
        assertEquals("renamed.jpg", dao.get(1)?.name)
    }

    @Test
    fun `store without verification keeps app data across an edit`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.store(listOf(mediaEntity(1, size = 2_000)), verify = false)

        assertTrue(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `store treats an ID on another volume as another picture`() = runTest {
        dao.upsert(listOf(mediaEntity(1, volumeName = "1234-5678")))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.store(listOf(mediaEntity(1)), verify = false)

        assertFalse(dao.isFavorite(1))
        assertEquals("external_primary", dao.get(1)?.volumeName)
    }
```

In `TrashDaoTest`, rename the call in `restored pictures leave the log and deleted ones cascade` from `trashDao.pruneRestored()` to `trashDao.pruneStale()`, and append:

```kotlin
    @Test
    fun `a picture trashed again elsewhere leaves the log`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true).copy(dateExpires = 100)))
        trashDao.log(listOf(1), now = 7)
        // Restored and trashed again by another app: MediaStore sets a new expiry.
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true).copy(dateExpires = 200)))

        assertEquals(emptyList<Long>(), trashDao.trashedByVeil().map { it.id })
        trashDao.pruneStale()
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `Veil trashing a picture again refreshes its log entry`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true).copy(dateExpires = 100)))
        trashDao.log(listOf(1), now = 7)
        mediaDao.upsert(listOf(mediaEntity(1, isTrashed = true).copy(dateExpires = 200)))

        trashDao.log(listOf(1), now = 8)

        assertEquals(listOf(1L), trashDao.trashedByVeil().map { it.id })
    }
```

Append to `MediaSyncerTest` (add `import com.syes.mgalery.data.db.mediaFingerprint`):

```kotlin
    @Test
    fun `an ID reused after a MediaStore rebuild drops the old picture's favorite`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        // The rebuilt MediaStore gives ID 1 to another file.
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(1, size = 2_000))

        syncer.sync()

        assertFalse(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `the same picture keeps its favorite across a MediaStore rebuild`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        source.mounted[PRIMARY] = "v2"

        syncer.sync()

        assertTrue(dao.isFavorite(1))
    }

    @Test
    fun `an edit by another app keeps the picture's favorite`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        source.add(mediaRow(1, generation = 10, size = 2_000))

        syncer.sync()

        assertTrue(dao.isFavorite(1))
        assertEquals(mediaFingerprint(2_000, 4_000, 3_000), dao.get(1)?.fingerprint)
    }

    @Test
    fun `refresh after a rebuild drops the app data of a reused ID`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(1, size = 2_000))

        assertTrue(syncer.refresh(listOf(1)))

        assertFalse(dao.isFavorite(1))
    }

    @Test
    fun `an ID reused on another volume while a card was out drops its trash log`() = runTest {
        source.mounted["1234-5678"] = "s1"
        source.add(mediaRow(2, volumeName = "1234-5678", isTrashed = true))
        syncer.sync()
        trashDao.log(listOf(2), now = 0)
        // The card is unmounted, then a rebuilt MediaStore gives ID 2 to a picture on primary.
        source.mounted.remove("1234-5678")
        source.mounted[PRIMARY] = "v2"
        source.add(mediaRow(2, isTrashed = true))

        syncer.sync()

        assertEquals(PRIMARY, dao.get(2)?.volumeName)
        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }

    @Test
    fun `a picture trashed again elsewhere while Veil was away leaves the trash log`() = runTest {
        source.add(mediaRow(1, isTrashed = true, dateExpires = 100))
        syncer.sync()
        trashDao.log(listOf(1), now = 0)
        // Restored and trashed again by another app: MediaStore sets a new expiry.
        source.add(mediaRow(1, generation = 10, isTrashed = true, dateExpires = 200))

        syncer.sync()

        assertEquals(emptyList<Long>(), trashDao.loggedIds())
    }
```

Replace `data/src/test/kotlin/com/syes/mgalery/data/db/VeilDatabaseMigrationTest.kt` (generalised to any exported version; the v1 test now migrates to the latest version):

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
    fun `version 1 migrates to the latest keeping pictures and favorites`() = runTest {
        createDatabase(version = 1) {
            execSQL(insertMedia(id = 1))
            execSQL("INSERT INTO favorites (mediaId, addedAt) VALUES (1, 0)")
        }

        withLatest { db ->
            assertNotNull(db.mediaDao().get(1))
            assertTrue(db.mediaDao().isFavorite(1))
            db.mediaDao().upsert(listOf(mediaEntity(2, isTrashed = true)))
            db.trashDao().log(listOf(2), now = 1)
            assertEquals(listOf(2L), db.trashDao().loggedIds())
        }
    }

    @Test
    fun `version 2 migrates to 3 with fingerprints and the logged trash expiry`() = runTest {
        createDatabase(version = 2) {
            execSQL(insertMedia(id = 1))
            execSQL(insertMedia(id = 2, isTrashed = true, dateExpires = 1_700))
            execSQL("INSERT INTO favorites (mediaId, addedAt) VALUES (1, 0)")
            execSQL("INSERT INTO trash_log (mediaId, trashedAt) VALUES (2, 5)")
        }

        withLatest { db ->
            assertEquals(
                mediaFingerprint(1_000, 4_000, 3_000),
                db.mediaDao().get(1)?.fingerprint,
            )
            assertTrue(db.mediaDao().isFavorite(1))
            // Auto-empty still trusts the entry: its expiry was copied from the picture.
            assertEquals(listOf(2L), db.trashDao().trashedByVeil().map { it.id })
        }
    }

    private suspend fun withLatest(block: suspend (VeilDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, VeilDatabase::class.java, NAME)
            .allowMainThreadQueries()
            .build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    /**
     * Creates the database exactly as exported in schemas/…/[version].json (what
     * `MigrationTestHelper` would do from assets, which local Robolectric tests don't get), then
     * runs [fill] on it.
     */
    private fun createDatabase(version: Int, fill: SQLiteDatabase.() -> Unit) {
        val file = context.getDatabasePath(NAME)
        file.parentFile?.mkdirs()
        // Unit tests run with the module directory as the working directory.
        val schema = JSONObject(File("$SCHEMAS/$version.json").readText())
            .getJSONObject("database")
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
            db.fill()
            db.version = version
        }
    }

    /** A `media` row valid in every schema version (later columns have defaults). */
    private fun insertMedia(id: Long, isTrashed: Boolean = false, dateExpires: Long? = null) =
        "INSERT INTO media (id, volumeName, uri, name, dateTaken, dateAdded, sortKey, size, " +
            "width, height, mimeType, bucketId, bucketName, relativePath, orientation, " +
            "isTrashed, dateExpires, isAvailable) VALUES ($id, 'external_primary', " +
            "'content://media/external_primary/images/media/$id', 'IMG_$id.jpg', 1000, 1, " +
            "1000, 1000, 4000, 3000, 'image/jpeg', 1, 'Camera', 'DCIM/Camera/', 0, " +
            "${if (isTrashed) 1 else 0}, ${dateExpires ?: "NULL"}, 1)"

    private companion object {
        const val NAME = "migration-test.db"
        const val SCHEMAS = "schemas/com.syes.mgalery.data.db.VeilDatabase"
        const val TABLE_PLACEHOLDER = "\${TABLE_NAME}"
    }
}
```

- [ ] **Step 3: Run them to verify they fail**

Run (Gradle tool): `:data:testDebugUnitTest --tests "com.syes.mgalery.data.db.*" --tests "com.syes.mgalery.data.sync.MediaSyncerTest"`
Expected: FAIL to compile: `fingerprint`, `mediaFingerprint`, `store`, `pruneStale` unresolved.

- [ ] **Step 4: Entities** — in `data/src/main/kotlin/com/syes/mgalery/data/db/Entities.kt`:

Add `import androidx.room.ColumnInfo`. In `MediaEntity`, add after `isAvailable`:

```kotlin
    /**
     * [mediaFingerprint] of the file. Tells the same picture from another one that reuses its
     * MediaStore ID after a rebuild (the sync compares it only when the ID can't be trusted).
     */
    @ColumnInfo(defaultValue = "")
    val fingerprint: String,
```

Replace `TrashLogEntity` with:

```kotlin
/**
 * Pictures Veil itself moved to the bin: the only ones auto-empty may delete (spec §3.2).
 * Written after MediaStore confirms the trash, pruned once a picture leaves the bin. [dateExpires]
 * is MediaStore's expiry when Veil logged it: MediaStore sets a new one on every trash, so a
 * picture another app restored and trashed again no longer matches and is never auto-emptied.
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
data class TrashLogEntity(
    @PrimaryKey val mediaId: Long,
    val trashedAt: Long,
    val dateExpires: Long? = null,
)
```

Append at the end of the file:

```kotlin
/** What the sync compares to tell a reused MediaStore ID from the same picture. */
data class MediaIdentity(val id: Long, val volumeName: String, val fingerprint: String)

/**
 * A picture's identity beyond its MediaStore `_ID`: the file's byte size and pixel size. They
 * survive renames, moves, the trash and a MediaStore rebuild (MediaStore re-reads them from the
 * file), and two different photos almost never share all three. [FINGERPRINT_SQL] must build the
 * same text.
 */
internal fun mediaFingerprint(size: Long, width: Int, height: Int): String =
    "$size:${width}x$height"

/** SQL twin of [mediaFingerprint] over the `media` columns (used by the v3 migration). */
internal const val FINGERPRINT_SQL = "size || ':' || width || 'x' || height"
```

- [ ] **Step 5: Rows carry the fingerprint** — in `data/src/main/kotlin/com/syes/mgalery/data/sync/MediaStoreSource.kt`, add `import com.syes.mgalery.data.db.mediaFingerprint` and in `MediaRow.toEntity()` add after `isAvailable = true,`:

```kotlin
    fingerprint = mediaFingerprint(size, width, height),
```

- [ ] **Step 6: `MediaDao`** — in `data/src/main/kotlin/com/syes/mgalery/data/db/MediaDao.kt`, add after `upsert`:

```kotlin
    @Query("SELECT id, volumeName, fingerprint FROM media WHERE id IN (:ids)")
    suspend fun identities(ids: List<Long>): List<MediaIdentity>

    /**
     * Writes MediaStore rows. A row whose ID is indexed for another volume, or (with [verify])
     * with another fingerprint, is another picture reusing the ID: the old row is deleted first,
     * so its favorite, trash-log entry and tags cascade instead of moving to the new picture.
     * [rows] stay within one sync batch (≤ 500), far below SQLite's parameter limit.
     */
    @Transaction
    suspend fun store(rows: List<MediaEntity>, verify: Boolean) {
        if (rows.isEmpty()) return
        val known = identities(rows.map { it.id }).associateBy { it.id }
        val reused = rows.filter { row ->
            val old = known[row.id] ?: return@filter false
            old.volumeName != row.volumeName || (verify && old.fingerprint != row.fingerprint)
        }
        if (reused.isNotEmpty()) delete(reused.map { it.id })
        upsert(rows)
    }
```

- [ ] **Step 7: `TrashDao`** — replace `data/src/main/kotlin/com/syes/mgalery/data/db/TrashDao.kt`:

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

    /** Auto-empty candidates: in the bin and still in the trash Veil put them in (same expiry). */
    @Query(
        "SELECT m.id, m.uri FROM media m JOIN trash_log t ON t.mediaId = m.id " +
            "WHERE $IN_BIN AND m.dateExpires IS t.dateExpires",
    )
    suspend fun trashedByVeil(): List<MediaUri>

    @Query("SELECT mediaId FROM trash_log ORDER BY mediaId")
    suspend fun loggedIds(): List<Long>

    /**
     * Logs pictures Veil trashed, keeping only those MediaStore reports as trashed, with the
     * expiry MediaStore gave them. Replaces an older entry (Veil trashed the picture again).
     */
    @Query(
        "INSERT OR REPLACE INTO trash_log (mediaId, trashedAt, dateExpires) " +
            "SELECT id, :now, dateExpires FROM media WHERE id IN (:ids) AND isTrashed = 1",
    )
    suspend fun log(ids: List<Long>, now: Long)

    /**
     * Forgets pictures that left the bin (restored here or elsewhere) or were trashed again by
     * another app (another expiry); deleted ones cascade.
     */
    @Query(
        "DELETE FROM trash_log WHERE mediaId IN (SELECT m.id FROM media m " +
            "JOIN trash_log t ON t.mediaId = m.id " +
            "WHERE m.isTrashed = 0 OR m.dateExpires IS NOT t.dateExpires)",
    )
    suspend fun pruneStale()

    /** A new MediaStore version may reuse IDs: drop the volume's entries so none points at another picture. */
    @Query(
        "DELETE FROM trash_log WHERE mediaId IN (SELECT id FROM media WHERE volumeName = :volume)",
    )
    suspend fun forgetVolume(volume: String)
}
```

- [ ] **Step 8: Database v3** — replace `data/src/main/kotlin/com/syes/mgalery/data/db/VeilDatabase.kt`:

```kotlin
package com.syes.mgalery.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [MediaEntity::class, FavoriteEntity::class, TrashLogEntity::class],
    version = 3,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3, spec = VeilDatabase.FingerprintMigration::class),
    ],
)
abstract class VeilDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    abstract fun trashDao(): TrashDao

    /** Fills the v3 columns for rows indexed before: fingerprints, and logged trash expiries. */
    class FingerprintMigration : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL("UPDATE media SET fingerprint = $FINGERPRINT_SQL")
            db.execSQL(
                "UPDATE trash_log SET dateExpires = " +
                    "(SELECT m.dateExpires FROM media m WHERE m.id = trash_log.mediaId)",
            )
        }
    }
}
```

- [ ] **Step 9: Syncer** — replace `data/src/main/kotlin/com/syes/mgalery/data/sync/MediaSyncer.kt`:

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
 * - Never runs without photo access: a revoked grant must not wipe favorites or tags.
 * - Reads the volume's generation before scanning, so changes made during the scan are re-read
 *   next time.
 * - Presence always comes from the compact ID query, never from the scan (a long cross-process
 *   cursor is not a snapshot and can skip rows); rows Room lacks are re-read by ID.
 * - Deletes only what MediaStore no longer has under full access; rows outside a partial
 *   selection or on an unmounted volume are marked unavailable instead.
 * - A volume that fails keeps its rows and gets no cursor (full scan next time); other volumes
 *   still sync.
 * - Keeps app data on the right picture: an indexed ID that comes back on another volume, or with
 *   another fingerprint on a volume whose cursor doesn't vouch for the MediaStore version, is
 *   another picture reusing the ID. Its old row is deleted first, so favorites, trash-log entries
 *   and tags cascade instead of moving. Vouched volumes never compare fingerprints: an edit made
 *   by another app keeps the picture's tags.
 * - Keeps `trash_log` honest: entries of pictures that left the bin or were trashed again
 *   elsewhere (another DATE_EXPIRES) are pruned, and before every sync or refresh a volume's
 *   entries are dropped unless its stored cursor has the current MediaStore version.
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
            forgetLogsOfChangedVolumes(mounted, previous)
            dao.markOtherVolumesUnavailable(mounted.keys.toList())
            val cursors = buildMap {
                for ((volume, version) in mounted) {
                    val cursor = previous.cursors[volume]
                    val plan = SyncPlanner.plan(access, previous.access, cursor, version)
                    val verify = !previous.vouchesFor(volume, version)
                    try {
                        val generation = syncVolume(volume, plan, access, verify)
                        put(volume, VolumeCursor(version, generation))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // No cursor for this volume: it gets a full scan next time. Other volumes still sync.
                        Log.w(TAG, "Sync failed for volume $volume", e)
                    }
                }
            }
            trashDao.pruneStale()
            stateStore.write(SyncState(access, cursors))
        }
    }

    /**
     * Re-reads [ids] right after Veil changed them (trash, restore, delete), so the index doesn't
     * wait for MediaStore's change notification; rows on an unmounted volume are hidden. Returns
     * false when MediaStore can't be read (no access). Throws if a MediaStore query fails.
     */
    suspend fun refresh(ids: Collection<Long>): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val access = accessRepository.access()
            if (access == MediaAccess.NONE) return@withLock false
            val mounted = source.volumes()
            val previous = stateStore.read()
            // Auto-empty runs right after a refresh, possibly in a fresh process: check here too.
            forgetLogsOfChangedVolumes(mounted, previous)
            val byVolume = ids.toList().chunked(SQL_CHUNK)
                .flatMap { dao.volumesOf(it) }
                .groupBy(keySelector = { it.volumeName }, valueTransform = { it.id })
            for ((volume, volumeIds) in byVolume) {
                val version = mounted[volume]
                if (version == null) {
                    // Not readable right now: hide but keep, like sync() does.
                    volumeIds.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
                    continue
                }
                val verify = !previous.vouchesFor(volume, version)
                val found = HashSet<Long>()
                source.scanIds(volume, volumeIds) { rows ->
                    rows.forEach { found += it.id }
                    dao.store(rows.map { it.toEntity() }, verify)
                }
                val gone = volumeIds.filterNot { it in found }
                if (access == MediaAccess.FULL) {
                    gone.chunked(SQL_CHUNK).forEach { dao.delete(it) }
                } else {
                    gone.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
                }
            }
            trashDao.pruneStale()
            true
        }
    }

    /**
     * A new MediaStore version may reuse IDs, so a logged ID could point at a picture Veil never
     * trashed. Only a stored cursor with the current version vouches for a volume's IDs.
     */
    private suspend fun forgetLogsOfChangedVolumes(
        mounted: Map<String, String>,
        previous: SyncState,
    ) {
        for ((volume, version) in mounted) {
            if (!previous.vouchesFor(volume, version)) trashDao.forgetVolume(volume)
        }
    }

    /** Returns the generation to resume from for [volume]. */
    private suspend fun syncVolume(
        volume: String,
        plan: ScanPlan,
        access: MediaAccess,
        verify: Boolean,
    ): Long {
        // Snapshot first: anything that changes while we scan gets a higher generation and is re-read next time.
        val generation = source.generation(volume)
        source.scan(volume, (plan as? ScanPlan.Incremental)?.sinceGeneration) { rows ->
            dao.store(rows.map { it.toEntity() }, verify)
        }
        // A long scan is not a snapshot, so presence always comes from the compact ID query.
        val present = source.ids(volume)
        val indexed = dao.idsIn(volume).toHashSet()
        // In MediaStore but not in Room: skipped by the scan, or the index was reset while cursors survived.
        val notIndexed = present.filterNot { it in indexed }
        if (notIndexed.isNotEmpty()) {
            source.scanIds(volume, notIndexed) { rows ->
                dao.store(rows.map { it.toEntity() }, verify)
            }
        }
        val missing = indexed.filterNot { it in present }
        if (access == MediaAccess.FULL) {
            // Gone from MediaStore: drop the rows (favorites, trash log and tags cascade).
            missing.chunked(SQL_CHUNK).forEach { dao.delete(it) }
            dao.markVolumeAvailable(volume)
        } else {
            // Outside the user's selection: hide but keep, so favorites survive a later "Allow all".
            missing.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
        }
        return generation
    }

    /** Only a stored cursor with the current MediaStore version vouches for a volume's IDs. */
    private fun SyncState.vouchesFor(volume: String, version: String): Boolean =
        cursors[volume]?.version == version

    private companion object {
        const val TAG = "MediaSyncer"

        /** Stays far below SQLite's bound-parameter limit. */
        const val SQL_CHUNK = 500
    }
}
```

- [ ] **Step 10: Run the tests** — Run (Gradle tool): `:data:testDebugUnitTest`
Expected: PASS (every `:data` test, including the 15 new or changed ones). The build exports `data/schemas/com.syes.mgalery.data.db.VeilDatabase/3.json`. Check that its `media.createSql` has ``, `fingerprint` TEXT NOT NULL DEFAULT ''`` and `trash_log` has `` `dateExpires` INTEGER``.

- [ ] **Step 11: ktlint + stage** — Gradle tool: `ktlintFormat ktlintCheck`; then `git add data/schemas/com.syes.mgalery.data.db.VeilDatabase/3.json`.

### Task 2: Domain — tag model, `TagNamePolicy`, `TagRepository` and tag use cases

**Files:**
- Create: `domain/src/main/kotlin/com/syes/mgalery/domain/model/Tag.kt`, `domain/.../policy/TagNamePolicy.kt`, `domain/.../repository/TagRepository.kt`, `domain/.../usecase/tag/TagUseCases.kt`
- Create (fixtures): `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeTagRepository.kt`
- Test: `domain/src/test/kotlin/com/syes/mgalery/domain/policy/TagNamePolicyTest.kt`, `domain/src/test/kotlin/com/syes/mgalery/domain/model/TagCheckTest.kt`, `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/tag/TagUseCasesTest.kt`

- [ ] **Step 1: Write the failing tests**

`domain/src/test/kotlin/com/syes/mgalery/domain/policy/TagNamePolicyTest.kt`
```kotlin
package com.syes.mgalery.domain.policy

import com.syes.mgalery.domain.model.TagNameError
import org.junit.Assert.assertEquals
import org.junit.Test

class TagNamePolicyTest {

    @Test
    fun `the name is trimmed`() {
        assertEquals(
            TagNameCheck.Valid("Beach"),
            TagNamePolicy.validate("  Beach \n", emptyList()),
        )
    }

    @Test
    fun `a blank name is empty`() {
        assertEquals(
            TagNameCheck.Invalid(TagNameError.EMPTY),
            TagNamePolicy.validate("   ", emptyList()),
        )
    }

    @Test
    fun `forty characters is the limit`() {
        val forty = "a".repeat(40)
        assertEquals(TagNameCheck.Valid(forty), TagNamePolicy.validate(forty, emptyList()))
        assertEquals(
            TagNameCheck.Invalid(TagNameError.TOO_LONG),
            TagNamePolicy.validate(forty + "a", emptyList()),
        )
    }

    @Test
    fun `length counts characters, not UTF-16 units`() {
        val forty = "🏖".repeat(40) // 🏖 is two UTF-16 units
        assertEquals(TagNameCheck.Valid(forty), TagNamePolicy.validate(forty, emptyList()))
        assertEquals(
            TagNameCheck.Invalid(TagNameError.TOO_LONG),
            TagNamePolicy.validate(forty + "🏖", emptyList()),
        )
    }

    @Test
    fun `names are unique ignoring case and surrounding spaces`() {
        assertEquals(
            TagNameCheck.Invalid(TagNameError.DUPLICATE),
            TagNamePolicy.validate("beach", listOf("Beach")),
        )
        assertEquals(
            TagNameCheck.Invalid(TagNameError.DUPLICATE),
            TagNamePolicy.validate(" BEACH ", listOf("beach")),
        )
    }

    @Test
    fun `the built-in Private name is always taken`() {
        assertEquals(
            TagNameCheck.Invalid(TagNameError.DUPLICATE),
            TagNamePolicy.validate("private", emptyList()),
        )
    }

    @Test
    fun `similar names are allowed`() {
        assertEquals(
            TagNameCheck.Valid("Beach 2"),
            TagNamePolicy.validate("Beach 2", listOf("Beach")),
        )
    }
}
```

`domain/src/test/kotlin/com/syes/mgalery/domain/model/TagCheckTest.kt`
```kotlin
package com.syes.mgalery.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TagCheckTest {

    @Test
    fun `all, some or none of the pictures carry the tag`() {
        assertEquals(TagCheck.NONE, TagCheck.of(tagged = 0, total = 3))
        assertEquals(TagCheck.SOME, TagCheck.of(tagged = 1, total = 3))
        assertEquals(TagCheck.ALL, TagCheck.of(tagged = 3, total = 3))
    }

    @Test
    fun `no pictures means none`() {
        assertEquals(TagCheck.NONE, TagCheck.of(tagged = 0, total = 0))
    }
}
```

`domain/src/test/kotlin/com/syes/mgalery/domain/usecase/tag/TagUseCasesTest.kt`
```kotlin
package com.syes.mgalery.domain.usecase.tag

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.repository.TagRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagUseCasesTest {

    private val tags = FakeTagRepository()

    @Test
    fun `create trims the name and stores a regular tag`() = runTest {
        val result = CreateTag(tags)("  Beach ", isPrivate = false)

        val saved = (result as TagEditResult.Saved).tag
        assertEquals("Beach", saved.name)
        assertFalse(saved.isPrivate)
        assertEquals(listOf(saved), tags.tags(TagScope.REGULAR).first())
    }

    @Test
    fun `create refuses a name any tag uses, private ones included`() = runTest {
        tags.add("Ana", isPrivate = true)

        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            CreateTag(tags)("ana", isPrivate = false),
        )
        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            CreateTag(tags)("PRIVATE", isPrivate = false),
        )
    }

    @Test
    fun `create refuses empty and too long names`() = runTest {
        assertEquals(
            TagEditResult.InvalidName(TagNameError.EMPTY),
            CreateTag(tags)("  ", isPrivate = false),
        )
        assertEquals(
            TagEditResult.InvalidName(TagNameError.TOO_LONG),
            CreateTag(tags)("a".repeat(41), isPrivate = false),
        )
    }

    @Test
    fun `create reports a lost race as a duplicate`() = runTest {
        val racing = object : TagRepository by tags {
            override suspend fun create(name: String, isPrivate: Boolean): Tag? = null
        }

        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            CreateTag(racing)("Beach", isPrivate = false),
        )
    }

    @Test
    fun `rename may change only the case`() = runTest {
        val beach = tags.add("beach")

        assertEquals(
            TagEditResult.Saved(beach.copy(name = "Beach")),
            RenameTag(tags)(beach.id, " Beach"),
        )
    }

    @Test
    fun `rename refuses another tag's name`() = runTest {
        val beach = tags.add("Beach")
        tags.add("City")

        assertEquals(
            TagEditResult.InvalidName(TagNameError.DUPLICATE),
            RenameTag(tags)(beach.id, "city"),
        )
    }

    @Test
    fun `the built-in Private tag can't be renamed or deleted`() = runTest {
        assertEquals(TagEditResult.NotAllowed, RenameTag(tags)(Tag.PRIVATE_ID, "Secret"))
        assertFalse(DeleteTag(tags)(Tag.PRIVATE_ID))
        assertEquals(listOf(FakeTagRepository.PRIVATE_TAG), tags.tags(TagScope.ALL).first())
    }

    @Test
    fun `a gone tag can't be renamed`() = runTest {
        assertEquals(TagEditResult.NotAllowed, RenameTag(tags)(99, "Beach"))
    }

    @Test
    fun `deleting a tag removes it from its pictures`() = runTest {
        val beach = tags.add("Beach")
        AssignTags(tags)(listOf(1L, 2L), listOf(beach.id))

        assertTrue(DeleteTag(tags)(beach.id))

        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)
    }

    @Test
    fun `assign and remove change every listed picture`() = runTest {
        val beach = tags.add("Beach")

        AssignTags(tags)(listOf(1L, 2L), listOf(beach.id))
        assertEquals(mapOf(beach.id to 2), ObserveTagCounts(tags)(listOf(1L, 2L)).first())

        RemoveTags(tags)(listOf(2L), listOf(beach.id))
        assertEquals(mapOf(beach.id to 1), ObserveTagCounts(tags)(listOf(1L, 2L)).first())
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run (Gradle tool): `:domain:test`
Expected: FAIL to compile — `TagNamePolicy`, `TagCheck`, `FakeTagRepository`, the use cases are unresolved.

- [ ] **Step 3: `domain/src/main/kotlin/com/syes/mgalery/domain/model/Tag.kt`**

```kotlin
package com.syes.mgalery.domain.model

/**
 * A tag (spec §4.2). Regular or private, fixed at creation. Built-in tags ("Private") can't be
 * renamed or deleted.
 */
data class Tag(val id: Long, val name: String, val isPrivate: Boolean, val isBuiltIn: Boolean) {
    companion object {
        /** The built-in "Private" tag: seeded with this ID on every database. */
        const val PRIVATE_ID: Long = 1L
    }
}

/** A tag with how many visible pictures carry it (Tag manager). */
data class TagWithCount(val tag: Tag, val count: Int)

/** Which tags a screen lists. M3 screens list [REGULAR] only; M4 adds private ones. */
enum class TagScope {
    REGULAR,
    PRIVATE,
    ALL,
}

/** How many of the pictures a tag picker edits carry a tag (spec §6.3, 1..n photos). */
enum class TagCheck {
    ALL,
    SOME,
    NONE,
    ;

    companion object {
        fun of(tagged: Int, total: Int): TagCheck = when {
            tagged <= 0 -> NONE
            tagged >= total -> ALL
            else -> SOME
        }
    }
}

/** Why a tag name was refused (spec §3.3, §7). */
enum class TagNameError {
    EMPTY,
    TOO_LONG,
    DUPLICATE,
}

/** Outcome of creating or renaming a tag. */
sealed interface TagEditResult {
    data class Saved(val tag: Tag) : TagEditResult

    data class InvalidName(val error: TagNameError) : TagEditResult

    /** The built-in tag, or a tag that no longer exists. */
    data object NotAllowed : TagEditResult
}
```

- [ ] **Step 4: `domain/src/main/kotlin/com/syes/mgalery/domain/policy/TagNamePolicy.kt`**

```kotlin
package com.syes.mgalery.domain.policy

import com.syes.mgalery.domain.model.TagNameError

/** Result of [TagNamePolicy.validate]: the cleaned name, or why it's refused. */
sealed interface TagNameCheck {
    data class Valid(val name: String) : TagNameCheck

    data class Invalid(val error: TagNameError) : TagNameCheck
}

/** Spec §3.3: tag names are trimmed, 1–40 characters long, and unique ignoring case. */
object TagNamePolicy {
    const val MAX_LENGTH = 40

    /** The built-in private tag's name: always taken, even when the caller's list omits it. */
    const val BUILT_IN_PRIVATE_NAME = "Private"

    /**
     * Validates [name] against the names of every other tag ([existing], private ones included:
     * names are unique across both kinds). Length counts Unicode code points, so an emoji is one
     * character. The database's NOCASE index only folds ASCII; this check is the stricter one.
     */
    fun validate(name: String, existing: Collection<String>): TagNameCheck {
        val trimmed = name.trim()
        val length = trimmed.codePointCount(0, trimmed.length)
        val taken = (existing + BUILT_IN_PRIVATE_NAME).any {
            it.trim().equals(trimmed, ignoreCase = true)
        }
        return when {
            length == 0 -> TagNameCheck.Invalid(TagNameError.EMPTY)
            length > MAX_LENGTH -> TagNameCheck.Invalid(TagNameError.TOO_LONG)
            taken -> TagNameCheck.Invalid(TagNameError.DUPLICATE)
            else -> TagNameCheck.Valid(trimmed)
        }
    }
}
```

- [ ] **Step 5: `domain/src/main/kotlin/com/syes/mgalery/domain/repository/TagRepository.kt`**

```kotlin
package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import kotlinx.coroutines.flow.Flow

interface TagRepository {
    /** Tags in [scope], by name (ignoring case). */
    fun tags(scope: TagScope): Flow<List<Tag>>

    /** Tags in [scope] with how many visible pictures carry each, by name. */
    fun tagsWithCounts(scope: TagScope): Flow<List<TagWithCount>>

    /** The tags in [scope] on one picture, by name. */
    fun tagsOf(mediaId: Long, scope: TagScope): Flow<List<Tag>>

    /** For each tag, how many of [mediaIds] carry it; tags on none of them are absent. */
    fun tagCounts(mediaIds: List<Long>): Flow<Map<Long, Int>>

    /** Inserts a tag whose name is already validated; null when the name is taken (a race). */
    suspend fun create(name: String, isPrivate: Boolean): Tag?

    /** Renames a non-built-in tag; false when it's built in, gone, or the name is taken. */
    suspend fun rename(tagId: Long, name: String): Boolean

    /** Deletes a non-built-in tag and its assignments; false when it's built in or gone. */
    suspend fun delete(tagId: Long): Boolean

    /** Gives every tag in [tagIds] to every still-indexed picture in [mediaIds] (atomic). */
    suspend fun assign(mediaIds: List<Long>, tagIds: List<Long>)

    /** Removes every tag in [tagIds] from every picture in [mediaIds] (atomic). */
    suspend fun remove(mediaIds: List<Long>, tagIds: List<Long>)
}
```

- [ ] **Step 6: `domain/src/main/kotlin/com/syes/mgalery/domain/usecase/tag/TagUseCases.kt`**

```kotlin
package com.syes.mgalery.domain.usecase.tag

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.policy.TagNameCheck
import com.syes.mgalery.domain.policy.TagNamePolicy
import com.syes.mgalery.domain.repository.TagRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf

class ObserveTags @Inject constructor(private val repository: TagRepository) {
    operator fun invoke(scope: TagScope): Flow<List<Tag>> = repository.tags(scope)
}

class ObserveTagsWithCounts @Inject constructor(private val repository: TagRepository) {
    operator fun invoke(scope: TagScope): Flow<List<TagWithCount>> =
        repository.tagsWithCounts(scope)
}

class ObserveMediaTags @Inject constructor(private val repository: TagRepository) {
    operator fun invoke(mediaId: Long, scope: TagScope): Flow<List<Tag>> =
        repository.tagsOf(mediaId, scope)
}

class ObserveTagCounts @Inject constructor(private val repository: TagRepository) {
    /** For each tag, how many of [mediaIds] carry it (the picker's all / some / none). */
    operator fun invoke(mediaIds: Collection<Long>): Flow<Map<Long, Int>> =
        if (mediaIds.isEmpty()) flowOf(emptyMap()) else repository.tagCounts(mediaIds.toList())
}

class CreateTag @Inject constructor(private val repository: TagRepository) {
    suspend operator fun invoke(name: String, isPrivate: Boolean): TagEditResult {
        val existing = repository.tags(TagScope.ALL).first().map { it.name }
        return when (val check = TagNamePolicy.validate(name, existing)) {
            is TagNameCheck.Invalid -> TagEditResult.InvalidName(check.error)

            // Another create may have won since the check: the unique index refuses this one.
            is TagNameCheck.Valid ->
                repository.create(check.name, isPrivate)?.let { TagEditResult.Saved(it) }
                    ?: TagEditResult.InvalidName(TagNameError.DUPLICATE)
        }
    }
}

class RenameTag @Inject constructor(private val repository: TagRepository) {
    /** A case-only change of the same tag is allowed; the built-in tag never changes. */
    suspend operator fun invoke(tagId: Long, name: String): TagEditResult {
        val all = repository.tags(TagScope.ALL).first()
        val tag = all.find { it.id == tagId }
        if (tag == null || tag.isBuiltIn) return TagEditResult.NotAllowed
        val others = all.filter { it.id != tagId }.map { it.name }
        return when (val check = TagNamePolicy.validate(name, others)) {
            is TagNameCheck.Invalid -> TagEditResult.InvalidName(check.error)

            is TagNameCheck.Valid ->
                if (repository.rename(tagId, check.name)) {
                    TagEditResult.Saved(tag.copy(name = check.name))
                } else {
                    TagEditResult.InvalidName(TagNameError.DUPLICATE)
                }
        }
    }
}

class DeleteTag @Inject constructor(private val repository: TagRepository) {
    /** False for the built-in tag (spec §3.3) or a tag that's already gone. */
    suspend operator fun invoke(tagId: Long): Boolean = repository.delete(tagId)
}

class AssignTags @Inject constructor(private val repository: TagRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>, tagIds: Collection<Long>) {
        if (mediaIds.isNotEmpty() && tagIds.isNotEmpty()) {
            repository.assign(mediaIds.toList(), tagIds.toList())
        }
    }
}

class RemoveTags @Inject constructor(private val repository: TagRepository) {
    suspend operator fun invoke(mediaIds: Collection<Long>, tagIds: Collection<Long>) {
        if (mediaIds.isNotEmpty() && tagIds.isNotEmpty()) {
            repository.remove(mediaIds.toList(), tagIds.toList())
        }
    }
}
```

- [ ] **Step 7: `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeTagRepository.kt`**

```kotlin
package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.policy.TagNamePolicy
import com.syes.mgalery.domain.repository.TagRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * In-memory tags. Starts with the built-in "Private" tag, like a fresh database. Counts every
 * assignment (no visibility rule: that's the DAO's job, tested in `:data`).
 */
class FakeTagRepository : TagRepository {
    val tagsState = MutableStateFlow(listOf(PRIVATE_TAG))

    /** (mediaId, tagId) pairs. */
    val assignments = MutableStateFlow<Set<Pair<Long, Long>>>(emptySet())

    private var nextId = PRIVATE_TAG.id + 1

    /** Adds a tag directly (test setup). */
    fun add(name: String, isPrivate: Boolean = false): Tag {
        val tag = Tag(nextId++, name, isPrivate, isBuiltIn = false)
        tagsState.update { it + tag }
        return tag
    }

    override fun tags(scope: TagScope): Flow<List<Tag>> = tagsState.map { it.inScope(scope) }

    override fun tagsWithCounts(scope: TagScope): Flow<List<TagWithCount>> =
        combine(tagsState, assignments) { tags, pairs ->
            tags.inScope(scope).map { tag ->
                TagWithCount(tag, pairs.count { it.second == tag.id })
            }
        }

    override fun tagsOf(mediaId: Long, scope: TagScope): Flow<List<Tag>> =
        combine(tagsState, assignments) { tags, pairs ->
            tags.inScope(scope).filter { (mediaId to it.id) in pairs }
        }

    override fun tagCounts(mediaIds: List<Long>): Flow<Map<Long, Int>> =
        assignments.map { pairs ->
            pairs.filter { it.first in mediaIds }.groupingBy { it.second }.eachCount()
        }

    override suspend fun create(name: String, isPrivate: Boolean): Tag? {
        if (tagsState.value.any { it.name.equals(name, ignoreCase = true) }) return null
        return add(name, isPrivate)
    }

    override suspend fun rename(tagId: Long, name: String): Boolean {
        val tag = tagsState.value.find { it.id == tagId } ?: return false
        if (tag.isBuiltIn) return false
        val taken = tagsState.value.any {
            it.id != tagId && it.name.equals(name, ignoreCase = true)
        }
        if (taken) return false
        tagsState.update { list -> list.map { if (it.id == tagId) it.copy(name = name) else it } }
        return true
    }

    override suspend fun delete(tagId: Long): Boolean {
        val tag = tagsState.value.find { it.id == tagId } ?: return false
        if (tag.isBuiltIn) return false
        tagsState.update { list -> list.filterNot { it.id == tagId } }
        assignments.update { pairs -> pairs.filterNot { it.second == tagId }.toSet() }
        return true
    }

    override suspend fun assign(mediaIds: List<Long>, tagIds: List<Long>) {
        assignments.update { pairs ->
            pairs + mediaIds.flatMap { mediaId -> tagIds.map { mediaId to it } }
        }
    }

    override suspend fun remove(mediaIds: List<Long>, tagIds: List<Long>) {
        assignments.update { pairs ->
            pairs.filterNot { it.first in mediaIds && it.second in tagIds }.toSet()
        }
    }

    private fun List<Tag>.inScope(scope: TagScope): List<Tag> = filter {
        when (scope) {
            TagScope.REGULAR -> !it.isPrivate
            TagScope.PRIVATE -> it.isPrivate
            TagScope.ALL -> true
        }
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    companion object {
        val PRIVATE_TAG = Tag(
            id = Tag.PRIVATE_ID,
            name = TagNamePolicy.BUILT_IN_PRIVATE_NAME,
            isPrivate = true,
            isBuiltIn = true,
        )
    }
}
```

- [ ] **Step 8: Run the tests** — Run (Gradle tool): `:domain:test`
Expected: PASS (19 new tests, plus the existing 16).

- [ ] **Step 9: ktlint + stage** — Gradle tool: `ktlintFormat ktlintCheck`; then `git add domain/src/main/kotlin/com/syes/mgalery/domain/model/Tag.kt domain/src/main/kotlin/com/syes/mgalery/domain/policy/TagNamePolicy.kt domain/src/main/kotlin/com/syes/mgalery/domain/repository/TagRepository.kt domain/src/main/kotlin/com/syes/mgalery/domain/usecase/tag/TagUseCases.kt domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeTagRepository.kt domain/src/test/kotlin/com/syes/mgalery/domain/policy/TagNamePolicyTest.kt domain/src/test/kotlin/com/syes/mgalery/domain/model/TagCheckTest.kt domain/src/test/kotlin/com/syes/mgalery/domain/usecase/tag/TagUseCasesTest.kt`.

### Task 3: Room v4 — `tags`, `media_tags`, the built-in "Private" tag, `TagDao`, `RoomTagRepository`

**Files:**
- Modify: `data/src/main/kotlin/com/syes/mgalery/data/db/Entities.kt`, `data/.../db/MediaDao.kt`, `data/.../db/VeilDatabase.kt`, `data/.../di/DataModule.kt`
- Create: `data/src/main/kotlin/com/syes/mgalery/data/db/Visibility.kt`, `data/.../db/TagDao.kt`, `data/src/main/kotlin/com/syes/mgalery/data/tag/RoomTagRepository.kt`
- Generated: `data/schemas/com.syes.mgalery.data.db.VeilDatabase/4.json`
- Test: modify `data/src/test/.../testing/Fixtures.kt`, `data/src/test/.../db/VeilDatabaseMigrationTest.kt`; create `data/src/test/kotlin/com/syes/mgalery/data/db/TagDaoTest.kt`, `data/src/test/kotlin/com/syes/mgalery/data/tag/RoomTagRepositoryTest.kt`

- [ ] **Step 1: Test database gets the seed** — in `Fixtures.kt` replace `inMemoryDatabase()`:

```kotlin
fun inMemoryDatabase(): VeilDatabase = Room.inMemoryDatabaseBuilder(
    ApplicationProvider.getApplicationContext<Context>(),
    VeilDatabase::class.java,
)
    .addCallback(VeilDatabase.SeedCallback)
    .allowMainThreadQueries()
    .build()
```

- [ ] **Step 2: Write the failing tests**

`data/src/test/kotlin/com/syes/mgalery/data/db/TagDaoTest.kt`
```kotlin
package com.syes.mgalery.data.db

import android.database.sqlite.SQLiteConstraintException
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.policy.TagNamePolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TagDaoTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var tagDao: TagDao

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        tagDao = db.tagDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a new database has only the built-in Private tag`() = runTest {
        assertEquals(
            listOf(
                TagEntity(
                    id = Tag.PRIVATE_ID,
                    name = TagNamePolicy.BUILT_IN_PRIVATE_NAME,
                    isPrivate = true,
                    isBuiltIn = true,
                ),
            ),
            tagDao.tags(includeRegular = true, includePrivate = true).first(),
        )
    }

    @Test
    fun `names are unique ignoring case`() = runTest {
        tagDao.insert(TagEntity(name = "Beach", isPrivate = false))

        val failure = runCatching {
            tagDao.insert(TagEntity(name = "BEACH", isPrivate = true))
        }.exceptionOrNull()

        assertTrue(failure is SQLiteConstraintException)
    }

    @Test
    fun `scopes list regular or private tags by name`() = runTest {
        tagDao.insert(TagEntity(name = "city", isPrivate = false))
        tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagDao.insert(TagEntity(name = "Ana", isPrivate = true))

        assertEquals(
            listOf("Beach", "city"),
            tagDao.tags(includeRegular = true, includePrivate = false).first().map { it.name },
        )
        assertEquals(
            listOf("Ana", "Private"),
            tagDao.tags(includeRegular = false, includePrivate = true).first().map { it.name },
        )
    }

    @Test
    fun `counts include only pictures the gallery shows`() = runTest {
        mediaDao.upsert(
            listOf(
                mediaEntity(1),
                mediaEntity(2, isTrashed = true),
                mediaEntity(3, isAvailable = false),
                mediaEntity(4),
            ),
        )
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagDao.assign(listOf(1, 2, 3), listOf(beach))

        assertEquals(
            listOf(TagCountRow(TagEntity(beach, "Beach", isPrivate = false), count = 1)),
            tagDao.tagsWithCounts(includeRegular = true, includePrivate = false).first(),
        )
    }

    @Test
    fun `assign skips pictures that left the index and can repeat`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1)))
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))

        tagDao.assign(listOf(1, 99), listOf(beach))
        tagDao.assign(listOf(1), listOf(beach))

        assertEquals(
            mapOf(beach to 1),
            tagDao.counts(listOf(1, 99)).first().associate { it.tagId to it.count },
        )
    }

    @Test
    fun `counts per tag for a selection`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1), mediaEntity(2), mediaEntity(3)))
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        val city = tagDao.insert(TagEntity(name = "City", isPrivate = false))
        tagDao.assign(listOf(1, 2, 3), listOf(beach, city))

        tagDao.remove(listOf(2, 3), listOf(beach))

        assertEquals(
            mapOf(beach to 1, city to 2),
            tagDao.counts(listOf(1, 2)).first().associate { it.tagId to it.count },
        )
    }

    @Test
    fun `deleting a picture or a tag removes its assignments`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1), mediaEntity(2)))
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagDao.assign(listOf(1, 2), listOf(beach))

        mediaDao.delete(listOf(1))
        assertTrue(tagDao.tagsOf(1, includeRegular = true, includePrivate = true).first().isEmpty())
        assertEquals(
            listOf(beach),
            tagDao.tagsOf(2, includeRegular = true, includePrivate = true).first().map { it.id },
        )

        assertEquals(1, tagDao.delete(beach))
        assertTrue(tagDao.counts(listOf(2)).first().isEmpty())
    }

    @Test
    fun `the built-in tag can't be renamed or deleted`() = runTest {
        assertEquals(0, tagDao.rename(Tag.PRIVATE_ID, "Secret"))
        assertEquals(0, tagDao.delete(Tag.PRIVATE_ID))
        assertEquals(1, tagDao.tags(includeRegular = false, includePrivate = true).first().size)
    }

    @Test
    fun `a picture re-indexed under a reused ID loses the old picture's tags`() = runTest {
        mediaDao.upsert(listOf(mediaEntity(1)))
        val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
        tagDao.assign(listOf(1), listOf(beach))

        mediaDao.store(listOf(mediaEntity(1, size = 2_000)), verify = true)

        assertTrue(tagDao.tagsOf(1, includeRegular = true, includePrivate = true).first().isEmpty())
    }
}
```

`data/src/test/kotlin/com/syes/mgalery/data/tag/RoomTagRepositoryTest.kt`
```kotlin
package com.syes.mgalery.data.tag

import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomTagRepositoryTest {

    private lateinit var db: VeilDatabase
    private lateinit var repository: RoomTagRepository

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        repository = RoomTagRepository(db.tagDao())
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `create returns the tag, or null when the name is taken`() = runTest {
        val beach = repository.create("Beach", isPrivate = false)

        assertEquals("Beach", beach?.name)
        assertNull(repository.create("beach", isPrivate = false))
    }

    @Test
    fun `rename refuses taken names and the built-in tag`() = runTest {
        val beach = checkNotNull(repository.create("Beach", isPrivate = false))
        repository.create("City", isPrivate = false)

        assertFalse(repository.rename(beach.id, "CITY"))
        assertTrue(repository.rename(beach.id, "Sea"))
        assertFalse(repository.rename(Tag.PRIVATE_ID, "Secret"))
    }

    @Test
    fun `delete refuses the built-in tag`() = runTest {
        val beach = checkNotNull(repository.create("Beach", isPrivate = false))

        assertFalse(repository.delete(Tag.PRIVATE_ID))
        assertTrue(repository.delete(beach.id))
    }

    @Test
    fun `the regular scope hides private tags and counts follow assignments`() = runTest {
        db.mediaDao().upsert(listOf(mediaEntity(1), mediaEntity(2)))
        val beach = checkNotNull(repository.create("Beach", isPrivate = false))

        repository.assign(listOf(1, 2), listOf(beach.id))

        assertEquals(
            listOf(TagWithCount(beach, count = 2)),
            repository.tagsWithCounts(TagScope.REGULAR).first(),
        )
        assertEquals(mapOf(beach.id to 2), repository.tagCounts(listOf(1, 2)).first())
        assertEquals(listOf(beach), repository.tagsOf(1, TagScope.REGULAR).first())
    }
}
```

Append to `VeilDatabaseMigrationTest` (add `import kotlinx.coroutines.flow.first`):

```kotlin
    @Test
    fun `version 3 migrates to 4 with the built-in Private tag`() = runTest {
        createDatabase(version = 3) { execSQL(insertMedia(id = 1)) }

        withLatest { db ->
            val tagDao = db.tagDao()
            assertEquals(
                listOf(TagEntity(id = 1, name = "Private", isPrivate = true, isBuiltIn = true)),
                tagDao.tags(includeRegular = true, includePrivate = true).first(),
            )
            val beach = tagDao.insert(TagEntity(name = "Beach", isPrivate = false))
            tagDao.assign(listOf(1), listOf(beach))
            assertEquals(
                listOf(beach),
                tagDao.tagsOf(1, includeRegular = true, includePrivate = true).first()
                    .map { it.id },
            )
        }
    }
```

- [ ] **Step 3: Run them to verify they fail**

Run (Gradle tool): `:data:testDebugUnitTest --tests "com.syes.mgalery.data.db.*" --tests "com.syes.mgalery.data.tag.*"`
Expected: FAIL to compile — `TagEntity`, `TagDao`, `tagDao()`, `SeedCallback`, `RoomTagRepository` unresolved.

- [ ] **Step 4: `data/src/main/kotlin/com/syes/mgalery/data/db/Visibility.kt`** — the shared rule, moved out of `MediaDao.kt`:

```kotlin
package com.syes.mgalery.data.db

/**
 * The gallery's visibility rule for a `media m` row, shared by every query that shows, counts or
 * searches pictures (timeline, albums, tag counts, tag search). M4 adds the strict private-tag
 * fragment (spec §5.2) here, in one place.
 */
internal const val VISIBLE = "m.isTrashed = 0 AND m.isAvailable = 1"
```

In `MediaDao.kt` delete these two lines (the constant now lives in `Visibility.kt`):

```kotlin
// Single visibility fragment for every gallery query (M4 adds the private-tag rule here).
private const val VISIBLE = "m.isTrashed = 0 AND m.isAvailable = 1"
```

- [ ] **Step 5: Entities** — append to `Entities.kt`:

```kotlin
/** A user tag (spec §5.2). [name] is unique ignoring (ASCII) case through its NOCASE index. */
@Entity(tableName = "tags", indices = [Index(value = ["name"], unique = true)])
data class TagEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(collate = ColumnInfo.NOCASE) val name: String,
    val isPrivate: Boolean,
    val isBuiltIn: Boolean = false,
)

/** A tag on a picture; removed with either side (cascade). */
@Entity(
    tableName = "media_tags",
    primaryKeys = ["mediaId", "tagId"],
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["tagId"])],
)
data class MediaTagEntity(val mediaId: Long, val tagId: Long)

data class TagCountRow(@Embedded val tag: TagEntity, val count: Int)

data class TagUsageRow(val tagId: Long, val count: Int)
```

- [ ] **Step 6: `data/src/main/kotlin/com/syes/mgalery/data/db/TagDao.kt`**

```kotlin
package com.syes.mgalery.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

// Which tags a scope lists (TagScope.REGULAR / PRIVATE / ALL).
private const val IN_SCOPE =
    "((:includeRegular = 1 AND t.isPrivate = 0) OR (:includePrivate = 1 AND t.isPrivate = 1))"
private const val BY_NAME = "ORDER BY t.name COLLATE NOCASE, t.id"

@Dao
interface TagDao {

    @Query("SELECT t.* FROM tags t WHERE $IN_SCOPE $BY_NAME")
    fun tags(includeRegular: Boolean, includePrivate: Boolean): Flow<List<TagEntity>>

    /** Counts only pictures the gallery shows: hidden pictures stay out of counts (spec §3.4). */
    @Query(
        "SELECT t.*, (SELECT COUNT(*) FROM media_tags mt JOIN media m ON m.id = mt.mediaId " +
            "WHERE mt.tagId = t.id AND $VISIBLE) AS count FROM tags t WHERE $IN_SCOPE $BY_NAME",
    )
    fun tagsWithCounts(includeRegular: Boolean, includePrivate: Boolean): Flow<List<TagCountRow>>

    @Query(
        "SELECT t.* FROM tags t JOIN media_tags mt ON mt.tagId = t.id " +
            "WHERE mt.mediaId = :mediaId AND $IN_SCOPE $BY_NAME",
    )
    fun tagsOf(
        mediaId: Long,
        includeRegular: Boolean,
        includePrivate: Boolean,
    ): Flow<List<TagEntity>>

    /** For each tag, how many of [mediaIds] carry it; tags on none of them are absent. */
    @Query(
        "SELECT tagId, COUNT(*) AS count FROM media_tags WHERE mediaId IN (:mediaIds) " +
            "GROUP BY tagId",
    )
    fun counts(mediaIds: List<Long>): Flow<List<TagUsageRow>>

    /** Throws `SQLiteConstraintException` when the name is taken (ignoring case). */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(tag: TagEntity): Long

    /** Rows changed: 0 for the built-in tag or a gone one. Throws when the name is taken. */
    @Query("UPDATE tags SET name = :name WHERE id = :tagId AND isBuiltIn = 0")
    suspend fun rename(tagId: Long, name: String): Int

    /** Deletes a tag and its assignments (cascade); 0 for the built-in tag or a gone one. */
    @Query("DELETE FROM tags WHERE id = :tagId AND isBuiltIn = 0")
    suspend fun delete(tagId: Long): Int

    // INSERT … SELECT: pictures and tags that left the index are skipped (OR IGNORE doesn't cover
    // FK failures), repeats are ignored.
    @Query(
        "INSERT OR IGNORE INTO media_tags (mediaId, tagId) SELECT m.id, t.id " +
            "FROM media m, tags t WHERE m.id IN (:mediaIds) AND t.id IN (:tagIds)",
    )
    suspend fun assign(mediaIds: List<Long>, tagIds: List<Long>)

    @Query("DELETE FROM media_tags WHERE mediaId IN (:mediaIds) AND tagId IN (:tagIds)")
    suspend fun remove(mediaIds: List<Long>, tagIds: List<Long>)
}
```

- [ ] **Step 7: Database v4** — replace `VeilDatabase.kt`:

```kotlin
package com.syes.mgalery.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MediaEntity::class,
        FavoriteEntity::class,
        TrashLogEntity::class,
        TagEntity::class,
        MediaTagEntity::class,
    ],
    version = 4,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3, spec = VeilDatabase.FingerprintMigration::class),
        AutoMigration(from = 3, to = 4, spec = VeilDatabase.TagsMigration::class),
    ],
)
abstract class VeilDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    abstract fun trashDao(): TrashDao

    abstract fun tagDao(): TagDao

    /** Fills the v3 columns for rows indexed before: fingerprints, and logged trash expiries. */
    class FingerprintMigration : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL("UPDATE media SET fingerprint = $FINGERPRINT_SQL")
            db.execSQL(
                "UPDATE trash_log SET dateExpires = " +
                    "(SELECT m.dateExpires FROM media m WHERE m.id = trash_log.mediaId)",
            )
        }
    }

    /** The built-in "Private" tag exists from the first run (spec §3.3), upgrades included. */
    class TagsMigration : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL(SEED_PRIVATE_TAG_SQL)
        }
    }

    /** Every builder adds this: a fresh database gets the built-in tag too. */
    object SeedCallback : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            db.execSQL(SEED_PRIVATE_TAG_SQL)
        }
    }

    private companion object {
        // Tag.PRIVATE_ID and TagNamePolicy.BUILT_IN_PRIVATE_NAME (TagDaoTest checks they match).
        const val SEED_PRIVATE_TAG_SQL =
            "INSERT OR IGNORE INTO tags (id, name, isPrivate, isBuiltIn) " +
                "VALUES (1, 'Private', 1, 1)"
    }
}
```

- [ ] **Step 8: `data/src/main/kotlin/com/syes/mgalery/data/tag/RoomTagRepository.kt`**

```kotlin
package com.syes.mgalery.data.tag

import android.database.sqlite.SQLiteConstraintException
import com.syes.mgalery.data.db.TagDao
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.repository.TagRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Singleton
class RoomTagRepository @Inject constructor(private val dao: TagDao) : TagRepository {

    override fun tags(scope: TagScope): Flow<List<Tag>> =
        dao.tags(scope.includesRegular, scope.includesPrivate)
            .map { rows -> rows.map { it.toDomain() } }
            .distinctUntilChanged()

    override fun tagsWithCounts(scope: TagScope): Flow<List<TagWithCount>> =
        dao.tagsWithCounts(scope.includesRegular, scope.includesPrivate)
            .map { rows -> rows.map { TagWithCount(it.tag.toDomain(), it.count) } }
            .distinctUntilChanged()

    override fun tagsOf(mediaId: Long, scope: TagScope): Flow<List<Tag>> =
        dao.tagsOf(mediaId, scope.includesRegular, scope.includesPrivate)
            .map { rows -> rows.map { it.toDomain() } }
            .distinctUntilChanged()

    override fun tagCounts(mediaIds: List<Long>): Flow<Map<Long, Int>> =
        dao.counts(mediaIds)
            .map { rows -> rows.associate { it.tagId to it.count } }
            .distinctUntilChanged()

    override suspend fun create(name: String, isPrivate: Boolean): Tag? = try {
        val id = dao.insert(TagEntity(name = name, isPrivate = isPrivate))
        Tag(id = id, name = name, isPrivate = isPrivate, isBuiltIn = false)
    } catch (e: SQLiteConstraintException) {
        // The unique NOCASE index: another tag took the name since it was validated.
        null
    }

    override suspend fun rename(tagId: Long, name: String): Boolean = try {
        dao.rename(tagId, name) == 1
    } catch (e: SQLiteConstraintException) {
        false
    }

    override suspend fun delete(tagId: Long): Boolean = dao.delete(tagId) == 1

    // Selections stay far below SQLite's 32,766-parameter limit (API 35+), as in toggleFavorites.
    override suspend fun assign(mediaIds: List<Long>, tagIds: List<Long>) {
        if (mediaIds.isNotEmpty() && tagIds.isNotEmpty()) dao.assign(mediaIds, tagIds)
    }

    override suspend fun remove(mediaIds: List<Long>, tagIds: List<Long>) {
        if (mediaIds.isNotEmpty() && tagIds.isNotEmpty()) dao.remove(mediaIds, tagIds)
    }

    private val TagScope.includesRegular: Boolean get() = this != TagScope.PRIVATE

    private val TagScope.includesPrivate: Boolean get() = this != TagScope.REGULAR
}

internal fun TagEntity.toDomain() =
    Tag(id = id, name = name, isPrivate = isPrivate, isBuiltIn = isBuiltIn)
```

- [ ] **Step 9: DI** — in `data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt`:
  - Add imports `com.syes.mgalery.data.db.TagDao`, `com.syes.mgalery.data.tag.RoomTagRepository`, `com.syes.mgalery.domain.repository.TagRepository`.
  - In `StorageModule`, replace `provideDatabase` and add the DAO provider:

```kotlin
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): VeilDatabase =
        Room.databaseBuilder(context, VeilDatabase::class.java, "veil.db")
            .addCallback(VeilDatabase.SeedCallback)
            .build()

    @Provides
    fun provideTagDao(database: VeilDatabase): TagDao = database.tagDao()
```

  - In `RepositoryModule`, add:

```kotlin
    @Binds
    @Singleton
    abstract fun bindTagRepository(impl: RoomTagRepository): TagRepository
```

- [ ] **Step 10: Run the tests** — Run (Gradle tool): `:data:testDebugUnitTest`
Expected: PASS (14 new tests, plus all existing ones). The build exports `4.json`. Check it: `tags.createSql` has `` `name` TEXT NOT NULL COLLATE NOCASE `` plus a unique `index_tags_name`, and `media_tags` has `index_media_tags_tagId`. If the seed test fails because Room 2.8 calls only the `SQLiteConnection` overloads, override `onCreate(connection: SQLiteConnection)` / `onPostMigrate(connection: SQLiteConnection)` instead, with `connection.execSQL(SEED_PRIVATE_TAG_SQL)` (import `androidx.sqlite.SQLiteConnection` and `androidx.sqlite.execSQL`).

- [ ] **Step 11: ktlint + stage** — Gradle tool: `ktlintFormat ktlintCheck`; then `git add data/src/main/kotlin/com/syes/mgalery/data/db/Visibility.kt data/src/main/kotlin/com/syes/mgalery/data/db/TagDao.kt data/src/main/kotlin/com/syes/mgalery/data/tag/RoomTagRepository.kt data/schemas/com.syes.mgalery.data.db.VeilDatabase/4.json data/src/test/kotlin/com/syes/mgalery/data/db/TagDaoTest.kt data/src/test/kotlin/com/syes/mgalery/data/tag/RoomTagRepositoryTest.kt`.

### Task 4: AND search — `MediaFilter.Tagged` from domain to the viewer key

**Files:**
- Modify: `domain/src/main/kotlin/com/syes/mgalery/domain/model/Media.kt`, `domain/.../usecase/tag/TagUseCases.kt`, `domain/src/testFixtures/.../testing/FakeMediaRepository.kt`, `data/src/main/kotlin/com/syes/mgalery/data/db/MediaDao.kt`, `data/.../media/RoomMediaRepository.kt`, `app/src/main/java/com/syes/mgalery/navigation/VeilKeys.kt`, `app/src/main/res/values/strings.xml`
- Test: create `data/src/test/kotlin/com/syes/mgalery/data/db/TagSearchTest.kt`, `data/src/test/kotlin/com/syes/mgalery/data/media/RoomMediaRepositoryTest.kt`

- [ ] **Step 1: Write the failing tests**

`data/src/test/kotlin/com/syes/mgalery/data/db/TagSearchTest.kt` — parity with the spec's rule, computed in Kotlin:
```kotlin
package com.syes.mgalery.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.testing.TestPager
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TagSearchTest {

    private lateinit var db: VeilDatabase
    private lateinit var mediaDao: MediaDao
    private lateinit var tagDao: TagDao

    // 2 and 3 tie on date; 5 is trashed and 6 unavailable, so the search must hide them.
    private val pictures = listOf(
        mediaEntity(1, sortKey = 100),
        mediaEntity(2, sortKey = 300),
        mediaEntity(3, sortKey = 300),
        mediaEntity(4, sortKey = 50),
        mediaEntity(5, sortKey = 400, isTrashed = true),
        mediaEntity(6, sortKey = 500, isAvailable = false),
    )

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        mediaDao = db.mediaDao()
        tagDao = db.tagDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `AND search follows the rule, newest first, for every combination`() = runTest {
        val (a, b, c) = listOf("A", "B", "C").map {
            tagDao.insert(TagEntity(name = it, isPrivate = false))
        }
        val tagsOf = mapOf(
            1L to setOf(a, b),
            2L to setOf(a),
            3L to setOf(a, b, c),
            4L to setOf(b),
            5L to setOf(a, b),
            6L to setOf(a, b),
        )
        mediaDao.upsert(pictures)
        tagsOf.forEach { (mediaId, tagIds) -> tagDao.assign(listOf(mediaId), tagIds.toList()) }

        val selections =
            listOf(setOf(a), setOf(b), setOf(c), setOf(a, b), setOf(a, c), setOf(a, b, c))
        for (selection in selections) {
            assertEquals(
                "tags $selection",
                expected(selection, tagsOf),
                pageIds(selection.toList()),
            )
        }
    }

    @Test
    fun `positions and matches agree with the paged order`() = runTest {
        mediaDao.upsert(pictures)
        val a = tagDao.insert(TagEntity(name = "A", isPrivate = false))
        tagDao.assign(listOf(1, 2, 3, 5), listOf(a))
        val order = pageIds(listOf(a))

        assertEquals(listOf(3L, 2L, 1L), order)
        order.forEachIndexed { index, id ->
            val row = checkNotNull(mediaDao.get(id))
            assertEquals(index, mediaDao.countBeforeTagged(listOf(a), 1, row.sortKey, row.id))
        }
        assertTrue(mediaDao.matchesTags(1, listOf(a), 1))
        assertFalse(mediaDao.matchesTags(4, listOf(a), 1))
        assertFalse(mediaDao.matchesTags(5, listOf(a), 1)) // trashed
    }

    @Test
    fun `a repeated tag ID counts once and an unknown one matches nothing`() = runTest {
        mediaDao.upsert(pictures)
        val a = tagDao.insert(TagEntity(name = "A", isPrivate = false))
        tagDao.assign(listOf(1, 2), listOf(a))

        assertEquals(listOf(2L, 1L), pageIds(listOf(a, a), tagCount = 1))
        assertEquals(emptyList<Long>(), pageIds(listOf(a, 99)))
    }

    /** Spec §3.3 in Kotlin: visible, carries every selected tag, newest first (ties: id). */
    private fun expected(selection: Set<Long>, tagsOf: Map<Long, Set<Long>>): List<Long> =
        pictures
            .filter { !it.isTrashed && it.isAvailable }
            .filter { tagsOf.getValue(it.id).containsAll(selection) }
            .sortedWith(compareByDescending<MediaEntity> { it.sortKey }.thenByDescending { it.id })
            .map { it.id }

    private suspend fun pageIds(tagIds: List<Long>, tagCount: Int = tagIds.size): List<Long> {
        val source = mediaDao.pagedTagged(tagIds, tagCount)
        val page = TestPager(PagingConfig(pageSize = 50), source).refresh()
        return (page as PagingSource.LoadResult.Page).data.map { it.media.id }
    }
}
```

`data/src/test/kotlin/com/syes/mgalery/data/media/RoomMediaRepositoryTest.kt`
```kotlin
package com.syes.mgalery.data.media

import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.TagEntity
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.data.testing.FakeMediaStoreSource
import com.syes.mgalery.data.testing.InMemorySyncStateStore
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomMediaRepositoryTest {

    private lateinit var db: VeilDatabase
    private lateinit var repository: RoomMediaRepository

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        val source = FakeMediaStoreSource()
        val syncer = MediaSyncer(
            source,
            db.mediaDao(),
            InMemorySyncStateStore(),
            FakeMediaAccessRepository(),
            db.trashDao(),
        )
        repository = RoomMediaRepository(
            db.mediaDao(),
            syncer,
            source,
            MediaDetailsReader(ApplicationProvider.getApplicationContext()),
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `positionOf finds a picture within a tag search`() = runTest {
        db.mediaDao().upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 200),
                mediaEntity(3, sortKey = 300),
            ),
        )
        val beach = db.tagDao().insert(TagEntity(name = "Beach", isPrivate = false))
        db.tagDao().assign(listOf(1, 3), listOf(beach))
        val search = MediaFilter.Tagged(setOf(beach))

        assertEquals(0, repository.positionOf(search, 3))
        assertEquals(1, repository.positionOf(search, 1))
        assertNull(repository.positionOf(search, 2))
        assertNull(repository.positionOf(MediaFilter.Tagged(emptySet()), 1))
    }

    @Test
    fun `album positions are unchanged`() = runTest {
        db.mediaDao().upsert(
            listOf(mediaEntity(1, sortKey = 100), mediaEntity(2, sortKey = 200)),
        )

        assertEquals(0, repository.positionOf(MediaFilter.All, 2))
        assertEquals(1, repository.positionOf(MediaFilter.All, 1))
        assertNull(repository.positionOf(MediaFilter.Favorites, 1))
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

Run (Gradle tool): `:data:testDebugUnitTest --tests "com.syes.mgalery.data.db.TagSearchTest" --tests "com.syes.mgalery.data.media.RoomMediaRepositoryTest"`
Expected: FAIL to compile — `pagedTagged`, `countBeforeTagged`, `matchesTags`, `MediaFilter.Tagged` unresolved.

- [ ] **Step 3: Domain filter** — in `domain/src/main/kotlin/com/syes/mgalery/domain/model/Media.kt`, add inside `MediaFilter` after `Folder`:

```kotlin
    /** Tag search (spec §3.3): pictures carrying every tag in [tagIds]. */
    data class Tagged(val tagIds: Set<Long>) : MediaFilter
```

- [ ] **Step 4: `ObserveTagSearch`** — append to `domain/.../usecase/tag/TagUseCases.kt` (add imports `androidx.paging.PagingData`, `com.syes.mgalery.domain.model.MediaFilter`, `com.syes.mgalery.domain.model.MediaItem`, `com.syes.mgalery.domain.repository.MediaRepository`):

```kotlin
class ObserveTagSearch @Inject constructor(private val repository: MediaRepository) {
    /** Visible pictures carrying every tag in [tagIds], newest first; nothing for no tags. */
    operator fun invoke(tagIds: Set<Long>): Flow<PagingData<MediaItem>> =
        if (tagIds.isEmpty()) {
            flowOf(PagingData.empty())
        } else {
            repository.pagedMedia(MediaFilter.Tagged(tagIds))
        }
}
```

- [ ] **Step 5: Fake** — in `domain/src/testFixtures/.../testing/FakeMediaRepository.kt`, add after `detailsById`:

```kotlin
    /** Tag IDs per picture, for [MediaFilter.Tagged]. */
    val mediaTags = mutableMapOf<Long, Set<Long>>()
```

and add the branch to `matches`:

```kotlin
        is MediaFilter.Tagged ->
            filter.tagIds.isNotEmpty() && mediaTags[id].orEmpty().containsAll(filter.tagIds)
```

- [ ] **Step 6: `MediaDao`** — in `data/src/main/kotlin/com/syes/mgalery/data/db/MediaDao.kt` add after the `FILTER` constant:

```kotlin
// AND search (spec §5.2): pictures carrying every one of the :tagCount distinct IDs in :tagIds.
private const val HAS_ALL_TAGS =
    "m.id IN (SELECT mediaId FROM media_tags WHERE tagId IN (:tagIds) " +
        "GROUP BY mediaId HAVING COUNT(DISTINCT tagId) = :tagCount)"
```

and add after `countBefore`:

```kotlin
    /** Tag search, newest first: the same order as every grid. */
    @Query(
        "SELECT m.*, (f.mediaId IS NOT NULL) AS isFavorite $FROM_WITH_FAVORITES " +
            "WHERE $VISIBLE AND $HAS_ALL_TAGS ORDER BY m.sortKey DESC, m.id DESC",
    )
    fun pagedTagged(tagIds: List<Long>, tagCount: Int): PagingSource<Int, MediaWithFavorite>

    /** Number of matches ordered before (sortKey, id) — the item's index in [pagedTagged]. */
    @Query(
        "SELECT COUNT(*) FROM media m WHERE $VISIBLE AND $HAS_ALL_TAGS " +
            "AND (m.sortKey > :sortKey OR (m.sortKey = :sortKey AND m.id > :id))",
    )
    suspend fun countBeforeTagged(tagIds: List<Long>, tagCount: Int, sortKey: Long, id: Long): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM media m WHERE m.id = :mediaId AND $VISIBLE " +
            "AND $HAS_ALL_TAGS)",
    )
    suspend fun matchesTags(mediaId: Long, tagIds: List<Long>, tagCount: Int): Boolean
```

- [ ] **Step 7: Repository** — replace `data/src/main/kotlin/com/syes/mgalery/data/media/RoomMediaRepository.kt`:

```kotlin
package com.syes.mgalery.data.media

import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.map
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.MediaWithFavorite
import com.syes.mgalery.data.sync.MediaStoreSource
import com.syes.mgalery.data.sync.MediaSyncer
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.MediaRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class RoomMediaRepository @Inject constructor(
    private val dao: MediaDao,
    private val syncer: MediaSyncer,
    private val source: MediaStoreSource,
    private val detailsReader: MediaDetailsReader,
) : MediaRepository {

    override fun pagedMedia(filter: MediaFilter, startAt: Int): Flow<PagingData<MediaItem>> =
        Pager(
            config = PagingConfig(
                pageSize = PAGE_SIZE,
                enablePlaceholders = true,
                jumpThreshold = PAGE_SIZE * 3,
            ),
            initialKey = startAt,
            pagingSourceFactory = { pagingSource(filter) },
        ).flow.map { page -> page.map { it.toDomain() } }

    override fun albums(): Flow<Albums> = combine(
        dao.collection(favoritesOnly = false),
        dao.collection(favoritesOnly = true),
        dao.folders(),
    ) { all, favorites, folders ->
        Albums(
            all = Album(MediaFilter.All, name = null, coverUri = all.coverUri, count = all.count),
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

    override suspend fun positionOf(filter: MediaFilter, mediaId: Long): Int? {
        val item = dao.get(mediaId)?.takeIf { !it.isTrashed && it.isAvailable } ?: return null
        if (filter is MediaFilter.Tagged) {
            val tagIds = filter.tagIds.toList()
            if (tagIds.isEmpty() || !dao.matchesTags(mediaId, tagIds, tagIds.size)) return null
            return dao.countBeforeTagged(tagIds, tagIds.size, item.sortKey, item.id)
        }
        val query = filter.toQuery()
        if (query.bucketId != null && item.bucketId != query.bucketId) return null
        if (query.favoritesOnly && !dao.isFavorite(mediaId)) return null
        return dao.countBefore(query.bucketId, query.favoritesOnly, item.sortKey, item.id)
    }

    override suspend fun details(mediaId: Long): MediaDetails? {
        val entity = dao.get(mediaId) ?: return null
        return withContext(Dispatchers.IO) { detailsReader.read(entity) }
    }

    override suspend fun toggleFavorites(mediaIds: List<Long>) {
        if (mediaIds.isNotEmpty()) dao.toggleFavorites(mediaIds, System.currentTimeMillis())
    }

    // One query keeps the newest-first order; selections stay far below SQLite's 32,766-parameter
    // limit (API 35+), as in toggleFavorites.
    override suspend fun urisOf(mediaIds: List<Long>): List<String> = dao.visibleUris(mediaIds)

    override suspend fun sync() {
        try {
            syncer.sync()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Media sync failed; keeping the last good index", e)
        }
    }

    override fun externalChanges(): Flow<Unit> = source.changes()

    // A tag search passes its distinct IDs and their count (the AND rule's HAVING clause).
    private fun pagingSource(filter: MediaFilter): PagingSource<Int, MediaWithFavorite> =
        when (filter) {
            is MediaFilter.Tagged -> filter.tagIds.toList().let { dao.pagedTagged(it, it.size) }
            else -> filter.toQuery().let { dao.paged(it.bucketId, it.favoritesOnly) }
        }

    private data class Query(val bucketId: Long?, val favoritesOnly: Boolean)

    /** Album filters only: tag searches have their own queries. */
    private fun MediaFilter.toQuery(): Query = when (this) {
        MediaFilter.All -> Query(bucketId = null, favoritesOnly = false)
        MediaFilter.Favorites -> Query(bucketId = null, favoritesOnly = true)
        is MediaFilter.Folder -> Query(bucketId = bucketId, favoritesOnly = false)
        is MediaFilter.Tagged -> throw IllegalArgumentException("Tag searches use pagedTagged")
    }

    private companion object {
        const val TAG = "RoomMediaRepository"

        /** Divisible by every column count (2–6) so pages end on full rows. */
        const val PAGE_SIZE = 60
    }
}
```

- [ ] **Step 8: Viewer key for search results** — in `app/src/main/java/com/syes/mgalery/navigation/VeilKeys.kt`:

Add inside `AlbumRef` after `Folder`:

```kotlin
    /** Search results: the viewer pages through pictures carrying every one of [tagIds]. */
    @Serializable
    data class Tagged(val tagIds: List<Long>) : AlbumRef
```

Add a branch to each `when`:

```kotlin
    is AlbumRef.Tagged -> MediaFilter.Tagged(tagIds.toSet())
```
(in `toFilter`),

```kotlin
    is MediaFilter.Tagged -> AlbumRef.Tagged(albumFilter.tagIds.sorted())
```
(in `toRef`), and

```kotlin
    is AlbumRef.Tagged -> stringResource(R.string.tab_search)
```
(in `title`).

In `app/src/main/res/values/strings.xml` add after `tab_albums`:

```xml
    <string name="tab_search">Search</string>
```

- [ ] **Step 9: Run the tests** — Run (Gradle tool): `:domain:test :data:testDebugUnitTest :app:testDebugUnitTest`
Expected: PASS (5 new `:data` tests; nothing else changes behaviour).

- [ ] **Step 10: ktlint + stage** — Gradle tool: `ktlintFormat ktlintCheck`; then `git add data/src/test/kotlin/com/syes/mgalery/data/db/TagSearchTest.kt data/src/test/kotlin/com/syes/mgalery/data/media/RoomMediaRepositoryTest.kt`.

- [ ] **Checkpoint A (user commits)** — Gradle tool: `:domain:test :data:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug`, all green. Stop and tell the user Phase A is ready to commit. Suggested message: `feat(m3): per-row fingerprint, tags schema and AND tag search`.

---

## Phase B — Screens and navigation

### Task 5: Tag picker sheet (strings, shared name errors, ViewModel, content)

**Files:**
- Modify: `app/src/main/res/values/strings.xml`
- Create: `app/src/main/java/com/syes/mgalery/feature/tags/TagNameErrorText.kt`, `.../feature/tags/TagPickerContract.kt`, `.../feature/tags/TagPickerViewModel.kt`, `.../feature/tags/TagPickerSheet.kt`
- Test: `app/src/test/java/com/syes/mgalery/feature/tags/TagPickerViewModelTest.kt`

- [ ] **Step 1: Strings** — in `app/src/main/res/values/strings.xml` add before `<!-- Settings -->` (the whole M3 block, used by Tasks 5–9):

```xml
    <!-- Tags -->
    <string name="action_tag">Tag</string>
    <string name="action_tags">Tags</string>
    <string name="viewer_tags">Edit tags</string>
    <plurals name="tag_picker_title">
        <item quantity="one">Tag %d photo</item>
        <item quantity="other">Tag %d photos</item>
    </plurals>
    <string name="tag_picker_field">Find or create a tag</string>
    <string name="tag_picker_create">Create “%1$s”</string>
    <string name="tag_picker_no_tags">No tags yet. Type a name to create one.</string>
    <string name="tag_name_empty">Enter a name</string>
    <string name="tag_name_too_long">Use %1$d characters or fewer</string>
    <string name="tag_name_duplicate">A tag with this name already exists</string>
    <string name="tags_title">Tags</string>
    <string name="tags_empty">No tags yet</string>
    <string name="tags_empty_body">Tag photos from a selection or the viewer, then find them in Search.</string>
    <string name="tags_rename">Rename</string>
    <string name="tags_rename_title">Rename tag</string>
    <string name="tags_name_label">Name</string>
    <string name="tags_save">Save</string>
    <string name="tags_delete_title">Delete “%1$s”?</string>
    <plurals name="tags_delete_body">
        <item quantity="one">It will be removed from %d photo. The photo stays in your gallery.</item>
        <item quantity="other">It will be removed from %d photos. The photos stay in your gallery.</item>
    </plurals>

    <!-- Search -->
    <string name="search_filter">Filter tags</string>
    <string name="search_clear_filter">Clear filter</string>
    <string name="search_no_tags_match">No tags match “%1$s”</string>
    <string name="search_pick">Pick one or more tags</string>
    <string name="search_pick_body">Photos with all the selected tags show up here, newest first.</string>
    <string name="search_no_results">No photos have all these tags</string>
```

and after `details_no_maps_app`:

```xml
    <string name="details_tags">Tags</string>
    <string name="details_no_tags">No tags</string>
```

- [ ] **Step 2: Write the failing test**

`app/src/test/java/com/syes/mgalery/feature/tags/TagPickerViewModelTest.kt`
```kotlin
package com.syes.mgalery.feature.tags

import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.usecase.tag.AssignTags
import com.syes.mgalery.domain.usecase.tag.CreateTag
import com.syes.mgalery.domain.usecase.tag.ObserveTagCounts
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.domain.usecase.tag.RemoveTags
import com.syes.mgalery.feature.tags.TagPickerContract.Intent
import com.syes.mgalery.feature.tags.TagPickerContract.Row
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TagPickerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val tags = FakeTagRepository()

    private fun viewModel(vararg mediaIds: Long) = TagPickerViewModel(
        mediaIds.toList(),
        ObserveTags(tags),
        ObserveTagCounts(tags),
        CreateTag(tags),
        AssignTags(tags),
        RemoveTags(tags),
    )

    @Test
    fun `lists regular tags with how many of the photos carry each`() = runTest {
        val beach = tags.add("Beach")
        val city = tags.add("City")
        val dogs = tags.add("Dogs")
        tags.add("Ana", isPrivate = true)
        tags.assign(listOf(1, 2), listOf(beach.id))
        tags.assign(listOf(1), listOf(city.id))

        val state = viewModel(1, 2).state.value

        assertEquals(
            listOf(Row(beach, TagCheck.ALL), Row(city, TagCheck.SOME), Row(dogs, TagCheck.NONE)),
            state.rows,
        )
        assertEquals(2, state.mediaCount)
        assertTrue(state.loaded)
    }

    @Test
    fun `a tap gives the tag to every photo unless all of them have it`() = runTest {
        val city = tags.add("City")
        tags.assign(listOf(1), listOf(city.id))
        val viewModel = viewModel(1, 2)

        viewModel.onIntent(Intent.TagClicked(viewModel.state.value.rows.single()))
        assertEquals(TagCheck.ALL, viewModel.state.value.rows.single().check)

        viewModel.onIntent(Intent.TagClicked(viewModel.state.value.rows.single()))
        assertEquals(TagCheck.NONE, viewModel.state.value.rows.single().check)
        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)
    }

    @Test
    fun `typing filters the tags and offers a new name`() = runTest {
        tags.add("Beach")
        tags.add("Birthday")
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("bea"))
        assertEquals(listOf("Beach"), viewModel.state.value.rows.map { it.tag.name })
        assertEquals("bea", viewModel.state.value.newName)

        viewModel.onIntent(Intent.QueryChanged(" beach "))
        assertNull(viewModel.state.value.newName)
    }

    @Test
    fun `create gives the new tag to every photo and clears the field`() = runTest {
        val viewModel = viewModel(1, 2)

        viewModel.onIntent(Intent.QueryChanged("  Trip "))
        viewModel.onIntent(Intent.CreateClicked)

        val trip = viewModel.state.value.rows.single()
        assertEquals("Trip", trip.tag.name)
        assertEquals(TagCheck.ALL, trip.check)
        assertEquals("", viewModel.state.value.query)
        assertEquals(setOf(1L to trip.tag.id, 2L to trip.tag.id), tags.assignments.value)
    }

    @Test
    fun `a name a hidden tag uses shows an inline error until the text changes`() = runTest {
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("private"))
        assertEquals("private", viewModel.state.value.newName)
        viewModel.onIntent(Intent.CreateClicked)
        assertEquals(TagNameError.DUPLICATE, viewModel.state.value.error)

        viewModel.onIntent(Intent.QueryChanged("privat"))
        assertNull(viewModel.state.value.error)
    }

    @Test
    fun `a name over the limit shows an inline error`() = runTest {
        val viewModel = viewModel(1)

        viewModel.onIntent(Intent.QueryChanged("a".repeat(41)))
        viewModel.onIntent(Intent.CreateClicked)

        assertEquals(TagNameError.TOO_LONG, viewModel.state.value.error)
        assertTrue(viewModel.state.value.rows.isEmpty())
    }
}
```

- [ ] **Step 3: Run it to verify it fails**

Run (Gradle tool): `:app:testDebugUnitTest --tests "com.syes.mgalery.feature.tags.TagPickerViewModelTest"`
Expected: FAIL to compile — `TagPickerViewModel`, `TagPickerContract` unresolved.

- [ ] **Step 4: `app/src/main/java/com/syes/mgalery/feature/tags/TagNameErrorText.kt`**

```kotlin
package com.syes.mgalery.feature.tags

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.syes.mgalery.R
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.policy.TagNamePolicy

/** Inline text for a refused tag name (spec §7), shared by the picker and the Tag manager. */
@Composable
fun tagNameErrorText(error: TagNameError): String = when (error) {
    TagNameError.EMPTY -> stringResource(R.string.tag_name_empty)
    TagNameError.TOO_LONG -> stringResource(R.string.tag_name_too_long, TagNamePolicy.MAX_LENGTH)
    TagNameError.DUPLICATE -> stringResource(R.string.tag_name_duplicate)
}
```

- [ ] **Step 5: `app/src/main/java/com/syes/mgalery/feature/tags/TagPickerContract.kt`**

```kotlin
package com.syes.mgalery.feature.tags

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagNameError

object TagPickerContract {
    /** A listed tag and whether all, some or none of the photos carry it. */
    data class Row(val tag: Tag, val check: TagCheck)

    data class State(
        val mediaCount: Int,
        val query: String = "",
        /** Regular tags whose name contains the trimmed [query], by name. */
        val rows: List<Row> = emptyList(),
        /** False until the tag list first arrives. */
        val loaded: Boolean = false,
        /** Whether any regular tag exists (otherwise the "no tags yet" hint shows). */
        val hasTags: Boolean = false,
        /** The trimmed [query] when no listed tag has that name: offered as "Create …". */
        val newName: String? = null,
        /** Why the last create was refused; cleared when the text changes. */
        val error: TagNameError? = null,
    ) : UiState

    sealed interface Intent : UiIntent {
        data class QueryChanged(val query: String) : Intent

        /** Carries the row as shown, so the tap acts on what the user saw. */
        data class TagClicked(val row: Row) : Intent

        data object CreateClicked : Intent
    }

    /** No one-off effects: every change shows in the state. */
    sealed interface Effect : UiEffect
}
```

- [ ] **Step 6: `app/src/main/java/com/syes/mgalery/feature/tags/TagPickerViewModel.kt`**

```kotlin
package com.syes.mgalery.feature.tags

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagScope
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Tags for 1..n photos (spec §6.3). Every tap applies at once, because the sheet can be dismissed
 * at any moment: a tag some or none of the photos carry goes to all of them, a tag all of them
 * carry is removed from all. M3 lists regular tags only; M4 adds private ones while unlocked.
 */
@HiltViewModel(assistedFactory = TagPickerViewModel.Factory::class)
class TagPickerViewModel @AssistedInject constructor(
    @Assisted private val mediaIds: List<Long>,
    observeTags: ObserveTags,
    observeTagCounts: ObserveTagCounts,
    private val createTag: CreateTag,
    private val assignTags: AssignTags,
    private val removeTags: RemoveTags,
) : MviViewModel<State, Intent, Effect>(State(mediaCount = mediaIds.size)) {

    private val query = MutableStateFlow("")

    /** A create in flight: a second tap would only report its own new name as taken. */
    private var creating = false

    init {
        combine(
            observeTags(TagScope.REGULAR),
            observeTagCounts(mediaIds),
            query,
        ) { tags, counts, text -> listing(tags, counts, text.trim()) }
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
            is Intent.TagClicked -> viewModelScope.launch {
                val tagIds = listOf(intent.row.tag.id)
                if (intent.row.check == TagCheck.ALL) {
                    removeTags(mediaIds, tagIds)
                } else {
                    assignTags(mediaIds, tagIds)
                }
            }

            Intent.CreateClicked -> create()
        }
    }

    private fun create() {
        if (creating) return
        creating = true
        val name = currentState.query
        viewModelScope.launch {
            try {
                when (val result = createTag(name, isPrivate = false)) {
                    is TagEditResult.Saved -> {
                        assignTags(mediaIds, listOf(result.tag.id))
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
        fun create(mediaIds: List<Long>): TagPickerViewModel
    }
}
```

- [ ] **Step 7: `app/src/main/java/com/syes/mgalery/feature/tags/TagPickerSheet.kt`**

```kotlin
package com.syes.mgalery.feature.tags

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagCheck
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.feature.tags.TagPickerContract.Intent
import com.syes.mgalery.feature.tags.TagPickerContract.Row
import com.syes.mgalery.feature.tags.TagPickerContract.State

/** Content of the Tag picker sheet entries (the sheet comes from `BottomSheetSceneStrategy`). */
@Composable
fun TagPickerRoute(
    mediaIds: List<Long>,
    viewModel: TagPickerViewModel = hiltViewModel<TagPickerViewModel, TagPickerViewModel.Factory> {
        it.create(mediaIds)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    TagPickerContent(state = state, onIntent = viewModel::onIntent)
}

/** Title, a find-or-create field with inline errors, then "Create …" and the tri-state rows. */
@Composable
fun TagPickerContent(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    // The sheet is its own window: imePadding keeps the field and the list above the keyboard.
    Column(modifier.fillMaxWidth().imePadding().padding(bottom = 16.dp)) {
        Text(
            pluralStringResource(R.plurals.tag_picker_title, state.mediaCount, state.mediaCount),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        val error = state.error
        OutlinedTextField(
            value = state.query,
            onValueChange = { onIntent(Intent.QueryChanged(it)) },
            label = { Text(stringResource(R.string.tag_picker_field)) },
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
            keyboardActions = KeyboardActions(
                onDone = { if (state.newName != null) onIntent(Intent.CreateClicked) },
            ),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        )
        if (state.loaded && !state.hasTags && state.newName == null) {
            Text(
                stringResource(R.string.tag_picker_no_tags),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
            )
        }
        // The sheet's surface shows through (ListItem would paint its own container).
        val rowColors = ListItemDefaults.colors(containerColor = Color.Transparent)
        LazyColumn(Modifier.fillMaxWidth()) {
            val newName = state.newName
            if (newName != null) {
                item(key = "create") {
                    ListItem(
                        headlineContent = {
                            Text(stringResource(R.string.tag_picker_create, newName))
                        },
                        leadingContent = { Icon(Icons.Outlined.Add, contentDescription = null) },
                        colors = rowColors,
                        modifier = Modifier.clickable { onIntent(Intent.CreateClicked) },
                    )
                }
            }
            items(state.rows, key = { it.tag.id }) { row ->
                TagRow(row, rowColors, onClick = { onIntent(Intent.TagClicked(row)) })
            }
        }
    }
}

/** ☑ all, ▣ some, ☐ none of the photos; the whole row toggles (TalkBack: a checkbox). */
@Composable
private fun TagRow(row: Row, colors: ListItemColors, onClick: () -> Unit) {
    val toggleState = when (row.check) {
        TagCheck.ALL -> ToggleableState.On
        TagCheck.SOME -> ToggleableState.Indeterminate
        TagCheck.NONE -> ToggleableState.Off
    }
    ListItem(
        headlineContent = { Text(row.tag.name) },
        leadingContent = { TriStateCheckbox(state = toggleState, onClick = null) },
        colors = colors,
        modifier = Modifier.triStateToggleable(
            state = toggleState,
            role = Role.Checkbox,
            onClick = onClick,
        ),
    )
}

@PreviewLightDark
@Composable
private fun TagPickerPreview() {
    val rows = listOf(
        Row(Tag(2, "Beach", isPrivate = false, isBuiltIn = false), TagCheck.ALL),
        Row(Tag(3, "Birthday", isPrivate = false, isBuiltIn = false), TagCheck.SOME),
        Row(Tag(4, "Dogs", isPrivate = false, isBuiltIn = false), TagCheck.NONE),
    )
    VeilTheme {
        Surface {
            TagPickerContent(
                state = State(mediaCount = 3, rows = rows, loaded = true, hasTags = true),
                onIntent = {},
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun TagPickerErrorPreview() {
    VeilTheme {
        Surface {
            TagPickerContent(
                state = State(
                    mediaCount = 1,
                    query = "private",
                    loaded = true,
                    newName = "private",
                    error = TagNameError.DUPLICATE,
                ),
                onIntent = {},
            )
        }
    }
}
```

- [ ] **Step 8: Run the test** — same command as Step 3. Expected: PASS (6 tests).

- [ ] **Step 9: ktlint + stage** — Gradle tool: `ktlintFormat ktlintCheck`; then `git add app/src/main/java/com/syes/mgalery/feature/tags/TagNameErrorText.kt app/src/main/java/com/syes/mgalery/feature/tags/TagPickerContract.kt app/src/main/java/com/syes/mgalery/feature/tags/TagPickerViewModel.kt app/src/main/java/com/syes/mgalery/feature/tags/TagPickerSheet.kt app/src/test/java/com/syes/mgalery/feature/tags/TagPickerViewModelTest.kt`.

### Task 6: Entry points — selection bar Tag, viewer Tags, picker sheet entries

**Files:**
- Modify: `app/src/main/java/com/syes/mgalery/feature/grid/{GridContract,GridViewModel,GridScreen}.kt`, `app/.../feature/viewer/{ViewerContract,ViewerViewModel,ViewerScreen}.kt`, `app/.../feature/home/HomeScreen.kt`, `app/.../navigation/VeilKeys.kt`, `app/.../navigation/VeilNavigation.kt`
- Test (modify): `app/src/test/java/com/syes/mgalery/feature/grid/GridViewModelTest.kt`, `app/src/test/java/com/syes/mgalery/feature/viewer/ViewerViewModelTest.kt`

- [ ] **Step 1: Write the failing tests**

Append to `GridViewModelTest`:

```kotlin
    @Test
    fun `tag opens the picker for the selection and ends it`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.SelectionChanged(setOf(1L, 3L)))

        viewModel.effects.test {
            viewModel.onIntent(Intent.TagSelected)
            assertEquals(Effect.OpenTagPicker(listOf(1L, 3L)), awaitItem())
            viewModel.onIntent(Intent.TagSelected) // a double tap opens nothing more
            expectNoEvents()
        }
        assertTrue(viewModel.state.value.selection.isEmpty())
    }
```

Append to `ViewerViewModelTest`:

```kotlin
    @Test
    fun `tags opens the picker for the current picture`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.TagsClicked(media.items.value[1]))
            assertEquals(Effect.OpenTags(2), awaitItem())
        }
    }
```

- [ ] **Step 2: Run them to verify they fail**

Run (Gradle tool): `:app:testDebugUnitTest --tests "com.syes.mgalery.feature.grid.GridViewModelTest" --tests "com.syes.mgalery.feature.viewer.ViewerViewModelTest"`
Expected: FAIL to compile — `TagSelected`, `OpenTagPicker`, `TagsClicked`, `OpenTags` unresolved.

- [ ] **Step 3: Grid contract and ViewModel**

In `GridContract.Intent` add after `data object ShareSelected : Intent`:

```kotlin
        data object TagSelected : Intent
```

In `GridContract.Effect` add after `Share`:

```kotlin
        data class OpenTagPicker(val mediaIds: List<Long>) : Effect
```

In `GridViewModel.handleIntent` add after the `Intent.ShareSelected` branch:

```kotlin
            Intent.TagSelected -> {
                // The sheet applies every tap at once, so there's nothing to come back to: the
                // selection ends here, like after Share and Favorite (read and cleared first, so a
                // double tap opens one sheet).
                val ids = currentState.selection
                if (ids.isEmpty()) return
                clearSelection()
                emit(Effect.OpenTagPicker(ids.toList()))
            }
```

- [ ] **Step 4: Grid screen** — in `GridScreen.kt`:
  - Add `import androidx.compose.material.icons.outlined.LocalOffer`.
  - In `GridRoute`'s parameters add after `onOpenViewer: (Long) -> Unit,`:

```kotlin
    onOpenTagPicker: (List<Long>) -> Unit,
```

  - In its `CollectEffects` add:

```kotlin
            is Effect.OpenTagPicker -> onOpenTagPicker(effect.mediaIds)
```

  - In the `SelectionTopBar` actions, insert between the Share and Favorite buttons (spec §6.3 order: Share · Tag · Favorite · Delete):

```kotlin
                    IconButton(onClick = { onIntent(Intent.TagSelected) }) {
                        Icon(
                            Icons.Outlined.LocalOffer,
                            contentDescription = stringResource(R.string.action_tag),
                        )
                    }
```

- [ ] **Step 5: Viewer contract, ViewModel and screen**

In `ViewerContract.Intent` add after `ShareClicked`:

```kotlin
        data class TagsClicked(val media: MediaItem) : Intent
```

In `ViewerContract.Effect` add after `OpenDetails`:

```kotlin
        data class OpenTags(val mediaId: Long) : Effect
```

In `ViewerViewModel.handleIntent` add after the `Intent.ShareClicked` branch:

```kotlin
            is Intent.TagsClicked -> emit(Effect.OpenTags(intent.media.id))
```

In `ViewerScreen.kt`:
  - Add `import androidx.compose.material.icons.outlined.LocalOffer`.
  - In `ViewerRoute`'s parameters add after `onOpenDetails: (Long) -> Unit,`:

```kotlin
    onOpenTags: (Long) -> Unit,
```

  - In its `CollectEffects` add:

```kotlin
            is Effect.OpenTags -> onOpenTags(effect.mediaId)
```

  - In `ViewerChrome`, change the comment `// Spec §6.3 order: Favorite · Share · Tags (M3) · Details · Delete.` to `// Spec §6.3 order: Favorite · Share · Tags · Details · Delete.` and insert between the Share and Details buttons:

```kotlin
                IconButton(onClick = { onIntent(Intent.TagsClicked(media)) }) {
                    Icon(
                        Icons.Outlined.LocalOffer,
                        contentDescription = stringResource(R.string.viewer_tags),
                        tint = Color.White,
                    )
                }
```

- [ ] **Step 6: Home passes the picker through** — in `HomeScreen.kt`:
  - In both `HomeRoute` and `HomeScreen` parameter lists, add after `onOpenAlbum: (Album) -> Unit,`:

```kotlin
    onOpenTagPicker: (List<Long>) -> Unit,
```

  - In `HomeRoute`'s `HomeScreen(...)` call add `onOpenTagPicker = onOpenTagPicker,` after `onOpenAlbum = onOpenAlbum,`.
  - In the `Tab.PHOTOS -> GridRoute(...)` call add `onOpenTagPicker = onOpenTagPicker,` after `onOpenViewer = onOpenPhoto,`.

- [ ] **Step 7: Keys** — in `VeilKeys.kt` add after `DetailsKey`:

```kotlin
/** The Tag picker sheet for a grid selection. */
@Serializable
data class TagPickerKey(val mediaIds: List<Long>) : NavKey

/** The Tag picker sheet over the viewer (its own key: light status-bar icons over black). */
@Serializable
data class ViewerTagsKey(val mediaId: Long) : NavKey
```

- [ ] **Step 8: Navigation** — in `VeilNavigation.kt`:
  - Add `import com.syes.mgalery.feature.tags.TagPickerRoute`.
  - In the `entry<HomeKey>` `HomeRoute(...)` call add after the `onOpenAlbum` lambda:

```kotlin
                            onOpenTagPicker = { mediaIds ->
                                guard { backStack.push(TagPickerKey(mediaIds)) }
                            },
```

  - In the `entry<AlbumKey>` `GridRoute(...)` call add after the `onOpenViewer` lambda:

```kotlin
                            onOpenTagPicker = { mediaIds ->
                                guard { backStack.push(TagPickerKey(mediaIds)) }
                            },
```

  - In the `entry<ViewerKey>` `ViewerRoute(...)` call add after the `onOpenDetails` lambda:

```kotlin
                            onOpenTags = { mediaId ->
                                guard { backStack.push(ViewerTagsKey(mediaId)) }
                            },
```

  - Add after the `entry<DetailsKey>` block:

```kotlin
                    // Over the grid: the bars follow the theme (the scrim only dims it).
                    entry<TagPickerKey>(
                        metadata = BottomSheetSceneStrategy.bottomSheet(
                            ModalBottomSheetProperties(
                                isAppearanceLightStatusBars = !darkTheme,
                                isAppearanceLightNavigationBars = !darkTheme,
                            ),
                        ),
                    ) { key ->
                        TagPickerRoute(mediaIds = key.mediaIds)
                    }
                    // Over the black viewer, like Details. Closing the viewer pops it too.
                    entry<ViewerTagsKey>(
                        metadata = BottomSheetSceneStrategy.bottomSheet(
                            ModalBottomSheetProperties(
                                isAppearanceLightStatusBars = false,
                                isAppearanceLightNavigationBars = !darkTheme,
                            ),
                        ),
                    ) { key ->
                        TagPickerRoute(mediaIds = listOf(key.mediaId))
                    }
```

- [ ] **Step 9: Run the tests** — Run (Gradle tool): `:app:testDebugUnitTest :app:assembleDebug`
Expected: PASS (2 new tests) and BUILD SUCCESSFUL.

- [ ] **Step 10: ktlint** — Gradle tool: `ktlintFormat ktlintCheck`. No new files to stage.

### Task 7: Details sheet — tag chips

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/designsystem/component/TagLabel.kt`
- Modify: `app/src/main/java/com/syes/mgalery/feature/details/{DetailsContract,DetailsViewModel,DetailsSheet}.kt`
- Test (modify): `app/src/test/java/com/syes/mgalery/feature/details/DetailsViewModelTest.kt`

- [ ] **Step 1: Write the failing test** — replace `DetailsViewModelTest.kt`:

```kotlin
package com.syes.mgalery.feature.details

import app.cash.turbine.test
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaDetails
import com.syes.mgalery.domain.usecase.media.GetMediaDetails
import com.syes.mgalery.domain.usecase.tag.ObserveMediaTags
import com.syes.mgalery.feature.details.DetailsContract.Effect
import com.syes.mgalery.feature.details.DetailsContract.Intent
import com.syes.mgalery.feature.details.DetailsContract.State
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DetailsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val media = FakeMediaRepository()
    private val tags = FakeTagRepository()

    private fun viewModel() = DetailsViewModel(5, GetMediaDetails(media), ObserveMediaTags(tags))

    @Test
    fun `loads the details`() = runTest {
        val details = mediaDetails()
        media.detailsById[5] = details
        assertEquals(State(loading = false, details = details), viewModel().state.value)
    }

    @Test
    fun `a missing picture stops loading without details`() = runTest {
        assertEquals(State(loading = false, details = null), viewModel().state.value)
    }

    @Test
    fun `open in maps emits the location`() = runTest {
        val point = GeoPoint(4.711, -74.0721)
        media.detailsById[5] = mediaDetails(location = point)
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.OpenInMapsClicked)
            assertEquals(Effect.OpenMap(point), awaitItem())
        }
    }

    @Test
    fun `shows the picture's regular tags and follows changes`() = runTest {
        val beach = tags.add("Beach")
        val ana = tags.add("Ana", isPrivate = true)
        tags.assign(listOf(5), listOf(beach.id, ana.id))
        val viewModel = viewModel()

        assertEquals(listOf(beach), viewModel.state.value.tags)

        tags.remove(listOf(5), listOf(beach.id))
        assertEquals(emptyList<Tag>(), viewModel.state.value.tags)
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run (Gradle tool): `:app:testDebugUnitTest --tests "com.syes.mgalery.feature.details.DetailsViewModelTest"`
Expected: FAIL to compile — `DetailsViewModel` takes no `ObserveMediaTags`, `State.tags` unresolved.

- [ ] **Step 3: Contract** — in `DetailsContract.kt` add `import com.syes.mgalery.domain.model.Tag` and replace `State`:

```kotlin
    /** [tags] are live: the regular tags on the picture (M4 adds revealed private ones). */
    data class State(
        val loading: Boolean = true,
        val details: MediaDetails? = null,
        val tags: List<Tag> = emptyList(),
    ) : UiState
```

- [ ] **Step 4: ViewModel** — replace `DetailsViewModel.kt`:

```kotlin
package com.syes.mgalery.feature.details

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.media.GetMediaDetails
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
    getMediaDetails: GetMediaDetails,
    observeMediaTags: ObserveMediaTags,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        viewModelScope.launch {
            val details = getMediaDetails(mediaId)
            reduce { copy(loading = false, details = details) }
        }
        // Regular tags only until M4 (private ones show only while unlocked and revealed).
        observeMediaTags(mediaId, TagScope.REGULAR)
            .onEach { tags -> reduce { copy(tags = tags) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.OpenInMapsClicked ->
                currentState.details?.location?.let { emit(Effect.OpenMap(it)) }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(mediaId: Long): DetailsViewModel
    }
}
```

- [ ] **Step 5: `app/src/main/java/com/syes/mgalery/designsystem/component/TagLabel.kt`**

```kotlin
package com.syes.mgalery.designsystem.component

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.syes.mgalery.designsystem.theme.VeilTheme

/** A read-only tag name: a chip that does nothing on tap would mislead TalkBack. */
@Composable
fun TagLabel(name: String, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier,
    ) {
        Text(
            name,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@PreviewLightDark
@Composable
private fun TagLabelPreview() {
    VeilTheme { TagLabel("Beach") }
}
```

- [ ] **Step 6: Sheet** — in `DetailsSheet.kt`:
  - Add imports `androidx.compose.foundation.layout.Arrangement`, `androidx.compose.foundation.layout.ExperimentalLayoutApi`, `androidx.compose.foundation.layout.FlowRow`, `com.syes.mgalery.designsystem.component.TagLabel`, `com.syes.mgalery.domain.model.Tag`.
  - In `DetailsContent`, replace `else -> DetailsRows(details, onIntent)` with:

```kotlin
            else -> {
                DetailsRows(details, onIntent)
                DetailTags(state.tags)
            }
```

  - Add after `DetailRow`:

```kotlin
/** Spec §6.3 "tag chips": read-only here; the viewer's Tags action edits them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailTags(tags: List<Tag>) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            stringResource(R.string.details_tags),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (tags.isEmpty()) {
            Text(
                stringResource(R.string.details_no_tags),
                style = MaterialTheme.typography.bodyLarge,
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                tags.forEach { TagLabel(it.name) }
            }
        }
    }
}
```

  - In `DetailsPreview`, replace the `DetailsContent(...)` call with:

```kotlin
            DetailsContent(
                state = State(
                    loading = false,
                    details = details,
                    tags = listOf(
                        Tag(2, "Beach", isPrivate = false, isBuiltIn = false),
                        Tag(3, "Family", isPrivate = false, isBuiltIn = false),
                    ),
                ),
                onIntent = {},
            )
```

- [ ] **Step 7: Run the test** — same command as Step 2. Expected: PASS (4 tests).

- [ ] **Step 8: ktlint + stage** — Gradle tool: `ktlintFormat ktlintCheck`; then `git add app/src/main/java/com/syes/mgalery/designsystem/component/TagLabel.kt`.

### Task 8: Search tab

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/feature/search/SearchContract.kt`, `.../feature/search/SearchViewModel.kt`, `.../feature/search/SearchScreen.kt`
- Modify: `app/.../feature/home/HomeScreen.kt`, `app/.../navigation/VeilNavigation.kt`
- Test: `app/src/test/java/com/syes/mgalery/feature/search/SearchViewModelTest.kt`

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/syes/mgalery/feature/search/SearchViewModelTest.kt`
```kotlin
package com.syes.mgalery.feature.search

import androidx.paging.testing.asSnapshot
import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTagSearch
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.search.SearchContract.Effect
import com.syes.mgalery.feature.search.SearchContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SearchViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 3))
    private val media = FakeMediaRepository()
    private val tags = FakeTagRepository()

    private fun viewModel() = SearchViewModel(
        ObserveTags(tags),
        ObserveTagSearch(media),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
    )

    @Test
    fun `chips list regular tags filtered by the text, selected ones first`() = runTest {
        val beach = tags.add("Beach")
        val birthday = tags.add("Birthday")
        val city = tags.add("City")
        tags.add("Ana", isPrivate = true)
        val viewModel = viewModel()
        assertEquals(listOf(beach, birthday, city), viewModel.state.value.chips)

        viewModel.onIntent(Intent.TagToggled(city.id))
        viewModel.onIntent(Intent.QueryChanged("b"))
        assertEquals(listOf(city, beach, birthday), viewModel.state.value.chips)

        viewModel.onIntent(Intent.QueryChanged("BIRTH "))
        assertEquals(listOf(city, birthday), viewModel.state.value.chips)
    }

    @Test
    fun `selected tags find the photos having all of them, newest first`() = runTest {
        val beach = tags.add("Beach")
        val dogs = tags.add("Dogs")
        media.items.value = listOf(
            mediaItem(3, takenAt = 300),
            mediaItem(2, takenAt = 200),
            mediaItem(1, takenAt = 100),
        )
        media.mediaTags[3] = setOf(beach.id, dogs.id)
        media.mediaTags[2] = setOf(beach.id)
        media.mediaTags[1] = setOf(beach.id, dogs.id)
        val viewModel = viewModel()

        viewModel.onIntent(Intent.TagToggled(beach.id))
        viewModel.onIntent(Intent.TagToggled(dogs.id))

        assertEquals(listOf(3L, 1L), viewModel.results.asSnapshot().photoIds())
    }

    @Test
    fun `nothing selected finds nothing`() = runTest {
        media.items.value = listOf(mediaItem(1))

        assertTrue(viewModel().results.asSnapshot().isEmpty())
    }

    @Test
    fun `a deleted tag leaves the selection`() = runTest {
        val beach = tags.add("Beach")
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TagToggled(beach.id))
        assertEquals(setOf(beach.id), viewModel.state.value.selected)

        tags.delete(beach.id)

        assertEquals(emptySet<Long>(), viewModel.state.value.selected)
    }

    @Test
    fun `a result opens the viewer over the search, tags sorted`() = runTest {
        val beach = tags.add("Beach")
        val dogs = tags.add("Dogs")
        val viewModel = viewModel()
        viewModel.onIntent(Intent.TagToggled(dogs.id))
        viewModel.onIntent(Intent.TagToggled(beach.id))

        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotoClicked(7))
            assertEquals(Effect.OpenViewer(listOf(beach.id, dogs.id), 7), awaitItem())
        }
    }

    @Test
    fun `only the built-in tag means no tags to search yet`() = runTest {
        val state = viewModel().state.value

        assertTrue(state.loaded)
        assertFalse(state.hasTags)
        assertTrue(state.chips.isEmpty())
    }

    private fun List<TimelineItem>.photoIds() = map { (it as TimelineItem.Photo).media.id }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run (Gradle tool): `:app:testDebugUnitTest --tests "com.syes.mgalery.feature.search.SearchViewModelTest"`
Expected: FAIL to compile — `SearchViewModel`, `SearchContract` unresolved.

- [ ] **Step 3: `app/src/main/java/com/syes/mgalery/feature/search/SearchContract.kt`**

```kotlin
package com.syes.mgalery.feature.search

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.policy.GridColumns

object SearchContract {
    data class State(
        val columns: Int = GridColumns.DEFAULT,
        val query: String = "",
        /** Selected tags first, then the ones whose name contains the trimmed [query]. */
        val chips: List<Tag> = emptyList(),
        val selected: Set<Long> = emptySet(),
        /** False until the tag list first arrives. */
        val loaded: Boolean = false,
        /** Whether any regular tag exists (otherwise the "no tags yet" state shows). */
        val hasTags: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data class QueryChanged(val query: String) : Intent
        data class TagToggled(val tagId: Long) : Intent
        data class ColumnsChanged(val columns: Int) : Intent
        data class PhotoClicked(val mediaId: Long) : Intent
    }

    sealed interface Effect : UiEffect {
        /** Opens the viewer over the current results; [tagIds] sorted, so the key is stable. */
        data class OpenViewer(val tagIds: List<Long>, val mediaId: Long) : Effect
    }
}
```

- [ ] **Step 4: `app/src/main/java/com/syes/mgalery/feature/search/SearchViewModel.kt`**

```kotlin
package com.syes.mgalery.feature.search

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.domain.usecase.tag.ObserveTagSearch
import com.syes.mgalery.domain.usecase.tag.ObserveTags
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.toggled
import com.syes.mgalery.feature.grid.withoutHeaders
import com.syes.mgalery.feature.search.SearchContract.Effect
import com.syes.mgalery.feature.search.SearchContract.Intent
import com.syes.mgalery.feature.search.SearchContract.State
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
 * Spec §3.3 / §6.3: the text filters the chips, the selected chips (AND) list the photos carrying
 * all of them, newest first. Regular tags only until M4. Lives in Home's entry, so it survives
 * tab switches and rotation.
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    observeTags: ObserveTags,
    observeTagSearch: ObserveTagSearch,
    observeAppSettings: ObserveAppSettings,
    private val setGridColumns: SetGridColumns,
) : MviViewModel<State, Intent, Effect>(State()) {

    private val query = MutableStateFlow("")
    private val selected = MutableStateFlow<Set<Long>>(emptySet())

    /** Pictures carrying every selected tag, newest first; empty while nothing is selected. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val results: Flow<PagingData<TimelineItem>> = selected
        .flatMapLatest { tagIds -> observeTagSearch(tagIds) }
        .map { it.withoutHeaders() }
        .cachedIn(viewModelScope)

    init {
        observeAppSettings()
            .map { it.gridColumns }
            .distinctUntilChanged()
            .onEach { columns -> reduce { copy(columns = columns) } }
            .launchIn(viewModelScope)
        combine(observeTags(TagScope.REGULAR), query, selected) { tags, text, picked ->
            // A tag deleted in the Tag manager leaves the search: its chip is gone, so it
            // couldn't be unpicked, and the AND rule would match nothing.
            val existing = tags.mapTo(HashSet()) { it.id }
            val kept: Set<Long> = picked.filterTo(LinkedHashSet()) { it in existing }
            if (kept != picked) selected.value = kept
            val name = text.trim()
            val chips = tags.filter { it.id in kept } +
                tags.filter { it.id !in kept && it.name.contains(name, ignoreCase = true) }
            Listing(chips, kept, hasTags = tags.isNotEmpty())
        }
            .onEach { listing ->
                reduce {
                    copy(
                        chips = listing.chips,
                        selected = listing.selected,
                        hasTags = listing.hasTags,
                        loaded = true,
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.QueryChanged -> {
                reduce { copy(query = intent.query) }
                query.value = intent.query
            }

            is Intent.TagToggled -> selected.value = selected.value.toggled(intent.tagId)

            is Intent.ColumnsChanged -> viewModelScope.launch { setGridColumns(intent.columns) }

            is Intent.PhotoClicked ->
                emit(Effect.OpenViewer(selected.value.sorted(), intent.mediaId))
        }
    }

    private data class Listing(
        val chips: List<Tag>,
        val selected: Set<Long>,
        val hasTags: Boolean,
    )
}
```

- [ ] **Step 5: `app/src/main/java/com/syes/mgalery/feature/search/SearchScreen.kt`**

```kotlin
package com.syes.mgalery.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.feature.grid.PhotoGrid
import com.syes.mgalery.feature.grid.TimelineItem
import com.syes.mgalery.feature.grid.previewPhoto
import com.syes.mgalery.feature.search.SearchContract.Effect
import com.syes.mgalery.feature.search.SearchContract.Intent
import com.syes.mgalery.feature.search.SearchContract.State
import kotlinx.coroutines.flow.flowOf

@Composable
fun SearchRoute(
    onOpenViewer: (tagIds: List<Long>, mediaId: Long) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val results = viewModel.results.collectAsLazyPagingItems()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenViewer -> onOpenViewer(effect.tagIds, effect.mediaId)
        }
    }
    SearchScreen(
        state = state,
        results = results,
        onIntent = viewModel::onIntent,
        modifier = modifier,
        actions = actions,
        banner = banner,
        contentWindowInsets = contentWindowInsets,
    )
}

/** Spec §6.3: the text field filters the chips; selected chips (AND) list the matching photos. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    state: State,
    results: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.tab_search)) },
                actions = actions,
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        Column(Modifier.padding(padding)) {
            banner()
            when {
                // First load pending: nothing, rather than a flash of the empty state.
                !state.loaded -> Unit

                !state.hasTags -> EmptyState(
                    icon = Icons.Outlined.LocalOffer,
                    title = stringResource(R.string.tags_empty),
                    message = stringResource(R.string.tags_empty_body),
                )

                else -> {
                    TagFilter(state, onIntent)
                    SearchResults(state, results, onIntent)
                }
            }
        }
    }
}

@Composable
private fun TagFilter(state: State, onIntent: (Intent) -> Unit) {
    OutlinedTextField(
        value = state.query,
        onValueChange = { onIntent(Intent.QueryChanged(it)) },
        placeholder = { Text(stringResource(R.string.search_filter)) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = if (state.query.isNotEmpty()) {
            {
                IconButton(onClick = { onIntent(Intent.QueryChanged("")) }) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.search_clear_filter),
                    )
                }
            }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
    if (state.chips.isEmpty()) {
        Text(
            stringResource(R.string.search_no_tags_match, state.query.trim()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    } else {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.chips, key = { it.id }) { tag ->
                val selected = tag.id in state.selected
                FilterChip(
                    selected = selected,
                    onClick = { onIntent(Intent.TagToggled(tag.id)) },
                    label = { Text(tag.name) },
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
        }
    }
}

@Composable
private fun SearchResults(
    state: State,
    results: LazyPagingItems<TimelineItem>,
    onIntent: (Intent) -> Unit,
) {
    when {
        state.selected.isEmpty() -> EmptyState(
            icon = Icons.Outlined.Search,
            title = stringResource(R.string.search_pick),
            message = stringResource(R.string.search_pick_body),
        )

        results.isLoadedEmpty -> EmptyState(
            icon = Icons.Outlined.SearchOff,
            title = stringResource(R.string.search_no_results),
        )

        else -> PhotoGrid(
            items = results,
            columns = state.columns,
            onColumnsChange = { onIntent(Intent.ColumnsChanged(it)) },
            onPhotoClick = { onIntent(Intent.PhotoClicked(it.id)) },
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@PreviewLightDark
@Composable
private fun SearchScreenPreview() {
    val beach = Tag(2, "Beach", isPrivate = false, isBuiltIn = false)
    val dogs = Tag(3, "Dogs", isPrivate = false, isBuiltIn = false)
    val results = flowOf(
        PagingData.from(
            listOf<TimelineItem>(
                TimelineItem.Photo(previewPhoto(1)),
                TimelineItem.Photo(previewPhoto(2)),
            ),
        ),
    ).collectAsLazyPagingItems()
    VeilTheme {
        SearchScreen(
            state = State(
                columns = 3,
                chips = listOf(beach, dogs),
                selected = setOf(beach.id),
                loaded = true,
                hasTags = true,
            ),
            results = results,
            onIntent = {},
        )
    }
}
```

- [ ] **Step 6: Home's third tab** — in `HomeScreen.kt`:
  - Add imports `androidx.compose.material.icons.outlined.Search` and `com.syes.mgalery.feature.search.SearchRoute`.
  - Add to `Tab` after `ALBUMS(...)`:

```kotlin
    SEARCH(Icons.Outlined.Search, R.string.tab_search),
```

  - In both `HomeRoute` and `HomeScreen` parameter lists, add after `onOpenTagPicker: (List<Long>) -> Unit,`:

```kotlin
    onOpenSearchResult: (tagIds: List<Long>, mediaId: Long) -> Unit,
```

  - In `HomeRoute`'s `HomeScreen(...)` call add `onOpenSearchResult = onOpenSearchResult,` after `onOpenTagPicker = onOpenTagPicker,`.
  - Change the KDoc of `HomeScreen` to `/** Container for the Photos, Albums and Search tabs; each tab keeps its own scroll position. */`.
  - In `when (tab)`, add after the `Tab.ALBUMS -> AlbumsRoute(...)` branch:

```kotlin

                            Tab.SEARCH -> SearchRoute(
                                onOpenViewer = onOpenSearchResult,
                                actions = menu,
                                banner = banner,
                                contentWindowInsets = tabInsets,
                            )
```

- [ ] **Step 7: Navigation** — in `VeilNavigation.kt`, in the `HomeRoute(...)` call add after the `onOpenTagPicker` lambda:

```kotlin
                            onOpenSearchResult = { tagIds, mediaId ->
                                val results = AlbumRef.Tagged(tagIds)
                                guard { backStack.push(ViewerKey(results, mediaId)) }
                            },
```

(The `VeilNavigation` KDoc is rewritten once, in Task 9.)

- [ ] **Step 8: Run the tests** — Run (Gradle tool): `:app:testDebugUnitTest :app:assembleDebug`
Expected: PASS (6 new tests) and BUILD SUCCESSFUL.

- [ ] **Step 9: ktlint + stage** — Gradle tool: `ktlintFormat ktlintCheck`; then `git add app/src/main/java/com/syes/mgalery/feature/search/SearchContract.kt app/src/main/java/com/syes/mgalery/feature/search/SearchViewModel.kt app/src/main/java/com/syes/mgalery/feature/search/SearchScreen.kt app/src/test/java/com/syes/mgalery/feature/search/SearchViewModelTest.kt`.

### Task 9: Tag manager and ⋮ Tags

**Files:**
- Create: `app/src/main/java/com/syes/mgalery/feature/tags/TagManagerContract.kt`, `.../feature/tags/TagManagerViewModel.kt`, `.../feature/tags/TagManagerScreen.kt`
- Modify: `app/.../designsystem/component/OverflowMenu.kt`, `app/.../feature/home/HomeScreen.kt`, `app/.../navigation/VeilKeys.kt`, `app/.../navigation/VeilNavigation.kt`
- Test: `app/src/test/java/com/syes/mgalery/feature/tags/TagManagerViewModelTest.kt`

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/syes/mgalery/feature/tags/TagManagerViewModelTest.kt`
```kotlin
package com.syes.mgalery.feature.tags

import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.domain.testing.FakeTagRepository
import com.syes.mgalery.domain.usecase.tag.DeleteTag
import com.syes.mgalery.domain.usecase.tag.ObserveTagsWithCounts
import com.syes.mgalery.domain.usecase.tag.RenameTag
import com.syes.mgalery.feature.tags.TagManagerContract.Dialog
import com.syes.mgalery.feature.tags.TagManagerContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TagManagerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val tags = FakeTagRepository()

    private fun viewModel() =
        TagManagerViewModel(ObserveTagsWithCounts(tags), RenameTag(tags), DeleteTag(tags))

    @Test
    fun `lists regular tags with their photo counts`() = runTest {
        val beach = tags.add("Beach")
        tags.add("Ana", isPrivate = true)
        tags.assign(listOf(1, 2), listOf(beach.id))

        val state = viewModel().state.value

        assertTrue(state.loaded)
        assertEquals(listOf(TagWithCount(beach, 2)), state.tags)
    }

    @Test
    fun `rename saves a valid name and closes the dialog`() = runTest {
        val beach = tags.add("beach")
        val viewModel = viewModel()

        viewModel.onIntent(Intent.RenameClicked(beach))
        assertEquals(Dialog.Rename(beach, "beach"), viewModel.state.value.dialog)
        viewModel.onIntent(Intent.NameChanged("Beach"))
        viewModel.onIntent(Intent.RenameConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertEquals(listOf("Beach"), viewModel.state.value.tags.map { it.tag.name })
    }

    @Test
    fun `another tag's name keeps the dialog open with an inline error`() = runTest {
        val beach = tags.add("Beach")
        tags.add("City")
        val viewModel = viewModel()

        viewModel.onIntent(Intent.RenameClicked(beach))
        viewModel.onIntent(Intent.NameChanged("city"))
        viewModel.onIntent(Intent.RenameConfirmed)
        assertEquals(
            Dialog.Rename(beach, "city", TagNameError.DUPLICATE),
            viewModel.state.value.dialog,
        )

        viewModel.onIntent(Intent.NameChanged("City 2"))
        assertEquals(Dialog.Rename(beach, "City 2"), viewModel.state.value.dialog)
    }

    @Test
    fun `delete asks first, then removes the tag from its photos`() = runTest {
        val beach = tags.add("Beach")
        tags.assign(listOf(1), listOf(beach.id))
        val viewModel = viewModel()

        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(beach, 1)))
        assertEquals(Dialog.Delete(beach, 1), viewModel.state.value.dialog)
        viewModel.onIntent(Intent.DeleteConfirmed)

        assertNull(viewModel.state.value.dialog)
        assertTrue(viewModel.state.value.tags.isEmpty())
        assertEquals(emptySet<Pair<Long, Long>>(), tags.assignments.value)
    }

    @Test
    fun `dismissing keeps the tag`() = runTest {
        val beach = tags.add("Beach")
        val viewModel = viewModel()

        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(beach, 0)))
        viewModel.onIntent(Intent.DialogDismissed)

        assertNull(viewModel.state.value.dialog)
        assertEquals(listOf(beach), viewModel.state.value.tags.map { it.tag })
    }

    @Test
    fun `built-in tags offer no rename or delete`() = runTest {
        val viewModel = viewModel()

        viewModel.onIntent(Intent.RenameClicked(FakeTagRepository.PRIVATE_TAG))
        viewModel.onIntent(Intent.DeleteClicked(TagWithCount(FakeTagRepository.PRIVATE_TAG, 0)))

        assertNull(viewModel.state.value.dialog)
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run (Gradle tool): `:app:testDebugUnitTest --tests "com.syes.mgalery.feature.tags.TagManagerViewModelTest"`
Expected: FAIL to compile — `TagManagerViewModel`, `TagManagerContract` unresolved.

- [ ] **Step 3: `app/src/main/java/com/syes/mgalery/feature/tags/TagManagerContract.kt`**

```kotlin
package com.syes.mgalery.feature.tags

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagWithCount

object TagManagerContract {
    /** [dialog] lives in the state so its text survives rotation. */
    data class State(
        val loaded: Boolean = false,
        val tags: List<TagWithCount> = emptyList(),
        val dialog: Dialog? = null,
    ) : UiState

    sealed interface Dialog {
        data class Rename(val tag: Tag, val name: String, val error: TagNameError? = null) :
            Dialog

        data class Delete(val tag: Tag, val count: Int) : Dialog
    }

    sealed interface Intent : UiIntent {
        data class RenameClicked(val tag: Tag) : Intent
        data class NameChanged(val name: String) : Intent
        data object RenameConfirmed : Intent
        data class DeleteClicked(val item: TagWithCount) : Intent
        data object DeleteConfirmed : Intent
        data object DialogDismissed : Intent
    }

    /** No one-off effects: every change shows in the state. */
    sealed interface Effect : UiEffect
}
```

- [ ] **Step 4: `app/src/main/java/com/syes/mgalery/feature/tags/TagManagerViewModel.kt`**

```kotlin
package com.syes.mgalery.feature.tags

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.TagEditResult
import com.syes.mgalery.domain.model.TagScope
import com.syes.mgalery.domain.usecase.tag.DeleteTag
import com.syes.mgalery.domain.usecase.tag.ObserveTagsWithCounts
import com.syes.mgalery.domain.usecase.tag.RenameTag
import com.syes.mgalery.feature.tags.TagManagerContract.Dialog
import com.syes.mgalery.feature.tags.TagManagerContract.Effect
import com.syes.mgalery.feature.tags.TagManagerContract.Intent
import com.syes.mgalery.feature.tags.TagManagerContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Spec §6.3 Tag manager: regular tags with their visible-photo counts; rename (inline error) and
 * delete (confirmed). Built-in tags never get a dialog (spec §7). Private tags are managed in Veil
 * Keys (M4).
 */
@HiltViewModel
class TagManagerViewModel @Inject constructor(
    observeTagsWithCounts: ObserveTagsWithCounts,
    private val renameTag: RenameTag,
    private val deleteTag: DeleteTag,
) : MviViewModel<State, Intent, Effect>(State()) {

    /** A rename in flight: a double tap on Save must not run it twice. */
    private var renaming = false

    init {
        observeTagsWithCounts(TagScope.REGULAR)
            .onEach { tags -> reduce { copy(loaded = true, tags = tags) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.RenameClicked -> if (!intent.tag.isBuiltIn) {
                reduce { copy(dialog = Dialog.Rename(intent.tag, intent.tag.name)) }
            }

            is Intent.NameChanged -> reduce {
                val rename = dialog as? Dialog.Rename ?: return@reduce this
                copy(dialog = rename.copy(name = intent.name, error = null))
            }

            Intent.RenameConfirmed -> rename()

            is Intent.DeleteClicked -> if (!intent.item.tag.isBuiltIn) {
                reduce { copy(dialog = Dialog.Delete(intent.item.tag, intent.item.count)) }
            }

            Intent.DeleteConfirmed -> {
                val delete = currentState.dialog as? Dialog.Delete ?: return
                reduce { copy(dialog = null) }
                viewModelScope.launch { deleteTag(delete.tag.id) }
            }

            Intent.DialogDismissed -> reduce { copy(dialog = null) }
        }
    }

    private fun rename() {
        val rename = currentState.dialog as? Dialog.Rename ?: return
        if (renaming) return
        renaming = true
        viewModelScope.launch {
            try {
                when (val result = renameTag(rename.tag.id, rename.name)) {
                    is TagEditResult.InvalidName -> reduce {
                        copy(dialog = (dialog as? Dialog.Rename)?.copy(error = result.error))
                    }

                    // Saved, or the tag is gone or built in: nothing left to edit.
                    else -> reduce { copy(dialog = null) }
                }
            } finally {
                renaming = false
            }
        }
    }
}
```

- [ ] **Step 5: `app/src/main/java/com/syes/mgalery/feature/tags/TagManagerScreen.kt`**

```kotlin
package com.syes.mgalery.feature.tags

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.component.BackButton
import com.syes.mgalery.designsystem.component.EmptyState
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.Tag
import com.syes.mgalery.domain.model.TagNameError
import com.syes.mgalery.domain.model.TagWithCount
import com.syes.mgalery.feature.tags.TagManagerContract.Dialog
import com.syes.mgalery.feature.tags.TagManagerContract.Intent
import com.syes.mgalery.feature.tags.TagManagerContract.State

@Composable
fun TagManagerRoute(onBack: () -> Unit, viewModel: TagManagerViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    TagManagerScreen(state = state, onIntent = viewModel::onIntent, onBack = onBack)
}

/** Spec §6.3: regular tags with their photo counts; rename and delete (never a built-in tag). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagManagerScreen(
    state: State,
    onIntent: (Intent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.tags_title)) },
                navigationIcon = { BackButton(onClick = onBack) },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        when {
            !state.loaded -> Unit

            state.tags.isEmpty() -> EmptyState(
                icon = Icons.Outlined.LocalOffer,
                title = stringResource(R.string.tags_empty),
                message = stringResource(R.string.tags_empty_body),
                modifier = Modifier.padding(padding),
            )

            else -> LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
                items(state.tags, key = { it.tag.id }) { item -> TagManagerRow(item, onIntent) }
            }
        }
    }
    when (val dialog = state.dialog) {
        is Dialog.Rename -> RenameDialog(dialog, onIntent)
        is Dialog.Delete -> DeleteDialog(dialog, onIntent)
        null -> Unit
    }
}

@Composable
private fun TagManagerRow(item: TagWithCount, onIntent: (Intent) -> Unit) {
    ListItem(
        headlineContent = { Text(item.tag.name) },
        supportingContent = {
            Text(pluralStringResource(R.plurals.album_count, item.count, item.count))
        },
        trailingContent = if (item.tag.isBuiltIn) {
            null
        } else {
            {
                Row {
                    IconButton(onClick = { onIntent(Intent.RenameClicked(item.tag)) }) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.tags_rename),
                        )
                    }
                    IconButton(onClick = { onIntent(Intent.DeleteClicked(item)) }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.action_delete),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun RenameDialog(dialog: Dialog.Rename, onIntent: (Intent) -> Unit) {
    val error = dialog.error
    AlertDialog(
        onDismissRequest = { onIntent(Intent.DialogDismissed) },
        title = { Text(stringResource(R.string.tags_rename_title)) },
        text = {
            OutlinedTextField(
                value = dialog.name,
                onValueChange = { onIntent(Intent.NameChanged(it)) },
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
                keyboardActions = KeyboardActions(onDone = { onIntent(Intent.RenameConfirmed) }),
            )
        },
        confirmButton = {
            TextButton(onClick = { onIntent(Intent.RenameConfirmed) }) {
                Text(stringResource(R.string.tags_save))
            }
        },
        dismissButton = {
            TextButton(onClick = { onIntent(Intent.DialogDismissed) }) {
                Text(stringResource(R.string.action_cancel))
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
            Text(pluralStringResource(R.plurals.tags_delete_body, dialog.count, dialog.count))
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
private fun TagManagerPreview() {
    val tags = listOf(
        TagWithCount(Tag(2, "Beach", isPrivate = false, isBuiltIn = false), 12),
        TagWithCount(Tag(3, "Family", isPrivate = false, isBuiltIn = false), 1),
    )
    VeilTheme {
        TagManagerScreen(
            state = State(loaded = true, tags = tags),
            onIntent = {},
            onBack = {},
        )
    }
}

@PreviewLightDark
@Composable
private fun TagManagerRenamePreview() {
    val beach = Tag(2, "Beach", isPrivate = false, isBuiltIn = false)
    VeilTheme {
        TagManagerScreen(
            state = State(
                loaded = true,
                tags = listOf(TagWithCount(beach, 12)),
                dialog = Dialog.Rename(beach, "Family", TagNameError.DUPLICATE),
            ),
            onIntent = {},
            onBack = {},
        )
    }
}
```

- [ ] **Step 6: ⋮ menu** — replace `app/src/main/java/com/syes/mgalery/designsystem/component/OverflowMenu.kt`:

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

/** Top-bar ⋮ menu (spec §6.2): Recycle bin, Tags (the Tag manager) and Settings. */
@Composable
fun OverflowMenu(onOpenBin: () -> Unit, onOpenTags: () -> Unit, onOpenSettings: () -> Unit) {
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
                text = { Text(stringResource(R.string.action_tags)) },
                onClick = {
                    expanded = false
                    onOpenTags()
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

- [ ] **Step 7: Home** — in `HomeScreen.kt`:
  - In both `HomeRoute` and `HomeScreen` parameter lists, add after `onOpenBin: () -> Unit,`:

```kotlin
    onOpenTags: () -> Unit,
```

  - In `HomeRoute`'s `HomeScreen(...)` call add `onOpenTags = onOpenTags,` after `onOpenBin = onOpenBin,`.
  - Replace `OverflowMenu(onOpenBin, onOpenSettings)` with `OverflowMenu(onOpenBin, onOpenTags, onOpenSettings)`.

- [ ] **Step 8: Key and navigation**

In `VeilKeys.kt` add after `BinKey`:

```kotlin
@Serializable
data object TagsKey : NavKey
```

In `VeilNavigation.kt`:
  - Add `import com.syes.mgalery.feature.tags.TagManagerRoute`.
  - Replace the KDoc above `VeilNavigation` with:

```kotlin
/**
 * Veil's single back stack: Onboarding (first run only) -> Home { Photos | Albums | Search } ->
 * Album -> Viewer -> Details or Tags sheet, plus Settings, the Recycle bin, the Tag manager and
 * the grid's Tag picker sheet. Each entry gets its own ViewModelStore, so assisted ViewModels are
 * keyed per destination.
 */
```

  - In the `HomeRoute(...)` call add after `onOpenBin = { guard { backStack.push(BinKey) } },`:

```kotlin
                            onOpenTags = { guard { backStack.push(TagsKey) } },
```

  - Add after the `entry<BinKey>` block:

```kotlin
                    entry<TagsKey> {
                        TagManagerRoute(onBack = { backStack.popThrough(TagsKey) })
                    }
```

- [ ] **Step 9: Run the tests** — Run (Gradle tool): `:app:testDebugUnitTest :app:assembleDebug`
Expected: PASS (6 new tests) and BUILD SUCCESSFUL.

- [ ] **Step 10: ktlint + stage** — Gradle tool: `ktlintFormat ktlintCheck`; then `git add app/src/main/java/com/syes/mgalery/feature/tags/TagManagerContract.kt app/src/main/java/com/syes/mgalery/feature/tags/TagManagerViewModel.kt app/src/main/java/com/syes/mgalery/feature/tags/TagManagerScreen.kt app/src/test/java/com/syes/mgalery/feature/tags/TagManagerViewModelTest.kt`.

- [ ] **Checkpoint B (user commits)** — Gradle tool: `:domain:test :data:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug`, all green. Stop and tell the user Phase B is ready to commit. Suggested message: `feat(m3): tag picker, search tab, tag manager and tag entry points`.

---

## Phase C — Verification

### Task 10: Full check and device run

- [ ] **Step 1: Static checks and tests** — Gradle tool, one at a time:
  - `ktlintFormat ktlintCheck` — clean.
  - `:domain:test :data:testDebugUnitTest :app:testDebugUnitTest` — all PASS.
  - `:app:lintDebug` — no new errors.
  - `:app:assembleDebug` — BUILD SUCCESSFUL.

- [ ] **Step 2: Device run on the API 37 emulator** (`emulator-5554`). Install the **M2** build first if it isn't there; it has favorites and a Veil-trashed picture in the bin. Then install over it with Gradle tool `:app:installDebug`, which keeps the data. If adb is flaky, wait and retry. Shell commands run with `pty: false`. Look up a picture's ID with `adb shell content query --uri content://media/external/images/media --projection _id:_display_name:is_trashed:date_expires --where "_display_name='s1.png'"` (add `--bind` filters as needed).

| # | Check | Expected |
|---|---|---|
| 1 | Launch over the M2 install | Opens normally. Favorites and the bin are intact (Room 2 → 3 → 4). Leaving with MANAGE_MEDIA allowed still auto-empties the Veil-trashed item (its expiry was copied) |
| 2 | Photos: long-press 3 photos | Selection bar order Share · Tag · Favorite · Delete |
| 3 | Tag | Selection ends. The sheet "Tag 3 photos" opens with "No tags yet…". Status-bar icons are readable in light and dark theme |
| 4 | Type "Beach" → tap "Create “Beach”" (or IME Done) | Beach appears checked; the field clears. The keyboard never covers the field or the list |
| 5 | Type "beach" | No create row; Beach is listed |
| 6 | Type "private" → Create; type 41 characters → Create | Inline errors "A tag with this name already exists" / "Use 40 characters or fewer"; typing clears them |
| 7 | Select 2 photos where only 1 has Beach → Tag | Beach shows ▣. Tap → ☑ (both). Tap → ☐ (neither) |
| 8 | Viewer bar | Order Favorite · Share · Tags · Details · Delete. Tags opens the sheet "Tag 1 photo" over the black viewer with light status-bar icons |
| 9 | Viewer → Details | "Tags" row with Beach as a label; "No tags" on an untagged photo. Tagging with the sheet open beforehand shows up when Details reopens |
| 10 | Home → Search tab | Third tab. Chips list regular tags only (never "Private"). The filter field narrows them; selected chips stay first |
| 11 | Select 2 chips | Only photos with both, newest first. Deselect all → "Pick one or more tags". A combination with no photo → "No photos have all these tags" |
| 12 | Tap a result; swipe | The viewer pages within the results only. Remove a selected tag via Tags → the photo drops out of the pager; the last one closes the viewer |
| 13 | Delete a tagged photo from the search viewer → Undo | Disappears from results and Search, then returns still tagged |
| 14 | ⋮ menu | Order Recycle bin · Tags · Settings. Tags opens the Tag manager with counts |
| 15 | Tag manager: trash a tagged photo elsewhere, come back | Its count drops by one (hidden photos aren't counted); restore → back |
| 16 | Rename "beach" → "Beach"; rename to an existing name; rotate with the dialog open | Case-only rename saves. The duplicate shows the inline error and the dialog stays. Text and error survive rotation |
| 17 | Delete a tag that is selected in Search | Confirmation shows the photo count. The tag leaves the manager, Search chips and the Search selection; the photos stay |
| 18 | Edit a tagged picture's bytes in place: `adb shell 'cat /sdcard/Pictures/VeilTest/s2.png > /sdcard/Pictures/VeilTest/s1.png'`, reopen Veil | s1 keeps its tags and favorite (normal syncs never compare fingerprints) |
| 19 | Re-trash gap: MANAGE_MEDIA denied. Trash photo X in Veil, go Home. `adb shell content update --uri content://media/external_primary/images/media/<X> --bind is_trashed:i:0`, wait 2 s, then `--bind is_trashed:i:1`. Check that `date_expires` changed (query above). Reopen after ≥ 5 min | No auto-empty dialog for X (X was the only Veil-trashed item); X stays in the bin |
| 20 | TalkBack on a picker row | Reads the tag name with checkbox state (checked / partially checked / not checked) |
| 21 | Optional, resets the emulator's media index: `adb shell pm clear com.android.providers.media.module`, then reboot and open Veil | No crash. No picture shows another picture's tags or favorite. Pictures whose ID changed lost their tags (known, Decision 4) |

- [ ] **Checkpoint C (user commits)** — record the results in a "Device verification" section at the end of this plan, then stop and tell the user it's ready to commit. Suggested message: `feat(m3): tags and search verified on device`. Then update memory:
  - `veil-project-status.md`: M3 done; next is the M4 plan, which must decide on carry-over after a rebuild.
  - `veil-deferred-review-items.md`: remove the fingerprint item and the two auto-empty gaps; add anything new from the M3 reviews.

---

## Self-review

**Spec coverage (M3 row of §9 and the sections it depends on):**

| Requirement | Task |
|---|---|
| Deferred: per-row fingerprint before any tag work; matching ID + different fingerprint = delete-then-insert | 1 |
| Deferred: the two M2 auto-empty gaps (re-trash elsewhere; SD card out during a rebuild) | 1 |
| `tags` (id, name UNIQUE NOCASE, isPrivate, isBuiltIn) and `media_tags` ((mediaId, tagId) PK, FK cascades, tagId index) (§5.2) | 3 |
| Built-in "Private" exists from the first run, can't be renamed or deleted (§3.3, §7) | 2, 3, 9 |
| Names: unique ignoring case, trimmed, 1–40 characters (§3.3, `TagNamePolicy.validate` §4.3) | 2 |
| Regular vs private fixed at creation (`CreateTag(name, isPrivate)`, no type change anywhere) | 2, 3 |
| Tag use cases `ObserveTags(scope)`, `CreateTag`, `RenameTag`, `DeleteTag`, `AssignTags`, `RemoveTags`, `ObserveTagSearch` (§4.4) | 2, 4 |
| AND search, visibility-filtered, `COALESCE(dateTaken, dateAdded*1000)` descending (= `sortKey`), DAO parity test (§3.3, §5.2, §8) | 4 |
| Search chips list regular tags only (no lock yet) (§3.3) | 8 |
| Tag picker sheet for 1..n photos, inline create of regular tags (§6.3) | 5, 6 |
| Selection bar Tag (§6.3 Selection mode) and viewer bar Tags (§6.3 Viewer) | 6 |
| Details sheet tag chips (§4.2 `MediaDetails.tags`, §6.3) | 7 |
| Search: text field filters chips, multi-select AND, results newest first, empty state (§6.3); Home third tab (§6.2) | 8 |
| Tag manager: regular tags, rename, delete, counts; ⋮ entry (§6.2, §6.3) | 9 |
| Duplicate or invalid name → inline error (§7) | 5, 9 |
| Counts and search hide trashed and unavailable pictures; one `VISIBLE` fragment for M4's strict rule (§3.4, §5.2) | 3, 4 |
| Tests: policy, use cases, DAO and migration (Robolectric), ViewModels (§8) | 1–9 |

**Deliberate deviations:**
- `MediaDetails` doesn't gain a `tags` field. The Details sheet observes `ObserveMediaTags` instead, so its chips stay live.
- Search results have no date headers and no multi-select (Decision 10).

**Placeholder scan:** every step has its code or an exact edit with its anchor. The only conditional instructions are named fallbacks: Room's `SQLiteConnection` overloads (Task 3, Step 10) and the device-only checks.

**Type consistency:**
- `mediaFingerprint(size, width, height)` and `FINGERPRINT_SQL` both produce `"<size>:<w>x<h>"`. `MediaDao.store(rows, verify)` is the only write path in `MediaSyncer`.
- `TrashDao.pruneStale()` replaces `pruneRestored()` everywhere (syncer and `TrashDaoTest`).
- `Tag(id, name, isPrivate, isBuiltIn)` and `Tag.PRIVATE_ID = 1` match `SEED_PRIVATE_TAG_SQL` (asserted in `TagDaoTest`).
- `TagScope` maps to `includeRegular` / `includePrivate` only in `RoomTagRepository`.
- `TagCheck.of(tagged, total)` is used by the picker with `total = mediaIds.size`.
- `TagEditResult` is returned by `CreateTag` and `RenameTag`, and handled by the picker and the Tag manager.
- `MediaFilter.Tagged(Set<Long>)` ↔ `AlbumRef.Tagged(List<Long>)` (sorted).
- `ObserveTagSearch(Set<Long>)` is used by `SearchViewModel`.
- Navigation:
  - `TagPickerKey(List<Long>)` and `ViewerTagsKey(Long)` both render `TagPickerRoute(mediaIds)`.
  - `GridRoute(onOpenTagPicker)`, `ViewerRoute(onOpenTags)`, `HomeRoute(onOpenTagPicker, onOpenSearchResult, onOpenTags)` and `OverflowMenu(onOpenBin, onOpenTags, onOpenSettings)` are each wired once in `VeilNavigation` / `HomeScreen`.
- `FakeTagRepository.add` / `assignments` / `PRIVATE_TAG` and `FakeMediaRepository.mediaTags` are the fixtures the domain and app tests use.

**Known risks to watch while executing**
- **Fingerprint trade-offs:**
  - On a volume whose cursor doesn't vouch for the version (rebuilt, never synced, or last sync failed), an edit another app made in that window counts as another picture, and its tags and favorite are dropped. This goes with the deferred "keep the old cursor after a transient failure".
  - Two different files with the same byte size *and* dimensions that also swap IDs in a rebuild would keep each other's data. This is very unlikely, and M2's forget-on-version-change still guards the trash log.
- **No carry-over after a rebuild (Decision 4):** tags are lost for pictures whose `_ID` changes. M4 must address it before private tags ship.
- **`DATE_EXPIRES` has second resolution.** A restore and re-trash by another app within the same second keeps gap 1 open for that picture. Device row 19 also confirms that a shell `content update` sets a new expiry.
- **Room 2.8 callback overloads:** if the seed doesn't run, use the `SQLiteConnection` overloads (Task 3, Step 10).
- **IME in the sheet:** `imePadding()` inside a `ModalBottomSheet` window is expected to lift the content. Device row 4 checks it. If it doesn't, set `contentWindowInsets = { WindowInsets.ime }` on the sheet in `BottomSheetScene` for the tag keys only.
- **Saved-state size:** `TagPickerKey(mediaIds)` is saved with the back stack. A selection of many thousands of photos could exceed the saved-state limit when Veil goes to the background. Drag-selecting that many is impractical; cap the Tag action if it ever shows up.
- **Stale selection** (the deferred M2 item): if a selected photo is deleted elsewhere while the picker is open, a tag given to "all" shows ▣.
- **`asSnapshot` over `cachedIn` in `SearchViewModelTest`:** if it hangs, snapshot `ObserveTagSearch(media)(ids)` directly for the result assertion and keep the ViewModel test for state and effects.
- **Case-insensitivity beyond ASCII:** SQLite NOCASE folds ASCII only. The policy (Kotlin `equals(ignoreCase)`) is the real guard, and the index is a backstop.
- **KSP snapshot error:** "Number of loaded files in snapshots differs" → delete `<module>/build/kspCaches` and `<module>/build/generated/ksp`, rerun.

---

## Amendments from the Phase A code review (applied 2026-12-10)

The Phase A code differs from Tasks 1–4 above in these reviewed ways (the code is the source of truth):

- **Unmounted volumes keep their sync cursor.** `MediaSyncer.sync()` writes `previous.cursors.filterKeys { it !in mounted } + cursors`. Before, a card that was merely unmounted during one sync came back untrusted: its trash log was forgotten, and a verifying sync could drop favorites and tags of edited photos. A mounted volume that fails still loses its cursor, and a version change on remount is still untrusted.
- **A verifying sync checks every present row.** `syncVolume` collects the IDs the scan delivered and, with `verify` on, re-reads `present - scanned` (not only `present - indexed`). A row the full scan skipped can no longer keep the old picture's data on a reused ID. This relies on a verifying sync always being a full scan (`SyncPlanner`).
- **`RenameTag` returns `NotAllowed` for a tag deleted meanwhile** (it used to report `DUPLICATE`).
- **`TagNamePolicy` cleans names:** NFC, then ISO control characters to a space, then trim. This applies to the new name and the existing ones, and the cleaned name is stored. There is no whitespace collapsing (the spec says "trimmed"), and zero-width or format characters aren't handled.
- **Extra tests:**
  - `MediaSyncerTest`: an unmounted card keeps its cursor, favorites and trash log; a card back with another version is untrusted; a verifying sync checks skipped rows; the sync after a failed one verifies.
  - `VeilDatabaseMigrationTest`: 1 → latest has the built-in Private tag.
  - `TagDaoTest`: a case-only rename.
  - `TagNamePolicyTest`: composed vs decomposed spellings, control characters.
  - `TagUseCasesTest`: renaming a deleted tag, a lost race.
- **Deferred:**
  - **For the M4 carry-over decision:** under partial access, a verifying sync can't see rows outside the selection but still writes the new-version cursor. After "Allow all", a reused ID among those rows keeps the old picture's favorites and tags. A `verified` flag on `VolumeCursor` would close it.
  - `MediaStore.getVersion` can also change on MediaProvider updates, so verifying syncs may be more frequent than "rebuilds". Consider logging how many rows one deletes.
  - `FakeTagRepository` sorts with full case-insensitive order, while Room's NOCASE is ASCII-only.
  - `TagNamePolicyTest` uses raw combining characters. `\u` escapes would be sturdier.
  - Kept cursors of cards that never return are never pruned.

## Amendments from the Phase B code review (applied 2026-12-11)

- **The viewer's sheets follow the picture on screen.** `ViewerRoute` reports the current media id (`onCurrentMediaChanged`). The `ViewerKey` entry pops a `ViewerTagsKey`/`DetailsKey` above it when `sheetIsStale(top, currentId)` (a pure function in `VeilNavigation.kt`). Unticking the searched tag from a search-results viewer used to leave the sheet editing a photo that had dropped out of the results.
- **Text fields own their text.** The picker field, the Search filter and the rename dialog keep `rememberSaveable` text and forward every change as an intent. Round-tripping through the ViewModel's StateFlow could drop characters with fast, glide or composing IMEs. Picker and Search reset the local text when the ViewModel's query becomes empty.
- **Tag picker:**
  - Create uses the offered `newName` only.
  - The query is cleared after a create only if it is unchanged since submit.
  - Create + assign run in `withContext(NonCancellable)`.
  - IME Done with nothing to create hides the keyboard.
  - The Create row has role Button.
- **`TagNamePolicy.clean` is public** and used by the picker listing and the Search chip filter, so composed and decomposed spellings match.
- **Navigation guard:** `rememberNavigationGuard(backStack, key)` also requires the entry to be on top (Home, Album, Viewer), so two buttons in one frame can't stack two sheets.
- **Tag manager:** row buttons read "Rename %s" / "Delete %s", and the rename dialog focuses its field. The unused `tags_rename` string was removed. `TagLabel` is single-line with ellipsis. `tag_name_too_long` is a plural.
- **Extra tests:**
  - Picker: no name offered, decomposed spelling, double create in flight, lost race, text kept during a create, create in flight when the sheet closes.
  - Manager: double Save in flight.
  - Search: chip off, decomposed chip.
  - `BackStackOpsTest`: four `sheetIsStale` cases.
  - `TagNamePolicyTest`: `clean`.
  - `FakeTagRepository` gained `onCreate` / `onRename` hooks.
- **Deferred:**
  - `TagPickerKey(mediaIds)` has no size cap, and a picker whose photos were all deleted elsewhere stays open.
  - Possible "No photos have all these tags" flash on the first chip pick (device check).
  - A tapped chip jumps to the front without animation.
  - No IME inset handling in the Search tab.
  - Side effect inside `combine` in `SearchViewModel`.
  - `NotAllowed` closes the rename dialog silently.
  - Details can flash "No tags" before the first emission.
  - An `InvalidName` error still shows after the text changed while a create was in flight.
  - **From the re-review:**
    - The text-reset effect can wipe a character typed in the same frame as a clear. A one-off clear signal would fix it.
    - The current media id is peeked during composition, so an index shift (a new photo arriving while Details/Tags is open over All) might close the sheet for one frame. Popping only when the sheet's id is absent from `photos.itemSnapshotList` would fix it.
    - The rename dialog's cursor starts at position 0. A `TextFieldValue` with the selection at the end would fix it.
- **Task 10 device checks added by the review:**
  1. I1 with other results left and as the last result.
  2. A sheet stays open while a new photo arrives over All.
  3. Fast, glide, autocorrect and composing-IME typing in all three fields, plus holding backspace then typing at once.
  4. The picker with the keyboard up: no double padding, the list scrolls, swipe-to-dismiss doesn't fight the list, IME Done hides the keyboard.
  5. A double tap on Create makes one tag, and closing the sheet right after Create still tags the photos.
  6. Search:
     - first chip pick: no empty-state flash;
     - chip reordering;
     - the keyboard over results;
     - state across a tab switch, rotation and a return from the viewer;
     - landscape height.
  7. System-bar icon colours for both sheets.
  8. A two-finger tap on Details + Tags opens one sheet.
  9. Tag manager:
     - focus, keyboard and cursor;
     - rotation with a dialog open;
     - case-only rename and the duplicate error;
     - deleting a tag clears it from Search.
  10. TalkBack: tri-state rows, the Create button, chips, named manager buttons.
  11. Process death with the Tags sheet open.
  12. Details: tag labels update live and a 40-character name ellipsizes.

## Device verification (Task 10, 2026-12-11)

- **Static checks:** `ktlintCheck`, `:domain:test` (42), `:data:testDebugUnitTest` (101), `:app:testDebugUnitTest` (143), `:app:lintDebug` (0 errors) and `:app:assembleDebug` are green at `55b834c`.
- **The device run was stopped early at the user's request**, so no device results were recorded. The 21-row table and the 12 review checks above are still open. The emulator may have M3 installed (database v4) and settings changed mid-run (dark mode, rotation, TalkBack, MANAGE_MEDIA). Check them before the next device session.
- **The highest-value checks to run by hand later:**
  - the 2 → 4 migration keeps favorites and the bin;
  - the tag picker with the keyboard up;
  - the I1 Tags sheet over search results;
  - fast typing in the three text fields;
  - Search chips, AND results and the empty state.
