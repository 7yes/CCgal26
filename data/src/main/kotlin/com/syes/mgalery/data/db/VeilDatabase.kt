package com.syes.mgalery.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [MediaEntity::class, FavoriteEntity::class], version = 1, exportSchema = true)
abstract class VeilDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
}
