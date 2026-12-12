package party.biatch.shiyi.data

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import party.biatch.shiyi.data.db.*
import party.biatch.shiyi.domain.*

class RoomMemoryStore(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) : MemoryStore {
    private val memories = db.memoryDao()
    private val vectors = db.vectorDao()
    private val events = db.eventDao()
    private data class CachedMatrix(val revision: Long, val matrix: VectorMatrix)
    private val matrices = mutableMapOf<String, CachedMatrix>()

    override fun observeActive() = memories.observeActive().map { rows -> rows.map { it.toDomain() } }
    override fun observeReplacedIds() = memories.observeReplacedIds().map { it.toSet() }
    override suspend fun get(id: Long) = memories.get(id)?.toDomain()
    override suspend fun activeCount() = memories.activeCount()

    override suspend fun history(id: Long): List<Memory> = db.withTransaction {
        val result = mutableListOf<Memory>()
        val visited = mutableSetOf(id)
        suspend fun visit(current: Long) {
            for (old in memories.predecessors(current)) {
                if (visited.add(old.id)) {
                    result += old.toDomain()
                    visit(old.id)
                }
            }
        }
        visit(id)
        result
    }

    private suspend fun insert(content: String, category: MemoryCategory, sourceMessageId: Long?,
        vector: FloatArray, modelId: String, pinned: Boolean = false): Long {
        val now = clock()
        val id = memories.insert(MemoryEntity(content = content, category = category.name,
            createdAt = now, updatedAt = now, sourceMessageId = sourceMessageId, pinned = pinned))
        saveVector(id, vector, modelId)
        return id
    }

    private suspend fun saveVector(id: Long, vector: FloatArray, modelId: String) {
        require(vector.isNotEmpty()) { "向量不能为空" }
        require(modelId.isNotBlank()) { "向量模型不能为空" }
        val dimension = vectors.dimension(modelId)
        require(dimension == null || dimension == vector.size) { "同一模型的向量维度不一致" }
        vectors.put(VectorEntity(id, modelId, vector.size, VectorCodec.encode(VectorCodec.l2normalize(vector))))
    }

    override suspend fun add(content: String, category: MemoryCategory, sourceMessageId: Long?,
        vector: FloatArray, modelId: String) = db.write { insert(content, category, sourceMessageId, vector, modelId) }

    override suspend fun supersede(oldId: Long, content: String, category: MemoryCategory,
        sourceMessageId: Long?, vector: FloatArray, modelId: String): Long = db.write {
        val old = requireNotNull(memories.get(oldId)) { "要更新的记忆不存在" }
        require(old.active) { "只能更新有效记忆" }
        val id = insert(content, category, sourceMessageId, vector, modelId, old.pinned)
        memories.update(old.copy(active = false, supersededBy = id, updatedAt = clock()))
        id
    }

    override suspend fun deactivate(id: Long) = db.write {
        memories.get(id)?.let { memories.update(it.copy(active = false, updatedAt = clock())) }
        Unit
    }

    override suspend fun hardDelete(id: Long) = db.write { memories.delete(id) }

    override suspend fun restore(id: Long) = db.write {
        memories.get(id)?.let { memories.update(it.copy(active = true, supersededBy = null, updatedAt = clock())) }
        Unit
    }

    override suspend fun setPinned(id: Long, pinned: Boolean) = db.write {
        memories.get(id)?.let { memories.update(it.copy(pinned = pinned, updatedAt = clock())) }
        Unit
    }

    override suspend fun editContent(id: Long, content: String, category: MemoryCategory,
        vector: FloatArray, modelId: String) = db.write {
        val memory = requireNotNull(memories.get(id)) { "要编辑的记忆不存在" }
        memories.update(memory.copy(content = content, category = category.name, updatedAt = clock()))
        // Content changed: embeddings from every other model are now stale.
        vectors.deleteFor(id)
        saveVector(id, vector, modelId)
    }

    override suspend fun searchByVector(query: FloatArray, modelId: String, limit: Int): List<RetrievedMemory> {
        if (limit <= 0) return emptyList()
        return db.memoryMutex.withLock {
            val matrix = matrices[modelId]?.takeIf { it.revision == db.memoryRevision }?.matrix ?: run {
                val rows = vectors.active(modelId)
                val dimension = rows.firstOrNull()?.dim ?: 0
                require(rows.all { it.dim == dimension }) { "模型向量维度不一致" }
                val values = FloatArray(Math.multiplyExact(rows.size, dimension))
                rows.forEachIndexed { index, row ->
                    val decoded = VectorCodec.decode(row.vector)
                    require(decoded.size == dimension) { "向量数据长度不一致" }
                    decoded.copyInto(values, index * dimension)
                }
                VectorMatrix(rows.map { it.memoryId }.toLongArray(), dimension, values).also {
                    matrices[modelId] = CachedMatrix(db.memoryRevision, it)
                }
            }
            matrix.topK(VectorCodec.l2normalize(query), limit).mapNotNull { (id, score) ->
                memories.get(id)?.takeIf { it.active }?.let { RetrievedMemory(it.toDomain(), score) }
            }
        }
    }

    override suspend fun searchByKeyword(query: String, limit: Int): List<Memory> {
        if (limit <= 0) return emptyList()
        val tokens = KeywordSearch.tokens(query)
        if (tokens.candidates.isEmpty()) return emptyList()
        // Stay below SQLite's bind-variable limit even for long queries.
        val candidates = tokens.candidates.chunked(400).flatMap { chunk ->
            val predicates = chunk.joinToString(" OR ") { "content LIKE ? ESCAPE '\\'" }
            val sql = SimpleSQLiteQuery("SELECT * FROM memories WHERE active = 1 AND ($predicates)",
                chunk.map(KeywordSearch::likePattern).toTypedArray())
            memories.keywordCandidates(sql)
        }.distinctBy { it.id }
        return candidates.sortedWith(
            compareByDescending<MemoryEntity> { KeywordSearch.score(it.content, tokens) }
                .thenByDescending { KeywordSearch.singleScore(it.content, tokens) }
                .thenByDescending { it.updatedAt }.thenByDescending { it.id }
        ).take(limit).map { it.toDomain() }
    }

    override suspend fun missingVectors(modelId: String, limit: Int) =
        if (limit <= 0) emptyList() else memories.missingVectors(modelId, limit).map { it.toDomain() }

    override suspend fun putVector(memoryId: Long, vector: FloatArray, modelId: String) =
        db.write { saveVector(memoryId, vector, modelId) }

    override fun observeUpcomingEvents(fromMillis: Long) = events.observeUpcoming(fromMillis)
        .map { rows -> rows.map { it.toDomain() } }

    override suspend fun addEvent(event: MemoryEvent) = db.write { events.insert(EventEntity.from(event)) }
    override suspend fun eventsBetween(fromMillis: Long, toMillis: Long) =
        events.between(fromMillis, toMillis).map { it.toDomain() }
    override suspend fun deleteEvent(id: Long) = db.write { events.delete(id) }
    override suspend fun getEvent(id: Long) = events.get(id)?.toDomain()
    override suspend fun eventsOf(memoryId: Long) = events.ofMemory(memoryId).map { it.toDomain() }
    override suspend fun updateEvent(event: MemoryEvent) = db.write { events.update(EventEntity.from(event)) }
    override suspend fun activeUpcomingEvents() = events.activeUpcoming().map { it.toDomain() }
    /**
     * 0.4.1 之前更新记忆时如果没带时间，日程留在被取代的旧记忆名下，0.4.0 起就从日程页消失了。
     * 把这些事件复制给取代链末端仍有效、且自己没有任何事件的记忆；返回补回的事件数。只需执行一次。
     */
    suspend fun carryOverSupersededEvents(nowMillis: Long): Int = db.write {
        var carried = 0
        for ((oldId, rows) in events.ofSuperseded().groupBy { it.memoryId }) {
            val visited = mutableSetOf(oldId)
            var head = memories.get(oldId) ?: continue
            while (true) {
                val next = head.supersededBy ?: break
                if (!visited.add(next)) break
                head = memories.get(next) ?: break
            }
            if (!head.active || head.supersededBy != null || events.ofMemory(head.id).isNotEmpty()) continue
            rows.filter { it.repeatRule != EventRepeat.NONE.name || it.startAt >= nowMillis }.forEach {
                events.insert(it.copy(id = 0, memoryId = head.id))
                carried++
            }
        }
        carried
    }

    override fun observeActiveUpcomingEvents() = events.observeActiveUpcoming().map { rows -> rows.map { it.toDomain() } }
}
