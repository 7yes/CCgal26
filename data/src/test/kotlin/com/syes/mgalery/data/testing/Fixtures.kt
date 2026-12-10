package com.syes.mgalery.data.testing

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.data.db.VeilDatabase
import com.syes.mgalery.data.sync.MediaRow

const val PRIMARY = "external_primary"

fun inMemoryDatabase(): VeilDatabase = Room.inMemoryDatabaseBuilder(
    ApplicationProvider.getApplicationContext<Context>(),
    VeilDatabase::class.java,
)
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
