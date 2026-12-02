package com.example.llamacppondevice.rag.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import java.util.concurrent.ConcurrentHashMap

/**
 * RAG 데이터베이스
 * 문서 청크와 임베딩 벡터 저장
 */
@Database(
    entities = [DocumentChunk::class],
    version = 1,
    exportSchema = false
)
abstract class RagDatabase : RoomDatabase() {

    abstract fun chunkDao(): ChunkDao

    companion object {
        private const val USER_DB_NAME = "rag_database"
        private const val SEED_DB_NAME = "rag_seed_database"
        private val INSTANCES = ConcurrentHashMap<String, RagDatabase>()

        fun getDatabase(context: Context): RagDatabase {
            return getDatabase(context, USER_DB_NAME)
        }

        fun getUserDatabase(context: Context): RagDatabase {
            return getDatabase(context, USER_DB_NAME)
        }

        fun getSeedDatabase(context: Context): RagDatabase {
            return getDatabase(context, SEED_DB_NAME)
        }

        private fun getDatabase(context: Context, name: String): RagDatabase {
            val existing = INSTANCES[name]
            if (existing != null) {
                return existing
            }
            return synchronized(this) {
                val recheck = INSTANCES[name]
                if (recheck != null) {
                    return@synchronized recheck
                }
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    RagDatabase::class.java,
                    name
                )
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCES[name] = instance
                instance
            }
        }
    }
}
