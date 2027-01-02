package com.syes.mgalery.core.media

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val MB = 1024 * 1024

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VaultDataSourceFlowTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reader = SpyReader()

    private fun spec(uri: String, position: Long = 0) =
        DataSpec.Builder().setUri(Uri.parse(uri)).setPosition(position).build()

    private fun DataSource.readAll(chunk: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(chunk)
        while (true) {
            val count = read(buffer, 0, chunk)
            if (count == C.RESULT_END_OF_INPUT) return out.toByteArray()
            out.write(buffer, 0, count)
        }
    }

    private fun randomBytes(size: Int) = ByteArray(size).also { Random(42).nextBytes(it) }

    // --- c. scheme dispatch through DefaultDataSource -------------------------------------

    @Test
    fun `DefaultDataSource sends the vault scheme to our data source and nothing else`() {
        val vault = randomBytes(300)
        reader.items[-5] = vault
        val factory = vaultDataSourceFactory(context, reader)

        val vaultSource = factory.createDataSource()
        val length = vaultSource.open(spec("veil-vault://items/-5"))
        val got = vaultSource.readAll(64)
        vaultSource.close()

        assertEquals(300L, length)
        assertArrayEquals(vault, got)
        assertEquals(1, reader.openCalls.get())
        assertEquals(1, reader.channels.single().closeCalls)

        val file = temp.newFile("plain.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val fileSource = factory.createDataSource()
        fileSource.open(spec(Uri.fromFile(file).toString()))
        assertArrayEquals(byteArrayOf(1, 2, 3), fileSource.readAll(8))
        fileSource.close()

        val contentSource = factory.createDataSource()
        assertThrows(IOException::class.java) {
            contentSource.open(spec("content://media/external/video/media/5"))
        }
        contentSource.close()

        assertEquals("only the vault uri reached the reader", 1, reader.openCalls.get())
    }

    @Test
    fun `the media source factory is built over the vault data source factory`() {
        assertTrue(vaultMediaSourceFactory(context, reader) is DefaultMediaSourceFactory)
    }

    // --- d. layouts and size --------------------------------------------------------------

    @Test
    fun `a file with its index at the end plays through a tail read then a head read`() {
        val file = randomBytes(600_000)
        reader.items[-5] = file
        val source = VaultDataSource(reader)

        // The extractor sniffs the head, finds no index, and is sent to the tail.
        source.open(spec("veil-vault://items/-5", position = 0))
        assertArrayEquals(file.copyOfRange(0, 64), ByteArray(64).also { source.read(it, 0, 64) })
        source.close()
        val tailStart = file.size - 40_000L
        assertEquals(40_000L, source.open(spec("veil-vault://items/-5", tailStart)))
        assertArrayEquals(file.copyOfRange(tailStart.toInt(), file.size), source.readAll(4096))
        source.close()
        // Then the media data from the head again, and a seek into the middle.
        source.open(spec("veil-vault://items/-5", 0))
        assertArrayEquals(file, source.readAll(4096))
        source.close()
        source.open(spec("veil-vault://items/-5", 250_000))
        assertArrayEquals(file.copyOfRange(250_000, file.size), source.readAll(5000))
        source.close()

        assertEquals(4, reader.channels.size)
        assertTrue(reader.channels.all { it.closeCalls == 1 })
        assertEquals(listOf(0L), reader.channels[0].positionCalls)
        assertEquals(listOf(tailStart), reader.channels[1].positionCalls)
    }

    @Test
    fun `a few megabytes read sequentially match by hash`() {
        val big = randomBytes(5 * MB + 123)
        reader.items[-5] = big
        val source = VaultDataSource(reader)

        source.open(spec("veil-vault://items/-5"))
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = source.read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) break
            digest.update(buffer, 0, count)
            total += count
        }
        source.close()

        assertEquals(big.size.toLong(), total)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(big), digest.digest())
    }

    // --- e. no disk writes ----------------------------------------------------------------

    @Test
    fun `reading writes nothing to any app directory`() {
        reader.items[-5] = randomBytes(200_000)
        val tmpDir = temp.newFolder("tmp")
        val previousTmp = System.getProperty("java.io.tmpdir")
        System.setProperty("java.io.tmpdir", tmpDir.absolutePath)
        try {
            val roots = listOfNotNull(
                context.cacheDir,
                context.codeCacheDir,
                context.filesDir,
                context.noBackupFilesDir,
                context.externalCacheDir,
                tmpDir,
            )
            val before = snapshot(roots)

            val source = vaultDataSourceFactory(context, reader).createDataSource()
            source.open(spec("veil-vault://items/-5", 1000))
            source.readAll(4096)
            source.close()

            assertEquals(before, snapshot(roots))
        } finally {
            System.setProperty("java.io.tmpdir", previousTmp.orEmpty())
        }
    }

    private fun snapshot(roots: List<File>): Map<String, Long> = buildMap {
        for (root in roots) {
            root.walkTopDown().forEach {
                put(it.absolutePath, if (it.isFile) it.length() else -1L)
            }
        }
    }
}
