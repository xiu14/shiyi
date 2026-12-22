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
    /** 日程页用：所属记忆被删除（软删除）或被更新取代后，事件不再显示。全天事件的 startAt 是当天零点，当天内仍要显示。 */
    @Query("SELECT e.* FROM events e JOIN memories m ON m.id = e.memoryId WHERE e.status = 'UPCOMING' AND m.active = 1 AND (e.startAt >= :fromMillis OR (e.allDay = 1 AND e.startAt > :fromMillis - 86400000)) ORDER BY e.startAt, e.id")
    fun observeUpcoming(fromMillis: Long): Flow<List<EventEntity>>

    @Query("SELECT * FROM events WHERE startAt >= :fromMillis AND startAt <= :toMillis ORDER BY startAt, id")
    suspend fun between(fromMillis: Long, toMillis: Long): List<EventEntity>

    @Insert suspend fun insert(event: EventEntity): Long
    @Update suspend fun update(event: EventEntity)
    @Query("SELECT * FROM events WHERE id = :id") suspend fun get(id: Long): EventEntity?
    @Query("SELECT * FROM events WHERE memoryId = :memoryId ORDER BY startAt, id") suspend fun ofMemory(memoryId: Long): List<EventEntity>
    /** 提醒同步用：未完成、且所属记忆仍有效的事件。 */
    @Query("SELECT e.* FROM events e JOIN memories m ON m.id = e.memoryId WHERE e.status = 'UPCOMING' AND m.active = 1 ORDER BY e.startAt, e.id")
    suspend fun activeUpcoming(): List<EventEntity>
    @Query("SELECT e.* FROM events e JOIN memories m ON m.id = e.memoryId WHERE e.status = 'UPCOMING' AND m.active = 1 ORDER BY e.startAt, e.id")
    fun observeActiveUpcoming(): Flow<List<EventEntity>>
    /** 一次性修复用：被更新取代的旧记忆名下未完成的事件，新记忆在前。 */
    @Query("SELECT e.* FROM events e JOIN memories m ON m.id = e.memoryId WHERE m.active = 0 AND m.supersededBy IS NOT NULL AND e.status = 'UPCOMING' ORDER BY m.id DESC, e.startAt, e.id")
    suspend fun ofSuperseded(): List<EventEntity>
    @Query("UPDATE events SET status = 'CANCELLED' WHERE id = :id") suspend fun cancel(id: Long)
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
    @Query("SELECT * FROM (SELECT * FROM messages ORDER BY createdAt DESC, id DESC LIMIT :limit) ORDER BY createdAt, id")
    fun observeLatest(limit: Int): Flow<List<MessageEntity>>
    @Query("SELECT COUNT(*) FROM messages") fun observeCount(): Flow<Int>
    @Query("SELECT * FROM messages WHERE content LIKE '%' || :pattern || '%' ESCAPE '\\' ORDER BY createdAt DESC, id DESC LIMIT :limit")
    suspend fun search(pattern: String, limit: Int): List<MessageEntity>
    @Query("SELECT COUNT(*) FROM messages WHERE createdAt > (SELECT createdAt FROM messages WHERE id = :id) OR (createdAt = (SELECT createdAt FROM messages WHERE id = :id) AND id >= :id)")
    suspend fun countFrom(id: Long): Int
    @Query("SELECT * FROM messages ORDER BY id") suspend fun all(): List<MessageEntity>
}
