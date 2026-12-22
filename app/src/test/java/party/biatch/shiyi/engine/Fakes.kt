package party.biatch.shiyi.engine

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import party.biatch.shiyi.domain.*

internal class FakeChatProvider : ChatProvider {
    var analysis = """{"intent":"ask"}"""
    var chunks = listOf("用户的记录[1]。")
    var completeError: ProviderException? = null
    var streamError: ProviderException? = null
    val completeRequests = mutableListOf<ChatRequest>()
    val streamRequests = mutableListOf<ChatRequest>()
    override suspend fun listModels() = listOf("测试模型")
    override suspend fun complete(request: ChatRequest): String {
        completeRequests += request
        completeError?.let { throw it }
        return analysis
    }
    override fun stream(request: ChatRequest): Flow<String> = flow {
        streamRequests += request
        chunks.forEach { emit(it) }
        streamError?.let { throw it }
    }
}

internal class FakeEmbedding : EmbeddingProvider {
    override val modelId = "测试向量模型"
    val queries = mutableListOf<String>()
    val documents = mutableListOf<List<String>>()
    var queryError: ProviderException? = null
    var documentError: ProviderException? = null
    var documentVectors: List<FloatArray>? = null
    override suspend fun embedDocuments(texts: List<String>): List<FloatArray> {
        documents += texts
        documentError?.let { throw it }
        return documentVectors ?: texts.map { floatArrayOf(1f, 0f) }
    }
    override suspend fun embedQuery(text: String): FloatArray {
        queries += text
        queryError?.let { throw it }
        return floatArrayOf(1f, 0f)
    }
}

internal class FakeRerank : RerankProvider {
    var hits: List<RerankHit>? = null
    var error: ProviderException? = null
    val calls = mutableListOf<Pair<String, List<String>>>()
    override suspend fun rerank(query: String, documents: List<String>, topN: Int?): List<RerankHit> {
        calls += query to documents
        error?.let { throw it }
        return hits ?: documents.indices.map { RerankHit(it, 0.8 - it * 0.01) }
    }
}

internal class InMemoryMemoryStore : MemoryStore {
    val rows = linkedMapOf<Long, Memory>()
    val events = linkedMapOf<Long, MemoryEvent>()
    val vectors = linkedMapOf<Long, Pair<String, FloatArray>>()
    val vectorSearches = mutableListOf<Pair<String, Int>>()
    val keywordSearches = mutableListOf<Pair<String, Int>>()
    val superseded = mutableListOf<Pair<Long, Long>>()
    val hardDeleted = mutableListOf<Long>()
    val restored = mutableListOf<Long>()
    val eventRanges = mutableListOf<Pair<Long, Long>>()
    var vectorResults: List<RetrievedMemory>? = null
    var keywordResults: List<Memory>? = null
    private var nextId = 1L
    private var nextEventId = 1L

    fun seed(content: String = "用户对青霉素过敏。", category: MemoryCategory = MemoryCategory.HEALTH): Memory {
        val memory = Memory(nextId++, content, category, 0, 0, false, true, null, null)
        rows[memory.id] = memory
        return memory
    }
    override fun observeActive() = flowOf(rows.values.filter { it.active })
    override fun observeReplacedIds() = flowOf(rows.values.mapNotNull { it.supersededBy }.toSet())
    override suspend fun history(id: Long): List<Memory> = rows.values.filter { it.supersededBy == id }
    override suspend fun get(id: Long) = rows[id]
    override suspend fun activeCount() = rows.values.count { it.active }
    override suspend fun add(content: String, category: MemoryCategory, sourceMessageId: Long?, vector: FloatArray, modelId: String): Long {
        val memory = seed(content, category).copy(sourceMessageId = sourceMessageId)
        rows[memory.id] = memory
        vectors[memory.id] = modelId to vector
        return memory.id
    }
    override suspend fun supersede(oldId: Long, content: String, category: MemoryCategory, sourceMessageId: Long?, vector: FloatArray, modelId: String): Long {
        val id = add(content, category, sourceMessageId, vector, modelId)
        rows[oldId] = rows.getValue(oldId).copy(active = false, supersededBy = id)
        superseded += oldId to id
        return id
    }
    override suspend fun deactivate(id: Long) { rows[id] = rows.getValue(id).copy(active = false) }
    override suspend fun hardDelete(id: Long) {
        hardDeleted += id
        rows.remove(id)
        vectors.remove(id)
        events.entries.removeAll { it.value.memoryId == id }
    }
    override suspend fun restore(id: Long) {
        restored += id
        rows[id] = rows.getValue(id).copy(active = true, supersededBy = null)
    }
    override suspend fun setPinned(id: Long, pinned: Boolean) { rows[id] = rows.getValue(id).copy(pinned = pinned) }
    override suspend fun editContent(id: Long, content: String, category: MemoryCategory, vector: FloatArray, modelId: String) {
        rows[id] = rows.getValue(id).copy(content = content, category = category)
        vectors[id] = modelId to vector
    }
    override suspend fun searchByVector(query: FloatArray, modelId: String, limit: Int): List<RetrievedMemory> {
        vectorSearches += modelId to limit
        return (vectorResults ?: rows.values.filter { it.active }.map { RetrievedMemory(it, 0.7) }).take(limit)
    }
    override suspend fun searchByKeyword(query: String, limit: Int): List<Memory> {
        keywordSearches += query to limit
        return (keywordResults ?: rows.values.filter { it.active }).take(limit)
    }
    override suspend fun missingVectors(modelId: String, limit: Int) = rows.values.filter { vectors[it.id]?.first != modelId }.take(limit)
    override suspend fun putVector(memoryId: Long, vector: FloatArray, modelId: String) { vectors[memoryId] = modelId to vector }
    override fun observeUpcomingEvents(fromMillis: Long) = flowOf(events.values.filter { it.startAt >= fromMillis || it.allDay && it.startAt > fromMillis - 86_400_000 })
    override suspend fun addEvent(event: MemoryEvent): Long {
        val id = nextEventId++
        events[id] = event.copy(id = id)
        return id
    }
    override suspend fun eventsBetween(fromMillis: Long, toMillis: Long): List<MemoryEvent> {
        eventRanges += fromMillis to toMillis
        return events.values.filter { it.startAt >= fromMillis && it.startAt < toMillis }
    }
    override suspend fun deleteEvent(id: Long) { events[id]?.let { events[id] = it.copy(status = EventStatus.CANCELLED) } }
    override suspend fun getEvent(id: Long) = events[id]
    override suspend fun eventsOf(memoryId: Long) = events.values.filter { it.memoryId == memoryId }
    override suspend fun updateEvent(event: MemoryEvent) { events[event.id] = event }
    override suspend fun activeUpcomingEvents() = events.values.filter { it.status == EventStatus.UPCOMING && rows[it.memoryId]?.active == true }
    override fun observeActiveUpcomingEvents() = flowOf(events.values.toList())
}

internal class InMemoryMessageStore : MessageStore {
    val rows = linkedMapOf<Long, ChatMessage>()
    val updates = mutableListOf<ChatMessage>()
    private var nextId = 1L
    override fun observeAll() = flowOf(rows.values.toList())
    override suspend fun recent(limit: Int) = rows.values.toList().takeLast(limit)
    override suspend fun add(role: Role, content: String, meta: MessageMeta): Long {
        val id = nextId++
        rows[id] = ChatMessage(id, role, content, id, meta)
        return id
    }
    override suspend fun update(id: Long, content: String, meta: MessageMeta) {
        rows[id] = rows.getValue(id).copy(content = content, meta = meta)
        updates += rows.getValue(id)
    }
    override suspend fun get(id: Long) = rows[id]
    override fun observeLatest(limit: Int) = flowOf(rows.values.toList().takeLast(limit))
    override fun observeCount() = flowOf(rows.size)
    override suspend fun search(query: String, limit: Int) = rows.values.filter { it.content.contains(query) }.reversed().take(limit)
    override suspend fun countFrom(id: Long) = rows.values.count { it.id >= id }
    override suspend fun clear() { rows.clear() }
    fun assistant() = rows.values.last { it.role == Role.ASSISTANT }
}

internal class FakeSettings : SettingsRepository {
    override val settings = MutableStateFlow(AppSettings(chatModel = "测试模型", retrieval = Retrieval.CLOUD))
    override suspend fun current() = settings.value
    override suspend fun update(transform: (AppSettings) -> AppSettings) { settings.value = transform(settings.value) }
    override suspend fun chatKey(): String? = null
    override suspend fun setChatKey(key: String) = Unit
    override suspend fun siliconKey(): String? = null
    override suspend fun setSiliconKey(key: String) = Unit
}

internal class FakeReminders : ReminderScheduler {
    val scheduled = mutableListOf<MemoryEvent>()
    val cancelled = mutableListOf<Long>()
    override fun schedule(event: MemoryEvent) { scheduled += event }
    override fun cancel(eventId: Long) { cancelled += eventId }
}
