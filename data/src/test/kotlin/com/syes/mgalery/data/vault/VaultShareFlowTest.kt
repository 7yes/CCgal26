package com.syes.mgalery.data.vault

import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.provider.OpenableColumns
import android.system.ErrnoException
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.MEDIA_TYPE_VIDEO
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.testing.inMemoryDatabase
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.time.Duration
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class ShareTestGate(var open: Boolean = true) : VaultGate {
    private var checks = 0
    private var closeAfterChecks = Int.MAX_VALUE

    /** Answers open for the next [checks] calls, then closed. */
    fun closeAfter(checks: Int) {
        this.checks = 0
        closeAfterChecks = checks
    }

    override fun isOpen(): Boolean {
        checks++
        if (checks > closeAfterChecks) open = false
        return open
    }
}

/** Counts opens and closes of every channel handed out. */
private class ChannelTracker {
    var opened = 0
    var closed = 0

    fun wrap(channel: SeekableByteChannel): SeekableByteChannel {
        opened++
        return object : SeekableByteChannel by channel {
            private var done = false

            override fun close() {
                if (!done) {
                    done = true
                    closed++
                }
                channel.close()
            }
        }
    }
}

/** A [ProxyFileOpener] that hands the callback to the test instead of the system. */
private class CapturingOpener(private val fail: Boolean = false) : ProxyFileOpener {
    var callback: ProxyFileDescriptorCallback? = null

    override fun open(callback: ProxyFileDescriptorCallback): ParcelFileDescriptor {
        if (fail) throw IOException("no proxy")
        this.callback = callback
        return ParcelFileDescriptor.createPipe()[0]
    }
}

/**
 * M6 Task 19: the share path on the real vault cipher over a temp directory. Grants need the gate
 * open; reading through a token never looks at it; an unknown, expired or malformed token reads
 * nothing; nothing decrypted touches the disk.
 */
@RunWith(RobolectricTestRunner::class)
class VaultShareFlowTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: VeilDatabase
    private lateinit var h: MoverHarness
    private lateinit var store: ShareGrantStore
    private lateinit var source: VaultContentSource
    private lateinit var grants: RoomVaultShareGrants
    private lateinit var shareSource: TokenGatedVaultShareSource
    private val clock = MutableClock()
    private val gate = ShareTestGate()
    private val tracker = ChannelTracker()

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        h = MoverHarness(tmp.root, db)
        store = ShareGrantStore(clock::millis, Duration.ofMinutes(10), 100)
        source = VaultContentSource(h.dao, h.mediaDao, h.storage, h.cipher, h.keys)
        source.channelDecorator = tracker::wrap
        grants = RoomVaultShareGrants(gate, source, store)
        shareSource = TokenGatedVaultShareSource(store, source)
        h.details.result = h.sampleDetails()
    }

    @After
    fun tearDown() = db.close()

    private fun tokenOf(uri: String): String = checkNotNull(VaultShareUris.tokenOf(Uri.parse(uri)))

    private suspend fun grantOne(id: Long): VaultShareGrant =
        (grants.grant(listOf(id)) as VaultShareResult.Granted).items.single()

    private fun SeekableByteChannel.readFully(): ByteArray {
        val out = ByteArray(size().toInt())
        val buf = ByteBuffer.wrap(out)
        while (buf.hasRemaining() && read(buf) >= 0) Unit
        return out
    }

    private fun Cursor.single(): Map<String, Any?> = use {
        assertEquals(1, count)
        moveToFirst()
        columnNames.associateWith { name ->
            val i = getColumnIndex(name)
            if (getType(i) == Cursor.FIELD_TYPE_INTEGER) getLong(i) else getString(i)
        }
    }

    // --- grants

    @Test
    fun `a grant is a provider uri with the real name and the real mime type`() = runTest {
        val id = h.givenSecured(1, randomBytes(5_000, 1), mimeType = "image/jpeg")

        val grant = grantOne(id)

        val uri = Uri.parse(grant.uri)
        assertEquals("content", uri.scheme)
        assertEquals(VaultShareUris.AUTHORITY, uri.authority)
        assertEquals(2, uri.pathSegments.size)
        assertEquals(22, uri.pathSegments[0].length)
        assertEquals("IMG_1.jpg", uri.pathSegments[1])
        assertEquals("image/jpeg", grant.mimeType)
        assertEquals(id, grant.vaultId)
        assertFalse(grant.toString().contains("IMG"))
    }

    @Test
    fun `several items keep the request order, and repeated or ordinary ids are dropped`() =
        runTest {
            val a = h.givenSecured(1, randomBytes(2_000, 1))
            val b = h.givenSecured(2, randomBytes(3_000, 2), MEDIA_TYPE_VIDEO, "video/mp4")

            val result = grants.grant(listOf(b, 42L, a, b)) as VaultShareResult.Granted

            assertEquals(listOf(b, a), result.items.map { it.vaultId })
            assertEquals("video/mp4", result.items[0].mimeType)
            assertEquals(2, store.size)
            assertNotEquals(result.items[0].uri, result.items[1].uri)
        }

    @Test
    fun `nothing to grant is an empty grant and reads nothing`() = runTest {
        assertEquals(VaultShareResult.Granted(emptyList()), grants.grant(emptyList()))
        assertEquals(VaultShareResult.Granted(emptyList()), grants.grant(listOf(5L)))
        assertEquals(0, store.size)
    }

    @Test
    fun `a closed gate grants nothing`() = runTest {
        val id = h.givenSecured(1, randomBytes(2_000, 1))
        gate.open = false

        assertEquals(VaultShareResult.Locked, grants.grant(listOf(id)))
        assertEquals(0, store.size)
    }

    @Test
    fun `a gate that closes half way rolls every grant back`() = runTest {
        val a = h.givenSecured(1, randomBytes(2_000, 1))
        val b = h.givenSecured(2, randomBytes(2_000, 2))
        // Checks: 1 up front, 1 before the first item (open), then the second one is refused.
        gate.closeAfter(2)

        assertEquals(VaultShareResult.Locked, grants.grant(listOf(a, b)))
        assertEquals(0, store.size)
    }

    @Test
    fun `one unreadable item fails the whole share and leaves no grant behind`() = runTest {
        val a = h.givenSecured(1, randomBytes(2_000, 1))

        assertEquals(VaultShareResult.Failed, grants.grant(listOf(a, -999L)))
        assertEquals(0, store.size)
    }

    @Test
    fun `missing keys fail the share`() = runTest {
        val a = h.givenSecured(1, randomBytes(2_000, 1))
        h.keys.keysExist = false

        assertEquals(VaultShareResult.Failed, grants.grant(listOf(a)))
        assertEquals(0, store.size)
    }

    // --- reading through a token

    @Test
    fun `a token reads the plaintext of exactly its item`() = runTest {
        val bytesA = randomBytes(20_000, 1)
        val bytesB = randomBytes(9_000, 2)
        val a = h.givenSecured(1, bytesA)
        val b = h.givenSecured(2, bytesB)
        val result = grants.grant(listOf(a, b)) as VaultShareResult.Granted

        shareSource.open(tokenOf(result.items[0].uri)).use {
            assertEquals(bytesA.size.toLong(), it.size())
            assertArrayEquals(bytesA, it.readFully())
        }
        shareSource.open(tokenOf(result.items[1].uri)).use {
            assertArrayEquals(bytesB, it.readFully())
        }
        assertEquals(tracker.opened, tracker.closed)
    }

    @Test
    fun `info answers the real name, mime type and size`() = runTest {
        val bytes = randomBytes(7_777, 3)
        val id = h.givenSecured(1, bytes, mimeType = "image/jpeg")
        val token = tokenOf(grantOne(id).uri)

        val info = shareSource.info(token)

        assertEquals("IMG_1.jpg", info.name)
        assertEquals("image/jpeg", info.mimeType)
        assertEquals(7_777L, info.size)
    }

    @Test
    fun `a closed gate with a valid grant can read (the Sharesheet relocks Veil)`() = runTest {
        val bytes = randomBytes(12_000, 4)
        val token = tokenOf(grantOne(h.givenSecured(1, bytes)).uri)

        gate.open = false

        shareSource.open(token).use { assertArrayEquals(bytes, it.readFully()) }
        assertEquals("IMG_1.jpg", shareSource.info(token).name)
    }

    @Test
    fun `no grant and a closed gate cannot read`() = runTest {
        h.givenSecured(1, randomBytes(2_000, 1))
        gate.open = false

        assertThrows(FileNotFoundException::class.java) {
            shareSource.open("AAAAAAAAAAAAAAAAAAAAAA")
        }
        assertEquals(0, tracker.opened)
    }

    @Test
    fun `an expired grant with a closed gate cannot read`() = runTest {
        val token = tokenOf(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)
        gate.open = false
        clock.advance(Duration.ofMinutes(10))

        assertThrows(FileNotFoundException::class.java) { shareSource.open(token) }
        assertThrows(FileNotFoundException::class.java) { shareSource.info(token) }
        assertEquals(0, tracker.opened)
    }

    @Test
    fun `unknown, malformed and expired tokens fail alike`() = runTest {
        val token = tokenOf(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)
        clock.advance(Duration.ofMinutes(11))

        val messages = listOf(token, "AAAAAAAAAAAAAAAAAAAAAA", "", "../../x", "a".repeat(300))
            .map { t ->
                assertThrows(FileNotFoundException::class.java) { shareSource.open(t) }.message
            }

        assertEquals(1, messages.toSet().size)
    }

    @Test
    fun `an item that cannot be opened any more is the same not found`() = runTest {
        val id = h.givenSecured(1, randomBytes(2_000, 1))
        val token = tokenOf(grantOne(id).uri)
        val good = assertThrows(FileNotFoundException::class.java) { shareSource.open("x") }
        h.storage.delete(checkNotNull(h.dao.item(id)).fileName)

        val gone = assertThrows(FileNotFoundException::class.java) { shareSource.open(token) }

        assertEquals(good.message, gone.message)
    }

    @Test
    fun `deleting an item revokes its grants`() = runTest {
        val repository = RoomVaultRepository(
            h.dao,
            h.storage,
            FakeVaultMoveScheduler(),
            h.originals,
            { true },
            store,
        )
        val a = h.givenSecured(1, randomBytes(2_000, 1))
        val b = h.givenSecured(2, randomBytes(2_000, 2))
        val result = grants.grant(listOf(a, b)) as VaultShareResult.Granted
        val tokenA = tokenOf(result.items[0].uri)
        val tokenB = tokenOf(result.items[1].uri)

        assertEquals(1, repository.deleteItems(listOf(a)).deleted)

        assertThrows(FileNotFoundException::class.java) { shareSource.info(tokenA) }
        assertEquals("IMG_2.jpg", shareSource.info(tokenB).name)
    }

    // --- the endpoint (what the ContentProvider answers)

    private fun endpoint(opener: ProxyFileOpener = CapturingOpener()) =
        VaultShareEndpoint(shareSource, opener)

    @Test
    fun `query answers the display name and size, type answers the mime type`() = runTest {
        val id = h.givenSecured(1, randomBytes(4_321, 5), mimeType = "image/jpeg")
        val uri = Uri.parse(grantOne(id).uri)
        val endpoint = endpoint()

        val both = checkNotNull(endpoint.query(uri, null)).single()
        assertEquals("IMG_1.jpg", both[OpenableColumns.DISPLAY_NAME])
        assertEquals(4_321L, both[OpenableColumns.SIZE])
        val onlySize = checkNotNull(endpoint.query(uri, arrayOf(OpenableColumns.SIZE))).single()
        assertEquals(mapOf<String, Any?>(OpenableColumns.SIZE to 4_321L), onlySize)
        assertEquals("image/jpeg", endpoint.type(uri))
    }

    @Test
    fun `query and type know nothing of an unknown token or a wrong uri shape`() = runTest {
        val endpoint = endpoint()
        val good = Uri.parse(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)

        val unknown = Uri.parse(
            "content://${VaultShareUris.AUTHORITY}/AAAAAAAAAAAAAAAAAAAAAA/x.jpg",
        )
        val noName = Uri.parse("content://${VaultShareUris.AUTHORITY}/${good.pathSegments[0]}")
        val deep = Uri.parse("$good/more")
        for (uri in listOf(unknown, noName, deep)) {
            assertNull(endpoint.query(uri, null))
            assertNull(endpoint.type(uri))
        }
    }

    @Test
    fun `any mode but r is refused and opens nothing`() = runTest {
        val uri = Uri.parse(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)
        val opener = CapturingOpener()
        val endpoint = endpoint(opener)

        for (mode in listOf("w", "rw", "rwt", "wt", "wa", "", "R", "rt")) {
            assertThrows(mode, FileNotFoundException::class.java) { endpoint.open(uri, mode) }
        }

        assertNull(opener.callback)
        assertEquals(0, tracker.opened)
    }

    @Test
    fun `opening an unknown token or a wrong uri shape is not found`() = runTest {
        val endpoint = endpoint()
        val good = Uri.parse(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)

        for (
        uri in listOf(
            Uri.parse("content://${VaultShareUris.AUTHORITY}/AAAAAAAAAAAAAAAAAAAAAA/x.jpg"),
            Uri.parse("content://${VaultShareUris.AUTHORITY}/"),
            Uri.parse("$good/extra"),
        )
        ) {
            assertThrows(FileNotFoundException::class.java) { endpoint.open(uri, "r") }
        }
    }

    @Test
    fun `the callback serves size, whole reads and random seeks of the plaintext`() = runTest {
        val bytes = randomBytes(20_000, 6)
        val uri = Uri.parse(grantOne(h.givenSecured(1, bytes)).uri)
        val opener = CapturingOpener()

        endpoint(opener).open(uri, "r").close()
        val callback = checkNotNull(opener.callback)
        fun readAt(offset: Long, size: Int): ByteArray {
            val data = ByteArray(size)
            return data.copyOf(callback.onRead(offset, size, data))
        }

        assertEquals(20_000L, callback.onGetSize())
        assertArrayEquals(bytes, readAt(0, 20_000))
        assertArrayEquals(bytes.copyOfRange(4_090, 4_290), readAt(4_090, 200))
        assertArrayEquals(bytes.copyOfRange(19_000, 20_000), readAt(19_000, 1_000))
        assertArrayEquals(bytes.copyOfRange(7, 8), readAt(7, 1))
        // Backwards after forwards, then a partial read at the end, then past the end.
        assertArrayEquals(bytes.copyOfRange(100, 228), readAt(100, 128))
        assertArrayEquals(bytes.copyOfRange(19_900, 20_000), readAt(19_900, 5_000))
        assertEquals(0, readAt(20_000, 16).size)
        assertEquals(0, readAt(90_000, 16).size)
    }

    @Test
    fun `a bad read is an errno, not a crash`() = runTest {
        val uri = Uri.parse(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)
        val opener = CapturingOpener()
        endpoint(opener).open(uri, "r").close()
        val callback = checkNotNull(opener.callback)

        assertThrows(ErrnoException::class.java) { callback.onRead(-1L, 10, ByteArray(10)) }
    }

    @Test
    fun `releasing the descriptor closes the channel, once`() = runTest {
        val uri = Uri.parse(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)
        val opener = CapturingOpener()

        endpoint(opener).open(uri, "r").close()
        assertEquals(1, tracker.opened)
        assertEquals(0, tracker.closed)

        checkNotNull(opener.callback).onRelease()
        checkNotNull(opener.callback).onRelease()

        assertEquals(1, tracker.closed)
    }

    @Test
    fun `a proxy that cannot be made closes the channel`() = runTest {
        val uri = Uri.parse(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)

        assertThrows(FileNotFoundException::class.java) {
            endpoint(CapturingOpener(fail = true)).open(uri, "r")
        }

        assertEquals(1, tracker.opened)
        assertEquals(1, tracker.closed)
    }

    // --- bounded open channels

    @Test
    fun `one token cannot hold more than its share of open channels`() = runTest {
        val capped = TokenGatedVaultShareSource(store, source, 2, 10)
        val token = tokenOf(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)
        val other = tokenOf(grantOne(h.givenSecured(2, randomBytes(2_000, 2))).uri)

        val first = capped.open(token)
        capped.open(token)
        val refused = assertThrows(FileNotFoundException::class.java) { capped.open(token) }
        assertEquals(notFound().message, refused.message)
        // Another token is not affected.
        capped.open(other).close()

        first.close()
        first.close()
        capped.open(token).close()
        assertEquals(1, capped.openChannels)
    }

    @Test
    fun `all tokens together cannot exceed the global bound`() = runTest {
        val capped = TokenGatedVaultShareSource(store, source, 5, 3)
        val id = h.givenSecured(1, randomBytes(2_000, 1))
        val tokens = (1..4).map { tokenOf(grantOne(id).uri) }

        val open = tokens.take(3).map { capped.open(it) }
        assertThrows(FileNotFoundException::class.java) { capped.open(tokens[3]) }

        open[1].close()
        capped.open(tokens[3]).close()
    }

    @Test
    fun `a failed open does not keep a slot`() = runTest {
        val capped = TokenGatedVaultShareSource(store, source, 2, 2)
        val id = h.givenSecured(1, randomBytes(2_000, 1))
        val token = tokenOf(grantOne(id).uri)
        h.storage.delete(checkNotNull(h.dao.item(id)).fileName)

        repeat(6) {
            assertThrows(FileNotFoundException::class.java) { capped.open(token) }
        }

        assertEquals(0, capped.openChannels)
    }

    @Test
    fun `releasing the descriptor frees the slot, also after a failed proxy`() = runTest {
        val capped = TokenGatedVaultShareSource(store, source, 1, 1)
        val uri = Uri.parse(grantOne(h.givenSecured(1, randomBytes(2_000, 1))).uri)
        val opener = CapturingOpener()
        val endpoint = VaultShareEndpoint(capped, opener)

        endpoint.open(uri, "r").close()
        assertThrows(FileNotFoundException::class.java) { endpoint.open(uri, "r") }
        checkNotNull(opener.callback).onRelease()
        assertEquals(0, capped.openChannels)

        assertThrows(FileNotFoundException::class.java) {
            VaultShareEndpoint(capped, CapturingOpener(fail = true)).open(uri, "r")
        }
        assertEquals(0, capped.openChannels)
        endpoint.open(uri, "r").close()
    }

    // --- nothing decrypted on disk

    @Test
    fun `sharing and reading writes no plaintext anywhere`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val marker = randomBytes(64, 99)
        val bytes = randomBytes(8_000, 7) + marker + randomBytes(5_000, 8)
        val id = h.givenSecured(1, bytes)
        val uri = Uri.parse(grantOne(id).uri)
        val opener = CapturingOpener()
        val endpoint = endpoint(opener)
        endpoint.query(uri, null)?.close()
        endpoint.open(uri, "r").close()
        shareSource.open(tokenOf(uri.toString())).use { assertArrayEquals(bytes, it.readFully()) }
        checkNotNull(opener.callback).onRead(0L, 100, ByteArray(100))

        val needle = String(marker, Charsets.ISO_8859_1)
        val roots = listOf(tmp.root, context.cacheDir, context.filesDir, context.noBackupFilesDir)
        val hits = roots.flatMap { it.walkTopDown().filter(File::isFile).toList() }
            .filter { String(it.readBytes(), Charsets.ISO_8859_1).contains(needle) }

        assertEquals(emptyList<File>(), hits)
    }
}
