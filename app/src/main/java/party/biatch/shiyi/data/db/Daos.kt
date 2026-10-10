package party.biatch.shiyi.data.db

import androidx.room.*
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories WHERE active = 1 ORDER BY pinned DESC, updatedAt DESC, id DESC")
    fun observeActive(): Flow<List<MemoryEntity>>

    @Query("SELECT DISTINCT current.id FROM memories current JOIN memories old ON old.supersededBy = current.id WHERE current.active = 1")
    fun observeReplacedIds(): Flow<List<Long>>

    @Query("SELECT * FROM memories WHERE supersededBy = :id ORDER BY updatedAt DESC, id DESC")
    suspend fun predecessors(id: Long): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE id = :id")
    suspend fun get(id: Long): MemoryEntity?

    @Query("SELECT COUNT(*) FROM memories WHERE active = 1")
    suspend fun activeCount(): Int

    @Insert suspend fun insert(memory: MemoryEntity): Long
    @Update suspend fun update(memory: MemoryEntity)
    @Query("DELETE FROM memories WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM memories") suspend fun clear()
    @Query("SELECT * FROM memories ORDER BY id") suspend fun all(): List<MemoryEntity>

    @RawQuery suspend fun keywordCandidates(query: SupportSQLiteQuery): List<MemoryEntity>

    @Query("SELECT m.* FROM memories m WHERE m.active = 1 AND NOT EXISTS (SELECT 1 FROM memory_vectors v WHERE v.memoryId = m.id AND v.modelId = :modelId) ORDER BY m.id LIMIT :limit")
    suspend fun missingVectors(modelId: String, limit: Int): List<MemoryEntity>
}

@Dao
interface VectorDao {
    @Query("SELECT v.* FROM memory_vectors v JOIN memories m ON m.id = v.memoryId WHERE m.active = 1 AND v.modelId = :modelId ORDER BY v.memoryId")
    suspend fun active(modelId: String): List<VectorEntity>

    @Query("SELECT dim FROM memory_vectors WHERE modelId = :modelId LIMIT 1")
    suspend fun dimension(modelId: String): Int?

    @Upsert suspend fun put(vector: VectorEntity)
    @Query("DELETE FROM memory_vectors WHERE memoryId = :memoryId") suspend fun deleteFor(memoryId: Long)
}

@Dao
interface EventDao {
    @Query("SELECT * FROM events WHERE status = 'UPCOMING' AND startAt >= :fromMillis ORDER BY startAt, id")
    fun observeUpcoming(fromMillis: Long): Flow<List<EventEntity>>

    @Query("SELECT * FROM events WHERE startAt >= :fromMillis AND startAt <= :toMillis ORDER BY startAt, id")
    suspend fun between(fromMillis: Long, toMillis: Long): List<EventEntity>

    @Insert suspend fun insert(event: EventEntity): Long
    @Query("DELETE FROM events WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM events") suspend fun clear()
    @Query("SELECT * FROM events ORDER BY id") suspend fun all(): List<EventEntity>
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages ORDER BY createdAt, id") fun observeAll(): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages ORDER BY createdAt DESC, id DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<MessageEntity>
    @Query("SELECT * FROM messages WHERE id = :id") suspend fun get(id: Long): MessageEntity?
    @Insert suspend fun insert(message: MessageEntity): Long
    @Query("UPDATE messages SET content = :content, metaJson = :metaJson WHERE id = :id")
    suspend fun update(id: Long, content: String, metaJson: String)
    @Query("DELETE FROM messages") suspend fun clear()
    @Query("SELECT * FROM messages ORDER BY id") suspend fun all(): List<MessageEntity>
}
