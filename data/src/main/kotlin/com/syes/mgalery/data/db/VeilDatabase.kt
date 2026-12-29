package com.syes.mgalery.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MediaEntity::class,
        FavoriteEntity::class,
        TrashLogEntity::class,
        TagEntity::class,
        MediaTagEntity::class,
        CarriedTagEntity::class,
        VaultItemEntity::class,
        VaultJobEntity::class,
        VaultSequenceEntity::class,
    ],
    version = 8,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3, spec = VeilDatabase.FingerprintMigration::class),
        AutoMigration(from = 3, to = 4, spec = VeilDatabase.TagsMigration::class),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
    ],
)
abstract class VeilDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    abstract fun vaultDao(): VaultDao

    abstract fun trashDao(): TrashDao

    abstract fun tagDao(): TagDao

    /** Fills the v3 columns for rows indexed before: fingerprints, and logged trash expiries. */
    class FingerprintMigration : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL("UPDATE media SET fingerprint = $FINGERPRINT_SQL")
            db.execSQL(
                "UPDATE trash_log SET dateExpires = " +
                    "(SELECT m.dateExpires FROM media m WHERE m.id = trash_log.mediaId)",
            )
        }
    }

    /** The built-in "Private" tag exists from the first run (spec §3.3), upgrades included. */
    class TagsMigration : AutoMigrationSpec {
        override fun onPostMigrate(db: SupportSQLiteDatabase) {
            db.execSQL(SEED_PRIVATE_TAG_SQL)
        }
    }

    /** Every builder adds this: a fresh database gets the built-in tag too. */
    object SeedCallback : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            db.execSQL(SEED_PRIVATE_TAG_SQL)
        }
    }

    private companion object {
        // Tag.PRIVATE_ID and TagNamePolicy.BUILT_IN_PRIVATE_NAME (TagDaoTest checks they match).
        const val SEED_PRIVATE_TAG_SQL =
            "INSERT OR IGNORE INTO tags (id, name, isPrivate, isBuiltIn) " +
                "VALUES (1, 'Private', 1, 1)"
    }
}
