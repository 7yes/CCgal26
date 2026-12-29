package com.syes.mgalery.data.vault

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.SecureRandom
import javax.inject.Inject

/**
 * On-disk layout and file lifecycle of encrypted vault files:
 * `<root>/items/<name>`, `<root>/thumbs/<name>` and `<root>/tmp/<random>`. It never encrypts; file
 * names are random and unrelated to the item id or original name.
 */
class VaultStorage internal constructor(
    private val root: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val usableSpace: (File) -> Long = File::getUsableSpace,
    private val random: SecureRandom = SecureRandom(),
) {
    // noBackupFilesDir is never backed up or device-transferred by Android (defence in depth on
    // top of the XML exclusions).
    @Inject
    constructor(@ApplicationContext context: Context) :
        this(File(context.noBackupFilesDir, "vault"))

    /** [skippedSuspicious]: a directory was left untouched by the mass-delete guard. */
    data class SweepResult(
        val orphanItems: Int,
        val orphanThumbs: Int,
        val staleTmp: Int,
        val skippedSuspicious: Boolean = false,
    )

    private val itemsDir get() = File(root, ITEMS)
    private val thumbsDir get() = File(root, THUMBS)
    private val tmpDir get() = File(root, TMP)

    /** 128-bit random hex name, free in both items/ and thumbs/. */
    fun newName(): String {
        val bytes = ByteArray(NAME_BYTES)
        while (true) {
            random.nextBytes(bytes)
            val name = bytes.joinToString("") { "%02x".format(it) }
            if (!File(itemsDir, name).exists() && !File(thumbsDir, name).exists()) return name
        }
    }

    fun itemFile(name: String): File = File(itemsDir, requireValid(name))

    fun thumbFile(name: String): File = File(thumbsDir, requireValid(name))

    /** A fresh, not yet created path inside tmp/. */
    fun newTmpFile(): File {
        tmpDir.mkdirs()
        while (true) {
            val bytes = ByteArray(NAME_BYTES)
            random.nextBytes(bytes)
            val f = File(tmpDir, bytes.joinToString("") { "%02x".format(it) })
            if (!f.exists()) return f
        }
    }

    /** A tmp file named in the move journal (`vault_job.tmpNames`). */
    fun tmpFile(name: String): File = File(tmpDir, requireValid(name))

    /** Whether any file exists in items/, thumbs/ or tmp/ (the vault may hold data). */
    fun hasFiles(): Boolean = listOf(itemsDir, thumbsDir, tmpDir).any { dir ->
        dir.listFiles()?.any { it.isFile } == true
    }

    fun commitItem(tmp: File, name: String) = commit(tmp, itemsDir, requireValid(name))

    fun commitThumb(tmp: File, name: String) = commit(tmp, thumbsDir, requireValid(name))

    /** Removes the item and thumbnail files for [name]; missing files are fine. */
    fun delete(name: String) {
        requireValid(name)
        File(itemsDir, name).delete()
        File(thumbsDir, name).delete()
    }

    /** Plaintext plus streaming-AEAD overhead plus a reserve, saturating at Long.MAX_VALUE. */
    fun requiredSpace(plainSize: Long): Long {
        val size = plainSize.coerceAtLeast(0)
        val segments = size / SEGMENT_SIZE + if (size % SEGMENT_SIZE == 0L) 0 else 1
        // segments <= Long.MAX_VALUE / 4096, so segments * 32 cannot overflow.
        val overhead = HEADER_OVERHEAD + segments * SEGMENT_OVERHEAD
        return saturatedAdd(saturatedAdd(size, overhead), RESERVE_BYTES)
    }

    fun hasSpaceFor(plainSize: Long): Boolean {
        var dir: File? = root
        while (dir != null && !dir.exists()) dir = dir.parentFile
        return usableSpace(dir ?: root) >= requiredSpace(plainSize)
    }

    /**
     * Deletes files not known to the database, but only those older than [graceMs]: a move in
     * progress renames a file to its final name before its row is committed. Subdirectories are
     * ignored. A file that cannot be deleted is skipped.
     *
     * Never deleted: files named in the known sets ([knownTmpNames] are the tmp files referenced
     * by the move journal, kept at any age), files whose modification time is unknown (0) or in
     * the future, and, in `items/` and `thumbs/`, anything at all when the sweep would delete
     * EVERY file of a non-empty directory (so none matched the known set: it is empty, wrong or
     * truncated, e.g. after a failed database read). That case is reported through
     * [SweepResult.skippedSuspicious]; pass [allowDeleteAll] = true only with positive proof that
     * the database is legitimately empty.
     *
     * Callers: a vault that is legitimately emptying leaves stray files until [allowDeleteAll] or
     * [delete]. [delete] removes files directly; sweep is only cleanup of leftovers.
     */
    fun sweep(
        knownItemNames: Set<String>,
        knownThumbNames: Set<String>,
        graceMs: Long = DEFAULT_GRACE_MS,
        knownTmpNames: Set<String> = emptySet(),
        allowDeleteAll: Boolean = false,
    ): SweepResult {
        val now = clock()
        val cutoff = now - graceMs
        val guard = !allowDeleteAll
        val items = sweepDir(itemsDir, knownItemNames, now, cutoff, guard)
        val thumbs = sweepDir(thumbsDir, knownThumbNames, now, cutoff, guard)
        val tmp = sweepDir(tmpDir, knownTmpNames, now, cutoff, guardMassDelete = false)
        return SweepResult(
            orphanItems = items.removed,
            orphanThumbs = thumbs.removed,
            staleTmp = tmp.removed,
            skippedSuspicious = items.suspicious || thumbs.suspicious,
        )
    }

    private class DirSweep(val removed: Int, val suspicious: Boolean)

    private fun sweepDir(
        dir: File,
        known: Set<String>,
        now: Long,
        cutoff: Long,
        guardMassDelete: Boolean,
    ): DirSweep {
        val files = dir.listFiles()?.filter { it.isFile } ?: return DirSweep(0, false)
        val doomed = files.filter { f ->
            val modified = f.lastModified()
            f.name !in known && modified != 0L && modified <= now && modified < cutoff
        }
        if (doomed.isEmpty()) return DirSweep(0, false)
        // Every file doomed means none matched the known set: an empty or wrong/truncated set.
        if (guardMassDelete && doomed.size == files.size) {
            return DirSweep(0, true)
        }
        return DirSweep(doomed.count { it.delete() }, false)
    }

    private fun commit(tmp: File, targetDir: File, name: String) {
        val tmpCanonical = tmp.canonicalFile
        if (tmpCanonical.parentFile != tmpDir.canonicalFile) {
            throw IOException("Refusing to commit a file outside the vault tmp directory")
        }
        if (!targetDir.isDirectory && !targetDir.mkdirs() && !targetDir.isDirectory) {
            throw IOException("Cannot create $targetDir")
        }
        val target = File(targetDir, name).toPath()
        val source = tmpCanonical.toPath()
        // tmp/ and the target directory share one filesystem, so this is a rename. Without options
        // it fails (FileAlreadyExistsException) instead of replacing an existing target. Not a hard
        // link and not ATOMIC_MOVE: Android's SELinux policy denies `link` in app storage (device
        // test VaultStackTest), and ATOMIC_MOVE would silently replace. Names are 128-bit random,
        // so a clash is a bug to surface, not a race to handle.
        Files.move(source, target)
        // The move keeps the encryption-time mtime; restart the sweep grace period from the
        // commit, since the database row may follow much later. Best effort.
        File(targetDir, name).setLastModified(clock())
        syncDirectory(targetDir)
    }

    private fun syncDirectory(dir: File) {
        try {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: Exception) {
            // Best effort: not every filesystem allows opening directories.
        }
    }

    private fun requireValid(name: String): String {
        require(NAME_REGEX.matches(name)) { "Invalid vault file name" }
        return name
    }

    private fun saturatedAdd(a: Long, b: Long): Long {
        val r = a + b
        return if (r < 0) Long.MAX_VALUE else r
    }

    private companion object {
        const val ITEMS = "items"
        const val THUMBS = "thumbs"
        const val TMP = "tmp"
        const val NAME_BYTES = 16
        const val SEGMENT_SIZE = 4096L
        const val SEGMENT_OVERHEAD = 32L
        const val HEADER_OVERHEAD = 40L
        const val RESERVE_BYTES = 64L * 1024 * 1024
        const val DEFAULT_GRACE_MS = 24L * 60 * 60 * 1000
        val NAME_REGEX = Regex("[0-9a-f]{32}")
    }
}
