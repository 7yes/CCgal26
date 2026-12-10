package com.syes.mgalery.data.testing

import com.syes.mgalery.data.sync.MediaRow
import com.syes.mgalery.data.sync.MediaStoreSource
import com.syes.mgalery.data.sync.SyncState
import com.syes.mgalery.data.sync.SyncStateStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** MediaStore in memory: [add] replaces a row with the same ID, [selected] simulates partial access. */
class FakeMediaStoreSource : MediaStoreSource {
    val mounted = mutableMapOf(PRIMARY to "v1")
    var selected: Set<Long>? = null
    var skippedInScan: Set<Long> = emptySet()
    var failIds = false
    var failScanIds = false
    val scans = mutableListOf<Pair<String, Long?>>()
    val scannedIds = mutableListOf<Collection<Long>>()
    private val rows = linkedMapOf<Long, MediaRow>()

    fun add(vararg added: MediaRow) = added.forEach { rows[it.id] = it }

    fun remove(id: Long) {
        rows.remove(id)
    }

    private fun visible(volume: String) =
        rows.values.filter { it.volumeName == volume && selected?.contains(it.id) != false }

    override fun volumes(): Map<String, String> = mounted.toMap()

    override suspend fun scan(
        volume: String,
        sinceGeneration: Long?,
        onBatch: suspend (List<MediaRow>) -> Unit,
    ) {
        scans += volume to sinceGeneration
        visible(volume)
            .filter { it.id !in skippedInScan }
            .filter { sinceGeneration == null || it.generation > sinceGeneration }
            .chunked(2)
            .forEach { onBatch(it) }
    }

    override fun generation(volume: String): Long =
        rows.values.filter { it.volumeName == volume }.maxOfOrNull { it.generation } ?: 0L

    override suspend fun scanIds(
        volume: String,
        ids: Collection<Long>,
        onBatch: suspend (List<MediaRow>) -> Unit,
    ) {
        check(!failScanIds) { "scanIds failed" }
        scannedIds += ids
        val wanted = visible(volume).filter { it.id in ids }
        if (wanted.isNotEmpty()) onBatch(wanted)
    }

    override fun ids(volume: String): Set<Long> {
        check(!failIds) { "ids failed" }
        return visible(volume).map { it.id }.toSet()
    }

    override fun changes(): Flow<Unit> = emptyFlow()
}

class InMemorySyncStateStore : SyncStateStore {
    var state = SyncState(access = null, cursors = emptyMap())

    override suspend fun read(): SyncState = state

    override suspend fun write(state: SyncState) {
        this.state = state
    }
}
