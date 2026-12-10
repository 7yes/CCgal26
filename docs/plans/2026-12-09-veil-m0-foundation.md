# Veil M0 — Foundation Implementation Plan

> **For agentic workers:** Use `mobiai-mobile-executing-plans-with-subagents` (recommended) or `mobiai-mobile-executing-plans` to implement this plan task-by-task. Steps use checkbox syntax for tracking.

**Goal:** Turn the Compose template into the Veil foundation: `:domain` / `:data` / `:app` modules, Hilt, an MVI base, a hand-tuned light/dark/dynamic theme backed by DataStore settings, Veil + Veil Keys branding (names, adaptive icons, splash), and an answer to the `MANAGE_MEDIA` headless-delete question.

**Architecture:** Clean Architecture with three Gradle modules (`:domain` pure Kotlin/JVM, `:data` Android library, `:app` application). `:app` hosts MVI ViewModels and Compose UI; `:data` implements `:domain` repository interfaces and is wired with Hilt.

**Tech Stack:** Kotlin 2.5.0 (AGP 9.5.3 built-in Kotlin), KSP 2.3.15, Hilt 2.61, Compose BOM 2026.12.00 / Material 3, DataStore 1.3.0, WorkManager 2.12.0, core-splashscreen 1.2.0, JUnit4, kotlinx-coroutines-test 1.11.0, Turbine 1.2.1.

**Platform:** Android (minSdk 35, target/compile 37)

**Spec:** `docs/designs/2026-12-09-veil-gallery-design.md`

---

## File map

| Path | Action | Responsibility |
|---|---|---|
| `gradle/libs.versions.toml` | Modify | All versions, libraries, plugins |
| `build.gradle.kts` | Modify | Declare plugins (`apply false`) |
| `settings.gradle.kts` | Modify | `rootProject.name = "Veil"`, include `:domain`, `:data` |
| `domain/build.gradle.kts` | Create | Kotlin/JVM module |
| `domain/src/main/kotlin/com/syes/mgalery/domain/model/AppSettings.kt` | Create | `ThemeMode`, `AppSettings` |
| `domain/src/main/kotlin/com/syes/mgalery/domain/repository/SettingsRepository.kt` | Create | Settings contract |
| `domain/src/main/kotlin/com/syes/mgalery/domain/usecase/settings/ObserveAppSettings.kt` | Create | Use case |
| `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/settings/ObserveAppSettingsTest.kt` | Create | Test |
| `data/build.gradle.kts` | Create | Android library module |
| `data/src/main/AndroidManifest.xml` | Create | Empty library manifest |
| `data/src/main/kotlin/com/syes/mgalery/data/settings/DataStoreSettingsRepository.kt` | Create | DataStore impl |
| `data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt` | Create | Hilt providers + bindings |
| `data/src/test/kotlin/com/syes/mgalery/data/settings/DataStoreSettingsRepositoryTest.kt` | Create | Test |
| `app/build.gradle.kts` | Modify | Plugins + dependencies |
| `app/src/main/java/com/syes/mgalery/VeilApp.kt` | Create | `@HiltAndroidApp` |
| `app/src/main/java/com/syes/mgalery/core/mvi/MviViewModel.kt` | Create | MVI base |
| `app/src/test/java/com/syes/mgalery/core/mvi/MviViewModelTest.kt` | Create | Test |
| `app/src/test/java/com/syes/mgalery/testing/MainDispatcherRule.kt` | Create | Test rule |
| `app/src/main/java/com/syes/mgalery/designsystem/theme/{Color,Theme,Type,Shape}.kt` | Create | Veil theme (replaces `ui/theme`) |
| `app/src/main/java/com/syes/mgalery/designsystem/component/VeilPlaceholder.kt` | Create | Branded placeholder screen |
| `app/src/main/java/com/syes/mgalery/AppShellViewModel.kt` | Create | Exposes settings to the shell |
| `app/src/main/java/com/syes/mgalery/MainActivity.kt` | Modify | Hilt, splash, edge-to-edge, theme |
| `app/src/main/java/com/syes/mgalery/keys/KeysActivity.kt` | Create | Veil Keys entry point |
| `app/src/main/AndroidManifest.xml` | Modify | App class, Keys activity, themes |
| `app/src/main/res/values/{strings,colors,themes}.xml` | Modify | Names, brand colors, splash themes |
| `app/src/main/res/drawable/ic_launcher_{background,foreground,monochrome}.xml` | Create/Replace | Veil icon |
| `app/src/main/res/drawable/ic_keys_{foreground,monochrome}.xml` | Create | Veil Keys icon |
| `app/src/main/res/mipmap-anydpi/ic_*` | Modify/Create | Adaptive icon XMLs |
| `app/src/main/res/mipmap-*dpi/*.webp` | Delete | Unused (minSdk 35 always uses adaptive icons) |
| `app/src/debug/**/spike/*` | Create, then delete | MANAGE_MEDIA headless-delete spike |

---

### Task 1: Toolchain and version catalog

**Files:** Modify `gradle/libs.versions.toml`, `build.gradle.kts`, `settings.gradle.kts`

- [ ] **Step 1: Replace `gradle/libs.versions.toml`**

```toml
[versions]
agp = "9.5.3"
kotlin = "2.5.0"
ksp = "2.3.15"
hilt = "2.61"
androidxHilt = "1.4.0"
coreKtx = "1.19.1"
activityCompose = "1.13.0"
lifecycle = "2.11.1"
fragment = "1.9.1"
composeBom = "2026.12.00"
splashscreen = "1.2.0"
datastore = "1.3.0"
work = "2.12.0"
coroutines = "1.11.0"
javaxInject = "1"
junit = "4.13.2"
turbine = "1.2.1"
junitVersion = "1.1.5"
espressoCore = "3.5.1"

[libraries]
androidx-core-ktx = { group = "androidx.core", name = "core-ktx", version.ref = "coreKtx" }
androidx-activity-compose = { group = "androidx.activity", name = "activity-compose", version.ref = "activityCompose" }
androidx-lifecycle-runtime-ktx = { group = "androidx.lifecycle", name = "lifecycle-runtime-ktx", version.ref = "lifecycle" }
androidx-lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version.ref = "lifecycle" }
androidx-lifecycle-viewmodel-ktx = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-ktx", version.ref = "lifecycle" }
androidx-fragment-ktx = { group = "androidx.fragment", name = "fragment-ktx", version.ref = "fragment" }
androidx-core-splashscreen = { group = "androidx.core", name = "core-splashscreen", version.ref = "splashscreen" }
androidx-datastore-preferences = { group = "androidx.datastore", name = "datastore-preferences", version.ref = "datastore" }
androidx-work-runtime-ktx = { group = "androidx.work", name = "work-runtime-ktx", version.ref = "work" }
androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
androidx-compose-ui = { group = "androidx.compose.ui", name = "ui" }
androidx-compose-ui-graphics = { group = "androidx.compose.ui", name = "ui-graphics" }
androidx-compose-ui-tooling = { group = "androidx.compose.ui", name = "ui-tooling" }
androidx-compose-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
androidx-compose-ui-test-manifest = { group = "androidx.compose.ui", name = "ui-test-manifest" }
androidx-compose-ui-test-junit4 = { group = "androidx.compose.ui", name = "ui-test-junit4" }
androidx-compose-material3 = { group = "androidx.compose.material3", name = "material3" }
hilt-android = { group = "com.google.dagger", name = "hilt-android", version.ref = "hilt" }
hilt-compiler = { group = "com.google.dagger", name = "hilt-compiler", version.ref = "hilt" }
androidx-hilt-lifecycle-viewmodel-compose = { group = "androidx.hilt", name = "hilt-lifecycle-viewmodel-compose", version.ref = "androidxHilt" }
kotlinx-coroutines-core = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-core", version.ref = "coroutines" }
kotlinx-coroutines-test = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-test", version.ref = "coroutines" }
javax-inject = { group = "javax.inject", name = "javax.inject", version.ref = "javaxInject" }
junit = { group = "junit", name = "junit", version.ref = "junit" }
turbine = { group = "app.cash.turbine", name = "turbine", version.ref = "turbine" }
androidx-junit = { group = "androidx.test.ext", name = "junit", version.ref = "junitVersion" }
androidx-espresso-core = { group = "androidx.test.espresso", name = "espresso-core", version.ref = "espressoCore" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
android-library = { id = "com.android.library", version.ref = "agp" }
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
hilt = { id = "com.google.dagger.hilt.android", version.ref = "hilt" }
```

Libraries for later milestones (Room, Paging, Navigation 3, Coil, Telephoto, Biometric, EXIF, serialization) are added in the milestone that first uses them.

- [ ] **Step 2: Replace root `build.gradle.kts`**

```kotlin
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}
```
(`kotlin-jvm` on the root classpath also pins KGP 2.5.0 for AGP's built-in Kotlin.)

- [ ] **Step 3: In `settings.gradle.kts`, replace the last two lines with**

```kotlin
rootProject.name = "Veil"
include(":app", ":domain", ":data")
```

### Task 2: `:domain` module + settings contract

**Files:** Create `domain/build.gradle.kts`, `AppSettings.kt`, `SettingsRepository.kt`, `ObserveAppSettings.kt`, `ObserveAppSettingsTest.kt`

- [ ] **Step 1: `domain/build.gradle.kts`**

```kotlin
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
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
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
```

- [ ] **Step 2: Write the failing test** `domain/src/test/kotlin/com/syes/mgalery/domain/usecase/settings/ObserveAppSettingsTest.kt`

```kotlin
package com.syes.mgalery.domain.usecase.settings

import app.cash.turbine.test
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ObserveAppSettingsTest {

    private class FakeSettingsRepository : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())
        override val settings: StateFlow<AppSettings> = state
        override suspend fun setThemeMode(mode: ThemeMode) { state.value = state.value.copy(themeMode = mode) }
        override suspend fun setDynamicColor(enabled: Boolean) { state.value = state.value.copy(dynamicColor = enabled) }
    }

    @Test
    fun `emits defaults then every change`() = runTest {
        val repository = FakeSettingsRepository()
        val observe = ObserveAppSettings(repository)

        observe().test {
            assertEquals(AppSettings(ThemeMode.SYSTEM, dynamicColor = false), awaitItem())
            repository.setThemeMode(ThemeMode.DARK)
            assertEquals(AppSettings(ThemeMode.DARK, dynamicColor = false), awaitItem())
            repository.setDynamicColor(true)
            assertEquals(AppSettings(ThemeMode.DARK, dynamicColor = true), awaitItem())
        }
    }
}
```

- [ ] **Step 3: Run it — expect FAIL (unresolved references)**

Run: `./gradlew :domain:test`

- [ ] **Step 4: Implement**

`domain/src/main/kotlin/com/syes/mgalery/domain/model/AppSettings.kt`
```kotlin
package com.syes.mgalery.domain.model

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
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
}
```

`domain/src/main/kotlin/com/syes/mgalery/domain/usecase/settings/ObserveAppSettings.kt`
```kotlin
package com.syes.mgalery.domain.usecase.settings

import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.repository.SettingsRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

class ObserveAppSettings @Inject constructor(
    private val repository: SettingsRepository,
) {
    operator fun invoke(): Flow<AppSettings> = repository.settings
}
```

- [ ] **Step 5: Run `./gradlew :domain:test` — expect PASS**

### Task 3: `:data` module + DataStore settings

**Files:** Create `data/build.gradle.kts`, `data/src/main/AndroidManifest.xml`, `DataStoreSettingsRepository.kt`, `DataModule.kt`, `DataStoreSettingsRepositoryTest.kt`

- [ ] **Step 1: `data/build.gradle.kts`**

```kotlin
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.syes.mgalery.data"
    compileSdk { version = release(37) }
    defaultConfig {
        minSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":domain"))
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
```

`data/src/main/AndroidManifest.xml`
```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest />
```

- [ ] **Step 2: Write the failing test** `data/src/test/kotlin/com/syes/mgalery/data/settings/DataStoreSettingsRepositoryTest.kt`

```kotlin
package com.syes.mgalery.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreSettingsRepositoryTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `defaults when nothing stored`() = runTest {
        val repository = repository()
        assertEquals(AppSettings(), repository.settings.first())
    }

    @Test
    fun `persists theme mode and dynamic color`() = runTest {
        val repository = repository()
        repository.setThemeMode(ThemeMode.DARK)
        repository.setDynamicColor(true)
        assertEquals(AppSettings(ThemeMode.DARK, dynamicColor = true), repository.settings.first())
    }

    private fun kotlinx.coroutines.test.TestScope.repository() = DataStoreSettingsRepository(
        PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tmp.root, "settings.preferences_pb") },
        ),
    )
}
```

- [ ] **Step 3: Run `./gradlew :data:testDebugUnitTest` — expect FAIL (unresolved reference)**

- [ ] **Step 4: Implement**

`data/src/main/kotlin/com/syes/mgalery/data/settings/DataStoreSettingsRepository.kt`
```kotlin
package com.syes.mgalery.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.model.ThemeMode
import com.syes.mgalery.domain.repository.SettingsRepository
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class DataStoreSettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {

    override val settings: Flow<AppSettings> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs ->
            AppSettings(
                themeMode = prefs[THEME_MODE]
                    ?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } }
                    ?: ThemeMode.SYSTEM,
                dynamicColor = prefs[DYNAMIC_COLOR] ?: false,
            )
        }
        .distinctUntilChanged()

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[THEME_MODE] = mode.name }
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[DYNAMIC_COLOR] = enabled }
    }

    private companion object {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
    }
}
```

`data/src/main/kotlin/com/syes/mgalery/data/di/DataModule.kt`
```kotlin
package com.syes.mgalery.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.syes.mgalery.data.settings.DataStoreSettingsRepository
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
object DataStoreModule {
    @Provides
    @Singleton
    fun providePreferencesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("veil_settings") }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {
    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: DataStoreSettingsRepository): SettingsRepository
}
```

- [ ] **Step 5: Run `./gradlew :data:testDebugUnitTest` — expect PASS**

### Task 4: `:app` wiring — Hilt, MVI base

**Files:** Modify `app/build.gradle.kts`; create `VeilApp.kt`, `core/mvi/MviViewModel.kt`, `testing/MainDispatcherRule.kt`, `core/mvi/MviViewModelTest.kt`; delete `ExampleUnitTest.kt`, `ExampleInstrumentedTest.kt`

- [ ] **Step 1: `app/build.gradle.kts`** — plugins and dependencies

```kotlin
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}
// android { … unchanged … }
dependencies {
    implementation(project(":domain"))
    implementation(project(":data"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
```

- [ ] **Step 2: `VeilApp.kt`**

```kotlin
package com.syes.mgalery

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class VeilApp : Application()
```

- [ ] **Step 3: Failing test** — `app/src/test/java/com/syes/mgalery/testing/MainDispatcherRule.kt`

```kotlin
package com.syes.mgalery.testing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = UnconfinedTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)
    override fun finished(description: Description) = Dispatchers.resetMain()
}
```

`app/src/test/java/com/syes/mgalery/core/mvi/MviViewModelTest.kt`
```kotlin
package com.syes.mgalery.core.mvi

import app.cash.turbine.test
import com.syes.mgalery.testing.MainDispatcherRule
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MviViewModelTest {

    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    private data class CounterState(val count: Int = 0) : UiState

    private sealed interface CounterIntent : UiIntent {
        data object Increment : CounterIntent
        data object Announce : CounterIntent
    }

    private data class Announced(val count: Int) : UiEffect

    private class CounterViewModel : MviViewModel<CounterState, CounterIntent, Announced>(CounterState()) {
        override fun handleIntent(intent: CounterIntent) {
            when (intent) {
                CounterIntent.Increment -> reduce { copy(count = count + 1) }
                CounterIntent.Announce -> emit(Announced(currentState.count))
            }
        }
    }

    @Test
    fun `intents reduce state`() = runTest {
        val viewModel = CounterViewModel()
        viewModel.state.test {
            assertEquals(0, awaitItem().count)
            viewModel.onIntent(CounterIntent.Increment)
            assertEquals(1, awaitItem().count)
        }
    }

    @Test
    fun `effects are delivered once`() = runTest {
        val viewModel = CounterViewModel()
        viewModel.onIntent(CounterIntent.Increment)
        viewModel.onIntent(CounterIntent.Announce)
        viewModel.effects.test {
            assertEquals(Announced(1), awaitItem())
            expectNoEvents()
        }
    }
}
```

- [ ] **Step 4: Run `./gradlew :app:testDebugUnitTest` — expect FAIL**

- [ ] **Step 5: Implement** `app/src/main/java/com/syes/mgalery/core/mvi/MviViewModel.kt`

```kotlin
package com.syes.mgalery.core.mvi

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Marker for immutable screen state. */
interface UiState

/** Marker for user/system intents sent to a ViewModel. */
interface UiIntent

/** Marker for one-off events (navigation, snackbars, launching system UI). */
interface UiEffect

/**
 * MVI base: state is a single [StateFlow], intents are the only input,
 * effects are delivered exactly once through a buffered channel.
 */
abstract class MviViewModel<S : UiState, I : UiIntent, E : UiEffect>(
    initialState: S,
) : ViewModel() {

    private val _state = MutableStateFlow(initialState)
    val state: StateFlow<S> = _state.asStateFlow()

    private val _effects = Channel<E>(Channel.BUFFERED)
    val effects: Flow<E> = _effects.receiveAsFlow()

    protected val currentState: S get() = _state.value

    fun onIntent(intent: I) = handleIntent(intent)

    protected abstract fun handleIntent(intent: I)

    protected fun reduce(block: S.() -> S) = _state.update(block)

    protected fun emit(effect: E) {
        viewModelScope.launch { _effects.send(effect) }
    }
}
```

- [ ] **Step 6: Run `./gradlew :app:testDebugUnitTest` — expect PASS. Delete template `ExampleUnitTest.kt` / `ExampleInstrumentedTest.kt`.**

- [ ] **Step 7: Commit** `git commit -m "feat(m0): modules, hilt, settings datastore and MVI base"`

### Task 5: Veil theme (light / dark / dynamic)

**Files:** Create `designsystem/theme/Color.kt`, `Theme.kt`, `Type.kt`, `Shape.kt`; delete `ui/theme/*`

- [ ] **Step 1: `Color.kt`** — brand constants + full light and dark Material 3 schemes

```kotlin
package com.syes.mgalery.designsystem.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

val VeilIndigo = Color(0xFF2B2D7C)
val VeilViolet = Color(0xFF7B4DDB)
val VeilAmber = Color(0xFFFFC86B)

internal val VeilLightColors = lightColorScheme(
    primary = Color(0xFF4B45B2), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE2DFFF), onPrimaryContainer = Color(0xFF14006B),
    secondary = Color(0xFF5E5C71), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE3E0F9), onSecondaryContainer = Color(0xFF1A1A2C),
    tertiary = Color(0xFF8A5000), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDCBC), onTertiaryContainer = Color(0xFF2C1600),
    error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFCF8FF), onBackground = Color(0xFF1B1B21),
    surface = Color(0xFFFCF8FF), onSurface = Color(0xFF1B1B21),
    surfaceVariant = Color(0xFFE4E1EC), onSurfaceVariant = Color(0xFF47464F),
    outline = Color(0xFF787680), outlineVariant = Color(0xFFC8C5D0),
    inverseSurface = Color(0xFF303036), inverseOnSurface = Color(0xFFF3EFF7),
    inversePrimary = Color(0xFFC3C0FF), scrim = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF6F2FA),
    surfaceContainer = Color(0xFFF0ECF4), surfaceContainerHigh = Color(0xFFEAE7EF),
    surfaceContainerHighest = Color(0xFFE4E1E9),
)

internal val VeilDarkColors = darkColorScheme(
    primary = Color(0xFFC3C0FF), onPrimary = Color(0xFF231A8F),
    primaryContainer = Color(0xFF3B33A0), onPrimaryContainer = Color(0xFFE2DFFF),
    secondary = Color(0xFFC7C4DC), onSecondary = Color(0xFF2F2F42),
    secondaryContainer = Color(0xFF464559), onSecondaryContainer = Color(0xFFE3E0F9),
    tertiary = Color(0xFFFFB86B), onTertiary = Color(0xFF4A2800),
    tertiaryContainer = Color(0xFF6A3C00), onTertiaryContainer = Color(0xFFFFDCBC),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF131318), onBackground = Color(0xFFE4E1E9),
    surface = Color(0xFF131318), onSurface = Color(0xFFE4E1E9),
    surfaceVariant = Color(0xFF47464F), onSurfaceVariant = Color(0xFFC8C5D0),
    outline = Color(0xFF918F9A), outlineVariant = Color(0xFF47464F),
    inverseSurface = Color(0xFFE4E1E9), inverseOnSurface = Color(0xFF303036),
    inversePrimary = Color(0xFF5550BD), scrim = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF0E0E13), surfaceContainerLow = Color(0xFF1B1B21),
    surfaceContainer = Color(0xFF1F1F25), surfaceContainerHigh = Color(0xFF2A292F),
    surfaceContainerHighest = Color(0xFF35343A),
)
```

- [ ] **Step 2: `Type.kt`, `Shape.kt`, `Theme.kt`**

```kotlin
// Type.kt
package com.syes.mgalery.designsystem.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight

private val Base = Typography()

internal val VeilTypography = Typography(
    displaySmall = Base.displaySmall.copy(fontWeight = FontWeight.SemiBold),
    headlineLarge = Base.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
    headlineMedium = Base.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = Base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
)
```

```kotlin
// Shape.kt
package com.syes.mgalery.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

internal val VeilShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)
```

```kotlin
// Theme.kt
package com.syes.mgalery.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.syes.mgalery.domain.model.ThemeMode

@Composable
fun ThemeMode.isDark(): Boolean = when (this) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun VeilTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && darkTheme -> dynamicDarkColorScheme(context)
        dynamicColor -> dynamicLightColorScheme(context)
        darkTheme -> VeilDarkColors
        else -> VeilLightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = VeilTypography,
        shapes = VeilShapes,
        content = content,
    )
}
```

- [ ] **Step 3: Delete `app/src/main/java/com/syes/mgalery/ui/theme/` (Color.kt, Theme.kt, Type.kt).**

### Task 6: Shell — placeholder screen, AppShellViewModel, MainActivity

- [ ] **Step 1: `designsystem/component/VeilPlaceholder.kt`** — branded gradient mark + title/subtitle, with light & dark previews.

```kotlin
package com.syes.mgalery.designsystem.component

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.syes.mgalery.R
import com.syes.mgalery.designsystem.theme.VeilIndigo
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.designsystem.theme.VeilViolet

@Composable
fun VeilPlaceholder(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    @DrawableRes markRes: Int = R.drawable.ic_launcher_foreground,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(112.dp)
                    .clip(RoundedCornerShape(32.dp))
                    .background(Brush.linearGradient(listOf(VeilIndigo, VeilViolet))),
                contentAlignment = Alignment.Center,
            ) {
                Image(painter = painterResource(markRes), contentDescription = null, modifier = Modifier.size(168.dp))
            }
            Spacer(Modifier.height(24.dp))
            Text(title, style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.height(8.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Preview(name = "Light")
@Composable
private fun VeilPlaceholderLightPreview() {
    VeilTheme(darkTheme = false) { VeilPlaceholder("Veil", "Your private gallery") }
}

@Preview(name = "Dark")
@Composable
private fun VeilPlaceholderDarkPreview() {
    VeilTheme(darkTheme = true) { VeilPlaceholder("Veil", "Your private gallery") }
}
```

- [ ] **Step 2: `AppShellViewModel.kt`**

```kotlin
package com.syes.mgalery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.syes.mgalery.domain.model.AppSettings
import com.syes.mgalery.domain.usecase.settings.ObserveAppSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** Holds app-wide settings for the activity shell; `null` until the first value is loaded. */
@HiltViewModel
class AppShellViewModel @Inject constructor(
    observeAppSettings: ObserveAppSettings,
) : ViewModel() {
    val settings: StateFlow<AppSettings?> = observeAppSettings()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}
```

- [ ] **Step 3: `core/ui/VeilActivityContent.kt`** — shared setContent helper used by both activities (theme + system-bar contrast)

```kotlin
package com.syes.mgalery.core.ui

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syes.mgalery.AppShellViewModel
import com.syes.mgalery.designsystem.theme.VeilTheme
import com.syes.mgalery.designsystem.theme.isDark
import com.syes.mgalery.domain.model.AppSettings

fun ComponentActivity.setVeilContent(
    shellViewModel: AppShellViewModel,
    content: @Composable () -> Unit,
) {
    enableEdgeToEdge()
    setContent {
        val settings by shellViewModel.settings.collectAsStateWithLifecycle()
        val resolved = settings ?: AppSettings()
        val dark = resolved.themeMode.isDark()
        DisposableEffect(dark) {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            )
            onDispose {}
        }
        VeilTheme(darkTheme = dark, dynamicColor = resolved.dynamicColor, content = content)
    }
}
```

- [ ] **Step 4: Replace `MainActivity.kt`**

```kotlin
package com.syes.mgalery

import android.os.Bundle
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.compose.ui.res.stringResource
import com.syes.mgalery.core.ui.setVeilContent
import com.syes.mgalery.designsystem.component.VeilPlaceholder
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val shellViewModel: AppShellViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setKeepOnScreenCondition { shellViewModel.settings.value == null }
        setVeilContent(shellViewModel) {
            VeilPlaceholder(
                title = stringResource(R.string.app_name),
                subtitle = stringResource(R.string.placeholder_gallery_subtitle),
            )
        }
    }
}
```

### Task 7: Veil Keys entry point

- [ ] **Step 1: `keys/KeysActivity.kt`** — separate task, `FLAG_SECURE` always on

```kotlin
package com.syes.mgalery.keys

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.viewModels
import androidx.compose.ui.res.stringResource
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import com.syes.mgalery.AppShellViewModel
import com.syes.mgalery.R
import com.syes.mgalery.core.ui.setVeilContent
import com.syes.mgalery.designsystem.component.VeilPlaceholder
import dagger.hilt.android.AndroidEntryPoint

/** "Veil Keys": a second launcher entry that manages which private tags Veil may reveal. */
@AndroidEntryPoint
class KeysActivity : FragmentActivity() {

    private val shellViewModel: AppShellViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        splash.setKeepOnScreenCondition { shellViewModel.settings.value == null }
        setVeilContent(shellViewModel) {
            VeilPlaceholder(
                title = stringResource(R.string.keys_app_name),
                subtitle = stringResource(R.string.placeholder_keys_subtitle),
                markRes = R.drawable.ic_keys_foreground,
            )
        }
    }
}
```

### Task 8: Branding — names, colors, splash themes, icons, manifest

- [ ] **Step 1: `values/strings.xml`**

```xml
<resources>
    <string name="app_name">Veil</string>
    <string name="keys_app_name">Veil Keys</string>
    <string name="placeholder_gallery_subtitle">Your private gallery is getting ready.</string>
    <string name="placeholder_keys_subtitle">Choose which private tags Veil can reveal.</string>
</resources>
```

- [ ] **Step 2: `values/colors.xml`**

```xml
<resources>
    <color name="veil_indigo">#FF2B2D7C</color>
    <color name="veil_violet">#FF7B4DDB</color>
    <color name="veil_amber">#FFFFC86B</color>
</resources>
```

- [ ] **Step 3: `values/themes.xml`**

```xml
<resources>
    <style name="Theme.Veil" parent="android:Theme.Material.Light.NoActionBar" />

    <style name="Theme.Veil.Starting" parent="Theme.SplashScreen">
        <item name="windowSplashScreenBackground">@color/veil_indigo</item>
        <item name="windowSplashScreenAnimatedIcon">@drawable/ic_launcher_foreground</item>
        <item name="postSplashScreenTheme">@style/Theme.Veil</item>
    </style>

    <style name="Theme.VeilKeys.Starting" parent="Theme.SplashScreen">
        <item name="windowSplashScreenBackground">@color/veil_indigo</item>
        <item name="windowSplashScreenAnimatedIcon">@drawable/ic_keys_foreground</item>
        <item name="postSplashScreenTheme">@style/Theme.Veil</item>
    </style>
</resources>
```

- [ ] **Step 4: Icons** (108 × 108 viewport; artwork kept inside the 66 dp safe zone)

`drawable/ic_launcher_background.xml`
```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient android:type="linear"
                android:startX="0" android:startY="0" android:endX="108" android:endY="108"
                android:startColor="#FF2B2D7C" android:endColor="#FF7B4DDB" />
        </aapt:attr>
    </path>
</vector>
```

`drawable/ic_launcher_foreground.xml` — frame, mountains, amber sun, translucent veil
```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M39,36H69A6,6 0,0 1,75 42V66A6,6 0,0 1,69 72H39A6,6 0,0 1,33 66V42A6,6 0,0 1,39 36Z"
        android:strokeColor="#FFFFFFFF" android:strokeWidth="3.5" android:fillColor="#00000000" />
    <path android:pathData="M38,68L48.5,54.5L55.5,62.5L60.5,57.5L70,68Z" android:fillColor="#FFFFFFFF" />
    <path android:pathData="M59,46a4,4 0,1 0,8 0a4,4 0,1 0,-8 0Z" android:fillColor="#FFFFC86B" />
    <path android:pathData="M30,33H53C49,41 42,47.5 30,52Z" android:fillColor="#FFFFFFFF" android:fillAlpha="0.35" />
</vector>
```

`drawable/ic_launcher_monochrome.xml` — same shapes, single color
```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M39,36H69A6,6 0,0 1,75 42V66A6,6 0,0 1,69 72H39A6,6 0,0 1,33 66V42A6,6 0,0 1,39 36Z"
        android:strokeColor="#FFFFFFFF" android:strokeWidth="3.5" android:fillColor="#00000000" />
    <path android:pathData="M38,68L48.5,54.5L55.5,62.5L60.5,57.5L70,68Z" android:fillColor="#FFFFFFFF" />
    <path android:pathData="M59,46a4,4 0,1 0,8 0a4,4 0,1 0,-8 0Z" android:fillColor="#FFFFFFFF" />
    <path android:pathData="M30,33H53C49,41 42,47.5 30,52Z" android:fillColor="#FFFFFFFF" android:fillAlpha="0.45" />
</vector>
```

`drawable/ic_keys_foreground.xml` — frame + amber keyhole
```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M39,36H69A6,6 0,0 1,75 42V66A6,6 0,0 1,69 72H39A6,6 0,0 1,33 66V42A6,6 0,0 1,39 36Z"
        android:strokeColor="#FFFFFFFF" android:strokeWidth="3.5" android:fillColor="#00000000" />
    <path android:pathData="M47.5,49.5a6.5,6.5 0,1 1,10.4 5.2L60,65H48L50.1,54.7A6.5,6.5 0,0 1,47.5 49.5Z"
        android:fillColor="#FFFFC86B" />
</vector>
```

`drawable/ic_keys_monochrome.xml` — same as above with `#FFFFFFFF` keyhole fill.

`mipmap-anydpi/ic_launcher.xml` and `ic_launcher_round.xml`
```xml
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
```

`mipmap-anydpi/ic_keys_launcher.xml` and `ic_keys_launcher_round.xml`
```xml
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_keys_foreground" />
    <monochrome android:drawable="@drawable/ic_keys_monochrome" />
</adaptive-icon>
```

Delete all `mipmap-{m,h,xh,xxh,xxxh}dpi/*.webp`.

- [ ] **Step 5: `AndroidManifest.xml` `<application>`**

```xml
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
</application>
```

- [ ] **Step 6: Build `./gradlew assembleDebug` — expect BUILD SUCCESSFUL; install, verify two launcher icons (Veil, Veil Keys), splash, light/dark placeholder, Keys appears as a separate task in Recents and is blank in Recents (FLAG_SECURE).**
- [ ] **Step 7: Commit** `git commit -m "feat(m0): veil theme, branding, icons and veil keys entry"`

### Task 9: MANAGE_MEDIA headless-delete spike (debug only, removed afterwards)

**Files:** Create `app/src/debug/AndroidManifest.xml`, `app/src/debug/java/com/syes/mgalery/spike/DeleteSpike.kt`

- [ ] **Step 1: Debug manifest**

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.READ_MEDIA_IMAGES" />
    <uses-permission android:name="android.permission.MANAGE_MEDIA" />
    <application>
        <receiver android:name=".spike.DeleteSpikeReceiver" android:exported="true" />
    </application>
</manifest>
```

- [ ] **Step 2: Receiver + worker** — modes: `trash` (direct `IS_TRASHED=1` update), `delete` (direct `ContentResolver.delete`), `request` (`createDeleteRequest(...).send()` with BAL-allowed options). Logs under tag `VeilSpike`, then logs whether the row still exists (including trashed rows).

```kotlin
package com.syes.mgalery.spike

import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

private const val TAG = "VeilSpike"

class DeleteSpikeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val request = OneTimeWorkRequestBuilder<DeleteSpikeWorker>()
            .setInitialDelay(10, TimeUnit.SECONDS)
            .setInputData(workDataOf("uri" to intent.getStringExtra("uri"), "mode" to intent.getStringExtra("mode")))
            .build()
        WorkManager.getInstance(context).enqueue(request)
        Log.i(TAG, "enqueued mode=${intent.getStringExtra("mode")} uri=${intent.getStringExtra("uri")}")
    }
}

class DeleteSpikeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val uri = requireNotNull(inputData.getString("uri")).toUri()
        val mode = inputData.getString("mode")
        val resolver = applicationContext.contentResolver
        Log.i(TAG, "start mode=$mode canManageMedia=${MediaStore.canManageMedia(applicationContext)}")
        runCatching {
            when (mode) {
                "trash" -> resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null)
                "delete" -> resolver.delete(uri, null)
                "request" -> {
                    val options = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                        .toBundle()
                    MediaStore.createDeleteRequest(resolver, listOf(uri))
                        .send(applicationContext, 0, null, null, null, null, options)
                    Thread.sleep(3_000)
                    -1
                }
                else -> error("unknown mode $mode")
            }
        }.onSuccess { Log.i(TAG, "result=$it") }
            .onFailure { Log.e(TAG, "failed: ${it::class.simpleName}: ${it.message}") }

        val queryArgs = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
        val row = resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_TRASHED), queryArgs, null)?.use { cursor ->
            if (cursor.moveToFirst()) "exists isTrashed=${cursor.getInt(0)}" else "gone"
        }
        Log.i(TAG, "after: $row")
        return Result.success()
    }
}
```

- [ ] **Step 3: Run on emulator** (app in background, test image owned by `shell`, not by Veil)

```bash
ADB=~/Library/Android/sdk/platform-tools/adb
./gradlew :app:installDebug
$ADB shell pm grant com.syes.mgalery android.permission.READ_MEDIA_IMAGES
$ADB shell appops set --uid com.syes.mgalery MANAGE_MEDIA allow
$ADB shell mkdir -p /sdcard/Pictures/VeilSpike
$ADB shell screencap -p /sdcard/Pictures/VeilSpike/s1.png   # repeat s2, s3
$ADB shell content query --uri content://media/external/images/media --projection _id:_display_name --where "relative_path='Pictures/VeilSpike/'"
$ADB shell monkey -p com.syes.mgalery 1 ; sleep 2 ; $ADB shell input keyevent HOME
$ADB shell am broadcast -n com.syes.mgalery/.spike.DeleteSpikeReceiver --es mode trash   --es uri content://media/external/images/media/<id1>
$ADB shell am broadcast -n com.syes.mgalery/.spike.DeleteSpikeReceiver --es mode delete  --es uri content://media/external/images/media/<id2>
$ADB shell am broadcast -n com.syes.mgalery/.spike.DeleteSpikeReceiver --es mode request --es uri content://media/external/images/media/<id3>
sleep 30; $ADB logcat -d -s VeilSpike
```

- [ ] **Step 4: Record the findings in spec §5.4 (which modes work headlessly with `MANAGE_MEDIA`) and decide: keep `AutoEmptyWorker` (some headless mode works) or drop it (on-open path only).**
- [ ] **Step 5: Delete `app/src/debug/AndroidManifest.xml` and `app/src/debug/java/com/syes/mgalery/spike/`.**
- [ ] **Step 6: Commit** `git commit -m "docs(m0): record MANAGE_MEDIA headless delete spike results"`

### Task 10: Final verification

- [ ] `./gradlew :domain:test :data:testDebugUnitTest :app:testDebugUnitTest assembleDebug` → all green.
- [ ] Manual: both launcher icons, themed icon (monochrome) in launcher, splash, light & dark (toggle emulator dark mode), Keys in separate Recents card and blank thumbnail.
- [ ] Commit any remaining changes.

---

## Self-review

- **Spec coverage (M0 row):** modules ✔ (T1–T3), dependencies ✔ (T1, T4), Hilt app ✔ (T4), MVI base ✔ (T4), theme light/dark/dynamic ✔ (T5–T6), Veil + Veil Keys names/icons/splash ✔ (T7–T8), MANAGE_MEDIA spike ✔ (T9). Theme mode/dynamic color are persisted now; their Settings UI arrives in M1.
- **Placeholders:** none; the placeholder *screen* is intentional and replaced in M1/M4.
- **Type consistency:** `AppSettings(themeMode, dynamicColor)`, `ThemeMode`, `SettingsRepository`, `ObserveAppSettings`, `AppShellViewModel.settings: StateFlow<AppSettings?>`, `setVeilContent(shellViewModel)` used consistently.

---

## Execution notes (2026-12-09)

Deviations from the plan, discovered while executing:

1. **compileSdk 37.1** — Compose BOM 2026.12.00 (Compose 1.13.1) requires `compileSdk` ≥ 37.1. `:app` and `:data` use `release(37) { minorApiLevel = 1 }`; AGP auto-installed the platform.
2. **Hilt + Kotlin 2.5** — Hilt 2.61 bundles a Kotlin metadata reader that supports ≤ 2.4. Added `kotlin-metadata-jvm` (= Kotlin version) to `ksp` and `annotationProcessor` in `:app` and `:data`. Remove once Hilt ships a newer reader.
3. **Module `.gitignore`** — `domain/.gitignore` and `data/.gitignore` (`/build`) were added; the root ignore only covers `/build` at the root.
4. **Spike** — also tested `createTrashRequest` and a no-`MANAGE_MEDIA` control. Results are recorded in spec §5.4; the debug-only spike code was deleted.

Final state: `:domain:test` (1), `:data:testDebugUnitTest` (2), `:app:testDebugUnitTest` (2) all green; `assembleDebug` OK; verified on an API 37 emulator (light/dark, splash, both launcher entries, `FLAG_SECURE` on Veil Keys).
