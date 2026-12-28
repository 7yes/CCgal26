package com.syes.mgalery.data.vault

import java.io.File
import java.io.IOException
import java.security.SecureRandom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultStorageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 10_000_000_000L
    private var space = Long.MAX_VALUE
    private val random = ScriptedRandom()
    private val grace = 1_000L

    private val root: File by lazy { File(tmp.root, "vault") }
    private val storage: VaultStorage by lazy {
        VaultStorage(root, clock = { now }, usableSpace = { space }, random = random)
    }

    private class ScriptedRandom : SecureRandom() {
        val queue = ArrayDeque<ByteArray>()

        override fun nextBytes(bytes: ByteArray) {
            val next = queue.removeFirstOrNull()
            if (next != null) next.copyInto(bytes) else super.nextBytes(bytes)
        }
    }

    private fun name(c: Char) = c.toString().repeat(32)

    private fun put(dir: String, fileName: String, age: Long = 0L, content: String = "x"): File {
        val f = File(File(root, dir).apply { mkdirs() }, fileName)
        f.writeText(content)
        f.setLastModified(now - age)
        return f
    }

    // ---- names ----

    @Test
    fun newName_is32LowercaseHex() {
        val n = storage.newName()
        assertTrue(n, Regex("[0-9a-f]{32}").matches(n))
    }

    @Test
    fun newName_isUniqueOverManyCalls() {
        val names = (1..2000).map { storage.newName() }.toSet()
        assertEquals(2000, names.size)
    }

    @Test
    fun newName_retriesOnCollisionWithItemOrThumb() {
        put("items", name('a'))
        put("thumbs", name('b'))
        random.queue.add(ByteArray(16) { 0xaa.toByte() })
        random.queue.add(ByteArray(16) { 0xbb.toByte() })
        random.queue.add(ByteArray(16) { 0xcc.toByte() })
        assertEquals(name('c'), storage.newName())
    }

    @Test
    fun nameValidation_rejectsBadNames() {
        listOf("../x", "a/b", name('A'), "abc", "", name('a') + "0", "..", name('g'))
            .forEach { bad ->
                assertThrows(bad, IllegalArgumentException::class.java) { storage.itemFile(bad) }
                assertThrows(bad, IllegalArgumentException::class.java) { storage.thumbFile(bad) }
                assertThrows(bad, IllegalArgumentException::class.java) { storage.delete(bad) }
            }
    }

    // ---- layout ----

    @Test
    fun layout_paths() {
        val n = name('1')
        assertEquals(File(root, "items/$n"), storage.itemFile(n))
        assertEquals(File(root, "thumbs/$n"), storage.thumbFile(n))
    }

    @Test
    fun newTmpFile_isInsideTmpAndNotCreated() {
        val f = storage.newTmpFile()
        assertEquals(File(root, "tmp").canonicalFile, f.canonicalFile.parentFile)
        assertTrue(f.parentFile!!.isDirectory)
        assertFalse(f.exists())
        assertFalse(f.name == storage.newTmpFile().name)
    }

    // ---- commit ----

    @Test
    fun commitItem_movesContentAndRemovesTmp() {
        val t = storage.newTmpFile().also { it.writeText("hello") }
        val n = name('1')
        storage.commitItem(t, n)
        assertFalse(t.exists())
        assertEquals("hello", storage.itemFile(n).readText())
    }

    @Test
    fun commitThumb_movesContent() {
        val t = storage.newTmpFile().also { it.writeText("thumb") }
        val n = name('2')
        storage.commitThumb(t, n)
        assertFalse(t.exists())
        assertEquals("thumb", storage.thumbFile(n).readText())
    }

    @Test
    fun commit_refusesToOverwrite() {
        val n = name('1')
        put("items", n, content = "old")
        val t = storage.newTmpFile().also { it.writeText("new") }
        assertThrows(IOException::class.java) { storage.commitItem(t, n) }
        assertEquals("old", storage.itemFile(n).readText())
        assertEquals("new", t.readText())
    }

    @Test
    fun commit_refusesTmpOutsideTmpDir() {
        val outside = tmp.newFile().also { it.writeText("o") }
        assertThrows(IOException::class.java) { storage.commitItem(outside, name('1')) }
        assertThrows(IOException::class.java) { storage.commitThumb(outside, name('1')) }
        assertTrue(outside.exists())
        assertFalse(storage.itemFile(name('1')).exists())
    }

    @Test
    fun commit_refusesTraversalOutOfTmp() {
        val outside = tmp.newFile().also { it.writeText("o") }
        storage.newTmpFile()
        val sneaky = File(File(root, "tmp"), "../../" + outside.name)
        assertThrows(IOException::class.java) { storage.commitItem(sneaky, name('1')) }
    }

    // ---- delete ----

    @Test
    fun delete_removesItemAndThumb_toleratesMissing() {
        val n = name('1')
        put("items", n)
        put("thumbs", n)
        storage.delete(n)
        assertFalse(storage.itemFile(n).exists())
        assertFalse(storage.thumbFile(n).exists())
        storage.delete(n)
        storage.delete(name('2'))
    }

    // ---- space ----

    @Test
    fun requiredSpace_monotonicAndIncludesReserve() {
        val reserve = 64L * 1024 * 1024
        assertTrue(storage.requiredSpace(0) >= reserve)
        assertTrue(storage.requiredSpace(1) > storage.requiredSpace(0))
        var prev = storage.requiredSpace(0)
        for (s in listOf(1L, 4095, 4096, 4097, 1_000_000, 5_000_000_000L)) {
            val r = storage.requiredSpace(s)
            assertTrue(r >= prev)
            assertTrue(r >= s + reserve)
            prev = r
        }
    }

    @Test
    fun requiredSpace_doesNotOverflow() {
        assertEquals(Long.MAX_VALUE, storage.requiredSpace(Long.MAX_VALUE))
        assertTrue(storage.requiredSpace(Long.MAX_VALUE / 2) > Long.MAX_VALUE / 2)
        assertTrue(storage.requiredSpace(Long.MAX_VALUE - 1) > 0)
    }

    @Test
    fun hasSpaceFor_boundary() {
        val need = storage.requiredSpace(1_000)
        space = need
        assertTrue(storage.hasSpaceFor(1_000))
        space = need - 1
        assertFalse(storage.hasSpaceFor(1_000))
    }

    @Test
    fun hasSpaceFor_usesExistingAncestorWhenRootMissing() {
        val asked = mutableListOf<File>()
        val s = VaultStorage(
            File(tmp.root, "missing/deeper/vault"),
            clock = { now },
            usableSpace = {
                asked.add(it)
                Long.MAX_VALUE
            },
            random = random,
        )
        assertTrue(s.hasSpaceFor(10))
        assertTrue(asked.single().exists())
    }

    // ---- sweep ----

    @Test
    fun sweep_removesOldOrphansKeepsYoungAndKnown() {
        val oldOrphan = name('1')
        val youngOrphan = name('2')
        val known = name('3')
        val oldThumb = name('4')
        val youngThumb = name('5')
        val knownThumb = name('6')
        put("items", oldOrphan, age = grace + 1)
        put("items", youngOrphan, age = grace - 1)
        put("items", known, age = grace * 100)
        put("thumbs", oldThumb, age = grace + 1)
        put("thumbs", youngThumb, age = 0)
        put("thumbs", knownThumb, age = grace * 100)
        put("tmp", "old", age = grace + 1)
        put("tmp", "young", age = 0)

        val r = storage.sweep(setOf(known), setOf(knownThumb), grace)

        assertEquals(VaultStorage.SweepResult(1, 1, 1), r)
        assertFalse(storage.itemFile(oldOrphan).exists())
        assertTrue(storage.itemFile(youngOrphan).exists())
        assertTrue(storage.itemFile(known).exists())
        assertFalse(storage.thumbFile(oldThumb).exists())
        assertTrue(storage.thumbFile(youngThumb).exists())
        assertTrue(storage.thumbFile(knownThumb).exists())
        assertFalse(File(root, "tmp/old").exists())
        assertTrue(File(root, "tmp/young").exists())
    }

    @Test
    fun sweep_junkNamesAreOrphansUnderGraceRule() {
        put("items", "junk.txt", age = grace + 1)
        put("items", "junk2", age = 0)
        val r = storage.sweep(emptySet(), emptySet(), grace)
        assertEquals(1, r.orphanItems)
        assertTrue(File(root, "items/junk2").exists())
    }

    @Test
    fun sweep_ignoresSubdirectories() {
        File(root, "items/sub").mkdirs()
        File(root, "items/sub/f").writeText("x")
        File(root, "items/sub").setLastModified(now - grace * 10)
        File(root, "thumbs/sub").mkdirs()
        val r = storage.sweep(emptySet(), emptySet(), grace)
        assertEquals(VaultStorage.SweepResult(0, 0, 0), r)
        assertTrue(File(root, "items/sub/f").exists())
    }

    @Test
    fun sweep_onMissingRootIsNoop() {
        assertEquals(VaultStorage.SweepResult(0, 0, 0), storage.sweep(emptySet(), emptySet()))
    }

    @Test
    fun sweep_keepsFilesWithUnknownModificationTime() {
        put("items", name('1'), age = grace + 1)
        val unknown = put("items", name('2'))
        // Java reports a stat failure as 0; a real 0 timestamp is indistinguishable, so keep it.
        assertTrue(unknown.setLastModified(0L))
        val r = storage.sweep(emptySet(), emptySet(), grace, allowDeleteAll = true)
        assertEquals(1, r.orphanItems)
        assertTrue(storage.itemFile(name('2')).exists())
    }

    @Test
    fun sweep_keepsFilesFromTheFuture() {
        put("items", name('1'), age = grace + 1)
        put("items", name('2'), age = -5_000)
        val r = storage.sweep(emptySet(), emptySet(), grace)
        assertEquals(1, r.orphanItems)
        assertTrue(storage.itemFile(name('2')).exists())
    }

    @Test
    fun sweep_neverTouchesJournalReferencedTmpFiles() {
        put("tmp", "journaled", age = grace * 1000)
        put("tmp", "stale", age = grace * 1000)
        val r = storage.sweep(emptySet(), emptySet(), grace, knownTmpNames = setOf("journaled"))
        assertEquals(1, r.staleTmp)
        assertTrue(File(root, "tmp/journaled").exists())
        assertFalse(File(root, "tmp/stale").exists())
    }

    @Test
    fun sweep_massDeleteGuardKeepsEverythingAndReportsIt() {
        put("items", name('1'), age = grace + 1)
        put("items", name('2'), age = grace + 1)
        put("thumbs", name('3'), age = grace + 1)
        val r = storage.sweep(emptySet(), emptySet(), grace)
        assertEquals(VaultStorage.SweepResult(0, 0, 0, skippedSuspicious = true), r)
        assertTrue(storage.itemFile(name('1')).exists())
        assertTrue(storage.itemFile(name('2')).exists())
        assertTrue(storage.thumbFile(name('3')).exists())
    }

    @Test
    fun sweep_massDeleteGuardCanBeOverriddenWithProofOfAnEmptyDatabase() {
        put("items", name('1'), age = grace + 1)
        put("thumbs", name('3'), age = grace + 1)
        val r = storage.sweep(emptySet(), emptySet(), grace, allowDeleteAll = true)
        assertEquals(VaultStorage.SweepResult(1, 1, 0), r)
    }

    @Test
    fun sweep_guardDoesNotApplyWhenSomethingIsKnownOrSomethingSurvives() {
        put("items", name('1'), age = grace + 1)
        put("items", name('2'), age = 0)
        put("thumbs", name('3'), age = grace + 1)
        put("thumbs", name('4'), age = grace + 1)
        val r = storage.sweep(emptySet(), setOf(name('4')), grace)
        assertEquals(VaultStorage.SweepResult(1, 1, 0), r)
    }

    @Test
    fun sweep_guardAlsoCoversAKnownSetThatMatchesNothingOnDisk() {
        put("items", name('1'), age = grace + 1)
        put("items", name('2'), age = grace + 1)
        val r = storage.sweep(setOf(name('9')), emptySet(), grace)
        assertEquals(VaultStorage.SweepResult(0, 0, 0, skippedSuspicious = true), r)
        assertTrue(storage.itemFile(name('1')).exists())
        assertTrue(storage.itemFile(name('2')).exists())
        val forced = storage.sweep(setOf(name('9')), emptySet(), grace, allowDeleteAll = true)
        assertEquals(2, forced.orphanItems)
    }

    @Test
    fun sweep_mixedDirectoryStillDeletesItsOrphans() {
        put("items", name('1'), age = grace + 1)
        put("items", name('2'), age = grace + 1)
        put("items", name('3'), age = grace + 1)
        val r = storage.sweep(setOf(name('3')), emptySet(), grace)
        assertEquals(VaultStorage.SweepResult(2, 0, 0), r)
        assertTrue(storage.itemFile(name('3')).exists())
    }

    @Test
    fun commit_restartsTheGracePeriodAtCommitTime() {
        val t = storage.newTmpFile().also {
            it.writeText("x")
            it.setLastModified(now - 1000 * grace)
        }
        val n = name('1')
        storage.commitItem(t, n)
        assertEquals(now, storage.itemFile(n).lastModified() / 1000 * 1000)
        put("items", name('2'), age = grace + 1)
        put("items", name('3'), age = grace + 1)
        val r = storage.sweep(setOf(name('3')), emptySet(), grace)
        assertEquals(1, r.orphanItems)
        assertTrue(storage.itemFile(n).exists())
    }

    @Test
    fun sweep_defaultGraceIs24h() {
        val dayMs = 24L * 60 * 60 * 1000
        put("items", name('1'), age = dayMs + 1)
        put("items", name('2'), age = dayMs - 1000)
        assertEquals(1, storage.sweep(emptySet(), emptySet()).orphanItems)
    }
}
