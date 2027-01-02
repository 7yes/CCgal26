package com.syes.mgalery.core.media

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.syes.mgalery.data.vault.VaultCorruptException
import com.syes.mgalery.data.vault.VaultItemMissingException
import com.syes.mgalery.data.vault.VaultLockedException
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val URI = "veil-vault://items/-5"
private const val SECRET = "TOPSECRETPLAINTEXT"
private const val UNSET = C.LENGTH_UNSET.toLong()

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VaultDataSourceTest {
    private val reader = SpyReader()
    private val source = VaultDataSource(reader)
    private val content = ByteArray(1000) { (it * 31 + 7).toByte() }

    init {
        reader.items[-5] = content
    }

    private fun spec(position: Long = 0, length: Long = UNSET, uri: String = URI) =
        DataSpec.Builder().setUri(Uri.parse(uri)).setPosition(position).setLength(length).build()

    private fun DataSource.readAll(chunk: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(chunk + 3)
        while (true) {
            val count = read(buffer, 3, chunk)
            if (count == C.RESULT_END_OF_INPUT) return out.toByteArray()
            assertTrue("read returned $count", count in 1..chunk)
            out.write(buffer, 3, count)
        }
    }

    private fun expected(position: Long, length: Long): ByteArray {
        val from = minOf(position, content.size.toLong()).toInt()
        val to = if (length == UNSET) {
            content.size
        } else {
            minOf(position + length, content.size.toLong()).toInt()
        }
        return content.copyOfRange(from, to)
    }

    // --- a. reads -------------------------------------------------------------------------

    @Test
    fun `every position and length combination reads exactly the right bytes`() {
        val positions = listOf(0L, 1L, 500L, 999L, 1000L, 1001L, 5000L)
        val lengths = listOf(UNSET, 1L, 10L, 500L, 1000L, 5000L)
        for (position in positions) {
            for (length in lengths) {
                for (chunk in listOf(1, 7, 4096)) {
                    val label = "position=$position length=$length chunk=$chunk"
                    val want = expected(position, length)

                    val opened = source.open(spec(position, length))
                    val got = source.readAll(chunk)
                    source.close()

                    assertEquals(label, want.size.toLong(), opened)
                    assertArrayEquals(label, want, got)
                }
            }
        }
    }

    @Test
    fun `open positions the channel once and honors the position`() {
        source.open(spec(position = 123))

        assertEquals(listOf(123L), reader.channels.single().positionCalls)
        assertEquals(877L, source.open(spec(position = 123)))
    }

    @Test
    fun `the position is clamped to the end and never yields a negative length`() {
        assertEquals(0L, source.open(spec(position = 1000)))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(8), 0, 8))
        source.close()
        assertEquals(0L, source.open(spec(position = 99_999)))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(8), 0, 8))
    }

    @Test
    fun `a zero length read returns zero and consumes nothing`() {
        source.open(spec())

        assertEquals(0, source.read(ByteArray(4), 0, 0))
        assertTrue(reader.channels.single().readSizes.isEmpty())
        assertArrayEquals(content, source.readAll(64))
    }

    @Test
    fun `short reads from the channel are returned as they come`() {
        reader.maxChunk = 3
        source.open(spec())

        val buffer = ByteArray(50)
        assertEquals(3, source.read(buffer, 0, 50))
        assertArrayEquals(content.copyOfRange(0, 3), buffer.copyOfRange(0, 3))
        source.close()
        source.open(spec())
        assertArrayEquals(content, source.readAll(50))
    }

    @Test
    fun `reads never go past the requested length and report the end afterwards`() {
        assertEquals(10L, source.open(spec(position = 100, length = 10)))

        assertArrayEquals(expected(100, 10), source.readAll(4))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(4), 0, 4))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(4), 0, 4))
    }

    @Test
    fun `read writes at the caller's offset and touches nothing around it`() {
        source.open(spec())
        val buffer = ByteArray(20) { 0x55 }

        val count = source.read(buffer, 5, 10)

        assertEquals(10, count)
        assertArrayEquals(ByteArray(5) { 0x55 }, buffer.copyOfRange(0, 5))
        assertArrayEquals(content.copyOfRange(0, 10), buffer.copyOfRange(5, 15))
        assertArrayEquals(ByteArray(5) { 0x55 }, buffer.copyOfRange(15, 20))
    }

    @Test
    fun `open and close cycles on one instance each use a fresh channel`() {
        repeat(5) { cycle ->
            val position = cycle * 100L
            source.open(spec(position))
            assertArrayEquals(expected(position, UNSET), source.readAll(64))
            source.close()
        }

        assertEquals(5, reader.channels.size)
        assertTrue(reader.channels.all { it.closeCalls == 1 })
    }

    @Test
    fun `close closes the channel exactly once however often it is called`() {
        source.open(spec())

        source.close()
        source.close()
        source.close()

        assertEquals(1, reader.channels.single().closeCalls)
        assertNull(source.uri)
    }

    @Test
    fun `close without a prior open is a no-op`() {
        source.close()
        assertEquals(0, reader.openCalls.get())
    }

    @Test
    fun `close after a failed open is safe and the instance stays reusable`() {
        reader.open = false
        assertThrows(IOException::class.java) { source.open(spec()) }
        source.close()
        source.close()

        reader.open = true
        assertEquals(1000L, source.open(spec()))
        assertArrayEquals(content, source.readAll(100))
        source.close()
        assertEquals(1, reader.channels.single().closeCalls)
    }

    @Test
    fun `opening again without closing releases the previous channel`() {
        source.open(spec())
        source.open(spec(position = 10))

        assertEquals(1, reader.channels[0].closeCalls)
        source.close()
        assertEquals(1, reader.channels[1].closeCalls)
    }

    @Test
    fun `the uri is the opened one until close`() {
        assertNull(source.uri)
        source.open(spec())
        assertEquals(Uri.parse(URI), source.uri)
        source.close()
        assertNull(source.uri)
    }

    @Test
    fun `a failing read closes the channel and close stays safe`() {
        reader.readFailure = IOException("segment failed")
        source.open(spec())

        val failure = assertThrows(IOException::class.java) { source.read(ByteArray(8), 0, 8) }

        assertTrue(failure.cause is VaultCorruptException)
        assertEquals(1, reader.channels.single().closeCalls)
        source.close()
        assertEquals(1, reader.channels.single().closeCalls)
    }

    @Test
    fun `a truncated file fails the read instead of ending the stream early`() {
        reader.items[-5] = content.copyOf(400)
        reader.reportedSize = 1000
        source.open(spec())
        val buffer = ByteArray(300)
        assertEquals(300, source.read(buffer, 0, 300))
        assertEquals(100, source.read(buffer, 0, 300))

        val failure = assertThrows(IOException::class.java) { source.read(buffer, 0, 300) }

        assertTrue(failure.cause is VaultCorruptException)
        assertEquals(1, reader.channels.single().closeCalls)
    }

    @Test
    fun `a clean end of a complete file is still the end of input`() {
        source.open(spec())
        assertEquals(content.toList(), source.readAll(97).toList())
    }

    @Test
    fun `an interrupted read is an interruption and not a corrupt file`() {
        reader.readFailure = java.nio.channels.ClosedByInterruptException()
        source.open(spec())

        val failure = assertThrows(IOException::class.java) { source.read(ByteArray(8), 0, 8) }

        assertTrue(failure is java.io.InterruptedIOException)
        assertTrue(failure.cause !is VaultCorruptException)
        assertEquals(1, reader.channels.single().closeCalls)
    }

    @Test
    fun `an InterruptedIOException from the channel is propagated as is`() {
        val interruption = java.io.InterruptedIOException("stop")
        reader.readFailure = interruption
        source.open(spec())

        val failure = assertThrows(IOException::class.java) { source.read(ByteArray(8), 0, 8) }

        assertTrue(failure === interruption)
    }

    @Test
    fun `a channel closed by another thread is not reported as corrupt`() {
        reader.readFailure = java.nio.channels.ClosedChannelException()
        source.open(spec())

        val failure = assertThrows(IOException::class.java) { source.read(ByteArray(8), 0, 8) }

        assertTrue(failure.cause !is VaultCorruptException)
    }

    @Test
    fun `transfer events are reported once and count every byte`() {
        val events = mutableListOf<String>()
        var bytes = 0L
        source.addTransferListener(
            object : TransferListener {
                override fun onTransferInitializing(s: DataSource, d: DataSpec, n: Boolean) {
                    events += "init"
                }

                override fun onTransferStart(s: DataSource, d: DataSpec, n: Boolean) {
                    events += "start"
                }

                override fun onBytesTransferred(s: DataSource, d: DataSpec, n: Boolean, b: Int) {
                    bytes += b
                }

                override fun onTransferEnd(s: DataSource, d: DataSpec, n: Boolean) {
                    events += "end"
                }
            },
        )

        source.open(spec(position = 100))
        source.readAll(64)
        source.close()
        source.close()

        assertEquals(listOf("init", "start", "end"), events)
        assertEquals(900L, bytes)
    }

    // --- b. failure mapping ---------------------------------------------------------------

    @Test
    fun `a closed gate is an IOException caused by VaultLockedException`() {
        reader.open = false

        val failure = assertThrows(IOException::class.java) { source.open(spec()) }

        assertTrue(failure is DataSourceException)
        assertTrue(failure.cause is VaultLockedException)
    }

    @Test
    fun `a missing item is an IOException caused by VaultItemMissingException`() {
        val failure = assertThrows(IOException::class.java) {
            source.open(spec(uri = "veil-vault://items/-77"))
        }

        assertTrue(failure.cause is VaultItemMissingException)
    }

    @Test
    fun `a corrupt header is an IOException caused by VaultCorruptException`() {
        reader.openFailure = VaultCorruptException(-5, IOException("bad header"))

        val failure = assertThrows(IOException::class.java) { source.open(spec()) }

        assertTrue(failure.cause is VaultCorruptException)
    }

    @Test
    fun `a corrupt segment surfaces as VaultCorruptException and leaks no content`() {
        reader.items[-5] = SECRET.toByteArray() + content
        reader.readFailure = IOException("segment authentication failed")
        source.open(spec())

        val failure = assertThrows(IOException::class.java) { source.read(ByteArray(64), 0, 64) }

        assertTrue(failure.cause is VaultCorruptException)
        assertNoSecret(failure)
    }

    @Test
    fun `an unexpected reader failure is an IOException with the cause kept`() {
        reader.openFailure = IllegalStateException("keys missing")

        val failure = assertThrows(IOException::class.java) { source.open(spec()) }

        assertTrue(failure.cause is IllegalStateException)
    }

    @Test
    fun `no failure message contains content bytes`() {
        reader.items[-5] = SECRET.toByteArray()
        reader.open = false
        assertNoSecret(assertThrows(IOException::class.java) { source.open(spec()) })
        reader.open = true
        assertNoSecret(
            assertThrows(IOException::class.java) {
                source.open(spec(uri = "veil-vault://items/-9"))
            },
        )
        assertNoSecret(
            assertThrows(IOException::class.java) { source.open(spec(uri = "file:///$SECRET")) },
        )
    }

    private fun assertNoSecret(failure: Throwable) {
        var current: Throwable? = failure
        while (current != null) {
            assertFalse(current.message.orEmpty().contains(SECRET))
            current = current.cause
        }
    }

    @Test
    fun `anything but an item uri is rejected without opening a channel`() {
        for (uri in listOf(
            "veil-vault://thumbs/-5",
            "veil-vault://items/abc",
            "veil-vault://items/-5/extra",
            "file:///data/x.mp4",
            "content://media/external/video/media/5",
            "https://example.com/video.mp4",
        )) {
            assertThrows(uri, IOException::class.java) { source.open(spec(uri = uri)) }
        }
        assertEquals(0, reader.openCalls.get())
        source.close()
    }

    @Test
    fun `reading before open fails instead of crashing`() {
        assertThrows(IOException::class.java) { source.read(ByteArray(4), 0, 4) }
    }
}
