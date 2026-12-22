package party.biatch.shiyi.domain

import kotlinx.coroutines.flow.Flow

/**
 * 对话引擎：一条用户消息进来，产出一串事件。
 * 所有消息与元数据都由引擎持久化到 messages 表，UI 以数据库为准渲染；
 * 事件流只用于驱动「正在思考 / 流式输出」等瞬时状态。
 */
interface ChatEngine {
    fun handle(userText: String): Flow<EngineEvent>

    /**
     * 撤销某条助手消息上的写入：删除新增的记忆、恢复被取代或被删除的旧记忆、取消提醒。
     * 不能撤销时什么都不改，返回原因；成功返回 null。
     */
    suspend fun undo(assistantMessageId: Long): String?
}

sealed interface EngineEvent {
    data class UserSaved(val messageId: Long) : EngineEvent
    /** 正在进行的阶段，用于 UI 显示「正在回忆…」等。 */
    data class Stage(val stage: EngineStage) : EngineEvent
    data class AnswerDelta(val assistantMessageId: Long, val text: String) : EngineEvent
    /** 一轮结束，最终内容已写入数据库。 */
    data class Done(val assistantMessageId: Long) : EngineEvent
    data class Failed(val assistantMessageId: Long?, val message: String) : EngineEvent
}

enum class EngineStage { ANALYZING, RECALLING, ANSWERING, SAVING }

/** 记忆的存取与检索。实现：Room + 内存暴力余弦。 */
interface MemoryStore {
    fun observeActive(): Flow<List<Memory>>

    /** 取代过旧记忆的 active 记忆 id（UI 显示「已更新」）。 */
    fun observeReplacedIds(): Flow<Set<Long>>

    /** 某条记忆的历史版本（被它直接或间接取代的旧记忆），新到旧。 */
    suspend fun history(id: Long): List<Memory>

    suspend fun get(id: Long): Memory?
    suspend fun activeCount(): Int

    /** 新增记忆，同时写入向量；返回新 id。 */
    suspend fun add(content: String, category: MemoryCategory, sourceMessageId: Long?, vector: FloatArray, modelId: String): Long

    /** 用新内容取代旧记忆：旧记忆 active=false、supersededBy=新 id。返回新 id。 */
    suspend fun supersede(oldId: Long, content: String, category: MemoryCategory, sourceMessageId: Long?, vector: FloatArray, modelId: String): Long

    /** 软删除（active=false）。 */
    suspend fun deactivate(id: Long)

    /** 撤销用：彻底删除新增的记忆及其向量与事件。 */
    suspend fun hardDelete(id: Long)

    /** 撤销用：把旧记忆恢复为 active，清除 supersededBy。 */
    suspend fun restore(id: Long)

    suspend fun setPinned(id: Long, pinned: Boolean)
    suspend fun editContent(id: Long, content: String, category: MemoryCategory, vector: FloatArray, modelId: String)

    /** 用当前向量模型做暴力余弦检索，只返回 active 记忆。 */
    suspend fun searchByVector(query: FloatArray, modelId: String, limit: Int): List<RetrievedMemory>

    /** 关键词兜底检索（向量服务不可用时）。 */
    suspend fun searchByKeyword(query: String, limit: Int): List<Memory>

    /** 没有当前模型向量的 active 记忆（用于重建索引）。 */
    suspend fun missingVectors(modelId: String, limit: Int): List<Memory>
    suspend fun putVector(memoryId: Long, vector: FloatArray, modelId: String)

    // 事件
    /** [fromMillis] 之后的日程，含当天的全天日程。 */
    fun observeUpcomingEvents(fromMillis: Long): Flow<List<MemoryEvent>>
    suspend fun addEvent(event: MemoryEvent): Long
    suspend fun eventsBetween(fromMillis: Long, toMillis: Long): List<MemoryEvent>
    /** 用户删除日程：标成 CANCELLED 而不删行，之后更新记忆时才知道别再加回来。 */
    suspend fun deleteEvent(id: Long)
    suspend fun getEvent(id: Long): MemoryEvent?
    /** 某条记忆名下的全部事件（不论状态与记忆是否有效）。 */
    suspend fun eventsOf(memoryId: Long): List<MemoryEvent>
    suspend fun updateEvent(event: MemoryEvent)
    /** 未完成且所属记忆有效的事件：提醒同步、每年重复顺延用。 */
    suspend fun activeUpcomingEvents(): List<MemoryEvent>
    fun observeActiveUpcomingEvents(): Flow<List<MemoryEvent>>
}

/** 对话消息持久化。 */
interface MessageStore {
    fun observeAll(): Flow<List<ChatMessage>>
    /** 最近 [limit] 条，按时间正序；对话页分页加载用。 */
    fun observeLatest(limit: Int): Flow<List<ChatMessage>>
    fun observeCount(): Flow<Int>
    /** 内容包含 [query] 的消息，新到旧。 */
    suspend fun search(query: String, limit: Int): List<ChatMessage>
    /** 这条消息及之后的条数（用于把它加载进对话页的窗口）。 */
    suspend fun countFrom(id: Long): Int
    /** 只清空对话记录，不动记忆库。 */
    suspend fun clear()
    suspend fun recent(limit: Int): List<ChatMessage>
    suspend fun add(role: Role, content: String, meta: MessageMeta = MessageMeta()): Long
    suspend fun update(id: Long, content: String, meta: MessageMeta)
    suspend fun get(id: Long): ChatMessage?
}
