# Veil M1 — Core Gallery Implementation Plan

> **For agentic workers:** Use `mobiai-mobile-executing-plans-with-subagents` (recommended) or `mobiai-mobile-executing-plans` to implement this plan task-by-task. Steps use checkbox syntax for tracking. **Never run `git commit`/`git push`** — at each checkpoint, stop and tell the user the changes are ready for them to commit.

**Goal:** Turn the M0 shell into a working local gallery: onboarding + photo permissions, a Room index mirrored from MediaStore, the Photos timeline (date headers, pinch 2–6 columns), Albums (All, Favorites, folders), a zoomable full-screen Viewer, the Details sheet (EXIF + Open in Maps), Favorites, and the Settings screen.

**Architecture:** `:domain` gets media models, pure policies, repository contracts and use cases (plus shared fakes in `testFixtures`). `:data` adds Room (`media`, `favorites`), a MediaStore → Room syncer with per-volume generation cursors, and repository implementations. `:app` adds Navigation 3 (one back stack; Home hosts the Photos/Albums tabs; Details is a bottom-sheet scene), one MVI ViewModel per screen, Coil 3 + Telephoto for images, and a process-lifecycle sync trigger.

**Tech Stack:** Kotlin 2.5.0, AGP 9.5.3, KSP 2.3.15, Hilt 2.61, Compose BOM 2026.12.00 / Material 3, Room 2.8.5, Paging 3.5.3, Navigation 3 1.2.2, lifecycle 2.11.1 (+ `lifecycle-viewmodel-navigation3`, `lifecycle-process`), kotlinx-serialization 1.13.0, Coil 3.7.0, Telephoto 0.19.0, ExifInterface 1.4.2, material-icons-extended 1.7.8, Robolectric 4.18.1, paging-testing.

**Platform:** Android (minSdk 35, target 37, compileSdk 37.1)

**Spec:** `docs/designs/2026-12-09-veil-gallery-design.md` (M1 row of §9; §3.1, §5.1–5.6, §6.1–6.4, §7, §8)

---

## Decisions that need your OK before execution

1. **Three extra `media` columns** (spec §5.2): `volumeName`, `sortKey` (= `COALESCE(dateTaken, dateAdded*1000)`, indexed so every query orders on one column) and `isAvailable`. Without `isAvailable`, a partial photo grant or an unmounted SD card would make the sync *delete* rows — and `favorites` (and, from M3, private tags) cascade with them. A photo that later comes back would return without its private tag, i.e. visible. With the flag, those rows are hidden but kept.
2. **Per-volume sync cursors** (spec §5.1/§5.3): MediaStore generations and versions are only meaningful per volume, so DataStore stores `volume → (version, lastGeneration)` plus the last access level instead of a single `lastGeneration`/`mediaStoreVersion` pair. Partial access always does a full scan (newly selected photos have old generations).
3. **No sync without photo access.** `MediaAccess.NONE` leaves the index untouched (so revoking and re-granting doesn't wipe favorites).
4. **Room 2.8.5, not Room 3.0.3.** Room 3 lives in `androidx.room3` with different paging/converter wiring; 2.8.5 is the documented stepping stone. DAOs are written the Room-3-friendly way (all `suspend`/`Flow`/`PagingSource`, no `SupportSQLiteDatabase`), so the later move is mechanical.
5. **Details is a Navigation 3 bottom-sheet entry** (the official `BottomSheetSceneStrategy` recipe, copied into the app) so it gets its own ViewModel and can be reused from Veil Keys in M4.
6. **Settings screen ships in M1** (the M0 plan deferred its UI here): theme, dynamic color, Media management status, version.
7. **Grid thumbnails come from `ContentResolver.loadThumbnail`** through a small Coil fetcher (MediaStore's cached thumbnails are far cheaper than decoding full images). The Viewer decodes the original through Telephoto (sub-sampling).
8. **Deferred to later milestones (unchanged from spec):** Recycle bin tile and Share/Delete (M2), Search tab and Tags (M3), lock/private filtering (M4).
9. **Folds in one M0 review finding:** `MviViewModel` effects can be lost if the collector is cancelled right after receiving one. Task 9 adds `CollectEffects` (collects on `Dispatchers.Main.immediate` inside `repeatOnLifecycle`) and every Route uses it.

---

## File map

| Path | Action | Responsibility |
|---|---|---|
| `gradle/libs.versions.toml`, `build.gradle.kts` | Modify | New versions, libraries, plugins |
| `domain/build.gradle.kts` | Modify | paging-common, `java-test-fixtures` |
| `domain/src/main/kotlin/com/syes/mgalery/domain/model/Media.kt` | Create | `MediaItem`, `MediaFilter`, `Album(s)`, `GeoPoint`, `MediaDetails`, `MediaAccess` |
| `domain/src/main/kotlin/com/syes/mgalery/domain/model/AppSettings.kt` | Modify | + `gridColumns`, `onboardingDone` |
| `domain/src/main/kotlin/com/syes/mgalery/domain/policy/{GridColumns,TimelineGrouping}.kt` | Create | Pure policies |
| `domain/src/main/kotlin/com/syes/mgalery/domain/repository/{MediaRepository,MediaAccessRepository}.kt` | Create | Contracts |
| `domain/src/main/kotlin/com/syes/mgalery/domain/repository/SettingsRepository.kt` | Modify | + grid columns, onboarding |
| `domain/src/main/kotlin/com/syes/mgalery/domain/usecase/{media,access,settings}/*.kt` | Create | Use cases |
| `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/*.kt` | Create | Shared fakes + builders |
| `domain/src/test/kotlin/...` | Create/Modify | Policy + use case tests |
| `data/build.gradle.kts` | Modify | Room, EXIF, Robolectric |
| `data/src/main/kotlin/com/syes/mgalery/data/db/*.kt` | Create | Entities, DAO, database |
| `data/src/main/kotlin/com/syes/mgalery/data/sync/*.kt` | Create | MediaStore source, planner, state store, syncer |
| `data/src/main/kotlin/com/syes/mgalery/data/media/*.kt` | Create | Repository, mappers, EXIF reader |
| `data/src/main/kotlin/com/syes/mgalery/data/access/AndroidMediaAccessRepository.kt` | Create | Permission state |
| `data/src/main/kotlin/com/syes/mgalery/data/settings/DataStoreSettingsRepository.kt` | Modify | New keys |
| `data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt` | Modify | DB + bindings |
| `data/src/test/...` | Create/Modify | DAO, planner, state store, syncer, settings tests |
| `data/schemas/` | Generated | Room schema v1 (commit it) |
| `app/build.gradle.kts`, `AndroidManifest.xml`, `res/values/strings.xml` | Modify | Deps, permissions, strings |
| `app/src/main/java/com/syes/mgalery/VeilApp.kt` | Modify | Coil loader, sync observer |
| `app/src/main/java/com/syes/mgalery/core/**` | Create/Modify | `CollectEffects`, permissions, system intents, sync observer, thumbnails, paging helpers, shared elements, `setVeilContent` |
| `app/src/main/java/com/syes/mgalery/di/AppModule.kt` | Create | `Clock` |
| `app/src/main/java/com/syes/mgalery/designsystem/component/*.kt` | Create | Thumbnail, shimmer, status, menu, back button, section title |
| `app/src/main/java/com/syes/mgalery/feature/{grid,onboarding,home,albums,viewer,details,settings}/*` | Create | Contract / ViewModel / Route + Screen per screen |
| `app/src/main/java/com/syes/mgalery/navigation/*.kt` | Create | Keys, bottom-sheet strategy, `VeilNavigation` |
| `app/src/main/java/com/syes/mgalery/MainActivity.kt` | Modify | Hosts `VeilNavigation` |
| `app/src/test/java/com/syes/mgalery/feature/**` | Create | ViewModel + formatter + timeline tests |

Phases end with a build and a **user checkpoint**: A (data, Tasks 1–8) → B (app infrastructure, Task 9) → C (screens, Tasks 10–17) → D (navigation, shared elements, verification, Tasks 18–20).

---

## Phase A — Domain and data

### Task 1: Versions, plugins and module dependencies

**Files:** Modify `gradle/libs.versions.toml`, `build.gradle.kts`, `domain/build.gradle.kts`, `data/build.gradle.kts`, `app/build.gradle.kts`; create `data/src/test/resources/robolectric.properties`

- [ ] **Step 1: `gradle/libs.versions.toml`** — add to `[versions]` (and bump the two stale test versions):

```toml
room = "2.8.5"
paging = "3.5.3"
navigation3 = "1.2.2"
serialization = "1.13.0"
coil = "3.7.0"
telephoto = "0.19.0"
exifinterface = "1.4.2"
materialIconsExtended = "1.7.8"
robolectric = "4.18.1"
androidxTestCore = "1.7.0"
junitVersion = "1.3.0"     # was 1.1.5
espressoCore = "3.7.0"     # was 3.5.1 (3.5.x breaks on API 34+)
```

Add to `[libraries]`:

```toml
androidx-room-runtime = { group = "androidx.room", name = "room-runtime", version.ref = "room" }
androidx-room-paging = { group = "androidx.room", name = "room-paging", version.ref = "room" }
androidx-room-compiler = { group = "androidx.room", name = "room-compiler", version.ref = "room" }
androidx-paging-common = { group = "androidx.paging", name = "paging-common", version.ref = "paging" }
androidx-paging-compose = { group = "androidx.paging", name = "paging-compose", version.ref = "paging" }
androidx-paging-testing = { group = "androidx.paging", name = "paging-testing", version.ref = "paging" }
androidx-navigation3-runtime = { group = "androidx.navigation3", name = "navigation3-runtime", version.ref = "navigation3" }
androidx-navigation3-ui = { group = "androidx.navigation3", name = "navigation3-ui", version.ref = "navigation3" }
androidx-lifecycle-viewmodel-navigation3 = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-navigation3", version.ref = "lifecycle" }
androidx-lifecycle-process = { group = "androidx.lifecycle", name = "lifecycle-process", version.ref = "lifecycle" }
androidx-exifinterface = { group = "androidx.exifinterface", name = "exifinterface", version.ref = "exifinterface" }
androidx-compose-material-icons-extended = { group = "androidx.compose.material", name = "material-icons-extended", version.ref = "materialIconsExtended" }
kotlinx-serialization-core = { group = "org.jetbrains.kotlinx", name = "kotlinx-serialization-core", version.ref = "serialization" }
coil-compose = { group = "io.coil-kt.coil3", name = "coil-compose", version.ref = "coil" }
telephoto-zoomable-image-coil3 = { group = "me.saket.telephoto", name = "zoomable-image-coil3", version.ref = "telephoto" }
robolectric = { group = "org.robolectric", name = "robolectric", version.ref = "robolectric" }
androidx-test-core-ktx = { group = "androidx.test", name = "core-ktx", version.ref = "androidxTestCore" }
```

Add to `[plugins]`:

```toml
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
room = { id = "androidx.room", version.ref = "room" }
```

- [ ] **Step 2: Root `build.gradle.kts`** — add inside `plugins { }`:

```kotlin
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.room) apply false
```

- [ ] **Step 3: Replace `domain/build.gradle.kts`**

```kotlin
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.javax.inject)
    api(libs.androidx.paging.common)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
```

- [ ] **Step 4: `data/build.gradle.kts`** — add `alias(libs.plugins.room)` to `plugins { }`; add after the `android { }` block:

```kotlin
room {
    schemaDirectory("$projectDir/schemas")
}
```

and add to `dependencies { }`:

```kotlin
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.paging)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.exifinterface)

    testImplementation(testFixtures(project(":domain")))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.paging.testing)
```

- [ ] **Step 5: `data/src/test/resources/robolectric.properties`**

```properties
sdk=35
```

- [ ] **Step 6: `app/build.gradle.kts`** — add `alias(libs.plugins.kotlin.serialization)` to `plugins { }` and to `dependencies { }`:

```kotlin
    implementation(libs.androidx.paging.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.coil.compose)
    implementation(libs.telephoto.zoomable.image.coil3)

    testImplementation(testFixtures(project(":domain")))
    testImplementation(libs.androidx.paging.testing)
```

- [ ] **Step 7: Sync** — Run: `./gradlew :app:dependencies --configuration debugRuntimeClasspath -q > /dev/null && echo OK`
Expected: `OK` (all artifacts resolve).

### Task 2: Domain models and pure policies

**Files:** Create `domain/.../model/Media.kt`, `domain/.../policy/GridColumns.kt`, `domain/.../policy/TimelineGrouping.kt`; Test `domain/src/test/kotlin/com/syes/mgalery/domain/policy/{GridColumnsTest,TimelineGroupingTest}.kt`

- [ ] **Step 1: Write the failing tests**

`domain/src/test/kotlin/com/syes/mgalery/domain/policy/GridColumnsTest.kt`
```kotlin
package com.syes.mgalery.domain.policy

import org.junit.Assert.assertEquals
import org.junit.Test

class GridColumnsTest {

    @Test
    fun `clamps to the 2 to 6 range`() {
        assertEquals(2, GridColumns.clamp(1))
        assertEquals(3, GridColumns.clamp(3))
        assertEquals(6, GridColumns.clamp(9))
    }
}
```

`domain/src/test/kotlin/com/syes/mgalery/domain/policy/TimelineGroupingTest.kt`
```kotlin
package com.syes.mgalery.domain.policy

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineGroupingTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 9)

    private fun at(date: LocalDate, hour: Int = 12): Long =
        date.atTime(hour, 0).atZone(utc).toInstant().toEpochMilli()

    @Test
    fun `same day is Today`() {
        assertEquals(TimelineGroup.Today, TimelineGrouping.groupOf(at(today, 0), today, utc))
    }

    @Test
    fun `previous day is Yesterday`() {
        assertEquals(TimelineGroup.Yesterday, TimelineGrouping.groupOf(at(today.minusDays(1), 23), today, utc))
    }

    @Test
    fun `older days group by month`() {
        assertEquals(
            TimelineGroup.Month(YearMonth.of(2026, 12)),
            TimelineGrouping.groupOf(at(LocalDate.of(2026, 12, 2)), today, utc),
        )
        assertEquals(
            TimelineGroup.Month(YearMonth.of(2025, 1)),
            TimelineGrouping.groupOf(at(LocalDate.of(2025, 1, 31)), today, utc),
        )
    }

    @Test
    fun `uses the given zone`() {
        // 2026-12-09T02:00Z is still December 8 in New York.
        val newYork = ZoneId.of("America/New_York")
        assertEquals(TimelineGroup.Yesterday, TimelineGrouping.groupOf(at(today, 2), today, newYork))
    }
}
```

- [ ] **Step 2: Run — expect FAIL (unresolved references)**

Run: `./gradlew :domain:test`

- [ ] **Step 3: Implement**

`domain/src/main/kotlin/com/syes/mgalery/domain/model/Media.kt`
```kotlin
package com.syes.mgalery.domain.model

/**
 * A picture from the local index. [takenAt] is epoch millis (date taken, else date added) and is
 * the timeline order. [width]/[height] are as displayed (EXIF rotation applied).
 */
data class MediaItem(
    val id: Long,
    val uri: String,
    val name: String,
    val takenAt: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val bucketId: Long,
    val bucketName: String,
    val isFavorite: Boolean,
)

/** Which pictures a grid or the viewer shows. */
sealed interface MediaFilter {
    data object All : MediaFilter
    data object Favorites : MediaFilter
    data class Folder(val bucketId: Long) : MediaFilter
}

/** An album tile. [name] is null for the built-in collections (the UI labels them). */
data class Album(
    val filter: MediaFilter,
    val name: String?,
    val coverUri: String?,
    val count: Int,
)

data class Albums(
    val all: Album,
    val favorites: Album,
    val folders: List<Album>,
)

data class GeoPoint(val latitude: Double, val longitude: Double)

/** File info plus EXIF; EXIF fields are null when missing or unreadable. */
data class MediaDetails(
    val name: String,
    val relativePath: String?,
    val size: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val takenAt: Long,
    val make: String?,
    val model: String?,
    val iso: Int?,
    val aperture: Double?,
    val exposureSeconds: Double?,
    val focalLengthMm: Double?,
    val location: GeoPoint?,
)

/** How much of the photo library the user granted. */
enum class MediaAccess { FULL, PARTIAL, NONE }
```

`domain/src/main/kotlin/com/syes/mgalery/domain/policy/GridColumns.kt`
```kotlin
package com.syes.mgalery.domain.policy

/** Photo grid density bounds; pinch changes it one step at a time. */
object GridColumns {
    const val MIN = 2
    const val MAX = 6
    const val DEFAULT = 4

    fun clamp(columns: Int): Int = columns.coerceIn(MIN, MAX)
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/policy/TimelineGrouping.kt`
```kotlin
package com.syes.mgalery.domain.policy

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** The date header a timeline photo sits under. */
sealed interface TimelineGroup {
    data object Today : TimelineGroup
    data object Yesterday : TimelineGroup
    data class Month(val month: YearMonth) : TimelineGroup
}

object TimelineGrouping {
    fun groupOf(takenAt: Long, today: LocalDate, zone: ZoneId): TimelineGroup {
        val date = Instant.ofEpochMilli(takenAt).atZone(zone).toLocalDate()
        return when (date) {
            today -> TimelineGroup.Today
            today.minusDays(1) -> TimelineGroup.Yesterday
            else -> TimelineGroup.Month(YearMonth.from(date))
        }
    }
}
```

- [ ] **Step 4: Run `./gradlew :domain:test` — expect PASS**

### Task 3: Settings — grid columns and onboarding flag

**Files:** Modify `domain/.../model/AppSettings.kt`, `domain/.../repository/SettingsRepository.kt`, `domain/src/test/.../usecase/settings/ObserveAppSettingsTest.kt`, `data/.../settings/DataStoreSettingsRepository.kt`, `data/src/test/.../settings/DataStoreSettingsRepositoryTest.kt`; Create `domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeSettingsRepository.kt`, `domain/.../usecase/settings/SettingsUseCases.kt`

- [ ] **Step 1: Write the failing test** — add to `DataStoreSettingsRepositoryTest`:

```kotlin
    @Test
    fun `persists clamped grid columns and the onboarding flag`() = runTest {
        val repository = repository()
        repository.setGridColumns(9)
        repository.setOnboardingDone()
        val settings = repository.settings.first()
        assertEquals(6, settings.gridColumns)
        assertTrue(settings.onboardingDone)
    }
```
(add `import org.junit.Assert.assertTrue`)

- [ ] **Step 2: Run `./gradlew :data:testDebugUnitTest` — expect FAIL (unresolved `setGridColumns`)**

- [ ] **Step 3: Implement the domain side**

`domain/src/main/kotlin/com/syes/mgalery/domain/model/AppSettings.kt`
```kotlin
package com.syes.mgalery.domain.model

import com.syes.mgalery.domain.policy.GridColumns

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val gridColumns: Int = GridColumns.DEFAULT,
    val onboardingDone: Boolean = false,
)
```

`domain/src/main/kotlin/com/syes/mgalery/domain/repository/SettingsRepository.kt`
```kotlin
package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setDynamicColor(enabled: Boolean)
    suspend fun setGridColumns(columns: Int)
    suspend fun setOnboardingDone()
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/usecase/settings/SettingsUseCases.kt`
```kotlin
package com.syes.mgalery.domain.usecase.settings

import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.domain.policy.GridColumns
import com.syes.mgalery.domain.repository.SettingsRepository
import javax.inject.Inject

class SetThemeMode @Inject constructor(private val repository: SettingsRepository) {
    suspend operator fun invoke(mode: ThemeMode) = repository.setThemeMode(mode)
}

class SetDynamicColor @Inject constructor(private val repository: SettingsRepository) {
    suspend operator fun invoke(enabled: Boolean) = repository.setDynamicColor(enabled)
}

class SetGridColumns @Inject constructor(private val repository: SettingsRepository) {
    suspend operator fun invoke(columns: Int) = repository.setGridColumns(GridColumns.clamp(columns))
}

class CompleteOnboarding @Inject constructor(private val repository: SettingsRepository) {
    suspend operator fun invoke() = repository.setOnboardingDone()
}
```

`domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeSettingsRepository.kt`
```kotlin
package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.domain.policy.GridColumns
import com.syes.mgalery.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class FakeSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
    val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state

    override suspend fun setThemeMode(mode: ThemeMode) = state.update { it.copy(themeMode = mode) }
    override suspend fun setDynamicColor(enabled: Boolean) = state.update { it.copy(dynamicColor = enabled) }
    override suspend fun setGridColumns(columns: Int) =
        state.update { it.copy(gridColumns = GridColumns.clamp(columns)) }
    override suspend fun setOnboardingDone() = state.update { it.copy(onboardingDone = true) }
}
```

Replace the private fake in `ObserveAppSettingsTest` with the shared one: delete `private class FakeSettingsRepository …` and its now-unused imports (`MutableStateFlow`, `StateFlow`), and add `import com.syes.mgalery.domain.testing.FakeSettingsRepository`. The test body is unchanged.

- [ ] **Step 4: Implement the data side** — in `DataStoreSettingsRepository`:

replace the `AppSettings(...)` construction inside `.map { prefs -> … }` with
```kotlin
            AppSettings(
                themeMode = prefs[THEME_MODE]
                    ?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } }
                    ?: ThemeMode.SYSTEM,
                dynamicColor = prefs[DYNAMIC_COLOR] ?: false,
                gridColumns = GridColumns.clamp(prefs[GRID_COLUMNS] ?: GridColumns.DEFAULT),
                onboardingDone = prefs[ONBOARDING_DONE] ?: false,
            )
```
add the setters
```kotlin
    override suspend fun setGridColumns(columns: Int) {
        dataStore.edit { it[GRID_COLUMNS] = GridColumns.clamp(columns) }
    }

    override suspend fun setOnboardingDone() {
        dataStore.edit { it[ONBOARDING_DONE] = true }
    }
```
add to the companion
```kotlin
        val GRID_COLUMNS = intPreferencesKey("grid_columns")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
```
and imports `androidx.datastore.preferences.core.intPreferencesKey`, `com.syes.mgalery.domain.policy.GridColumns`.

- [ ] **Step 5: Run `./gradlew :domain:test :data:testDebugUnitTest` — expect PASS**

### Task 4: Media contracts, use cases and shared fakes

**Files:** Create `domain/.../repository/MediaRepository.kt`, `domain/.../repository/MediaAccessRepository.kt`, `domain/.../usecase/media/MediaUseCases.kt`, `domain/.../usecase/access/AccessUseCases.kt`, `domain/src/testFixtures/.../testing/{FakeMediaRepository,FakeMediaAccessRepository,MediaBuilders}.kt`; Test `domain/src/test/.../usecase/media/ToggleFavoriteTest.kt`

- [ ] **Step 1: Write the failing test**

`domain/src/test/kotlin/com/syes/mgalery/domain/usecase/media/ToggleFavoriteTest.kt`
```kotlin
package com.syes.mgalery.domain.usecase.media

import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToggleFavoriteTest {

    @Test
    fun `flips the favorite flag of the given picture`() = runTest {
        val repository = FakeMediaRepository().apply { items.value = listOf(mediaItem(1)) }
        val toggle = ToggleFavorite(repository)

        toggle(repository.items.value.single())
        assertTrue(repository.items.value.single().isFavorite)

        toggle(repository.items.value.single())
        assertFalse(repository.items.value.single().isFavorite)
    }
}
```

- [ ] **Step 2: Run `./gradlew :domain:test` — expect FAIL (unresolved references)**

- [ ] **Step 3: Implement the contracts**

`domain/src/main/kotlin/com/syes/mgalery/domain/repository/MediaRepository.kt`
```kotlin
package com.syes.mgalery.domain.repository

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import kotlinx.coroutines.flow.Flow

interface MediaRepository {
    /** Visible pictures for [filter], newest first; the first page is loaded around index [startAt]. */
    fun pagedMedia(filter: MediaFilter, startAt: Int = 0): Flow<PagingData<MediaItem>>

    fun albums(): Flow<Albums>

    /** Index of [mediaId] in [filter]'s order, or null when it is no longer visible there. */
    suspend fun positionOf(filter: MediaFilter, mediaId: Long): Int?

    suspend fun details(mediaId: Long): MediaDetails?

    suspend fun setFavorite(mediaId: Long, favorite: Boolean)

    /** Mirrors MediaStore into the local index. Never throws (except cancellation); failures keep the last good index. */
    suspend fun sync()

    /** Emits whenever MediaStore reports an image change. */
    fun externalChanges(): Flow<Unit>
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/repository/MediaAccessRepository.kt`
```kotlin
package com.syes.mgalery.domain.repository

import com.syes.mgalery.domain.model.MediaAccess

/** Current permission state; read again on every resume because it changes outside the app. */
interface MediaAccessRepository {
    fun access(): MediaAccess
    fun canManageMedia(): Boolean
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/usecase/media/MediaUseCases.kt`
```kotlin
package com.syes.mgalery.domain.usecase.media

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.MediaRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

class ObservePagedMedia @Inject constructor(private val repository: MediaRepository) {
    operator fun invoke(filter: MediaFilter, startAt: Int = 0): Flow<PagingData<MediaItem>> =
        repository.pagedMedia(filter, startAt)
}

class ObserveAlbums @Inject constructor(private val repository: MediaRepository) {
    operator fun invoke(): Flow<Albums> = repository.albums()
}

class GetMediaPosition @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke(filter: MediaFilter, mediaId: Long): Int? = repository.positionOf(filter, mediaId)
}

class GetMediaDetails @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke(mediaId: Long): MediaDetails? = repository.details(mediaId)
}

class ToggleFavorite @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke(item: MediaItem) = repository.setFavorite(item.id, !item.isFavorite)
}

class SyncMedia @Inject constructor(private val repository: MediaRepository) {
    suspend operator fun invoke() = repository.sync()
}

class ObserveMediaChanges @Inject constructor(private val repository: MediaRepository) {
    operator fun invoke(): Flow<Unit> = repository.externalChanges()
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/usecase/access/AccessUseCases.kt`
```kotlin
package com.syes.mgalery.domain.usecase.access

import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository
import javax.inject.Inject

class GetMediaAccess @Inject constructor(private val repository: MediaAccessRepository) {
    operator fun invoke(): MediaAccess = repository.access()
}

class CanManageMedia @Inject constructor(private val repository: MediaAccessRepository) {
    operator fun invoke(): Boolean = repository.canManageMedia()
}
```

- [ ] **Step 4: Implement the shared fakes**

`domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeMediaRepository.kt`
```kotlin
package com.syes.mgalery.domain.testing

import androidx.paging.PagingData
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.repository.MediaRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** In-memory repository; [items] are assumed to be in timeline order already. */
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
    val changes = MutableSharedFlow<Unit>()
    var syncCount = 0
        private set

    override fun pagedMedia(filter: MediaFilter, startAt: Int): Flow<PagingData<MediaItem>> =
        items.map { list -> PagingData.from(list.filter { it.matches(filter) }) }

    override fun albums(): Flow<Albums> = albumsState

    override suspend fun positionOf(filter: MediaFilter, mediaId: Long): Int? =
        items.value.filter { it.matches(filter) }.indexOfFirst { it.id == mediaId }.takeIf { it >= 0 }

    override suspend fun details(mediaId: Long): MediaDetails? = detailsById[mediaId]

    override suspend fun setFavorite(mediaId: Long, favorite: Boolean) {
        items.update { list -> list.map { if (it.id == mediaId) it.copy(isFavorite = favorite) else it } }
    }

    override suspend fun sync() {
        syncCount++
    }

    override fun externalChanges(): Flow<Unit> = changes

    private fun MediaItem.matches(filter: MediaFilter): Boolean = when (filter) {
        MediaFilter.All -> true
        MediaFilter.Favorites -> isFavorite
        is MediaFilter.Folder -> bucketId == filter.bucketId
    }
}
```

`domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/FakeMediaAccessRepository.kt`
```kotlin
package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository

class FakeMediaAccessRepository(
    var current: MediaAccess = MediaAccess.FULL,
    var canManage: Boolean = false,
) : MediaAccessRepository {
    override fun access(): MediaAccess = current
    override fun canManageMedia(): Boolean = canManage
}
```

`domain/src/testFixtures/kotlin/com/syes/mgalery/domain/testing/MediaBuilders.kt`
```kotlin
package com.syes.mgalery.domain.testing

import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.domain.model.MediaItem

fun mediaItem(
    id: Long,
    takenAt: Long = id,
    bucketId: Long = 1,
    isFavorite: Boolean = false,
) = MediaItem(
    id = id,
    uri = "content://media/external_primary/images/media/$id",
    name = "IMG_$id.jpg",
    takenAt = takenAt,
    size = 1_000,
    width = 4_000,
    height = 3_000,
    mimeType = "image/jpeg",
    bucketId = bucketId,
    bucketName = "Camera",
    isFavorite = isFavorite,
)

fun mediaDetails(location: GeoPoint? = null) = MediaDetails(
    name = "IMG_1.jpg",
    relativePath = "DCIM/Camera/",
    size = 2_500_000,
    width = 4_032,
    height = 3_024,
    mimeType = "image/jpeg",
    takenAt = 1_765_281_600_000,
    make = "Google",
    model = "Pixel 8",
    iso = 100,
    aperture = 1.8,
    exposureSeconds = 1.0 / 120,
    focalLengthMm = 6.9,
    location = location,
)
```

- [ ] **Step 5: Run `./gradlew :domain:test` — expect PASS**

### Task 5: Room schema and DAO

**Files:** Create `data/src/main/kotlin/com/syes/mgalery/data/db/{Entities,MediaDao,VeilDatabase}.kt`; Test `data/src/test/kotlin/com/syes/mgalery/data/testing/Fixtures.kt`, `data/src/test/kotlin/com/syes/mgalery/data/db/MediaDaoTest.kt`

- [ ] **Step 1: Test fixtures** — `data/src/test/kotlin/com/syes/mgalery/data/testing/Fixtures.kt`

```kotlin
package com.syes.mgalery.data.testing

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.VeilDatabase

const val PRIMARY = "external_primary"

fun inMemoryDatabase(): VeilDatabase =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), VeilDatabase::class.java)
        .allowMainThreadQueries()
        .build()

fun mediaEntity(
    id: Long,
    sortKey: Long = id * 1_000,
    bucketId: Long = 1,
    bucketName: String = "Camera",
    isTrashed: Boolean = false,
    isAvailable: Boolean = true,
    volumeName: String = PRIMARY,
) = MediaEntity(
    id = id,
    volumeName = volumeName,
    uri = "content://media/$volumeName/images/media/$id",
    name = "IMG_$id.jpg",
    dateTaken = sortKey,
    dateAdded = sortKey / 1_000,
    sortKey = sortKey,
    size = 1_000,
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
)
```
(Task 7 appends a `mediaRow` builder to this file.)

- [ ] **Step 2: Write the failing test** — `data/src/test/kotlin/com/syes/mgalery/data/db/MediaDaoTest.kt`

```kotlin
package com.syes.mgalery.data.db

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.testing.TestPager
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaEntity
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

@RunWith(RobolectricTestRunner::class)
class MediaDaoTest {

    private lateinit var db: VeilDatabase
    private lateinit var dao: MediaDao

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.mediaDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `paged hides trashed and unavailable rows, newest first`() = runTest {
        dao.upsert(
            listOf(
                mediaEntity(1, sortKey = 100),
                mediaEntity(2, sortKey = 300),
                mediaEntity(3, sortKey = 200, isTrashed = true),
                mediaEntity(4, sortKey = 400, isAvailable = false),
            ),
        )
        assertEquals(listOf(2L, 1L), dao.pageIds())
    }

    @Test
    fun `folder and favorites filters`() = runTest {
        dao.upsert(listOf(mediaEntity(1, bucketId = 10), mediaEntity(2, bucketId = 20), mediaEntity(3, bucketId = 10)))
        dao.addFavorite(FavoriteEntity(mediaId = 2, addedAt = 0))

        assertEquals(listOf(3L, 1L), dao.pageIds(bucketId = 10))
        assertEquals(listOf(2L), dao.pageIds(favoritesOnly = true))
    }

    @Test
    fun `countBefore matches the paged order including ties`() = runTest {
        dao.upsert(listOf(mediaEntity(1, sortKey = 500), mediaEntity(2, sortKey = 500), mediaEntity(3, sortKey = 900)))
        val order = dao.pageIds()

        assertEquals(listOf(3L, 2L, 1L), order)
        order.forEachIndexed { index, id ->
            val row = checkNotNull(dao.get(id))
            assertEquals(index, dao.countBefore(bucketId = null, favoritesOnly = false, sortKey = row.sortKey, id = row.id))
        }
    }

    @Test
    fun `folders count visible photos and use the newest as cover`() = runTest {
        dao.upsert(
            listOf(
                mediaEntity(1, sortKey = 100, bucketId = 10, bucketName = "Camera"),
                mediaEntity(2, sortKey = 300, bucketId = 10, bucketName = "Camera"),
                mediaEntity(3, sortKey = 900, bucketId = 10, bucketName = "Camera", isTrashed = true),
                mediaEntity(4, sortKey = 200, bucketId = 20, bucketName = "WhatsApp"),
            ),
        )
        val folders = dao.folders().first()

        assertEquals(listOf(10L, 20L), folders.map { it.bucketId })
        assertEquals(2, folders[0].count)
        assertEquals(mediaEntity(2).uri, folders[0].coverUri)
    }

    @Test
    fun `collection summary counts all and favorites`() = runTest {
        dao.upsert(listOf(mediaEntity(1, sortKey = 100), mediaEntity(2, sortKey = 200)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        assertEquals(CollectionRow(count = 2, coverUri = mediaEntity(2).uri, latest = 200), dao.collection(favoritesOnly = false).first())
        assertEquals(CollectionRow(count = 1, coverUri = mediaEntity(1).uri, latest = 100), dao.collection(favoritesOnly = true).first())
    }

    @Test
    fun `upsert keeps favorites and delete cascades to them`() = runTest {
        dao.upsert(listOf(mediaEntity(1)))
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))

        dao.upsert(listOf(mediaEntity(1).copy(name = "renamed.jpg")))
        assertTrue(dao.isFavorite(1))

        dao.delete(listOf(1))
        assertFalse(dao.isFavorite(1))
    }

    private suspend fun MediaDao.pageIds(bucketId: Long? = null, favoritesOnly: Boolean = false): List<Long> {
        val page = TestPager(PagingConfig(pageSize = 50), paged(bucketId, favoritesOnly)).refresh()
        return (page as PagingSource.LoadResult.Page).data.map { it.media.id }
    }
}
```

- [ ] **Step 3: Run — expect FAIL (unresolved references)**

Run: `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.db.MediaDaoTest"`

- [ ] **Step 4: Implement**

`data/src/main/kotlin/com/syes/mgalery/data/db/Entities.kt`
```kotlin
package com.syes.mgalery.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** One MediaStore image. Owned by the sync; files are never copied. */
@Entity(
    tableName = "media",
    indices = [
        Index(value = ["isTrashed", "isAvailable", "sortKey"]),
        Index(value = ["bucketId"]),
        Index(value = ["volumeName"]),
    ],
)
data class MediaEntity(
    /** MediaStore `_ID` (unique across external volumes). */
    @PrimaryKey val id: Long,
    val volumeName: String,
    val uri: String,
    val name: String,
    /** Epoch millis, null when the camera didn't record it. */
    val dateTaken: Long?,
    /** Epoch seconds. */
    val dateAdded: Long,
    /** `COALESCE(dateTaken, dateAdded * 1000)`: the timeline order (newest first). */
    val sortKey: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val bucketId: Long,
    val bucketName: String,
    val relativePath: String?,
    val orientation: Int,
    val isTrashed: Boolean,
    val dateExpires: Long?,
    /** False while the file is outside a partial grant or on an unmounted volume: hidden, not deleted. */
    val isAvailable: Boolean = true,
)

/** App-local favorites; separate so the sync never overwrites them. */
@Entity(
    tableName = "favorites",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class FavoriteEntity(
    @PrimaryKey val mediaId: Long,
    val addedAt: Long,
)

data class MediaWithFavorite(
    @Embedded val media: MediaEntity,
    val isFavorite: Boolean,
)

data class FolderRow(
    val bucketId: Long,
    val bucketName: String,
    val coverUri: String,
    val count: Int,
    val latest: Long,
)

data class CollectionRow(
    val count: Int,
    val coverUri: String?,
    val latest: Long?,
)
```

`data/src/main/kotlin/com/syes/mgalery/data/db/MediaDao.kt`
```kotlin
package com.syes.mgalery.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// Single visibility fragment for every gallery query (M4 adds the private-tag rule here).
private const val VISIBLE = "m.isTrashed = 0 AND m.isAvailable = 1"
private const val FROM_WITH_FAVORITES = "FROM media m LEFT JOIN favorites f ON f.mediaId = m.id"
// One query serves All (null, 0), Favorites (null, 1) and a folder (bucketId, 0).
private const val FILTER =
    "(:bucketId IS NULL OR m.bucketId = :bucketId) AND (:favoritesOnly = 0 OR f.mediaId IS NOT NULL)"

@Dao
interface MediaDao {

    @Query(
        "SELECT m.*, (f.mediaId IS NOT NULL) AS isFavorite $FROM_WITH_FAVORITES " +
            "WHERE $VISIBLE AND $FILTER ORDER BY m.sortKey DESC, m.id DESC",
    )
    fun paged(bucketId: Long?, favoritesOnly: Boolean): PagingSource<Int, MediaWithFavorite>

    /** Number of visible items ordered before (sortKey, id) — the item's index in [paged]. */
    @Query(
        "SELECT COUNT(*) $FROM_WITH_FAVORITES WHERE $VISIBLE AND $FILTER " +
            "AND (m.sortKey > :sortKey OR (m.sortKey = :sortKey AND m.id > :id))",
    )
    suspend fun countBefore(bucketId: Long?, favoritesOnly: Boolean, sortKey: Long, id: Long): Int

    @Query("SELECT * FROM media WHERE id = :id")
    suspend fun get(id: Long): MediaEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE mediaId = :mediaId)")
    suspend fun isFavorite(mediaId: Long): Boolean

    // SQLite returns the bare columns (bucketName, uri) from the row holding MAX(sortKey): the cover is the newest photo.
    @Query(
        "SELECT m.bucketId AS bucketId, m.bucketName AS bucketName, m.uri AS coverUri, " +
            "COUNT(*) AS count, MAX(m.sortKey) AS latest FROM media m WHERE $VISIBLE " +
            "GROUP BY m.bucketId ORDER BY latest DESC",
    )
    fun folders(): Flow<List<FolderRow>>

    @Query(
        "SELECT COUNT(*) AS count, m.uri AS coverUri, MAX(m.sortKey) AS latest $FROM_WITH_FAVORITES " +
            "WHERE $VISIBLE AND (:favoritesOnly = 0 OR f.mediaId IS NOT NULL)",
    )
    fun collection(favoritesOnly: Boolean): Flow<CollectionRow>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addFavorite(favorite: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE mediaId = :mediaId")
    suspend fun removeFavorite(mediaId: Long)

    // --- Sync. Upsert (INSERT … ON CONFLICT UPDATE), never REPLACE: REPLACE deletes first and would cascade favorites.

    @Upsert
    suspend fun upsert(rows: List<MediaEntity>)

    @Query("SELECT id FROM media WHERE volumeName = :volume")
    suspend fun idsIn(volume: String): List<Long>

    @Query("DELETE FROM media WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)

    @Query("UPDATE media SET isAvailable = :available WHERE id IN (:ids)")
    suspend fun setAvailable(ids: List<Long>, available: Boolean)

    @Query("UPDATE media SET isAvailable = 1 WHERE volumeName = :volume")
    suspend fun markVolumeAvailable(volume: String)

    @Query("UPDATE media SET isAvailable = 0 WHERE volumeName NOT IN (:mounted)")
    suspend fun markOtherVolumesUnavailable(mounted: List<String>)
}
```

`data/src/main/kotlin/com/syes/mgalery/data/db/VeilDatabase.kt`
```kotlin
package com.syes.mgalery.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [MediaEntity::class, FavoriteEntity::class], version = 1, exportSchema = true)
abstract class VeilDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
}
```

- [ ] **Step 5: Run the DAO test — expect PASS**

Run: `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.db.MediaDaoTest"`
Expected: 6 tests PASS and `data/schemas/com.syes.mgalery.data.db.VeilDatabase/1.json` is generated (it must be committed with this milestone).

### Task 6: Sync planning and persisted sync state

**Files:** Create `data/src/main/kotlin/com/syes/mgalery/data/sync/{SyncPlanner,SyncStateStore}.kt`; Test `data/src/test/kotlin/com/syes/mgalery/data/sync/{SyncPlannerTest,DataStoreSyncStateStoreTest}.kt`

- [ ] **Step 1: Write the failing tests**

`SyncPlannerTest.kt`
```kotlin
package com.syes.mgalery.data.sync

import com.syes.mgalery.domain.model.MediaAccess
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncPlannerTest {

    private val cursor = VolumeCursor(version = "v1", generation = 42)

    @Test
    fun `first sync is full`() {
        assertEquals(ScanPlan.Full, SyncPlanner.plan(MediaAccess.FULL, previousAccess = null, cursor = null, currentVersion = "v1"))
    }

    @Test
    fun `same version with full access is incremental`() {
        assertEquals(ScanPlan.Incremental(42), SyncPlanner.plan(MediaAccess.FULL, MediaAccess.FULL, cursor, "v1"))
    }

    @Test
    fun `a new MediaStore version is full`() {
        assertEquals(ScanPlan.Full, SyncPlanner.plan(MediaAccess.FULL, MediaAccess.FULL, cursor, "v2"))
    }

    @Test
    fun `partial access is always full`() {
        assertEquals(ScanPlan.Full, SyncPlanner.plan(MediaAccess.PARTIAL, MediaAccess.PARTIAL, cursor, "v1"))
    }

    @Test
    fun `regaining full access is full`() {
        assertEquals(ScanPlan.Full, SyncPlanner.plan(MediaAccess.FULL, MediaAccess.PARTIAL, cursor, "v1"))
    }
}
```

`DataStoreSyncStateStoreTest.kt`
```kotlin
package com.syes.mgalery.data.sync

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.syes.mgalery.domain.model.MediaAccess
import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreSyncStateStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `empty by default`() = runTest {
        assertEquals(SyncState(access = null, cursors = emptyMap()), store().read())
    }

    @Test
    fun `round-trips access and cursors, even when a version contains the separator`() = runTest {
        val store = store()
        val state = SyncState(
            access = MediaAccess.PARTIAL,
            cursors = mapOf(
                "external_primary" to VolumeCursor(version = "a|b", generation = 12),
                "1234-5678" to VolumeCursor(version = "x", generation = 3),
            ),
        )
        store.write(state)
        assertEquals(state, store.read())
    }

    private fun TestScope.store() = DataStoreSyncStateStore(
        PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "sync.preferences_pb") },
        ),
    )
}
```

- [ ] **Step 2: Run — expect FAIL**

Run: `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.sync.*"`

- [ ] **Step 3: Implement**

`data/src/main/kotlin/com/syes/mgalery/data/sync/SyncPlanner.kt`
```kotlin
package com.syes.mgalery.data.sync

import com.syes.mgalery.domain.model.MediaAccess

/** Per-volume progress: the MediaStore version and the highest generation already mirrored. */
data class VolumeCursor(val version: String, val generation: Long)

data class SyncState(val access: MediaAccess?, val cursors: Map<String, VolumeCursor>)

sealed interface ScanPlan {
    /** Read every row of the volume. */
    data object Full : ScanPlan

    /** Read rows changed after [sinceGeneration], then compare IDs to find deletions. */
    data class Incremental(val sinceGeneration: Long) : ScanPlan
}

internal object SyncPlanner {
    fun plan(access: MediaAccess, previousAccess: MediaAccess?, cursor: VolumeCursor?, currentVersion: String): ScanPlan =
        when {
            // A partial grant can add old photos (old generations): no shortcut is safe.
            access != MediaAccess.FULL -> ScanPlan.Full
            // Rows changed while access was partial were never seen.
            previousAccess != MediaAccess.FULL -> ScanPlan.Full
            // Generations are meaningless across MediaStore versions (e.g. after a data wipe).
            cursor == null || cursor.version != currentVersion -> ScanPlan.Full
            else -> ScanPlan.Incremental(cursor.generation)
        }
}
```

`data/src/main/kotlin/com/syes/mgalery/data/sync/SyncStateStore.kt`
```kotlin
package com.syes.mgalery.data.sync

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.syes.mgalery.domain.model.MediaAccess
import javax.inject.Inject
import kotlinx.coroutines.flow.first

interface SyncStateStore {
    suspend fun read(): SyncState
    suspend fun write(state: SyncState)
}

class DataStoreSyncStateStore @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : SyncStateStore {

    override suspend fun read(): SyncState {
        val prefs = dataStore.data.first()
        return SyncState(
            access = prefs[ACCESS]?.let { name -> MediaAccess.entries.firstOrNull { it.name == name } },
            cursors = prefs[CURSORS].orEmpty().mapNotNull(::decode).toMap(),
        )
    }

    override suspend fun write(state: SyncState) {
        dataStore.edit { prefs ->
            val access = state.access
            if (access == null) prefs.remove(ACCESS) else prefs[ACCESS] = access.name
            prefs[CURSORS] = state.cursors.map { (volume, cursor) -> encode(volume, cursor) }.toSet()
        }
    }

    private companion object {
        val ACCESS = stringPreferencesKey("sync_access")
        val CURSORS = stringSetPreferencesKey("sync_cursors")

        // "volume|version|generation". Volume names never contain '|'; versions are opaque, so split on the first and last.
        fun encode(volume: String, cursor: VolumeCursor) = "$volume|${cursor.version}|${cursor.generation}"

        fun decode(raw: String): Pair<String, VolumeCursor>? {
            val first = raw.indexOf('|')
            val last = raw.lastIndexOf('|')
            if (first <= 0 || last <= first) return null
            val generation = raw.substring(last + 1).toLongOrNull() ?: return null
            return raw.substring(0, first) to VolumeCursor(raw.substring(first + 1, last), generation)
        }
    }
}
```

- [ ] **Step 4: Run `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.sync.*"` — expect PASS**

### Task 7: MediaStore source and the syncer

**Files:** Create `data/src/main/kotlin/com/syes/mgalery/data/sync/{MediaStoreSource,AndroidMediaStoreSource,MediaSyncer}.kt`; Modify `data/src/test/.../testing/Fixtures.kt`; Test `data/src/test/kotlin/com/syes/mgalery/data/sync/MediaSyncerTest.kt`

- [ ] **Step 1: Write the failing test** — `MediaSyncerTest.kt`

```kotlin
package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.PRIMARY
import com.syes.mgalery.data.testing.inMemoryDatabase
import com.syes.mgalery.data.testing.mediaRow
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaSyncerTest {

    private lateinit var db: VeilDatabase
    private lateinit var dao: MediaDao
    private val source = FakeMediaStoreSource()
    private val stateStore = InMemorySyncStateStore()
    private val access = FakeMediaAccessRepository()
    private lateinit var syncer: MediaSyncer

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.mediaDao()
        syncer = MediaSyncer(source, dao, stateStore, access)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `first sync mirrors every row, trashed included`() = runTest {
        source.add(mediaRow(1, generation = 5), mediaRow(2, generation = 7, isTrashed = true))

        syncer.sync()

        assertEquals(false, dao.get(1)?.isTrashed)
        assertEquals(true, dao.get(2)?.isTrashed)
        assertEquals(listOf(PRIMARY to null), source.scans)
        assertEquals(VolumeCursor("v1", 7), stateStore.state.cursors[PRIMARY])
    }

    @Test
    fun `incremental sync reads newer rows and drops deleted files with their favorites`() = runTest {
        source.add(mediaRow(1, generation = 5), mediaRow(2, generation = 6))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        source.remove(1)
        source.add(mediaRow(3, generation = 9))

        syncer.sync()

        assertEquals(PRIMARY to 6L, source.scans.last())
        assertNull(dao.get(1))
        assertFalse(dao.isFavorite(1))
        assertNotNull(dao.get(3))
        assertEquals(9L, stateStore.state.cursors.getValue(PRIMARY).generation)
    }

    @Test
    fun `a new MediaStore version forces a full scan`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        source.mounted[PRIMARY] = "v2"

        syncer.sync()

        assertEquals(PRIMARY to null, source.scans.last())
    }

    @Test
    fun `partial access hides unselected rows but keeps them and their favorites`() = runTest {
        source.add(mediaRow(1), mediaRow(2))
        syncer.sync()
        dao.addFavorite(FavoriteEntity(mediaId = 1, addedAt = 0))
        access.current = MediaAccess.PARTIAL
        source.selected = setOf(2L)

        syncer.sync()

        assertEquals(false, dao.get(1)?.isAvailable)
        assertTrue(dao.isFavorite(1))
        assertEquals(true, dao.get(2)?.isAvailable)
    }

    @Test
    fun `no access leaves the index untouched`() = runTest {
        source.add(mediaRow(1))
        syncer.sync()
        access.current = MediaAccess.NONE
        source.remove(1)

        syncer.sync()

        assertNotNull(dao.get(1))
        assertEquals(1, source.scans.size)
    }

    @Test
    fun `rows on an unmounted volume become unavailable`() = runTest {
        source.mounted["1234-5678"] = "s1"
        source.add(mediaRow(1), mediaRow(2, volumeName = "1234-5678"))
        syncer.sync()
        source.mounted.remove("1234-5678")

        syncer.sync()

        assertEquals(true, dao.get(1)?.isAvailable)
        assertEquals(false, dao.get(2)?.isAvailable)
    }

    private class FakeMediaStoreSource : MediaStoreSource {
        val mounted = mutableMapOf(PRIMARY to "v1")
        var selected: Set<Long>? = null
        val scans = mutableListOf<Pair<String, Long?>>()
        private val rows = linkedMapOf<Long, MediaRow>()

        fun add(vararg added: MediaRow) = added.forEach { rows[it.id] = it }

        fun remove(id: Long) {
            rows.remove(id)
        }

        private fun visible(volume: String) =
            rows.values.filter { it.volumeName == volume && selected?.contains(it.id) != false }

        override fun volumes(): Map<String, String> = mounted.toMap()

        override suspend fun scan(volume: String, sinceGeneration: Long?, onBatch: suspend (List<MediaRow>) -> Unit) {
            scans += volume to sinceGeneration
            visible(volume)
                .filter { sinceGeneration == null || it.generation > sinceGeneration }
                .chunked(2)
                .forEach { onBatch(it) }
        }

        override fun ids(volume: String): Set<Long> = visible(volume).map { it.id }.toSet()

        override fun changes(): Flow<Unit> = emptyFlow()
    }

    private class InMemorySyncStateStore : SyncStateStore {
        var state = SyncState(access = null, cursors = emptyMap())
        override suspend fun read(): SyncState = state
        override suspend fun write(state: SyncState) {
            this.state = state
        }
    }
}
```

- [ ] **Step 2: Append the row builder to `data/src/test/.../testing/Fixtures.kt`** (and `import com.syes.mgalery.data.sync.MediaRow`)

```kotlin
fun mediaRow(
    id: Long,
    generation: Long = id,
    volumeName: String = PRIMARY,
    isTrashed: Boolean = false,
) = MediaRow(
    id = id,
    volumeName = volumeName,
    uri = "content://media/$volumeName/images/media/$id",
    name = "IMG_$id.jpg",
    dateTaken = id * 1_000,
    dateAdded = id,
    size = 1_000,
    width = 4_000,
    height = 3_000,
    mimeType = "image/jpeg",
    bucketId = 1,
    bucketName = "Camera",
    relativePath = "DCIM/Camera/",
    orientation = 0,
    isTrashed = isTrashed,
    dateExpires = null,
    generation = generation,
)
```

- [ ] **Step 3: Run — expect FAIL (unresolved `MediaStoreSource`, `MediaRow`, `MediaSyncer`)**

Run: `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.sync.MediaSyncerTest"`

- [ ] **Step 4: Implement the source contract**

`data/src/main/kotlin/com/syes/mgalery/data/sync/MediaStoreSource.kt`
```kotlin
package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.MediaEntity
import kotlinx.coroutines.flow.Flow

/** One MediaStore image row. */
data class MediaRow(
    val id: Long,
    val volumeName: String,
    val uri: String,
    val name: String,
    val dateTaken: Long?,
    val dateAdded: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val bucketId: Long,
    val bucketName: String,
    val relativePath: String?,
    val orientation: Int,
    val isTrashed: Boolean,
    val dateExpires: Long?,
    val generation: Long,
)

/** Read access to MediaStore images (faked in tests). Implementations block: call them off the main thread. */
interface MediaStoreSource {
    /** Mounted external volumes mapped to their MediaStore version. */
    fun volumes(): Map<String, String>

    /** Streams rows (trashed included) changed after [sinceGeneration] (null = all) in batches. Throws if MediaStore is unavailable. */
    suspend fun scan(volume: String, sinceGeneration: Long?, onBatch: suspend (List<MediaRow>) -> Unit)

    /** Every image ID currently in [volume], trashed included. Throws if MediaStore is unavailable. */
    fun ids(volume: String): Set<Long>

    /** Emits when MediaStore reports an image change. */
    fun changes(): Flow<Unit>
}

internal fun MediaRow.toEntity() = MediaEntity(
    id = id,
    volumeName = volumeName,
    uri = uri,
    name = name,
    dateTaken = dateTaken,
    dateAdded = dateAdded,
    sortKey = dateTaken ?: (dateAdded * 1_000),
    size = size,
    width = width,
    height = height,
    mimeType = mimeType,
    bucketId = bucketId,
    bucketName = bucketName,
    relativePath = relativePath,
    orientation = orientation,
    isTrashed = isTrashed,
    dateExpires = dateExpires,
    isAvailable = true,
)
```

- [ ] **Step 5: Implement the syncer** — `data/src/main/kotlin/com/syes/mgalery/data/sync/MediaSyncer.kt`

```kotlin
package com.syes.mgalery.data.sync

import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Mirrors MediaStore into Room, one volume at a time.
 *
 * - Never runs without photo access: a revoked grant must not wipe favorites (or, later, private tags).
 * - Deletes only what MediaStore no longer has under full access; rows outside a partial selection or on an
 *   unmounted volume are marked unavailable instead.
 * - Saves cursors only after every volume succeeded, so a failed run is simply repeated.
 */
@Singleton
class MediaSyncer @Inject constructor(
    private val source: MediaStoreSource,
    private val dao: MediaDao,
    private val stateStore: SyncStateStore,
    private val accessRepository: MediaAccessRepository,
) {
    private val mutex = Mutex()

    suspend fun sync() {
        mutex.withLock {
            val access = accessRepository.access()
            if (access == MediaAccess.NONE) return
            val previous = stateStore.read()
            val mounted = source.volumes()
            dao.markOtherVolumesUnavailable(mounted.keys.toList())
            val cursors = mounted.mapValues { (volume, version) ->
                val plan = SyncPlanner.plan(access, previous.access, previous.cursors[volume], version)
                VolumeCursor(version, syncVolume(volume, plan, access))
            }
            stateStore.write(SyncState(access, cursors))
        }
    }

    /** Returns the highest generation now mirrored for [volume]. */
    private suspend fun syncVolume(volume: String, plan: ScanPlan, access: MediaAccess): Long {
        val since = (plan as? ScanPlan.Incremental)?.sinceGeneration
        var highest = since ?: 0L
        val scanned = HashSet<Long>()
        source.scan(volume, since) { rows ->
            dao.upsert(rows.map { it.toEntity() })
            rows.forEach { row ->
                scanned += row.id
                highest = maxOf(highest, row.generation)
            }
        }
        val present = if (plan is ScanPlan.Full) scanned else source.ids(volume)
        val missing = dao.idsIn(volume).filterNot { it in present }
        if (access == MediaAccess.FULL) {
            // Gone from MediaStore: drop the rows (favorites cascade).
            missing.chunked(SQL_CHUNK).forEach { dao.delete(it) }
            dao.markVolumeAvailable(volume)
        } else {
            // Outside the user's selection: hide but keep, so favorites survive a later "Allow all".
            missing.chunked(SQL_CHUNK).forEach { dao.setAvailable(it, available = false) }
        }
        return highest
    }

    private companion object {
        /** Stays far below SQLite's bound-parameter limit. */
        const val SQL_CHUNK = 500
    }
}
```

- [ ] **Step 6: Run `./gradlew :data:testDebugUnitTest --tests "com.syes.mgalery.data.sync.MediaSyncerTest"` — expect 6 PASS**

- [ ] **Step 7: Implement the Android source** — `data/src/main/kotlin/com/syes/mgalery/data/sync/AndroidMediaStoreSource.kt`

```kotlin
package com.syes.mgalery.data.sync

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

class AndroidMediaStoreSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : MediaStoreSource {

    private val resolver: ContentResolver get() = context.contentResolver

    override fun volumes(): Map<String, String> =
        MediaStore.getExternalVolumeNames(context).associateWith { MediaStore.getVersion(context, it) }

    override suspend fun scan(volume: String, sinceGeneration: Long?, onBatch: suspend (List<MediaRow>) -> Unit) {
        val collection = MediaStore.Images.Media.getContentUri(volume)
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            if (sinceGeneration != null) {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.GENERATION_MODIFIED} > ?")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(sinceGeneration.toString()))
            }
        }
        val cursor = resolver.query(collection, PROJECTION, args, null) ?: error("MediaStore query failed for $volume")
        cursor.use {
            val columns = Columns(it)
            val batch = ArrayList<MediaRow>(BATCH_SIZE)
            while (it.moveToNext()) {
                batch += columns.read(it, volume, collection)
                if (batch.size == BATCH_SIZE) {
                    onBatch(batch.toList())
                    batch.clear()
                }
            }
            if (batch.isNotEmpty()) onBatch(batch.toList())
        }
    }

    override fun ids(volume: String): Set<Long> {
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
        val cursor = resolver.query(
            MediaStore.Images.Media.getContentUri(volume),
            arrayOf(MediaStore.MediaColumns._ID),
            args,
            null,
        ) ?: error("MediaStore ID query failed for $volume") // never treat "no cursor" as "no photos"
        return cursor.use { buildSet { while (it.moveToNext()) add(it.getLong(0)) } }
    }

    override fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    private class Columns(cursor: Cursor) {
        private val id = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        private val name = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        private val dateTaken = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
        private val dateAdded = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
        private val size = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
        private val width = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
        private val height = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
        private val mimeType = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
        private val bucketId = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_ID)
        private val bucketName = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
        private val relativePath = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
        private val orientation = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.ORIENTATION)
        private val isTrashed = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.IS_TRASHED)
        private val dateExpires = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_EXPIRES)
        private val generation = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.GENERATION_MODIFIED)

        fun read(cursor: Cursor, volume: String, collection: Uri): MediaRow {
            val rowId = cursor.getLong(id)
            return MediaRow(
                id = rowId,
                volumeName = volume,
                uri = ContentUris.withAppendedId(collection, rowId).toString(),
                name = cursor.getString(name).orEmpty(),
                dateTaken = cursor.longOrNull(dateTaken)?.takeIf { it > 0 },
                dateAdded = cursor.getLong(dateAdded),
                size = cursor.getLong(size),
                width = cursor.getInt(width),
                height = cursor.getInt(height),
                mimeType = cursor.getString(mimeType).orEmpty(),
                bucketId = cursor.getLong(bucketId),
                bucketName = cursor.getString(bucketName).orEmpty(),
                relativePath = cursor.getString(relativePath),
                orientation = cursor.getInt(orientation),
                isTrashed = cursor.getInt(isTrashed) == 1,
                dateExpires = cursor.longOrNull(dateExpires),
                generation = cursor.getLong(generation),
            )
        }

        private fun Cursor.longOrNull(index: Int): Long? = if (isNull(index)) null else getLong(index)
    }

    private companion object {
        const val BATCH_SIZE = 500
        val PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.ORIENTATION,
            MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.DATE_EXPIRES,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
        )
    }
}
```

- [ ] **Step 8: Compile** — Run: `./gradlew :data:compileDebugKotlin` — expect BUILD SUCCESSFUL

### Task 8: Repository implementations and DI

**Files:** Create `data/src/main/kotlin/com/syes/mgalery/data/media/{MediaMappers,MediaDetailsReader,RoomMediaRepository}.kt`, `data/src/main/kotlin/com/syes/mgalery/data/access/AndroidMediaAccessRepository.kt`; Modify `data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt`

- [ ] **Step 1: Mappers** — `data/src/main/kotlin/com/syes/mgalery/data/media/MediaMappers.kt`

```kotlin
package com.syes.mgalery.data.media

import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.MediaWithFavorite
import com.syes.mgalery.domain.model.MediaItem

internal fun MediaWithFavorite.toDomain(): MediaItem = media.toDomain(isFavorite)

/** Width/height as displayed: MediaStore reports them before the EXIF rotation. */
internal fun MediaEntity.toDomain(isFavorite: Boolean): MediaItem {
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
    )
}
```

- [ ] **Step 2: EXIF reader** — `data/src/main/kotlin/com/syes/mgalery/data/media/MediaDetailsReader.kt`

```kotlin
package com.syes.mgalery.data.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject

/** Blocking: call off the main thread. */
class MediaDetailsReader @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun read(entity: MediaEntity): MediaDetails {
        val exif = openExif(Uri.parse(entity.uri))
        val rotated = entity.orientation % 180 != 0
        return MediaDetails(
            name = entity.name,
            relativePath = entity.relativePath,
            size = entity.size,
            width = if (rotated) entity.height else entity.width,
            height = if (rotated) entity.width else entity.height,
            mimeType = entity.mimeType,
            takenAt = entity.sortKey,
            make = exif?.text(ExifInterface.TAG_MAKE),
            model = exif?.text(ExifInterface.TAG_MODEL),
            iso = exif?.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)?.takeIf { it > 0 },
            aperture = exif?.positive(ExifInterface.TAG_F_NUMBER),
            exposureSeconds = exif?.positive(ExifInterface.TAG_EXPOSURE_TIME),
            focalLengthMm = exif?.positive(ExifInterface.TAG_FOCAL_LENGTH),
            location = exif?.latLong?.let { (latitude, longitude) -> GeoPoint(latitude, longitude) },
        )
    }

    /** Null when the file can't be read; every EXIF field then shows "Not available". */
    private fun openExif(uri: Uri): ExifInterface? {
        // Only the original (un-redacted) file carries GPS, and opening it needs ACCESS_MEDIA_LOCATION.
        val canReadLocation = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val source = if (canReadLocation) MediaStore.setRequireOriginal(uri) else uri
        return try {
            context.contentResolver.openInputStream(source)?.use { ExifInterface(it) }
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: UnsupportedOperationException) {
            null
        }
    }

    private fun ExifInterface.text(tag: String): String? = getAttribute(tag)?.trim()?.takeIf { it.isNotEmpty() }

    private fun ExifInterface.positive(tag: String): Double? = getAttributeDouble(tag, 0.0).takeIf { it > 0.0 }
}
```

- [ ] **Step 3: Repository** — `data/src/main/kotlin/com/syes/mgalery/data/media/RoomMediaRepository.kt`

```kotlin
package com.syes.mgalery.data.media

import android.database.sqlite.SQLiteConstraintException
import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import com.syes.mgalery.data.db.FavoriteEntity
import com.syes.mgalery.data.db.MediaDao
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

    override fun pagedMedia(filter: MediaFilter, startAt: Int): Flow<PagingData<MediaItem>> {
        val query = filter.toQuery()
        return Pager(
            config = PagingConfig(pageSize = PAGE_SIZE, enablePlaceholders = true, jumpThreshold = PAGE_SIZE * 3),
            initialKey = startAt,
            pagingSourceFactory = { dao.paged(query.bucketId, query.favoritesOnly) },
        ).flow.map { page -> page.map { it.toDomain() } }
    }

    override fun albums(): Flow<Albums> = combine(
        dao.collection(favoritesOnly = false),
        dao.collection(favoritesOnly = true),
        dao.folders(),
    ) { all, favorites, folders ->
        Albums(
            all = Album(MediaFilter.All, name = null, coverUri = all.coverUri, count = all.count),
            favorites = Album(MediaFilter.Favorites, name = null, coverUri = favorites.coverUri, count = favorites.count),
            folders = folders.map { Album(MediaFilter.Folder(it.bucketId), it.bucketName, it.coverUri, it.count) },
        )
    }.distinctUntilChanged()

    override suspend fun positionOf(filter: MediaFilter, mediaId: Long): Int? {
        val item = dao.get(mediaId)?.takeIf { !it.isTrashed && it.isAvailable } ?: return null
        val query = filter.toQuery()
        if (query.bucketId != null && item.bucketId != query.bucketId) return null
        if (query.favoritesOnly && !dao.isFavorite(mediaId)) return null
        return dao.countBefore(query.bucketId, query.favoritesOnly, item.sortKey, item.id)
    }

    override suspend fun details(mediaId: Long): MediaDetails? {
        val entity = dao.get(mediaId) ?: return null
        return withContext(Dispatchers.IO) { detailsReader.read(entity) }
    }

    override suspend fun setFavorite(mediaId: Long, favorite: Boolean) {
        if (!favorite) {
            dao.removeFavorite(mediaId)
            return
        }
        try {
            dao.addFavorite(FavoriteEntity(mediaId = mediaId, addedAt = System.currentTimeMillis()))
        } catch (e: SQLiteConstraintException) {
            Log.w(TAG, "Picture $mediaId left the index before it could be favorited", e)
        }
    }

    override suspend fun sync() {
        try {
            withContext(Dispatchers.IO) { syncer.sync() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Media sync failed; keeping the last good index", e)
        }
    }

    override fun externalChanges(): Flow<Unit> = source.changes()

    private data class Query(val bucketId: Long?, val favoritesOnly: Boolean)

    private fun MediaFilter.toQuery(): Query = when (this) {
        MediaFilter.All -> Query(bucketId = null, favoritesOnly = false)
        MediaFilter.Favorites -> Query(bucketId = null, favoritesOnly = true)
        is MediaFilter.Folder -> Query(bucketId = bucketId, favoritesOnly = false)
    }

    private companion object {
        const val TAG = "RoomMediaRepository"
        /** Divisible by every column count (2–6) so pages end on full rows. */
        const val PAGE_SIZE = 60
    }
}
```

- [ ] **Step 4: Access repository** — `data/src/main/kotlin/com/syes/mgalery/data/access/AndroidMediaAccessRepository.kt`

```kotlin
package com.syes.mgalery.data.access

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.MediaStore
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.repository.MediaAccessRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

class AndroidMediaAccessRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) : MediaAccessRepository {

    override fun access(): MediaAccess = when {
        granted(Manifest.permission.READ_MEDIA_IMAGES) -> MediaAccess.FULL
        granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.PARTIAL
        else -> MediaAccess.NONE
    }

    override fun canManageMedia(): Boolean = MediaStore.canManageMedia(context)

    private fun granted(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
```

- [ ] **Step 5: DI** — replace `data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt`

```kotlin
package com.syes.mgalery.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.syes.mgalery.data.access.AndroidMediaAccessRepository
import com.syes.mgalery.data.db.MediaDao
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.media.RoomMediaRepository
import com.syes.mgalery.data.settings.DataStoreSettingsRepository
import com.syes.mgalery.data.sync.AndroidMediaStoreSource
import com.syes.mgalery.data.sync.DataStoreSyncStateStore
import com.syes.mgalery.data.sync.MediaStoreSource
import com.syes.mgalery.data.sync.SyncStateStore
import com.syes.mgalery.domain.repository.MediaAccessRepository
import com.syes.mgalery.domain.repository.MediaRepository
import com.syes.mgalery.domain.repository.SettingsRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    @Provides
    @Singleton
    fun providePreferencesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("veil_settings") }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): VeilDatabase =
        Room.databaseBuilder(context, VeilDatabase::class.java, "veil.db").build()

    @Provides
    fun provideMediaDao(database: VeilDatabase): MediaDao = database.mediaDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {
    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: DataStoreSettingsRepository): SettingsRepository

    @Binds
    @Singleton
    abstract fun bindMediaRepository(impl: RoomMediaRepository): MediaRepository

    @Binds
    abstract fun bindMediaAccessRepository(impl: AndroidMediaAccessRepository): MediaAccessRepository

    @Binds
    abstract fun bindMediaStoreSource(impl: AndroidMediaStoreSource): MediaStoreSource

    @Binds
    abstract fun bindSyncStateStore(impl: DataStoreSyncStateStore): SyncStateStore
}
```

- [ ] **Step 6: Run everything in Phase A**

Run: `./gradlew :domain:test :data:testDebugUnitTest :app:assembleDebug`
Expected: all tests PASS, BUILD SUCCESSFUL (the app still shows the M0 placeholder).

- [ ] **Checkpoint A (user commits)** — stop and report. Suggested message: `feat(m1): media index — room schema, mediastore sync, media repository`. Include `data/schemas/`.

---

## Phase B — App infrastructure

### Task 9: Permissions, strings, image loading, sync trigger, effects and shell

**Files:** Modify `app/src/main/AndroidManifest.xml`, `app/src/main/res/values/strings.xml`, `app/src/main/java/com/syes/mgalery/VeilApp.kt`, `app/src/main/java/com/syes/mgalery/core/mvi/MviViewModel.kt`, `app/src/main/java/com/syes/mgalery/core/ui/VeilActivityContent.kt`; Create `core/mvi/CollectEffects.kt`, `core/permission/MediaPermissions.kt`, `core/system/SystemIntents.kt`, `core/sync/MediaSyncObserver.kt`, `core/image/MediaThumbnail.kt`, `core/paging/PagingExt.kt`, `di/AppModule.kt` (all under `app/src/main/java/com/syes/mgalery/`)

- [ ] **Step 1: Manifest** — add the `tools` namespace to `<manifest>` and these lines before `<application>`:

```xml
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
```

- [ ] **Step 2: Strings** — replace `app/src/main/res/values/strings.xml` (drops the unused `placeholder_gallery_subtitle`)

```xml
<resources>
    <string name="app_name">Veil</string>
    <string name="keys_app_name">Veil Keys</string>
    <string name="placeholder_keys_subtitle">Choose which private tags Veil can reveal.</string>

    <!-- Common -->
    <string name="action_back">Back</string>
    <string name="action_more">More options</string>
    <string name="action_settings">Settings</string>
    <string name="action_open_settings">Open settings</string>

    <!-- Onboarding -->
    <string name="onboarding_photos_title">Your photos, kept private</string>
    <string name="onboarding_photos_body">Veil shows the pictures already on this phone. Nothing is uploaded or copied.</string>
    <string name="onboarding_photos_denied">Veil needs access to your photos to show your gallery.</string>
    <string name="onboarding_photos_allow">Allow access</string>
    <string name="onboarding_media_title">Delete without interruptions</string>
    <string name="onboarding_media_body">Allow media management so Veil can move pictures to the Recycle bin and empty it without asking every time.</string>
    <string name="onboarding_media_allow">Allow</string>
    <string name="onboarding_media_skip">Not now</string>

    <!-- Home and access -->
    <string name="tab_photos">Photos</string>
    <string name="tab_albums">Albums</string>
    <string name="access_none_title">Veil can\'t see your photos</string>
    <string name="access_none_body">Allow access to your photos to browse your gallery.</string>
    <string name="access_grant">Grant access</string>
    <string name="access_partial">Veil can only see some photos</string>
    <string name="access_allow_all">Allow all</string>

    <!-- Grid -->
    <string name="timeline_today">Today</string>
    <string name="timeline_yesterday">Yesterday</string>
    <string name="grid_empty">No photos here yet</string>

    <!-- Albums -->
    <string name="albums_collections">Collections</string>
    <string name="albums_folders">Folders</string>
    <string name="albums_no_folders">No folders yet</string>
    <string name="album_all">All</string>
    <string name="album_favorites">Favorites</string>
    <plurals name="album_count">
        <item quantity="one">%d photo</item>
        <item quantity="other">%d photos</item>
    </plurals>

    <!-- Viewer -->
    <string name="viewer_favorite">Add to favorites</string>
    <string name="viewer_unfavorite">Remove from favorites</string>
    <string name="viewer_details">Details</string>

    <!-- Details -->
    <string name="details_title">Details</string>
    <string name="details_not_available">Not available</string>
    <string name="details_unavailable">Details are not available for this picture.</string>
    <string name="details_date">Date</string>
    <string name="details_path">Path</string>
    <string name="details_size">Size</string>
    <string name="details_resolution">Resolution</string>
    <string name="details_camera">Camera</string>
    <string name="details_iso">ISO</string>
    <string name="details_aperture">Aperture</string>
    <string name="details_exposure">Exposure</string>
    <string name="details_focal_length">Focal length</string>
    <string name="details_location">Location</string>
    <string name="details_open_in_maps">Open in Maps</string>
    <string name="details_no_maps_app">No app can show this location.</string>

    <!-- Settings -->
    <string name="settings_title">Settings</string>
    <string name="settings_appearance">Appearance</string>
    <string name="settings_theme_system">System default</string>
    <string name="settings_theme_light">Light</string>
    <string name="settings_theme_dark">Dark</string>
    <string name="settings_dynamic_color">Use wallpaper colors</string>
    <string name="settings_media_management">Media management</string>
    <string name="settings_media_allowed">Allowed: moving to the Recycle bin and emptying it won\'t ask for confirmation.</string>
    <string name="settings_media_not_allowed">Not allowed: Android asks before each delete.</string>
    <string name="settings_media_allow">Allow</string>
    <string name="settings_about">About</string>
    <string name="settings_version">Version %1$s</string>
</resources>
```

- [ ] **Step 3: `core/mvi/CollectEffects.kt`**

```kotlin
package com.syes.mgalery.core.mvi

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Collects one-off [effects] while the screen is at least STARTED. Collection runs on
 * `Dispatchers.Main.immediate`, so an effect taken from the channel is handled before the collector
 * can be cancelled — none is lost when the screen stops.
 */
@Composable
fun <E> CollectEffects(effects: Flow<E>, onEffect: suspend (E) -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnEffect by rememberUpdatedState(onEffect)
    LaunchedEffect(effects, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            withContext(Dispatchers.Main.immediate) {
                effects.collect { currentOnEffect(it) }
            }
        }
    }
}
```

In `core/mvi/MviViewModel.kt` replace the class KDoc with:

```kotlin
/**
 * MVI base: the screen state is a single [StateFlow] and [onIntent] is the only input.
 * Effects go through a buffered channel: each reaches one collector, at most once. Routes must
 * collect them with [CollectEffects] so none is dropped when the screen stops.
 */
```

- [ ] **Step 4: `core/permission/MediaPermissions.kt`**

```kotlin
package com.syes.mgalery.core.permission

import android.Manifest
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

private val MEDIA_PERMISSIONS = arrayOf(
    Manifest.permission.READ_MEDIA_IMAGES,
    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    Manifest.permission.ACCESS_MEDIA_LOCATION,
)

/**
 * Returns a function that shows the photo permission dialog. [onResult] gets `permanentlyDenied = true`
 * when nothing was granted and Android won't show the dialog again, so the UI must open app settings.
 * Callers re-read the access level themselves (it also covers "Select photos").
 */
@Composable
fun rememberMediaPermissionLauncher(onResult: (permanentlyDenied: Boolean) -> Unit): () -> Unit {
    val activity = LocalActivity.current
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val anyGranted = grants[Manifest.permission.READ_MEDIA_IMAGES] == true ||
            grants[Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED] == true
        val canAskAgain = activity?.shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_IMAGES) ?: true
        currentOnResult(!anyGranted && !canAskAgain)
    }
    return remember(launcher) { { launcher.launch(MEDIA_PERMISSIONS) } }
}
```

- [ ] **Step 5: `core/system/SystemIntents.kt`**

```kotlin
package com.syes.mgalery.core.system

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri
import com.syes.mgalery.domain.model.GeoPoint

fun Context.openAppSettings() {
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
}

fun Context.openManageMediaSettings() {
    startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.fromParts("package", packageName, null)))
}

/** Returns false when no installed app can show a map. */
fun Context.openMap(point: GeoPoint): Boolean {
    val coordinates = "${point.latitude},${point.longitude}"
    return try {
        startActivity(Intent(Intent.ACTION_VIEW, "geo:$coordinates?q=$coordinates".toUri()))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}
```

- [ ] **Step 6: `core/sync/MediaSyncObserver.kt`**

```kotlin
package com.syes.mgalery.core.sync

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.syes.mgalery.domain.usecase.media.ObserveMediaChanges
import com.syes.mgalery.domain.usecase.media.SyncMedia
import javax.inject.Inject
import javax.inject.Singleton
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
 */
@Singleton
class MediaSyncObserver @Inject constructor(
    private val syncMedia: SyncMedia,
    private val observeMediaChanges: ObserveMediaChanges,
) : DefaultLifecycleObserver {

    private var job: Job? = null

    @OptIn(FlowPreview::class)
    override fun onStart(owner: LifecycleOwner) {
        job?.cancel()
        job = owner.lifecycleScope.launch {
            merge(flowOf(Unit), observeMediaChanges().debounce(CHANGE_DEBOUNCE_MS))
                .conflate()
                .collect { syncMedia() } // never throws: failures keep the last good index
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        job?.cancel()
        job = null
    }

    private companion object {
        const val CHANGE_DEBOUNCE_MS = 500L
    }
}
```

- [ ] **Step 7: `core/image/MediaThumbnail.kt`**

```kotlin
package com.syes.mgalery.core.image

import android.util.Size
import androidx.core.net.toUri
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import coil3.size.pxOrElse

/** Coil model for grid cells: served from MediaStore's thumbnail cache instead of decoding the original. */
data class MediaThumbnail(val uri: String)

class MediaThumbnailFetcher(
    private val data: MediaThumbnail,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val edge = options.size.width.pxOrElse { DEFAULT_EDGE_PX }.coerceIn(MIN_EDGE_PX, MAX_EDGE_PX)
        val bitmap = options.context.contentResolver.loadThumbnail(data.uri.toUri(), Size(edge, edge), null)
        return ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<MediaThumbnail> {
        override fun create(data: MediaThumbnail, options: Options, imageLoader: ImageLoader): Fetcher =
            MediaThumbnailFetcher(data, options)
    }

    private companion object {
        const val DEFAULT_EDGE_PX = 256
        const val MIN_EDGE_PX = 96
        const val MAX_EDGE_PX = 512
    }
}

class MediaThumbnailKeyer : Keyer<MediaThumbnail> {
    override fun key(data: MediaThumbnail, options: Options): String = "thumb:${data.uri}"
}
```

- [ ] **Step 8: `core/paging/PagingExt.kt`**

```kotlin
package com.syes.mgalery.core.paging

import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems

/** True only after a real load returned nothing (the initial, not-yet-loaded state is not "empty"). */
val LazyPagingItems<*>.isLoadedEmpty: Boolean
    get() = itemCount == 0 &&
        loadState.refresh is LoadState.NotLoading &&
        loadState.append.endOfPaginationReached

fun <T : Any> LazyPagingItems<T>.peekOrNull(index: Int): T? =
    if (index in 0 until itemCount) peek(index) else null
```

- [ ] **Step 9: `di/AppModule.kt`**

```kotlin
package com.syes.mgalery.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Clock

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    fun provideClock(): Clock = Clock.systemDefaultZone()
}
```

- [ ] **Step 10: `VeilApp.kt`**

```kotlin
package com.syes.mgalery

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.crossfade
import com.syes.mgalery.core.image.MediaThumbnailFetcher
import com.syes.mgalery.core.image.MediaThumbnailKeyer
import com.syes.mgalery.core.sync.MediaSyncObserver
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class VeilApp : Application(), SingletonImageLoader.Factory {

    @Inject
    lateinit var mediaSyncObserver: MediaSyncObserver

    override fun onCreate() {
        super.onCreate()
        ProcessLifecycleOwner.get().lifecycle.addObserver(mediaSyncObserver)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(MediaThumbnailKeyer())
                add(MediaThumbnailFetcher.Factory())
            }
            .crossfade(true)
            .build()
}
```

- [ ] **Step 11: `core/ui/VeilActivityContent.kt`** — compose the content only once settings are loaded (the splash covers the gap; composing earlier would start navigation from default settings) and hand them to the content:

```kotlin
fun ComponentActivity.setVeilContent(
    shellViewModel: AppShellViewModel,
    content: @Composable (AppSettings) -> Unit,
) {
    enableEdgeToEdge()
    setContent {
        val settings by shellViewModel.settings.collectAsStateWithLifecycle()
        settings?.let { loaded ->
            val dark = loaded.themeMode.isDark()
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                )
                onDispose {}
            }
            VeilTheme(darkTheme = dark, dynamicColor = loaded.dynamicColor) { content(loaded) }
        }
    }
}
```
`KeysActivity` compiles unchanged (its lambda ignores the implicit `it`).

- [ ] **Step 12: Build** — Run: `./gradlew :app:assembleDebug` — expect BUILD SUCCESSFUL

- [ ] **Checkpoint B (user commits)** — suggested message: `feat(m1): app infrastructure — permissions, thumbnails, sync trigger, effect collection`.

---

## Phase C — Screens

Every screen follows spec §6.1: `XxxContract` (State / Intent / Effect), `XxxViewModel : MviViewModel`, `XxxRoute` (collects state, effects via `CollectEffects`, launches side effects) and a stateless `XxxScreen` with light/dark previews. ViewModel tests use `MainDispatcherRule` and the `:domain` test fixtures.

### Task 10: Shared components and the photo grid

**Files:** Create under `app/src/main/java/com/syes/mgalery/`: `designsystem/component/{MediaThumbnailImage,ShimmerBox,StatusContent,OverflowMenu,BackButton,SectionTitle}.kt`, `feature/grid/{TimelineItem,PhotoGrid}.kt`; Test `app/src/test/java/com/syes/mgalery/feature/grid/TimelineItemTest.kt`

- [ ] **Step 1: Write the failing test** — `TimelineItemTest.kt`

```kotlin
package com.syes.mgalery.feature.grid

import androidx.paging.PagingData
import androidx.paging.testing.asSnapshot
import com.syes.mgalery.domain.policy.TimelineGroup
import com.syes.mgalery.domain.testing.mediaItem
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineItemTest {

    private val today = LocalDate.of(2026, 12, 9)

    private fun at(date: LocalDate): Long = date.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test
    fun `a header precedes each new date group`() = runTest {
        val photos = listOf(
            mediaItem(1, takenAt = at(today)),
            mediaItem(2, takenAt = at(today)),
            mediaItem(3, takenAt = at(today.minusDays(1))),
            mediaItem(4, takenAt = at(LocalDate.of(2026, 11, 3))),
        )

        val items = flowOf(PagingData.from(photos)).map { it.withDateHeaders(today, ZoneOffset.UTC) }.asSnapshot()

        assertEquals(
            listOf(
                TimelineItem.Header(TimelineGroup.Today),
                TimelineItem.Photo(photos[0]),
                TimelineItem.Photo(photos[1]),
                TimelineItem.Header(TimelineGroup.Yesterday),
                TimelineItem.Photo(photos[2]),
                TimelineItem.Header(TimelineGroup.Month(YearMonth.of(2026, 11))),
                TimelineItem.Photo(photos[3]),
            ),
            items,
        )
    }
}
```

- [ ] **Step 2: Run — expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.grid.TimelineItemTest"`

- [ ] **Step 3: `feature/grid/TimelineItem.kt`**

```kotlin
package com.syes.mgalery.feature.grid

import androidx.paging.PagingData
import androidx.paging.insertSeparators
import androidx.paging.map
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.policy.TimelineGroup
import com.syes.mgalery.domain.policy.TimelineGrouping
import java.time.LocalDate
import java.time.ZoneId

sealed interface TimelineItem {
    data class Header(val group: TimelineGroup) : TimelineItem
    data class Photo(val media: MediaItem) : TimelineItem
}

/** Interleaves Today / Yesterday / Month headers into a newest-first photo stream. */
fun PagingData<MediaItem>.withDateHeaders(today: LocalDate, zone: ZoneId): PagingData<TimelineItem> =
    map { TimelineItem.Photo(it) }
        .insertSeparators<TimelineItem.Photo, TimelineItem> { before, after ->
            if (after == null) return@insertSeparators null
            val group = TimelineGrouping.groupOf(after.media.takenAt, today, zone)
            val previous = before?.let { TimelineGrouping.groupOf(it.media.takenAt, today, zone) }
            if (group != previous) TimelineItem.Header(group) else null
        }
```

- [ ] **Step 4: Run the test — expect PASS**

- [ ] **Step 5: Design-system components**

`designsystem/component/MediaThumbnailImage.kt`
```kotlin
package com.syes.mgalery.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.syes.mgalery.core.image.MediaThumbnail

/** Square-cropped MediaStore thumbnail; a broken-image icon replaces pictures that can't be decoded. */
@Composable
fun MediaThumbnailImage(uri: String, contentDescription: String?, modifier: Modifier = Modifier) {
    var failed by remember(uri) { mutableStateOf(false) }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        AsyncImage(
            model = MediaThumbnail(uri),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
            onSuccess = { failed = false },
            onError = { failed = true },
        )
        if (failed) {
            Icon(Icons.Outlined.BrokenImage, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
```

`designsystem/component/ShimmerBox.kt`
```kotlin
package com.syes.mgalery.designsystem.component

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/** Pulsing placeholder for cells whose page hasn't loaded yet. */
@Composable
fun ShimmerBox(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 800), RepeatMode.Reverse),
        label = "shimmerAlpha",
    )
    Box(modifier.graphicsLayer { this.alpha = alpha }.background(MaterialTheme.colorScheme.surfaceVariant))
}
```

`designsystem/component/StatusContent.kt`
```kotlin
package com.syes.mgalery.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilTheme

/** Icon + one-line message + optional action (spec §6.4 empty states). */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (message != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(24.dp))
            Button(onClick = onAction) { Text(action) }
        }
    }
}

/** Full-screen state when Veil has no photo access (spec §7). */
@Composable
fun NoAccessContent(permanentlyDenied: Boolean, onGrant: () -> Unit, modifier: Modifier = Modifier) {
    EmptyState(
        icon = Icons.Outlined.HideImage,
        title = stringResource(R.string.access_none_title),
        message = stringResource(R.string.access_none_body),
        action = stringResource(if (permanentlyDenied) R.string.action_open_settings else R.string.access_grant),
        onAction = onGrant,
        modifier = modifier.safeDrawingPadding(),
    )
}

/** "Veil can only see some photos · Allow all" (spec §5.6). */
@Composable
fun PartialAccessBanner(onAllowAll: () -> Unit, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.access_partial),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAllowAll) { Text(stringResource(R.string.access_allow_all)) }
        }
    }
}

@PreviewLightDark
@Composable
private fun NoAccessPreview() {
    VeilTheme { Surface { NoAccessContent(permanentlyDenied = false, onGrant = {}) } }
}

@PreviewLightDark
@Composable
private fun PartialAccessBannerPreview() {
    VeilTheme { PartialAccessBanner(onAllowAll = {}) }
}
```

`designsystem/component/OverflowMenu.kt`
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

/** Top-bar ⋮ menu. M2 adds Recycle bin, M3 adds Tag manager. */
@Composable
fun OverflowMenu(onOpenSettings: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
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

`designsystem/component/BackButton.kt`
```kotlin
package com.syes.mgalery.designsystem.component

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.syes.mgalery.R

@Composable
fun BackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
    }
}
```

`designsystem/component/SectionTitle.kt`
```kotlin
package com.syes.mgalery.designsystem.component

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Section label; callers add their own horizontal padding. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 16.dp, bottom = 8.dp),
    )
}
```

- [ ] **Step 6: `feature/grid/PhotoGrid.kt`**

```kotlin
package com.syes.mgalery.feature.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.component.MediaThumbnailImage
import com.syes.mgalery.designsystem.component.ShimmerBox
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.domain.policy.GridColumns
import com.syes.mgalery.domain.policy.TimelineGroup
import java.time.format.DateTimeFormatter

private val GUTTER = 2.dp
private const val PINCH_STEP = 1.3f

/**
 * Timeline grid: square crops, 2 dp gutters, sticky date headers, shimmer cells for unloaded pages.
 * A two-finger pinch changes the column count one step per gesture; one-finger drags still scroll.
 */
@Composable
fun PhotoGrid(
    items: LazyPagingItems<TimelineItem>,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    onPhotoClick: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(),
) {
    val currentOnColumnsChange = rememberUpdatedState(onColumnsChange)
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = modifier.pinchToChangeColumns(columns, currentOnColumnsChange),
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(GUTTER),
        verticalArrangement = Arrangement.spacedBy(GUTTER),
    ) {
        for (index in 0 until items.itemCount) {
            when (val peeked = items.peek(index)) {
                is TimelineItem.Header -> stickyHeader(key = "header-${peeked.group}", contentType = "header") {
                    DateHeader(peeked.group)
                }
                is TimelineItem.Photo -> item(key = peeked.media.id, contentType = "photo") {
                    // items[index] (not peek) tells Paging this position is visible.
                    val photo = (items[index] as? TimelineItem.Photo)?.media ?: peeked.media
                    MediaThumbnailImage(
                        uri = photo.uri,
                        contentDescription = photo.name,
                        modifier = Modifier.aspectRatio(1f).clickable { onPhotoClick(photo) },
                    )
                }
                null -> item(contentType = "photo") {
                    items[index] // requests the page behind this placeholder
                    ShimmerBox(Modifier.aspectRatio(1f))
                }
            }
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
            group.month.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale)).replaceFirstChar { it.titlecase(locale) }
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
                        zoom > PINCH_STEP -> columns - 1 // fingers apart: bigger cells
                        zoom < 1f / PINCH_STEP -> columns + 1 // fingers together: denser grid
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

- [ ] **Step 7: Build** — `./gradlew :app:assembleDebug` — expect BUILD SUCCESSFUL

### Task 11: Grid screen (Photos tab and album pages)

**Files:** Create `feature/grid/{GridContract,GridViewModel,GridScreen}.kt`; Test `app/src/test/java/com/syes/mgalery/feature/grid/GridViewModelTest.kt`

- [ ] **Step 1: Write the failing test**

```kotlin
package com.syes.mgalery.feature.grid

import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetGridColumns
import com.syes.mgalery.feature.grid.GridContract.Effect
import com.syes.mgalery.feature.grid.GridContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GridViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(gridColumns = 3))
    private val media = FakeMediaRepository()
    private val clock = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC)

    private fun viewModel() = GridViewModel(
        MediaFilter.All,
        ObservePagedMedia(media),
        ObserveAppSettings(settings),
        SetGridColumns(settings),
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
}
```

- [ ] **Step 2: Run — expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.grid.GridViewModelTest"`

- [ ] **Step 3: Implement**

`feature/grid/GridContract.kt`
```kotlin
package com.syes.mgalery.feature.grid

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.policy.GridColumns

object GridContract {
    data class State(val columns: Int = GridColumns.DEFAULT) : UiState

    sealed interface Intent : UiIntent {
        data class ColumnsChanged(val columns: Int) : Intent
        data class PhotoClicked(val mediaId: Long) : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenViewer(val mediaId: Long) : Effect
    }
}
```

`feature/grid/GridViewModel.kt`
```kotlin
package com.syes.mgalery.feature.grid

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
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
    clock: Clock,
) : MviViewModel<State, Intent, Effect>(State()) {

    val photos: Flow<PagingData<TimelineItem>> = observePagedMedia(filter)
        .map { page -> page.withDateHeaders(LocalDate.now(clock), clock.zone) }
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
            is Intent.PhotoClicked -> emit(Effect.OpenViewer(intent.mediaId))
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(filter: MediaFilter): GridViewModel
    }
}
```

`feature/grid/GridScreen.kt`
```kotlin
package com.syes.mgalery.feature.grid

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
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
import com.syes.mgalery.domain.model.MediaFilter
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
    viewModel: GridViewModel = hiltViewModel<GridViewModel, GridViewModel.Factory>(key = filter.toString()) {
        it.create(filter)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenViewer -> onOpenViewer(effect.mediaId)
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
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(title) },
                navigationIcon = navigationIcon,
                actions = actions,
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        Column(Modifier.padding(padding)) {
            banner()
            if (photos.isLoadedEmpty) {
                EmptyState(icon = Icons.Outlined.PhotoLibrary, title = stringResource(R.string.grid_empty))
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
}

@PreviewLightDark
@Composable
private fun GridScreenPreview() {
    val photos = flowOf(
        PagingData.from(
            listOf<TimelineItem>(
                TimelineItem.Header(TimelineGroup.Today),
                TimelineItem.Header(TimelineGroup.Yesterday),
            ),
        ),
    ).collectAsLazyPagingItems()
    VeilTheme { GridScreen(title = "Photos", state = State(columns = 3), photos = photos, onIntent = {}) }
}
```

- [ ] **Step 4: Run `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.grid.*"` — expect PASS**

### Task 12: Onboarding

**Files:** Create `feature/onboarding/{OnboardingContract,OnboardingViewModel,OnboardingScreen}.kt`; Test `app/src/test/java/com/syes/mgalery/feature/onboarding/OnboardingViewModelTest.kt`

- [ ] **Step 1: Write the failing test**

```kotlin
package com.syes.mgalery.feature.onboarding

import app.cash.turbine.test
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.usecase.access.CanManageMedia
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.settings.CompleteOnboarding
import com.syes.mgalery.feature.onboarding.OnboardingContract.Effect
import com.syes.mgalery.feature.onboarding.OnboardingContract.Intent
import com.syes.mgalery.feature.onboarding.OnboardingContract.State
import com.syes.mgalery.feature.onboarding.OnboardingContract.Step
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OnboardingViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val access = FakeMediaAccessRepository(current = MediaAccess.NONE)
    private val settings = FakeSettingsRepository()

    private fun viewModel() = OnboardingViewModel(GetMediaAccess(access), CanManageMedia(access), CompleteOnboarding(settings))

    @Test
    fun `allow asks for the photo permission`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.AllowPhotosClicked)
            assertEquals(Effect.RequestPhotosPermission, awaitItem())
        }
    }

    @Test
    fun `a denial explains, a permanent denial sends to settings`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = true))
        assertEquals(State(photosDenied = true, permanentlyDenied = true), viewModel.state.value)
        viewModel.effects.test {
            viewModel.onIntent(Intent.AllowPhotosClicked)
            assertEquals(Effect.OpenAppSettings, awaitItem())
        }
    }

    @Test
    fun `granted photos moves to media management`() = runTest {
        access.current = MediaAccess.PARTIAL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = false))
        assertEquals(Step.MEDIA_MANAGEMENT, viewModel.state.value.step)
    }

    @Test
    fun `returning from settings with access advances`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = true))
        access.current = MediaAccess.FULL
        viewModel.onIntent(Intent.Resumed)
        assertEquals(Step.MEDIA_MANAGEMENT, viewModel.state.value.step)
    }

    @Test
    fun `media management already allowed finishes once`() = runTest {
        access.current = MediaAccess.FULL
        access.canManage = true
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = false))
            viewModel.onIntent(Intent.SkipMediaManagementClicked)
            assertEquals(Effect.Finished, awaitItem())
            expectNoEvents()
        }
        assertTrue(settings.state.value.onboardingDone)
    }

    @Test
    fun `skipping media management finishes`() = runTest {
        access.current = MediaAccess.FULL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied = false))
        viewModel.effects.test {
            viewModel.onIntent(Intent.SkipMediaManagementClicked)
            assertEquals(Effect.Finished, awaitItem())
        }
        assertTrue(settings.state.value.onboardingDone)
    }
}
```

- [ ] **Step 2: Run — expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.onboarding.*"`

- [ ] **Step 3: Implement**

`feature/onboarding/OnboardingContract.kt`
```kotlin
package com.syes.mgalery.feature.onboarding

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState

object OnboardingContract {
    enum class Step { PHOTOS, MEDIA_MANAGEMENT }

    data class State(
        val step: Step = Step.PHOTOS,
        val photosDenied: Boolean = false,
        val permanentlyDenied: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data object AllowPhotosClicked : Intent
        data class PhotosPermissionResult(val permanentlyDenied: Boolean) : Intent
        data object AllowMediaManagementClicked : Intent
        data object SkipMediaManagementClicked : Intent
        /** Back from the permission dialog or a Settings screen. */
        data object Resumed : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestPhotosPermission : Effect
        data object OpenAppSettings : Effect
        data object OpenMediaManagementSettings : Effect
        data object Finished : Effect
    }
}
```

`feature/onboarding/OnboardingViewModel.kt`
```kotlin
package com.syes.mgalery.feature.onboarding

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.usecase.access.CanManageMedia
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.settings.CompleteOnboarding
import com.syes.mgalery.feature.onboarding.OnboardingContract.Effect
import com.syes.mgalery.feature.onboarding.OnboardingContract.Intent
import com.syes.mgalery.feature.onboarding.OnboardingContract.State
import com.syes.mgalery.feature.onboarding.OnboardingContract.Step
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val getMediaAccess: GetMediaAccess,
    private val canManageMedia: CanManageMedia,
    private val completeOnboarding: CompleteOnboarding,
) : MviViewModel<State, Intent, Effect>(State()) {

    private var finished = false

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.AllowPhotosClicked ->
                emit(if (currentState.permanentlyDenied) Effect.OpenAppSettings else Effect.RequestPhotosPermission)
            is Intent.PhotosPermissionResult -> onPhotosResult(intent.permanentlyDenied)
            Intent.AllowMediaManagementClicked -> emit(Effect.OpenMediaManagementSettings)
            Intent.SkipMediaManagementClicked -> finish()
            Intent.Resumed -> onResumed()
        }
    }

    private fun onPhotosResult(permanentlyDenied: Boolean) {
        if (getMediaAccess() == MediaAccess.NONE) {
            reduce { copy(photosDenied = true, permanentlyDenied = permanentlyDenied) }
        } else {
            advance()
        }
    }

    private fun onResumed() {
        when (currentState.step) {
            // Back from app settings after granting access there.
            Step.PHOTOS -> if (currentState.photosDenied && getMediaAccess() != MediaAccess.NONE) advance()
            // Back from the Media management screen.
            Step.MEDIA_MANAGEMENT -> if (canManageMedia()) finish()
        }
    }

    private fun advance() {
        if (canManageMedia()) finish() else reduce { copy(step = Step.MEDIA_MANAGEMENT) }
    }

    private fun finish() {
        if (finished) return
        finished = true
        viewModelScope.launch {
            completeOnboarding()
            emit(Effect.Finished)
        }
    }
}
```

`feature/onboarding/OnboardingScreen.kt`
```kotlin
package com.syes.mgalery.feature.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.permission.rememberMediaPermissionLauncher
import com.syes.mgalery.core.system.openAppSettings
import com.syes.mgalery.core.system.openManageMediaSettings
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.feature.onboarding.OnboardingContract.Effect
import com.syes.mgalery.feature.onboarding.OnboardingContract.Intent
import com.syes.mgalery.feature.onboarding.OnboardingContract.State
import com.syes.mgalery.feature.onboarding.OnboardingContract.Step

@Composable
fun OnboardingRoute(onFinished: () -> Unit, viewModel: OnboardingViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val requestPhotos = rememberMediaPermissionLauncher { permanentlyDenied ->
        viewModel.onIntent(Intent.PhotosPermissionResult(permanentlyDenied))
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.onIntent(Intent.Resumed)
        onPauseOrDispose { }
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.RequestPhotosPermission -> requestPhotos()
            Effect.OpenAppSettings -> context.openAppSettings()
            Effect.OpenMediaManagementSettings -> context.openManageMediaSettings()
            Effect.Finished -> onFinished()
        }
    }
    OnboardingScreen(state = state, onIntent = viewModel::onIntent)
}

@Composable
fun OnboardingScreen(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (state.step) {
                Step.PHOTOS -> OnboardingStep(
                    icon = Icons.Outlined.PhotoLibrary,
                    title = stringResource(R.string.onboarding_photos_title),
                    body = stringResource(
                        if (state.photosDenied) R.string.onboarding_photos_denied else R.string.onboarding_photos_body,
                    ),
                    primary = stringResource(
                        if (state.permanentlyDenied) R.string.action_open_settings else R.string.onboarding_photos_allow,
                    ),
                    onPrimary = { onIntent(Intent.AllowPhotosClicked) },
                )
                Step.MEDIA_MANAGEMENT -> OnboardingStep(
                    icon = Icons.Outlined.DeleteSweep,
                    title = stringResource(R.string.onboarding_media_title),
                    body = stringResource(R.string.onboarding_media_body),
                    primary = stringResource(R.string.onboarding_media_allow),
                    onPrimary = { onIntent(Intent.AllowMediaManagementClicked) },
                    secondary = stringResource(R.string.onboarding_media_skip),
                    onSecondary = { onIntent(Intent.SkipMediaManagementClicked) },
                )
            }
        }
    }
}

@Composable
private fun OnboardingStep(
    icon: ImageVector,
    title: String,
    body: String,
    primary: String,
    onPrimary: () -> Unit,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
    Spacer(Modifier.height(24.dp))
    Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Spacer(Modifier.height(12.dp))
    Text(
        body,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(32.dp))
    Button(onClick = onPrimary, modifier = Modifier.fillMaxWidth()) { Text(primary) }
    if (secondary != null) {
        TextButton(onClick = onSecondary, modifier = Modifier.fillMaxWidth()) { Text(secondary) }
    }
}

@PreviewLightDark
@Composable
private fun OnboardingPhotosPreview() {
    VeilTheme { OnboardingScreen(state = State(), onIntent = {}) }
}

@PreviewLightDark
@Composable
private fun OnboardingMediaPreview() {
    VeilTheme { OnboardingScreen(state = State(step = Step.MEDIA_MANAGEMENT), onIntent = {}) }
}
```

- [ ] **Step 4: Run the onboarding tests — expect PASS**

### Task 13: Albums

**Files:** Create `feature/albums/{AlbumsContract,AlbumsViewModel,AlbumsScreen}.kt`; Test `app/src/test/java/com/syes/mgalery/feature/albums/AlbumsViewModelTest.kt`

- [ ] **Step 1: Write the failing test**

```kotlin
package com.syes.mgalery.feature.albums

import app.cash.turbine.test
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.usecase.media.ObserveAlbums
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
    private val whatsApp = Album(MediaFilter.Folder(7), name = "WhatsApp", coverUri = "content://media/7", count = 3)

    @Test
    fun `state mirrors the albums`() = runTest {
        media.albumsState.update { it.copy(folders = listOf(whatsApp)) }
        val viewModel = AlbumsViewModel(ObserveAlbums(media))
        assertEquals(listOf(whatsApp), viewModel.state.value.albums?.folders)
    }

    @Test
    fun `clicking an album opens it`() = runTest {
        val viewModel = AlbumsViewModel(ObserveAlbums(media))
        viewModel.effects.test {
            viewModel.onIntent(Intent.AlbumClicked(whatsApp))
            assertEquals(Effect.OpenAlbum(whatsApp), awaitItem())
        }
    }
}
```

- [ ] **Step 2: Run — expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.albums.*"`

- [ ] **Step 3: Implement**

`feature/albums/AlbumsContract.kt`
```kotlin
package com.syes.mgalery.feature.albums

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.Albums

object AlbumsContract {
    /** [albums] is null until the first load. */
    data class State(val albums: Albums? = null) : UiState

    sealed interface Intent : UiIntent {
        data class AlbumClicked(val album: Album) : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenAlbum(val album: Album) : Effect
    }
}
```

`feature/albums/AlbumsViewModel.kt`
```kotlin
package com.syes.mgalery.feature.albums

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.usecase.media.ObserveAlbums
import com.syes.mgalery.feature.albums.AlbumsContract.Effect
import com.syes.mgalery.feature.albums.AlbumsContract.Intent
import com.syes.mgalery.feature.albums.AlbumsContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

@HiltViewModel
class AlbumsViewModel @Inject constructor(
    observeAlbums: ObserveAlbums,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        observeAlbums()
            .onEach { albums -> reduce { copy(albums = albums) } }
            .launchIn(viewModelScope)
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.AlbumClicked -> emit(Effect.OpenAlbum(intent.album))
        }
    }
}
```

`feature/albums/AlbumsScreen.kt`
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.ExperimentalMaterial3Api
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
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
    viewModel: AlbumsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenAlbum -> onOpenAlbum(effect.album)
        }
    }
    AlbumsScreen(state = state, onIntent = viewModel::onIntent, modifier = modifier, actions = actions, banner = banner)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumsScreen(
    state: State,
    onIntent: (Intent) -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    banner: @Composable () -> Unit = {},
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
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Column(Modifier.padding(padding)) {
            banner()
            state.albums?.let { albums -> AlbumsGrid(albums, onIntent) }
        }
    }
}

@Composable
private fun AlbumsGrid(albums: Albums, onIntent: (Intent) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 150.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        fullWidth { SectionTitle(stringResource(R.string.albums_collections)) }
        item(key = "all") {
            AlbumCard(stringResource(R.string.album_all), albums.all) { onIntent(Intent.AlbumClicked(albums.all)) }
        }
        item(key = "favorites") {
            AlbumCard(stringResource(R.string.album_favorites), albums.favorites) {
                onIntent(Intent.AlbumClicked(albums.favorites))
            }
        }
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

/** 16 dp card: cover photo with a bottom scrim holding the name and count (spec §6.4). */
@Composable
private fun AlbumCard(title: String, album: Album, onClick: () -> Unit) {
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick),
    ) {
        val cover = album.coverUri
        if (cover != null) {
            MediaThumbnailImage(uri = cover, contentDescription = null, modifier = Modifier.fillMaxSize())
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant))
        }
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
                .padding(12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                pluralStringResource(R.plurals.album_count, album.count, album.count),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.85f),
            )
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
    VeilTheme { AlbumsScreen(state = State(albums), onIntent = {}) }
}
```

- [ ] **Step 4: Run the Albums tests — expect PASS**

### Task 14: Home — access handling and tabs

**Files:** Create `feature/home/{HomeContract,HomeViewModel,HomeScreen}.kt`; Test `app/src/test/java/com/syes/mgalery/feature/home/HomeViewModelTest.kt`

- [ ] **Step 1: Write the failing test**

```kotlin
package com.syes.mgalery.feature.home

import app.cash.turbine.test
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.media.SyncMedia
import com.syes.mgalery.feature.home.HomeContract.Effect
import com.syes.mgalery.feature.home.HomeContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HomeViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val access = FakeMediaAccessRepository()
    private val media = FakeMediaRepository()

    private fun viewModel() = HomeViewModel(GetMediaAccess(access), SyncMedia(media))

    @Test
    fun `first resume records access and syncs`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        assertEquals(MediaAccess.FULL, viewModel.state.value.access)
        assertEquals(1, media.syncCount)
    }

    @Test
    fun `resume with unchanged access does not sync again`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        viewModel.onIntent(Intent.Resumed)
        assertEquals(1, media.syncCount)
    }

    @Test
    fun `no access shows the grant state without syncing`() = runTest {
        access.current = MediaAccess.NONE
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        assertEquals(MediaAccess.NONE, viewModel.state.value.access)
        assertEquals(0, media.syncCount)
    }

    @Test
    fun `grant asks for the permission, then for settings once permanently denied`() = runTest {
        access.current = MediaAccess.NONE
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        viewModel.effects.test {
            viewModel.onIntent(Intent.GrantAccessClicked)
            assertEquals(Effect.RequestPhotosPermission, awaitItem())
            viewModel.onIntent(Intent.PermissionResult(permanentlyDenied = true))
            viewModel.onIntent(Intent.GrantAccessClicked)
            assertEquals(Effect.OpenAppSettings, awaitItem())
        }
    }

    @Test
    fun `allowing all from the banner syncs with the new access`() = runTest {
        access.current = MediaAccess.PARTIAL
        val viewModel = viewModel()
        viewModel.onIntent(Intent.Resumed)
        access.current = MediaAccess.FULL
        viewModel.onIntent(Intent.PermissionResult(permanentlyDenied = false))
        assertEquals(MediaAccess.FULL, viewModel.state.value.access)
        assertEquals(2, media.syncCount)
    }
}
```

- [ ] **Step 2: Run — expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.home.*"`

- [ ] **Step 3: Implement**

`feature/home/HomeContract.kt`
```kotlin
package com.syes.mgalery.feature.home

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.MediaAccess

object HomeContract {
    /** [access] is null until the first resume. */
    data class State(val access: MediaAccess? = null, val permanentlyDenied: Boolean = false) : UiState

    sealed interface Intent : UiIntent {
        data object Resumed : Intent
        data object GrantAccessClicked : Intent
        data class PermissionResult(val permanentlyDenied: Boolean) : Intent
    }

    sealed interface Effect : UiEffect {
        data object RequestPhotosPermission : Effect
        data object OpenAppSettings : Effect
    }
}
```

`feature/home/HomeViewModel.kt`
```kotlin
package com.syes.mgalery.feature.home

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.usecase.access.GetMediaAccess
import com.syes.mgalery.domain.usecase.media.SyncMedia
import com.syes.mgalery.feature.home.HomeContract.Effect
import com.syes.mgalery.feature.home.HomeContract.Intent
import com.syes.mgalery.feature.home.HomeContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val getMediaAccess: GetMediaAccess,
    private val syncMedia: SyncMedia,
) : MviViewModel<State, Intent, Effect>(State()) {

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.Resumed -> refreshAccess()
            Intent.GrantAccessClicked ->
                emit(if (currentState.permanentlyDenied) Effect.OpenAppSettings else Effect.RequestPhotosPermission)
            is Intent.PermissionResult -> {
                reduce { copy(permanentlyDenied = intent.permanentlyDenied) }
                refreshAccess()
            }
        }
    }

    /** Access changes outside the app (Settings, the partial picker): re-read it and re-sync when it changed. */
    private fun refreshAccess() {
        val access = getMediaAccess()
        if (access == currentState.access) return
        reduce { copy(access = access, permanentlyDenied = permanentlyDenied && access == MediaAccess.NONE) }
        if (access != MediaAccess.NONE) viewModelScope.launch { syncMedia() }
    }
}
```

`feature/home/HomeScreen.kt`
```kotlin
package com.syes.mgalery.feature.home

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.permission.rememberMediaPermissionLauncher
import com.syes.mgalery.core.system.openAppSettings
import com.syes.mgalery.designsystem.component.NoAccessContent
import com.syes.mgalery.designsystem.component.OverflowMenu
import com.syes.mgalery.designsystem.component.PartialAccessBanner
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.MediaAccess
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.feature.albums.AlbumsRoute
import com.syes.mgalery.feature.grid.GridRoute
import com.syes.mgalery.feature.home.HomeContract.Effect
import com.syes.mgalery.feature.home.HomeContract.Intent
import com.syes.mgalery.feature.home.HomeContract.State

private enum class Tab(val icon: ImageVector, @StringRes val label: Int) {
    PHOTOS(Icons.Outlined.Photo, R.string.tab_photos),
    ALBUMS(Icons.Outlined.PhotoAlbum, R.string.tab_albums),
}

@Composable
fun HomeRoute(
    onOpenPhoto: (Long) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val requestPhotos = rememberMediaPermissionLauncher { permanentlyDenied ->
        viewModel.onIntent(Intent.PermissionResult(permanentlyDenied))
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.onIntent(Intent.Resumed)
        onPauseOrDispose { }
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.RequestPhotosPermission -> requestPhotos()
            Effect.OpenAppSettings -> context.openAppSettings()
        }
    }
    HomeScreen(
        state = state,
        onIntent = viewModel::onIntent,
        onOpenPhoto = onOpenPhoto,
        onOpenAlbum = onOpenAlbum,
        onOpenSettings = onOpenSettings,
    )
}

/** Container for the Photos and Albums tabs; each tab keeps its own scroll position. */
@Composable
fun HomeScreen(
    state: State,
    onIntent: (Intent) -> Unit,
    onOpenPhoto: (Long) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by rememberSaveable { mutableStateOf(Tab.PHOTOS) }
    val tabStates = rememberSaveableStateHolder()
    val hasAccess = state.access != null && state.access != MediaAccess.NONE
    Scaffold(
        modifier = modifier,
        bottomBar = {
            if (hasAccess) {
                NavigationBar {
                    Tab.entries.forEach { entry ->
                        NavigationBarItem(
                            selected = tab == entry,
                            onClick = { tab = entry },
                            icon = { Icon(entry.icon, contentDescription = null) },
                            label = { Text(stringResource(entry.label)) },
                        )
                    }
                }
            }
        },
        // Each tab's own top app bar handles the status bar.
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val access = state.access) {
                null -> Unit // first resume pending
                MediaAccess.NONE -> NoAccessContent(
                    permanentlyDenied = state.permanentlyDenied,
                    onGrant = { onIntent(Intent.GrantAccessClicked) },
                )
                else -> {
                    val banner: @Composable () -> Unit = {
                        if (access == MediaAccess.PARTIAL) {
                            PartialAccessBanner(onAllowAll = { onIntent(Intent.GrantAccessClicked) })
                        }
                    }
                    val menu: @Composable RowScope.() -> Unit = { OverflowMenu(onOpenSettings) }
                    tabStates.SaveableStateProvider(tab) {
                        when (tab) {
                            Tab.PHOTOS -> GridRoute(
                                filter = MediaFilter.All,
                                title = stringResource(R.string.tab_photos),
                                onOpenViewer = onOpenPhoto,
                                actions = menu,
                                banner = banner,
                                contentWindowInsets = WindowInsets(0),
                            )
                            Tab.ALBUMS -> AlbumsRoute(onOpenAlbum = onOpenAlbum, actions = menu, banner = banner)
                        }
                    }
                }
            }
        }
    }
}
```

- [ ] **Step 4: Run `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.home.*" :app:assembleDebug` — expect PASS / BUILD SUCCESSFUL**

### Task 15: Viewer

**Files:** Create `feature/viewer/{ViewerContract,ViewerViewModel,ViewerScreen}.kt`; Test `app/src/test/java/com/syes/mgalery/feature/viewer/ViewerViewModelTest.kt`

- [ ] **Step 1: Write the failing test**

```kotlin
package com.syes.mgalery.feature.viewer

import app.cash.turbine.test
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaItem
import com.syes.mgalery.domain.usecase.media.GetMediaPosition
import com.syes.mgalery.domain.usecase.media.ObservePagedMedia
import com.syes.mgalery.domain.usecase.media.ToggleFavorite
import com.syes.mgalery.feature.viewer.ViewerContract.Effect
import com.syes.mgalery.feature.viewer.ViewerContract.Intent
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ViewerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val media = FakeMediaRepository().apply {
        items.value = listOf(mediaItem(3, takenAt = 300), mediaItem(2, takenAt = 200), mediaItem(1, takenAt = 100))
    }

    private fun viewModel(mediaId: Long) =
        ViewerViewModel(MediaFilter.All, mediaId, ObservePagedMedia(media), GetMediaPosition(media), ToggleFavorite(media))

    @Test
    fun `opens at the picture's position`() = runTest {
        assertEquals(1, viewModel(2).state.value.initialPage)
    }

    @Test
    fun `closes when the picture is gone`() = runTest {
        viewModel(99).effects.test {
            assertEquals(Effect.Close, awaitItem())
        }
    }

    @Test
    fun `tap toggles the chrome`() = runTest {
        val viewModel = viewModel(2)
        viewModel.onIntent(Intent.ToggleChrome)
        assertFalse(viewModel.state.value.chromeVisible)
    }

    @Test
    fun `favorite toggles the current picture`() = runTest {
        val viewModel = viewModel(2)
        viewModel.onIntent(Intent.ToggleFavorite(media.items.value[1]))
        assertTrue(media.items.value[1].isFavorite)
    }

    @Test
    fun `details opens the sheet for the current picture`() = runTest {
        val viewModel = viewModel(2)
        viewModel.effects.test {
            viewModel.onIntent(Intent.DetailsClicked(media.items.value[1]))
            assertEquals(Effect.OpenDetails(2), awaitItem())
        }
    }
}
```

- [ ] **Step 2: Run — expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.viewer.*"`

- [ ] **Step 3: Implement**

`feature/viewer/ViewerContract.kt`
```kotlin
package com.syes.mgalery.feature.viewer

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.MediaItem

object ViewerContract {
    /** [initialPage] is null until the opened picture's position is known. */
    data class State(val initialPage: Int? = null, val chromeVisible: Boolean = true) : UiState

    sealed interface Intent : UiIntent {
        data object ToggleChrome : Intent
        data class ToggleFavorite(val media: MediaItem) : Intent
        data class DetailsClicked(val media: MediaItem) : Intent
        /** Every picture of the album disappeared (deleted elsewhere). */
        data object ListEmptied : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenDetails(val mediaId: Long) : Effect
        data object Close : Effect
    }
}
```

`feature/viewer/ViewerViewModel.kt`
```kotlin
package com.syes.mgalery.feature.viewer

import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.syes.mgalery.core.mvi.MviViewModel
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
            is Intent.ToggleFavorite -> viewModelScope.launch { toggleFavorite(intent.media) }
            is Intent.DetailsClicked -> emit(Effect.OpenDetails(intent.media.id))
            Intent.ListEmptied -> emit(Effect.Close)
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(filter: MediaFilter, mediaId: Long): ViewerViewModel
    }
}
```

`feature/viewer/ViewerScreen.kt`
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.paging.isLoadedEmpty
import com.syes.mgalery.core.paging.peekOrNull
import com.syes.mgalery.domain.model.MediaFilter
import com.syes.mgalery.domain.model.MediaItem
import com.syes.mgalery.feature.viewer.ViewerContract.Effect
import com.syes.mgalery.feature.viewer.ViewerContract.Intent
import com.syes.mgalery.feature.viewer.ViewerContract.State
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage

private val ScrimColor = Color.Black.copy(alpha = 0.45f)

@Composable
fun ViewerRoute(
    filter: MediaFilter,
    mediaId: Long,
    onBack: () -> Unit,
    onOpenDetails: (Long) -> Unit,
    viewModel: ViewerViewModel = hiltViewModel<ViewerViewModel, ViewerViewModel.Factory> { it.create(filter, mediaId) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val photos = viewModel.photos.collectAsLazyPagingItems()
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenDetails -> onOpenDetails(effect.mediaId)
            Effect.Close -> onBack()
        }
    }
    val emptied = photos.isLoadedEmpty
    LaunchedEffect(emptied) {
        if (emptied) viewModel.onIntent(Intent.ListEmptied)
    }
    ImmersiveSystemBars(visible = state.chromeVisible)
    ViewerScreen(state = state, photos = photos, onIntent = viewModel::onIntent, onBack = onBack)
}

/**
 * Black full-screen pager; pinch / double-tap zoom come from Telephoto. A tap toggles the chrome.
 * Pictures deleted elsewhere drop out of the pager when Room invalidates the page.
 */
@Composable
fun ViewerScreen(
    state: State,
    photos: LazyPagingItems<MediaItem>,
    onIntent: (Intent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().background(Color.Black)) {
        val initialPage = state.initialPage
        if (initialPage != null && photos.itemCount > 0) {
            val pagerState = rememberPagerState(initialPage = initialPage.coerceAtMost(photos.itemCount - 1)) {
                photos.itemCount
            }
            HorizontalPager(
                state = pagerState,
                key = photos.itemKey { it.id },
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val media = photos[page]
                if (media != null) {
                    ZoomableAsyncImage(
                        model = media.uri,
                        contentDescription = media.name,
                        modifier = Modifier.fillMaxSize(),
                        onClick = { onIntent(Intent.ToggleChrome) },
                    )
                }
            }
            ViewerChrome(
                visible = state.chromeVisible,
                media = photos.peekOrNull(pagerState.currentPage),
                onBack = onBack,
                onIntent = onIntent,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BoxScope.ViewerChrome(visible: Boolean, media: MediaItem?, onBack: () -> Unit, onIntent: (Intent) -> Unit) {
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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
            },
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
                .navigationBarsPadding()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            if (media != null) {
                IconButton(onClick = { onIntent(Intent.ToggleFavorite(media)) }) {
                    Icon(
                        if (media.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = stringResource(
                            if (media.isFavorite) R.string.viewer_unfavorite else R.string.viewer_favorite,
                        ),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = { onIntent(Intent.DetailsClicked(media)) }) {
                    Icon(Icons.Outlined.Info, contentDescription = stringResource(R.string.viewer_details), tint = Color.White)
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
    DisposableEffect(window, view) {
        val controller = WindowCompat.getInsetsController(window, view)
        val lightStatusBars = controller.isAppearanceLightStatusBars
        val lightNavigationBars = controller.isAppearanceLightNavigationBars
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = lightStatusBars
            controller.isAppearanceLightNavigationBars = lightNavigationBars
        }
    }
    LaunchedEffect(window, view, visible) {
        val controller = WindowCompat.getInsetsController(window, view)
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
```

- [ ] **Step 4: Run the Viewer tests — expect PASS**

### Task 16: Details sheet

**Files:** Create `feature/details/{DetailsContract,DetailsViewModel,DetailsFormatter,DetailsSheet}.kt`; Test `app/src/test/java/com/syes/mgalery/feature/details/{DetailsViewModelTest,DetailsFormatterTest}.kt`

- [ ] **Step 1: Write the failing tests**

`DetailsFormatterTest.kt`
```kotlin
package com.syes.mgalery.feature.details

import com.syes.mgalery.domain.model.GeoPoint
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailsFormatterTest {

    private val formatter = DetailsFormatter(Locale.US)

    @Test
    fun `aperture drops a trailing zero`() {
        assertEquals("f/1.8", formatter.aperture(1.8))
        assertEquals("f/2", formatter.aperture(2.0))
    }

    @Test
    fun `exposure uses fractions below one second`() {
        assertEquals("1/120 s", formatter.exposure(1.0 / 120))
        assertEquals("1/2 s", formatter.exposure(0.5))
        assertEquals("2 s", formatter.exposure(2.0))
        assertEquals("1.5 s", formatter.exposure(1.5))
    }

    @Test
    fun `resolution includes megapixels`() {
        assertEquals("4032 × 3024 (12.2 MP)", formatter.resolution(4032, 3024))
        assertEquals("4000 × 3000 (12 MP)", formatter.resolution(4000, 3000))
    }

    @Test
    fun `camera does not repeat the make`() {
        assertEquals("Google Pixel 8", formatter.camera("Google", "Pixel 8"))
        assertEquals("Google Pixel 8", formatter.camera("Google", "Google Pixel 8"))
        assertEquals("Pixel 8", formatter.camera(null, "Pixel 8"))
        assertNull(formatter.camera(null, null))
    }

    @Test
    fun `coordinates use five decimals`() {
        assertEquals("4.71100, -74.07210", formatter.coordinates(GeoPoint(4.711, -74.0721)))
    }
}
```

`DetailsViewModelTest.kt`
```kotlin
package com.syes.mgalery.feature.details

import app.cash.turbine.test
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.testing.FakeMediaRepository
import com.syes.mgalery.domain.testing.mediaDetails
import com.syes.mgalery.domain.usecase.media.GetMediaDetails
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

    @Test
    fun `loads the details`() = runTest {
        val details = mediaDetails()
        media.detailsById[5] = details
        assertEquals(State(loading = false, details = details), DetailsViewModel(5, GetMediaDetails(media)).state.value)
    }

    @Test
    fun `a missing picture stops loading without details`() = runTest {
        assertEquals(State(loading = false, details = null), DetailsViewModel(5, GetMediaDetails(media)).state.value)
    }

    @Test
    fun `open in maps emits the location`() = runTest {
        val point = GeoPoint(4.711, -74.0721)
        media.detailsById[5] = mediaDetails(location = point)
        val viewModel = DetailsViewModel(5, GetMediaDetails(media))
        viewModel.effects.test {
            viewModel.onIntent(Intent.OpenInMapsClicked)
            assertEquals(Effect.OpenMap(point), awaitItem())
        }
    }
}
```

- [ ] **Step 2: Run — expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.details.*"`

- [ ] **Step 3: Implement**

`feature/details/DetailsContract.kt`
```kotlin
package com.syes.mgalery.feature.details

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails

object DetailsContract {
    data class State(val loading: Boolean = true, val details: MediaDetails? = null) : UiState

    sealed interface Intent : UiIntent {
        data object OpenInMapsClicked : Intent
    }

    sealed interface Effect : UiEffect {
        data class OpenMap(val point: GeoPoint) : Effect
    }
}
```

`feature/details/DetailsViewModel.kt`
```kotlin
package com.syes.mgalery.feature.details

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.usecase.media.GetMediaDetails
import com.syes.mgalery.feature.details.DetailsContract.Effect
import com.syes.mgalery.feature.details.DetailsContract.Intent
import com.syes.mgalery.feature.details.DetailsContract.State
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch

@HiltViewModel(assistedFactory = DetailsViewModel.Factory::class)
class DetailsViewModel @AssistedInject constructor(
    @Assisted mediaId: Long,
    getMediaDetails: GetMediaDetails,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        viewModelScope.launch {
            val details = getMediaDetails(mediaId)
            reduce { copy(loading = false, details = details) }
        }
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            Intent.OpenInMapsClicked -> currentState.details?.location?.let { emit(Effect.OpenMap(it)) }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(mediaId: Long): DetailsViewModel
    }
}
```

`feature/details/DetailsFormatter.kt`
```kotlin
package com.syes.mgalery.feature.details

import com.syes.mgalery.domain.model.GeoPoint
import java.util.Locale
import kotlin.math.roundToInt

/** Pure EXIF formatting (Android formats size and date in the sheet itself). */
class DetailsFormatter(private val locale: Locale) {

    fun aperture(fNumber: Double): String = "f/${decimal(fNumber)}"

    fun exposure(seconds: Double): String =
        if (seconds >= 1.0) "${decimal(seconds)} s" else "1/${(1.0 / seconds).roundToInt()} s"

    fun focalLength(millimeters: Double): String = "${decimal(millimeters)} mm"

    fun resolution(width: Int, height: Int): String = "$width × $height (${decimal(width * height / 1_000_000.0)} MP)"

    fun camera(make: String?, model: String?): String? = when {
        make == null -> model
        model == null -> make
        model.startsWith(make, ignoreCase = true) -> model
        else -> "$make $model"
    }

    fun coordinates(point: GeoPoint): String = String.format(locale, "%.5f, %.5f", point.latitude, point.longitude)

    private fun decimal(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else String.format(locale, "%.1f", value)
}
```

`feature/details/DetailsSheet.kt`
```kotlin
package com.syes.mgalery.feature.details

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.system.openMap
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.GeoPoint
import com.syes.mgalery.domain.model.MediaDetails
import com.syes.mgalery.feature.details.DetailsContract.Effect
import com.syes.mgalery.feature.details.DetailsContract.Intent
import com.syes.mgalery.feature.details.DetailsContract.State
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Content of the Details bottom-sheet entry (the sheet itself comes from `BottomSheetSceneStrategy`). */
@Composable
fun DetailsRoute(
    mediaId: Long,
    viewModel: DetailsViewModel = hiltViewModel<DetailsViewModel, DetailsViewModel.Factory> { it.create(mediaId) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val noMapsApp = stringResource(R.string.details_no_maps_app)
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            is Effect.OpenMap -> if (!context.openMap(effect.point)) {
                Toast.makeText(context, noMapsApp, Toast.LENGTH_SHORT).show()
            }
        }
    }
    DetailsContent(state = state, onIntent = viewModel::onIntent)
}

@Composable
fun DetailsContent(state: State, onIntent: (Intent) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
    ) {
        Text(
            stringResource(R.string.details_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        val details = state.details
        when {
            state.loading -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(24.dp))
            details == null -> Text(
                stringResource(R.string.details_unavailable),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> DetailsRows(details, onIntent)
        }
    }
}

@Composable
private fun DetailsRows(details: MediaDetails, onIntent: (Intent) -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) { DetailsFormatter(locale) }
    val notAvailable = stringResource(R.string.details_not_available)
    val date = remember(details.takenAt, locale) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
            .withLocale(locale)
            .format(Instant.ofEpochMilli(details.takenAt).atZone(ZoneId.systemDefault()))
    }
    DetailRow(stringResource(R.string.details_date), date)
    DetailRow(stringResource(R.string.details_path), details.relativePath.orEmpty() + details.name)
    DetailRow(stringResource(R.string.details_size), Formatter.formatShortFileSize(context, details.size))
    DetailRow(
        stringResource(R.string.details_resolution),
        if (details.width > 0 && details.height > 0) formatter.resolution(details.width, details.height) else notAvailable,
    )
    DetailRow(stringResource(R.string.details_camera), formatter.camera(details.make, details.model) ?: notAvailable)
    DetailRow(stringResource(R.string.details_iso), details.iso?.toString() ?: notAvailable)
    DetailRow(stringResource(R.string.details_aperture), details.aperture?.let(formatter::aperture) ?: notAvailable)
    DetailRow(stringResource(R.string.details_exposure), details.exposureSeconds?.let(formatter::exposure) ?: notAvailable)
    DetailRow(stringResource(R.string.details_focal_length), details.focalLengthMm?.let(formatter::focalLength) ?: notAvailable)
    DetailRow(stringResource(R.string.details_location), details.location?.let(formatter::coordinates) ?: notAvailable)
    if (details.location != null) {
        OutlinedButton(onClick = { onIntent(Intent.OpenInMapsClicked) }, modifier = Modifier.padding(top = 8.dp)) {
            Icon(Icons.Outlined.Map, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.details_open_in_maps))
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@PreviewLightDark
@Composable
private fun DetailsPreview() {
    val details = MediaDetails(
        name = "PXL_20261209.jpg", relativePath = "DCIM/Camera/", size = 2_500_000, width = 4032, height = 3024,
        mimeType = "image/jpeg", takenAt = 1_765_281_600_000, make = "Google", model = "Pixel 8", iso = 100,
        aperture = 1.8, exposureSeconds = 1.0 / 120, focalLengthMm = 6.9, location = GeoPoint(4.711, -74.0721),
    )
    VeilTheme { Surface { DetailsContent(state = State(loading = false, details = details), onIntent = {}) } }
}
```

- [ ] **Step 4: Run the Details tests — expect PASS**

### Task 17: Settings

**Files:** Create `feature/settings/{SettingsContract,SettingsViewModel,SettingsScreen}.kt`; Test `app/src/test/java/com/syes/mgalery/feature/settings/SettingsViewModelTest.kt`

- [ ] **Step 1: Write the failing test**

```kotlin
package com.syes.mgalery.feature.settings

import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.domain.testing.FakeMediaAccessRepository
import com.syes.mgalery.domain.testing.FakeSettingsRepository
import com.syes.mgalery.domain.usecase.access.CanManageMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetDynamicColor
import com.syes.mgalery.domain.usecase.settings.SetThemeMode
import com.syes.mgalery.feature.settings.SettingsContract.Effect
import com.syes.mgalery.feature.settings.SettingsContract.Intent
import com.syes.mgalery.feature.settings.SettingsContract.State
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository(AppSettings(themeMode = ThemeMode.DARK, dynamicColor = true))
    private val access = FakeMediaAccessRepository()

    private fun viewModel() = SettingsViewModel(
        ObserveAppSettings(settings),
        SetThemeMode(settings),
        SetDynamicColor(settings),
        CanManageMedia(access),
    )

    @Test
    fun `state mirrors the saved settings`() = runTest {
        assertEquals(State(ThemeMode.DARK, dynamicColor = true, mediaManagementAllowed = false), viewModel().state.value)
    }

    @Test
    fun `choices are saved`() = runTest {
        val viewModel = viewModel()
        viewModel.onIntent(Intent.ThemeSelected(ThemeMode.LIGHT))
        viewModel.onIntent(Intent.DynamicColorToggled(false))
        assertEquals(AppSettings(themeMode = ThemeMode.LIGHT, dynamicColor = false), settings.state.value)
    }

    @Test
    fun `resume refreshes the media management status`() = runTest {
        val viewModel = viewModel()
        access.canManage = true
        viewModel.onIntent(Intent.Resumed)
        assertTrue(viewModel.state.value.mediaManagementAllowed)
    }

    @Test
    fun `allow opens the media management screen`() = runTest {
        val viewModel = viewModel()
        viewModel.effects.test {
            viewModel.onIntent(Intent.AllowMediaManagementClicked)
            assertEquals(Effect.OpenMediaManagementSettings, awaitItem())
        }
    }
}
```

- [ ] **Step 2: Run — expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "com.syes.mgalery.feature.settings.*"`

- [ ] **Step 3: Implement**

`feature/settings/SettingsContract.kt`
```kotlin
package com.syes.mgalery.feature.settings

import com.syes.mgalery.core.mvi.UiEffect
import com.syes.mgalery.core.mvi.UiIntent
import com.syes.mgalery.core.mvi.UiState
import com.syes.mgalery.domain.model.ThemeMode

object SettingsContract {
    data class State(
        val themeMode: ThemeMode = ThemeMode.SYSTEM,
        val dynamicColor: Boolean = false,
        val mediaManagementAllowed: Boolean = false,
    ) : UiState

    sealed interface Intent : UiIntent {
        data class ThemeSelected(val mode: ThemeMode) : Intent
        data class DynamicColorToggled(val enabled: Boolean) : Intent
        data object AllowMediaManagementClicked : Intent
        data object Resumed : Intent
    }

    sealed interface Effect : UiEffect {
        data object OpenMediaManagementSettings : Effect
    }
}
```

`feature/settings/SettingsViewModel.kt`
```kotlin
package com.syes.mgalery.feature.settings

import androidx.lifecycle.viewModelScope
import com.syes.mgalery.core.mvi.MviViewModel
import com.syes.mgalery.domain.usecase.access.CanManageMedia
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import com.syes.mgalery.domain.usecase.settings.SetDynamicColor
import com.syes.mgalery.domain.usecase.settings.SetThemeMode
import com.syes.mgalery.feature.settings.SettingsContract.Effect
import com.syes.mgalery.feature.settings.SettingsContract.Intent
import com.syes.mgalery.feature.settings.SettingsContract.State
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    observeAppSettings: ObserveAppSettings,
    private val setThemeMode: SetThemeMode,
    private val setDynamicColor: SetDynamicColor,
    private val canManageMedia: CanManageMedia,
) : MviViewModel<State, Intent, Effect>(State()) {

    init {
        observeAppSettings()
            .onEach { settings -> reduce { copy(themeMode = settings.themeMode, dynamicColor = settings.dynamicColor) } }
            .launchIn(viewModelScope)
        refreshMediaManagement()
    }

    override fun handleIntent(intent: Intent) {
        when (intent) {
            is Intent.ThemeSelected -> viewModelScope.launch { setThemeMode(intent.mode) }
            is Intent.DynamicColorToggled -> viewModelScope.launch { setDynamicColor(intent.enabled) }
            Intent.AllowMediaManagementClicked -> emit(Effect.OpenMediaManagementSettings)
            Intent.Resumed -> refreshMediaManagement()
        }
    }

    private fun refreshMediaManagement() {
        val allowed = canManageMedia()
        reduce { copy(mediaManagementAllowed = allowed) }
    }
}
```

`feature/settings/SettingsScreen.kt`
```kotlin
package com.syes.mgalery.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.R
import com.syes.mgalery.core.mvi.CollectEffects
import com.syes.mgalery.core.system.openManageMediaSettings
import com.syes.mgalery.designsystem.component.BackButton
import com.syes.mgalery.designsystem.component.SectionTitle
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.feature.settings.SettingsContract.Effect
import com.syes.mgalery.feature.settings.SettingsContract.Intent
import com.syes.mgalery.feature.settings.SettingsContract.State

@Composable
fun SettingsRoute(onBack: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val versionName = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.onIntent(Intent.Resumed)
        onPauseOrDispose { }
    }
    CollectEffects(viewModel.effects) { effect ->
        when (effect) {
            Effect.OpenMediaManagementSettings -> context.openManageMediaSettings()
        }
    }
    SettingsScreen(state = state, versionName = versionName, onIntent = viewModel::onIntent, onBack = onBack)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: State,
    versionName: String,
    onIntent: (Intent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            SectionTitle(stringResource(R.string.settings_appearance), Modifier.padding(horizontal = 16.dp))
            ThemeMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = state.themeMode == mode,
                            role = Role.RadioButton,
                            onClick = { onIntent(Intent.ThemeSelected(mode)) },
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = state.themeMode == mode, onClick = null)
                    Spacer(Modifier.width(16.dp))
                    Text(stringResource(mode.label))
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = state.dynamicColor,
                        role = Role.Switch,
                        onValueChange = { onIntent(Intent.DynamicColorToggled(it)) },
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.settings_dynamic_color), Modifier.weight(1f))
                Switch(checked = state.dynamicColor, onCheckedChange = null)
            }
            HorizontalDivider()
            SectionTitle(stringResource(R.string.settings_media_management), Modifier.padding(horizontal = 16.dp))
            Text(
                stringResource(
                    if (state.mediaManagementAllowed) R.string.settings_media_allowed else R.string.settings_media_not_allowed,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            if (!state.mediaManagementAllowed) {
                Button(
                    onClick = { onIntent(Intent.AllowMediaManagementClicked) },
                    modifier = Modifier.padding(16.dp),
                ) { Text(stringResource(R.string.settings_media_allow)) }
            }
            HorizontalDivider(Modifier.padding(top = 16.dp))
            SectionTitle(stringResource(R.string.settings_about), Modifier.padding(horizontal = 16.dp))
            Text(
                stringResource(R.string.settings_version, versionName),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            )
        }
    }
}

@get:StringRes
private val ThemeMode.label: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.settings_theme_system
        ThemeMode.LIGHT -> R.string.settings_theme_light
        ThemeMode.DARK -> R.string.settings_theme_dark
    }

@PreviewLightDark
@Composable
private fun SettingsPreview() {
    VeilTheme { SettingsScreen(state = State(), versionName = "1.0", onIntent = {}, onBack = {}) }
}
```

- [ ] **Step 4: Run all app unit tests and build**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: all tests PASS, BUILD SUCCESSFUL (screens exist but aren't reachable yet).

- [ ] **Checkpoint C (user commits)** — suggested message: `feat(m1): gallery screens — onboarding, home, photos, albums, viewer, details, settings`.

---

## Phase D — Navigation, transitions and verification

### Task 18: Navigation 3 wiring

**Files:** Create `navigation/{VeilKeys,BottomSheetSceneStrategy,VeilNavigation}.kt`; Modify `MainActivity.kt` (all under `app/src/main/java/com/syes/mgalery/`)

- [ ] **Step 1: `navigation/VeilKeys.kt`**

```kotlin
package com.syes.mgalery.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavKey
import com.syes.mgalery.R
import com.syes.mgalery.domain.model.Album
import com.syes.mgalery.domain.model.MediaFilter
import kotlinx.serialization.Serializable

@Serializable
data object OnboardingKey : NavKey

@Serializable
data object HomeKey : NavKey

@Serializable
data object SettingsKey : NavKey

@Serializable
data class AlbumKey(val album: AlbumRef) : NavKey

@Serializable
data class ViewerKey(val album: AlbumRef, val mediaId: Long) : NavKey

@Serializable
data class DetailsKey(val mediaId: Long) : NavKey

/** Serializable album reference for keys; the domain [MediaFilter] stays free of serialization. */
@Serializable
sealed interface AlbumRef {
    @Serializable
    data object All : AlbumRef

    @Serializable
    data object Favorites : AlbumRef

    @Serializable
    data class Folder(val bucketId: Long, val name: String) : AlbumRef
}

fun AlbumRef.toFilter(): MediaFilter = when (this) {
    AlbumRef.All -> MediaFilter.All
    AlbumRef.Favorites -> MediaFilter.Favorites
    is AlbumRef.Folder -> MediaFilter.Folder(bucketId)
}

fun Album.toRef(): AlbumRef = when (val albumFilter = filter) {
    MediaFilter.All -> AlbumRef.All
    MediaFilter.Favorites -> AlbumRef.Favorites
    is MediaFilter.Folder -> AlbumRef.Folder(albumFilter.bucketId, name.orEmpty())
}

@Composable
fun AlbumRef.title(): String = when (this) {
    AlbumRef.All -> stringResource(R.string.album_all)
    AlbumRef.Favorites -> stringResource(R.string.album_favorites)
    is AlbumRef.Folder -> name
}
```

- [ ] **Step 2: `navigation/BottomSheetSceneStrategy.kt`** — the official Navigation 3 recipe (`android/nav3-recipes`, `bottomsheet/`), copied unchanged apart from the package and keeping its Apache 2.0 header:

```kotlin
/*
 * Copyright 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.syes.mgalery.navigation

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.get
import androidx.navigation3.runtime.metadata
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope

/** An [OverlayScene] that renders an [entry] within a [ModalBottomSheet]. */
@OptIn(ExperimentalMaterial3Api::class)
internal data class BottomSheetScene<T : Any>(
    override val key: T,
    override val previousEntries: List<NavEntry<T>>,
    override val overlaidEntries: List<NavEntry<T>>,
    private val entry: NavEntry<T>,
    private val modalBottomSheetProperties: ModalBottomSheetProperties,
    private val onBack: () -> Unit,
) : OverlayScene<T> {

    override val entries: List<NavEntry<T>> = listOf(entry)

    lateinit var sheetState: SheetState

    override val content: @Composable (() -> Unit) = {
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
        ModalBottomSheet(
            onDismissRequest = onBack,
            properties = modalBottomSheetProperties,
            sheetState = sheetState,
        ) {
            entry.Content()
        }
    }

    override suspend fun onRemove() {
        // Run the hide animation when this sheet is popped from the back stack.
        sheetState.hide()
    }
}

/**
 * Displays entries that added [bottomSheet] to their metadata inside a [ModalBottomSheet].
 * Add it before any non-overlay strategy.
 */
@OptIn(ExperimentalMaterial3Api::class)
class BottomSheetSceneStrategy<T : Any> : SceneStrategy<T> {

    override fun SceneStrategyScope<T>.calculateScene(entries: List<NavEntry<T>>): Scene<T>? {
        val lastEntry = entries.lastOrNull() ?: return null
        val properties = lastEntry.metadata[BottomSheetKey] ?: return null
        @Suppress("UNCHECKED_CAST")
        return BottomSheetScene(
            key = lastEntry.contentKey as T,
            previousEntries = entries.dropLast(1),
            overlaidEntries = entries.dropLast(1),
            entry = lastEntry,
            modalBottomSheetProperties = properties,
            onBack = onBack,
        )
    }

    companion object {
        fun bottomSheet(modalBottomSheetProperties: ModalBottomSheetProperties = ModalBottomSheetProperties()) =
            metadata { put(BottomSheetKey, modalBottomSheetProperties) }

        object BottomSheetKey : NavMetadataKey<ModalBottomSheetProperties>
    }
}
```

- [ ] **Step 3: `navigation/VeilNavigation.kt`**

```kotlin
package com.syes.mgalery.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.syes.mgalery.designsystem.component.BackButton
import com.syes.mgalery.feature.details.DetailsRoute
import com.syes.mgalery.feature.grid.GridRoute
import com.syes.mgalery.feature.home.HomeRoute
import com.syes.mgalery.feature.onboarding.OnboardingRoute
import com.syes.mgalery.feature.settings.SettingsRoute
import com.syes.mgalery.feature.viewer.ViewerRoute

/**
 * Veil's single back stack: Onboarding (first run only) → Home { Photos | Albums } → Album → Viewer → Details sheet,
 * plus Settings. Each entry gets its own ViewModelStore, so assisted ViewModels are keyed per destination.
 */
@Composable
fun VeilNavigation(onboardingDone: Boolean) {
    val backStack = rememberNavBackStack(if (onboardingDone) HomeKey else OnboardingKey)
    val bottomSheetStrategy = remember { BottomSheetSceneStrategy<NavKey>() }
    val back: () -> Unit = { backStack.removeLastOrNull() }
    NavDisplay(
        backStack = backStack,
        onBack = back,
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        sceneStrategies = listOf(bottomSheetStrategy),
        entryProvider = entryProvider {
            entry<OnboardingKey> {
                OnboardingRoute(
                    onFinished = {
                        backStack.clear()
                        backStack.add(HomeKey)
                    },
                )
            }
            entry<HomeKey> {
                HomeRoute(
                    onOpenPhoto = { mediaId -> backStack.push(ViewerKey(AlbumRef.All, mediaId)) },
                    onOpenAlbum = { album -> backStack.push(AlbumKey(album.toRef())) },
                    onOpenSettings = { backStack.push(SettingsKey) },
                )
            }
            entry<AlbumKey> { key ->
                GridRoute(
                    filter = key.album.toFilter(),
                    title = key.album.title(),
                    onOpenViewer = { mediaId -> backStack.push(ViewerKey(key.album, mediaId)) },
                    navigationIcon = { BackButton(onClick = back) },
                )
            }
            entry<ViewerKey> { key ->
                ViewerRoute(
                    filter = key.album.toFilter(),
                    mediaId = key.mediaId,
                    onBack = back,
                    onOpenDetails = { mediaId -> backStack.push(DetailsKey(mediaId)) },
                )
            }
            entry<DetailsKey>(metadata = BottomSheetSceneStrategy.bottomSheet()) { key ->
                DetailsRoute(mediaId = key.mediaId)
            }
            entry<SettingsKey> {
                SettingsRoute(onBack = back)
            }
        },
    )
}

/** Ignores a second tap that would push the same destination again during a transition. */
private fun NavBackStack<NavKey>.push(key: NavKey) {
    if (lastOrNull() != key) add(key)
}
```

- [ ] **Step 4: `MainActivity.kt`** — replace the `setVeilContent { … }` call and drop the now-unused `stringResource` / `VeilPlaceholder` imports:

```kotlin
        setVeilContent(shellViewModel) { settings ->
            VeilNavigation(onboardingDone = settings.onboardingDone)
        }
```
(import `com.syes.mgalery.navigation.VeilNavigation`)

- [ ] **Step 5: Build and smoke-test**

Run: `./gradlew :app:assembleDebug :app:installDebug`
Expected: BUILD SUCCESSFUL. A fresh install opens on Onboarding; after granting, Home shows the Photos grid.

### Task 19: Shared-element transition grid ↔ viewer

**Files:** Create `core/ui/SharedMedia.kt`; Modify `navigation/VeilNavigation.kt`, `feature/grid/PhotoGrid.kt`, `feature/viewer/ViewerScreen.kt`

- [ ] **Step 1: `core/ui/SharedMedia.kt`**

```kotlin
package com.syes.mgalery.core.ui

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.navigation3.ui.LocalNavAnimatedContentScope

/** Provided by `VeilNavigation`; null in previews, which turns [sharedMediaElement] into a no-op. */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

/** Pairs a grid thumbnail with the viewer image of the same picture. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedMediaElement(mediaId: Long): Modifier {
    val transitionScope = LocalSharedTransitionScope.current ?: return this
    val animatedScope = LocalNavAnimatedContentScope.current
    return with(transitionScope) {
        this@sharedMediaElement.sharedElement(
            sharedContentState = rememberSharedContentState(key = "media-$mediaId"),
            animatedVisibilityScope = animatedScope,
        )
    }
}
```

- [ ] **Step 2: Provide the scope** — in `VeilNavigation`, wrap `NavDisplay(...)` so the body becomes:

```kotlin
    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
            NavDisplay(
                // … unchanged arguments …
            )
        }
    }
```
Add `@OptIn(ExperimentalSharedTransitionApi::class)` on `VeilNavigation` and imports `androidx.compose.animation.ExperimentalSharedTransitionApi`, `androidx.compose.animation.SharedTransitionLayout`, `androidx.compose.runtime.CompositionLocalProvider`, `com.syes.mgalery.core.ui.LocalSharedTransitionScope`.

- [ ] **Step 3: Tag both ends**

In `PhotoGrid`, the photo cell modifier becomes
```kotlin
                        modifier = Modifier
                            .aspectRatio(1f)
                            .sharedMediaElement(photo.id)
                            .clickable { onPhotoClick(photo) },
```
In `ViewerScreen`, only the settled page carries the key (so back-navigation morphs the picture you are looking at):
```kotlin
                    ZoomableAsyncImage(
                        model = media.uri,
                        contentDescription = media.name,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (page == pagerState.settledPage) Modifier.sharedMediaElement(media.id) else Modifier),
                        onClick = { onIntent(Intent.ToggleChrome) },
                    )
```
(import `com.syes.mgalery.core.ui.sharedMediaElement` in both files)

- [ ] **Step 4: Build** — `./gradlew :app:assembleDebug` — expect BUILD SUCCESSFUL

### Task 20: Verification

- [ ] **Step 1: Full test suite** — Run: `./gradlew :domain:test :data:testDebugUnitTest :app:testDebugUnitTest`
Expected: all PASS (domain 7, data 22, app 36 tests).

- [ ] **Step 2: Lint** — Run: `./gradlew :app:lintDebug` — no new errors (warnings about the experimental shared-transition API are expected).

- [ ] **Step 3: Manual check on the API 37 emulator** (`./gradlew :app:installDebug`; if adb stops answering, wait and retry — known emulator flakiness). Seed pictures first: `adb shell mkdir -p /sdcard/Pictures/VeilTest && for i in 1 2 3; do adb shell screencap -p /sdcard/Pictures/VeilTest/s$i.png; done`, plus a camera photo with GPS (emulator camera with location on).

| # | Check | Expected |
|---|---|---|
| 1 | Fresh install → launch Veil | Splash → Onboarding step 1 |
| 2 | Allow access → "Don't allow" twice | Explanation, then "Open settings" opens app info |
| 3 | Grant in Settings → back | Moves to Media management step |
| 4 | "Not now" | Home → Photos grid with Today / month headers; back exits the app |
| 5 | Pinch out / in on the grid | Columns 4 → 3 → 2 and back up to 6; survives app restart |
| 6 | Albums tab | All / Favorites cards with counts; folders (Pictures/VeilTest, Camera…) newest cover first |
| 7 | Open a folder → a picture | Shared-element morph; swipe through the folder only; pinch + double-tap zoom |
| 8 | Tap the picture | Chrome and system bars hide/show |
| 9 | Favorite in the viewer → back → Albums | Favorites count +1; Favorites album shows it |
| 10 | Info → Details sheet | Date, path, size, resolution, camera/EXIF or "Not available"; GPS photo shows Open in Maps |
| 11 | Delete a seeded picture with the Files app while it's open in Veil | Pager drops it; last one removed → viewer closes |
| 12 | Settings → Dark / Light / dynamic color | Applies immediately to Veil and Veil Keys |
| 13 | Settings → Media management Allow → enable → back | Status shows "Allowed" |
| 14 | App info → Photos → "Allow limited access", pick 1 picture → back to Veil | Banner "Veil can only see some photos"; only that picture shown; favorites of hidden ones return after "Allow all" |
| 15 | App info → Photos → Don't allow → back | Full-screen "Veil can't see your photos" + Grant access |
| 16 | Rotate on every screen | State kept (tab, scroll, viewer page, sheet) |
| 17 | Veil Keys launcher entry | Still the M0 placeholder, own task, blank in Recents |

- [ ] **Checkpoint D (user commits)** — suggested message: `feat(m1): navigation 3 wiring and grid-viewer shared elements`. Then update the project-status memory: M1 done, next is M2 (plan first).

---

## Self-review

**Spec coverage (M1 row of §9):**

| Requirement | Task |
|---|---|
| Onboarding / permissions (2 steps, partial access banner, denied → settings) | 9, 12, 14 |
| MediaStore sync (start, observer debounced 500 ms, generation-incremental, ID scan, version change → full) | 6, 7, 8, 9 |
| Photos timeline (Today / Yesterday / Month headers, newest first, shimmer placeholders) | 2, 10, 11 |
| Pinch 2–6 columns, persisted | 2, 3, 10, 11 |
| Albums: collections (All, Favorites) + folders with cover / name / count | 5, 8, 13 |
| Album screen (same grid, folder filter) | 11, 18 |
| Viewer: pager, Telephoto zoom, tap toggles chrome, shared element | 15, 19 |
| Details sheet: file info, EXIF, GPS + Open in Maps, "Not available" | 8, 16 |
| Favorites (app-local, cascade-safe) | 5, 8, 15 |
| Error handling §7: no access, partial access, file removed while viewed, decode error, EXIF unreadable, sync failure | 7, 8, 10, 14, 15, 16 |
| Settings (deferred from M0) | 17 |
| Tests §8: domain policies/use cases, DAO + sync on Robolectric, ViewModels, light/dark previews | 2–7, 10–17 |

Out of M1 by design: Recycle bin tile, Share/Delete/Tags actions, Search tab, lock icon and private filtering (M2–M4).

**Known risks to watch while executing**
- Library APIs that moved recently: Navigation 3 (`sceneStrategies`, `NavMetadataKey`), Coil 3 fetcher API, Telephoto `onClick`. If one doesn't compile, check the library's current sample rather than changing the design.
- `@RawQuery` was deliberately avoided; the shared `VISIBLE` / `FILTER` SQL constants are where M4's private-tag rule goes.
- Robolectric runs at `sdk=35` (the SDK 37 runtime may not be supported by 4.18.1).

---

## Amendments from the Phase A code review (applied 2026-12-10)

The Phase A code diverges from Tasks 5–8 above in these reviewed ways (the code is the source of truth):

- **Sync presence comes from the ID query in every plan.** A multi-window MediaStore cursor is not a snapshot. `MediaStoreSource` gained `generation(volume)` (read *before* scanning, saved as the cursor) and `scanIds(volume, ids)`. Rows MediaStore has but Room lacks are re-added. This also rebuilds an emptied index when cursors survive.
- **Per-volume failure isolation.** A failing volume saves no cursor, so it gets a full scan next time, and the other volumes still sync. No mounted volume leaves the index untouched. `MediaSyncer.sync()` switches to `Dispatchers.IO` itself.
- **Availability UPDATEs are conditional** (`AND isAvailable != …`), so an unchanged sync no longer invalidates every gallery query.
- **The database is excluded from Auto Backup and device transfer** (`data_extraction_rules.xml`, `backup_rules.xml`) because MediaStore IDs differ on another device.
- **EXIF:** try the original, then the redacted URI. **DataStore:** `ReplaceFileCorruptionHandler`.
- **Deferred:**
  - **Before M3:** per-row fingerprint so a MediaStore ID reused after a MediaStore rebuild can't carry favorites or private tags to another photo.
  - **Later:** atomic favorite toggle; `@Upsert` → insert-ignore + update for big full scans; album cover tie-break; split the folder query for the `bucketId` index; `RoomMediaRepository`/mapper tests.

## Amendments from the Phase B code review (applied 2026-12-10)

- **Thumbnails** (`MediaThumbnailFetcher`):
  - Always requests a fixed 1024 px box, so it gets MediaStore's whole cached thumbnail.
  - Caps the short edge at 512 px, converts to a hardware bitmap and returns `isSampled = false`, so Coil reuses one bitmap for every cell size.
  - Cancels the MediaStore request when Coil cancels the load (undispatched watcher plus `CancellationSignal`).
- **Permission launcher:**
  - "Permanently denied" = `!anyGranted && !rationaleAfter && (rationaleBefore || askedBefore)`.
  - `askedBefore` is persisted in SharedPreferences `veil_permission_history`, which is excluded from backup and transfer. The ON_PAUSE heuristic was dropped because on API 35+ a blocked request still launches the permission activity.
  - Empty results (cancelled) are ignored, and a second launch while one is in flight is ignored.
- `openAppSettings`/`openManageMediaSettings` return Boolean and never throw; media management falls back to app settings. The geo URI uses `Locale.ROOT` formatting.
- `VeilTheme` remembers its color scheme; `AppModule` provides a clock that follows time-zone changes; the Coil disk cache is disabled (no photo bytes in `cacheDir`).
- `MainActivity` keeps the placeholder until Task 18, with its subtitle switched to `onboarding_photos_body`.
- **Deferred:** run `syncMedia()` in an app scope so going to the background doesn't cancel a first index.
- **For Task 12:** the Onboarding PHOTOS step advances on resume whenever access != NONE.

## Amendments from the Phase C code review (applied 2026-12-10)

- **Timeline:** future dates count as Today (`!date.isBefore(today)`). `TimelineItem.Header(group, firstMediaId)` is keyed by `"header-$firstMediaId"`; duplicate month keys used to crash the grid.
- **PhotoGrid** builds one `stickyHeader` per header and one `items(count)` interval per run of photos, keyed with `itemKey`, instead of one interval per item (the builder re-runs on every page load). One shimmer animation is shared by the grid and runs only while a placeholder is visible.
- **Insets:** the Grid and Albums tab content uses horizontal `safeDrawing` insets (landscape side nav bar and cutout).
- **Home:** `PermissionResult` always re-reads access and re-syncs (a new partial selection keeps the level PARTIAL).
- **Details:** exposure shows decimals from 0.3 s; numbers use `DecimalFormat("0.#")`; coordinates use `Locale.ROOT`.
- **Grid:** the month header comes from `getBestDateTimePattern("MMMMyyyy")`. On resume, GridViewModel emits `RefreshPhotos` when the day changed since its headers were built (Intent `Resumed`).
- **Onboarding and EmptyState** scroll when they don't fit (`BoxWithConstraints` + `verticalScroll` + `heightIn(min = maxHeight)`).
- **Viewer:**
  - Top and bottom bars use insets that ignore bar visibility; the top bar also takes horizontal insets.
  - System-bar icon appearance is restored from the theme.
  - The chrome (back button) is always rendered, and `ListEmptied → Close` is tested.
- **Accessibility:** "Open" click label on thumbnails, `selectableGroup` for the theme radios, `Role.Button` on album cards.
- **For Task 18:** the Viewer's Close/back pops the viewer entry and everything above it (e.g. an open Details sheet).
- **Deferred:** atomic favorite toggle; an accessible alternative to pinch for grid density.

## Amendments from the Phase D review and device check (applied 2026-12-10)

- **Back stack:**
  - Every back action pops its own entry: `popThrough(key)` for the Album, Settings and Viewer back buttons, which also closes a Details sheet above the viewer. NavDisplay's `onBack` keeps `removeLastOrNull()`. A double tap on a back arrow used to empty the stack and crash.
  - Navigation pushes run only while the entry is RESUMED (`rememberNavigationGuard`), so quick taps during a transition can't stack two viewers.
  - `push`/`popThrough` are `internal` and covered by `BackStackOpsTest`.
- **Details sheet:** opens fully (`skipPartiallyExpanded = true`), so one Back closes it. Light status-bar icons over the viewer; nav-bar icons follow the theme.
- **Viewer:** immersive setup/restore uses `LifecycleStartEffect`, so the bars return as soon as the viewer is popped; chrome toggles are ignored once it's stopped. The full image uses the grid thumbnail (`thumbnailCacheKey`) as its placeholder, so the morph never shows an empty box.
- **Home** reads the access level in `init`, so it doesn't fade in blank after onboarding.
- **Lint:** ktlint-gradle 15.0.1, KTX `Bitmap.scale`, unused `veil_violet`/`veil_amber` removed (0 errors; only the Gradle 9.9.4 notice remains).
- **Tried and reverted:** drawing the bars in the shared-transition overlay (they stopped fading with their screen).
- **Deferred:** the morphing photo briefly draws over bars and chrome; the grid doesn't scroll to the photo you return from; `rememberModalBottomSheetState` is deprecated in material3 1.5.0 (copied from the recipe).
