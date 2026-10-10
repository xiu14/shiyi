package party.biatch.shiyi.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Database(entities = [MessageEntity::class, MemoryEntity::class, VectorEntity::class,
    EventEntity::class], version = 2, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun vectorDao(): VectorDao
    abstract fun eventDao(): EventDao
    abstract fun messageDao(): MessageDao

    // Shared with backup import so every repository instance sees cache invalidation.
    internal val memoryMutex = Mutex()
    internal var memoryRevision = 0L
        private set

    internal suspend fun <T> write(block: suspend () -> T): T = memoryMutex.withLock {
        try {
            withTransaction(block)
        } finally {
            // Invalidate even if cancellation happens as the transaction finishes.
            memoryRevision++
        }
    }

    companion object {
        fun build(context: Context): AppDatabase = Room.databaseBuilder(
            context.applicationContext, AppDatabase::class.java, "shiyi.db")
            .addMigrations(*Migrations.ALL).build()
    }
}
