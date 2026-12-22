package party.biatch.shiyi.live

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Test
import party.biatch.shiyi.data.VectorCodec
import party.biatch.shiyi.domain.*
import party.biatch.shiyi.engine.DefaultChatEngine
import party.biatch.shiyi.net.Endpoint
import party.biatch.shiyi.net.OpenAiChatProvider
import party.biatch.shiyi.net.SiliconFlowEmbeddingProvider
import party.biatch.shiyi.net.SiliconFlowRerankProvider
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 真实 API 端到端评测：SHIYI_LIVE=1 时运行。
 * 用 eval/dataset.json 的 80 条记忆和 65 个问题走完整引擎流程，再测几个写入场景。
 * 结果写到 eval/results/live-<模型>.md。
 */
class LiveEvalTest {
    private val root = File(System.getProperty("user.dir")).let { if (it.name == "app") it.parentFile else it }
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = ZonedDateTime.of(2026, 10, 10, 19, 30, 0, 0, zone)
    private val model = System.getenv("SHIYI_LIVE_MODEL") ?: "硅基流动/deepseek-ai/DeepSeek-V4-Flash"

    @Test
    fun liveEval() = runBlocking {
        assumeTrue(System.getenv("SHIYI_LIVE") == "1")
        val baseUrl = requireNotNull(System.getenv("SHIYI_LIVE_BASE_URL")) { "设置 SHIYI_LIVE_BASE_URL 为对话服务地址" }
        val chatKey = File("/root/.config/newapi/api-key").readText().trim()
        val siliconKey = File("/root/.config/siliconflow/api-key").readText().trim()
        val settings = LiveSettings(AppSettings(chatBaseUrl = baseUrl, chatModel = model))
        val chat = OpenAiChatProvider({ Endpoint(settings.value.chatBaseUrl, chatKey) })
        val silicon = suspend { Endpoint(settings.value.siliconBaseUrl, siliconKey) }
        val embedding = SiliconFlowEmbeddingProvider(settings.value.embedModel, silicon)
        val rerank = SiliconFlowRerankProvider(settings.value.rerankModel, silicon)
        val store = LiveMemoryStore()
        val messages = LiveMessageStore()
        val engine = DefaultChatEngine(messages, store, chat, { embedding }, { rerank }, settings,
            TimeSource { now }, NoOpReminderScheduler)

        // 种子记忆：直接写库（不经过分析），记录时间分散在过去几个月
        val data = Json.parseToJsonElement(File(root, "eval/dataset.json").readText()).jsonObject
        val seeds = data["memories"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        val keys = seeds.keys.toList()
        val vectors = embedding.embedDocuments(keys.map { seeds.getValue(it) })
        val idOf = mutableMapOf<String, Long>()
        keys.forEachIndexed { i, k ->
            val category = when (k) { "m34", "m35", "m36" -> MemoryCategory.EVENT; else -> MemoryCategory.OTHER }
            idOf[k] = store.seed(seeds.getValue(k), category, vectors[i], embedding.modelId,
                now.minusDays((i * 3L) % 200 + 1).toInstant().toEpochMilli())
        }
        fun at(m: Int, d: Int, h: Int = 0, min: Int = 0) = ZonedDateTime.of(2026, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()
        store.addEvent(MemoryEvent(0, idOf.getValue("m34"), "牙医复诊", "徐汇", at(10, 17, 15), zone.id, false, emptyList(), EventStatus.UPCOMING))
        store.addEvent(MemoryEvent(0, idOf.getValue("m35"), "陈默的婚礼", "深圳", at(10, 25), zone.id, true, emptyList(), EventStatus.UPCOMING))
        store.addEvent(MemoryEvent(0, idOf.getValue("m36"), "飞东京", null, at(11, 8), zone.id, true, emptyList(), EventStatus.UPCOMING))
        val keyOf = idOf.entries.associate { (k, v) -> v to k }

        val report = StringBuilder("# 端到端评测（$model）\n\n当前时间设为 2026-10-10 19:30 周六。\n\n")
        report.append("| # | 类型 | 问题 | 结果 | 耗时 | 引用 | 回答 |\n|---|---|---|---|---|---|---|\n")
        var posPass = 0; var posTotal = 0; var negPass = 0; var negTotal = 0
        val limit = System.getenv("SHIYI_LIVE_LIMIT")?.toIntOrNull() ?: Int.MAX_VALUE
        data["questions"]!!.jsonArray.take(limit).forEachIndexed { i, el ->
            val q = el.jsonObject
            val text = q["q"]!!.jsonPrimitive.content
            val gold = q["gold"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
            val start = System.currentTimeMillis()
            val events = engine.handle(text).toList()
            val ms = System.currentTimeMillis() - start
            val done = events.filterIsInstance<EngineEvent.Done>().firstOrNull()
            val reply = done?.let { messages.get(it.assistantMessageId) }
            val cited = reply?.meta?.citations.orEmpty().mapNotNull { keyOf[it.memoryId] }.toSet()
            val content = reply?.content ?: events.filterIsInstance<EngineEvent.Failed>().firstOrNull()?.message.orEmpty()
            val refused = reply?.meta?.noRecord == true || Regex("没有.{0,12}(记录|信息)").containsMatchIn(content)
            val pass = if (gold.isNotEmpty()) (cited.any { it in gold } && !(reply?.meta?.noRecord ?: true)) else refused
            if (gold.isNotEmpty()) { posTotal++; if (pass) posPass++ } else { negTotal++; if (pass) negPass++ }
            report.append("| ${i + 1} | ${if (gold.isEmpty()) "无记录" else "有记录"} | $text | ${if (pass) "✅" else "❌"} | ${ms / 100 / 10.0}s | ${cited.joinToString(",")} | ${content.replace("\n", " ").replace("|", "／")} |\n")
            println("[$i] ${if (pass) "PASS" else "FAIL"} $text (${ms}ms)")
        }
        report.insert(report.indexOf("| # |"), "**有记录的问题：$posPass / $posTotal 答对并引用正确；无记录的问题：$negPass / $negTotal 正确拒答。**\n\n")

        if (limit < Int.MAX_VALUE) { File(root, "eval/results/live-smoke.md").writeText(report.toString()); return@runBlocking }
        // 写入场景
        report.append("\n## 写入场景\n\n")
        suspend fun say(text: String): ChatMessage? {
            val done = engine.handle(text).toList().filterIsInstance<EngineEvent.Done>().firstOrNull()
            return done?.let { messages.get(it.assistantMessageId) }
        }
        for (text in listOf(
            "我下周六下午三点要去做体检，在美年大健康。",
            "下周五（10月17日）上午十点我要开季度复盘会。",
            "我已经搬到杭州西湖区了。",
            "忘掉我喜欢周杰伦这件事吧。",
        )) {
            val reply = say(text)
            val items = reply?.meta?.remembered.orEmpty().joinToString("；") { item ->
                val time = item.eventStartAt?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toString() } ?: "-"
                "${item.content}（替换=${item.replacedMemoryId?.let { keyOf[it] ?: it } ?: "-"}，时间=$time，警告=${item.warning ?: "-"}）"
            }
            report.append("- **$text** → ${reply?.content?.replace("\n", " ")}；写入：${items.ifBlank { "无" }}\n")
        }
        report.append("- 周杰伦记忆 m26 是否仍有效：${store.get(idOf.getValue("m26"))?.active}\n")
        report.append("- 住址记忆 m03 是否仍有效：${store.get(idOf.getValue("m03"))?.active}\n")
        val after = say("我现在住在哪里？")
        report.append("- **我现在住在哪里？** → ${after?.content?.replace("\n", " ")}\n")

        val out = File(root, "eval/results/live-${model.replace(Regex("[^A-Za-z0-9.-]+"), "_")}.md")
        out.writeText(report.toString())
        println("report: $out")
    }
}

private class LiveSettings(initial: AppSettings) : SettingsRepository {
    val state = MutableStateFlow(initial)
    val value get() = state.value
    override val settings = state
    override suspend fun current() = state.value
    override suspend fun update(transform: (AppSettings) -> AppSettings) { state.value = transform(state.value) }
    override suspend fun chatKey(): String? = null
    override suspend fun setChatKey(key: String) = Unit
    override suspend fun siliconKey(): String? = null
    override suspend fun setSiliconKey(key: String) = Unit
}

/** 内存版存储，向量检索用真实点积（向量已归一化）。 */
private class LiveMemoryStore : MemoryStore {
    private val rows = linkedMapOf<Long, Memory>()
    private val vectors = mutableMapOf<Long, FloatArray>()
    private val events = linkedMapOf<Long, MemoryEvent>()
    private var nextId = 1L
    private var nextEvent = 1L

    fun seed(content: String, category: MemoryCategory, vector: FloatArray, modelId: String, createdAt: Long): Long {
        val id = nextId++
        rows[id] = Memory(id, content, category, createdAt, createdAt, false, true, null, null)
        vectors[id] = vector
        return id
    }

    override fun observeActive() = flowOf(rows.values.filter { it.active })
    override fun observeReplacedIds() = flowOf(rows.values.mapNotNull { it.supersededBy }.toSet())
    override suspend fun history(id: Long) = rows.values.filter { it.supersededBy == id }
    override suspend fun get(id: Long) = rows[id]
    override suspend fun activeCount() = rows.values.count { it.active }
    override suspend fun add(content: String, category: MemoryCategory, sourceMessageId: Long?, vector: FloatArray, modelId: String) =
        seed(content, category, vector, modelId, System.currentTimeMillis())
    override suspend fun supersede(oldId: Long, content: String, category: MemoryCategory, sourceMessageId: Long?, vector: FloatArray, modelId: String): Long {
        val id = add(content, category, sourceMessageId, vector, modelId)
        rows[oldId]?.let { rows[oldId] = it.copy(active = false, supersededBy = id) }
        return id
    }
    override suspend fun deactivate(id: Long) { rows[id]?.let { rows[id] = it.copy(active = false) } }
    override suspend fun hardDelete(id: Long) { rows.remove(id); vectors.remove(id); events.values.removeIf { it.memoryId == id } }
    override suspend fun restore(id: Long) { rows[id]?.let { rows[id] = it.copy(active = true, supersededBy = null) } }
    override suspend fun setPinned(id: Long, pinned: Boolean) { rows[id]?.let { rows[id] = it.copy(pinned = pinned) } }
    override suspend fun editContent(id: Long, content: String, category: MemoryCategory, vector: FloatArray, modelId: String) {
        rows[id]?.let { rows[id] = it.copy(content = content, category = category) }; vectors[id] = vector
    }
    override suspend fun searchByVector(query: FloatArray, modelId: String, limit: Int) =
        rows.values.filter { it.active && it.id in vectors }
            .map { RetrievedMemory(it, VectorCodec.dot(query, vectors.getValue(it.id)).toDouble()) }
            .sortedByDescending { it.score }.take(limit)
    override suspend fun searchByKeyword(query: String, limit: Int) = rows.values.filter { m -> m.active && query.any { it in m.content } }.take(limit)
    override suspend fun missingVectors(modelId: String, limit: Int) = rows.values.filter { it.active && it.id !in vectors }.take(limit)
    override suspend fun putVector(memoryId: Long, vector: FloatArray, modelId: String) { vectors[memoryId] = vector }
    override fun observeUpcomingEvents(fromMillis: Long) = flowOf(events.values.filter { it.startAt >= fromMillis })
    override suspend fun addEvent(event: MemoryEvent): Long { val id = nextEvent++; events[id] = event.copy(id = id); return id }
    override suspend fun eventsBetween(fromMillis: Long, toMillis: Long) = events.values.filter { it.startAt in fromMillis..toMillis }
    override suspend fun deleteEvent(id: Long) { events[id]?.let { events[id] = it.copy(status = EventStatus.CANCELLED) } }
    override suspend fun getEvent(id: Long) = events[id]
    override suspend fun eventsOf(memoryId: Long) = events.values.filter { it.memoryId == memoryId }
    override suspend fun updateEvent(event: MemoryEvent) { events[event.id] = event }
    override suspend fun activeUpcomingEvents() = events.values.toList()
    override fun observeActiveUpcomingEvents() = flowOf(events.values.toList())
}

private class LiveMessageStore : MessageStore {
    private val rows = linkedMapOf<Long, ChatMessage>()
    private var nextId = 1L
    override fun observeAll() = flowOf(rows.values.toList())
    override suspend fun recent(limit: Int) = rows.values.toList().takeLast(limit)
    override suspend fun add(role: Role, content: String, meta: MessageMeta): Long {
        val id = nextId++; rows[id] = ChatMessage(id, role, content, System.currentTimeMillis(), meta); return id
    }
    override suspend fun update(id: Long, content: String, meta: MessageMeta) { rows[id]?.let { rows[id] = it.copy(content = content, meta = meta) } }
    override suspend fun get(id: Long) = rows[id]
    override fun observeLatest(limit: Int) = flowOf(rows.values.toList().takeLast(limit))
    override fun observeCount() = flowOf(rows.size)
    override suspend fun search(query: String, limit: Int) = rows.values.filter { it.content.contains(query) }.reversed().take(limit)
    override suspend fun countFrom(id: Long) = rows.values.count { it.id >= id }
    override suspend fun clear() { rows.clear() }
}
