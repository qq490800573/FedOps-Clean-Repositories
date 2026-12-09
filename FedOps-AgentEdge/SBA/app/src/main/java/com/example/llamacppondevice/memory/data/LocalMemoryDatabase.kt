package com.example.llamacppondevice.memory.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [ChatMessageEntity::class],
    version = 1,
    exportSchema = false
)
abstract class LocalMemoryDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatMessageDao

    companion object {
        @Volatile private var INSTANCE: LocalMemoryDatabase? = null

        fun get(context: Context): LocalMemoryDatabase =
            INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    LocalMemoryDatabase::class.java,
                    "local_memory.db"
                ).fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
