package com.example.lrecconverter.persistence.room

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [AttemptEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class LrecDatabase : RoomDatabase() {
    abstract fun attemptDao(): AttemptDao

    companion object {
        private const val DB_NAME = "lrec_converter_attempts.db"

        /**
         * Must be called off the main thread (lazy construction on background executor).
         * No destructive migrations are configured.
         */
        fun create(context: Context): LrecDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                LrecDatabase::class.java,
                DB_NAME,
            ).build()
    }
}
