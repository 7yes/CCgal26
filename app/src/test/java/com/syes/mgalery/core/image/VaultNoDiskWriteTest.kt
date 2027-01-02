package com.syes.mgalery.core.image

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import coil3.request.allowHardware
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Decrypted vault content is never written anywhere: not a cache, not a temp file. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VaultNoDiskWriteTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reader = FakeVaultReader()
    private val loader = vaultLoader(context, reader)
    private val marker = ByteArray(64) { (0x41 + it % 26).toByte() }
    private lateinit var tmpDir: File
    private var previousTmp: String? = null

    @Before
    fun redirectTempDir() {
        tmpDir = temp.newFolder("tmp")
        previousTmp = System.getProperty("java.io.tmpdir")
        System.setProperty("java.io.tmpdir", tmpDir.absolutePath)
    }

    @After
    fun restoreTempDir() {
        System.setProperty("java.io.tmpdir", previousTmp.orEmpty())
    }

    private fun watched(): List<File> = listOfNotNull(
        context.cacheDir,
        context.codeCacheDir,
        context.filesDir,
        context.noBackupFilesDir,
        context.externalCacheDir,
        tmpDir,
    )

    private fun snapshot(): Map<String, Long> = buildMap {
        for (root in watched()) {
            root.walkTopDown().filter { it.isFile }.forEach { put(it.absolutePath, it.length()) }
            root.walkTopDown().filter { it.isDirectory }.forEach { put(it.absolutePath, -1L) }
        }
    }

    private fun filesContainingMarker(): List<String> = watched().flatMap { root ->
        root.walkTopDown().filter { it.isFile && contains(it.readBytes(), marker) }.map { it.path }
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (start in 0..haystack.size - needle.size) {
            for (i in needle.indices) if (haystack[start + i] != needle[i]) continue@outer
            return true
        }
        return false
    }

    private fun loadAll() = runBlocking {
        val photo = loader.execute(vaultRequest(context, "veil-vault://items/-5", "k1"))
        val thumb = loader.execute(vaultRequest(context, "veil-vault://thumbs/-5", "k2"))
        // A video's grid cell: the item URI of a vault video routes to its encrypted thumbnail.
        val video = loader.execute(
            mediaThumbnailRequest(context, "veil-vault://items/-6", "k3").newBuilder()
                .allowHardware(false)
                .build(),
        )
        listOf(photo, thumb, video)
    }

    @Test
    fun `loading a vault photo thumbnail and video thumbnail touches no directory`() {
        reader.items[-5] = imageBytes(64, 64, marker = marker)
        reader.thumbs[-5] = imageBytes(32, 32, marker = marker)
        reader.thumbs[-6] = imageBytes(32, 32, marker = marker)
        val before = snapshot()

        val results = loadAll()

        results.forEach { assertTrue(it.toString(), it is SuccessResult) }
        assertEquals(before, snapshot())
    }

    @Test
    fun `the plaintext marker is found nowhere on disk`() {
        reader.items[-5] = imageBytes(64, 64, marker = marker)
        reader.thumbs[-5] = imageBytes(32, 32, marker = marker)
        reader.thumbs[-6] = imageBytes(32, 32, marker = marker)
        // The marker really is part of what Coil reads.
        assertTrue(contains(reader.items.getValue(-5), marker))

        loadAll()

        assertEquals(emptyList<String>(), filesContainingMarker())
    }

    @Test
    fun `a failed decode writes nothing either`() {
        reader.items[-5] = imageBytes(64, 64, marker = marker)
        reader.readFailure = java.io.IOException("authentication failed")
        val before = snapshot()

        val result = runBlocking { loader.execute(vaultRequest(context, "veil-vault://items/-5")) }

        assertTrue(result is ErrorResult)
        assertEquals(before, snapshot())
        assertEquals(emptyList<String>(), filesContainingMarker())
    }
}
