package com.syes.mgalery.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [MediaEntity::class, FavoriteEntity::class, TrashLogEntity::class],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class VeilDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    abstract fun trashDao(): TrashDao
}
