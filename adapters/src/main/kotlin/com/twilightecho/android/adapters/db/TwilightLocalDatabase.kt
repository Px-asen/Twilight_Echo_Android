package com.twilightecho.android.adapters.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TrackEntity::class,
        TrackFtsEntity::class,
        FolderEntity::class,
        PlayStatsEntity::class,
        ReplayGainCacheEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class TwilightLocalDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun folderDao(): FolderDao
    abstract fun playStatsDao(): PlayStatsDao
    abstract fun replayGainCacheDao(): ReplayGainCacheDao

    companion object {
        const val DB_NAME = "twilight_local_library.db"

        fun create(context: Context): TwilightLocalDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                TwilightLocalDatabase::class.java,
                DB_NAME
            ).build()

        fun createInMemory(context: Context): TwilightLocalDatabase =
            Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                TwilightLocalDatabase::class.java
            ).allowMainThreadQueries().build()
    }
}
