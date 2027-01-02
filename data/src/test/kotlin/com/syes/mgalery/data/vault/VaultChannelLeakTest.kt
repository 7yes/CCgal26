package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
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

/** A channel that counts how often it is closed. */
private class SpyChannel(private val delegate: SeekableByteChannel) :
    SeekableByteChannel by delegate {
    private val closes = java.util.concurrent.atomic.AtomicInteger()
    val closed = CountDownLatch(1)
    val closeCount get() = closes.get()

    override fun close() {
        closes.incrementAndGet()
        delegate.close()
        closed.countDown()
    }
}

/**
 * A caller cancelled after the channel was created (fast pager swipes cancel Coil requests, a
 * player thread is interrupted) must never leave the file open.
 */
@RunWith(RobolectricTestRunner::class)
class VaultChannelLeakTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private lateinit var source: VaultContentSource
    private lateinit var reader: RoomVaultContentReader
    private val spies = CopyOnWriteArrayList<SpyChannel>()

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
        source = VaultContentSource(h.dao, h.mediaDao, h.storage, h.cipher, h.keys)
        reader = RoomVaultContentReader(
            source,
            object : VaultGate {
                override fun isOpen() = true
            },
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a caller cancelled after the channel exists but before it is delivered closes it once`() =
        runBlocking {
            val id = h.givenSecured(1)
            val opened = CountDownLatch(1)
            val release = CountDownLatch(1)
            source.channelDecorator = { channel ->
                SpyChannel(channel).also {
                    spies += it
                    opened.countDown()
                    release.await()
                }
            }

            val caller = launch(Dispatchers.Default) { reader.openItem(id) }
            assertTrue(opened.await(10, TimeUnit.SECONDS))
            // The open is blocked inside the decorator: cancel first, then let it finish.
            caller.cancel()
            release.countDown()
            caller.join()

            val spy = spies.single()
            assertTrue("the channel was never closed", spy.closed.await(10, TimeUnit.SECONDS))
            assertEquals(1, spy.closeCount)
        }

    @Test
    fun `a caller cancelled at any point leaves every opened channel closed exactly once`() =
        runBlocking {
            val id = h.givenSecured(2)
            source.channelDecorator = { SpyChannel(it).also(spies::add) }

            repeat(30) {
                val caller = launch(Dispatchers.Default) { reader.openItem(id) }
                caller.cancelAndJoin()
            }
            // Whatever was opened is closed by whoever owned it last.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (System.nanoTime() < deadline && spies.any { it.closeCount == 0 }) {
                Thread.sleep(10)
            }

            assertTrue(spies.all { it.closeCount == 1 })
        }

    @Test
    fun `a delivered channel stays open until its owner closes it`() = runBlocking {
        val id = h.givenSecured(3)
        source.channelDecorator = { SpyChannel(it).also(spies::add) }

        val channel = reader.openItem(id)

        assertEquals(0, spies.single().closeCount)
        channel.close()
        assertEquals(1, spies.single().closeCount)
    }

    @Test
    fun `cancelling a thumbnail read leaves the next read working`() = runBlocking {
        val id = h.givenSecured(4)
        val caller = launch(Dispatchers.Default) { reader.thumbnail(id) }
        try {
            caller.cancelAndJoin()
        } catch (_: CancellationException) {
            // Expected.
        }

        assertTrue(reader.thumbnail(id) != null)
    }
}
