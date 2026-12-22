package party.biatch.shiyi.ui

import androidx.lifecycle.ViewModelStore
import java.io.*
import java.time.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import party.biatch.shiyi.domain.*

@OptIn(ExperimentalCoroutinesApi::class)
class ShiyiViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { store.clear(); Dispatchers.resetMain() }
    private fun vm(deps: FakeDeps): ShiyiViewModel = ShiyiViewModel(deps, dispatcher).also { store.put("ui", it) }
    private fun uiTest(body: suspend TestScope.() -> Unit) = runTest {
        try { body() } finally { store.clear(); runCurrent() }
    }

    @Test fun `对话页先加载最近 60 条，往上滑再加载更早的`() = uiTest {
        val deps = FakeDeps()
        deps.messages.items.value = (1L..150L).map { deps.message(it, "消息$it") }
        val vm = vm(deps)
        runCurrent()
        assertEquals(60, vm.state.value.messages.size)
        assertEquals(91L, vm.state.value.messages.first().id)
        assertTrue(vm.state.value.hasOlderMessages)
        vm.loadOlder(); runCurrent()
        assertEquals(120, vm.state.value.messages.size)
        vm.loadOlder(); runCurrent()
        assertEquals(150, vm.state.value.messages.size)
        assertFalse(vm.state.value.hasOlderMessages)
        vm.loadOlder(); runCurrent()
        assertEquals(150, vm.state.value.messages.size)
    }

    @Test fun `搜索聊天记录并跳到窗口外的消息`() = uiTest {
        val deps = FakeDeps()
        deps.messages.items.value = (1L..150L).map { deps.message(it, if (it == 5L) "房东姓赵，电话尾号6688" else "消息$it") }
        val vm = vm(deps)
        runCurrent()
        vm.search(""); runCurrent()
        assertEquals("", vm.state.value.searchQuery)
        vm.search("房东"); runCurrent()
        advanceTimeBy(300); runCurrent()
        assertEquals(listOf(5L), vm.state.value.searchResults.map { it.id })
        vm.jumpTo(5); runCurrent()
        assertNull(vm.state.value.searchQuery)
        assertEquals(5L, vm.state.value.scrollToMessageId)
        assertTrue(vm.state.value.messages.any { it.id == 5L })
        vm.scrolled()
        assertNull(vm.state.value.scrollToMessageId)
        vm.search(null)
        assertNull(vm.state.value.searchQuery)
    }

    @Test fun `清空对话记录只删消息`() = uiTest {
        val deps = FakeDeps()
        deps.messages.items.value = listOf(deps.message(1, "你好"))
        val vm = vm(deps)
        runCurrent()
        vm.clearChat(); runCurrent()
        assertTrue(vm.state.value.messages.isEmpty())
        assertEquals("对话记录已清空，记忆不受影响", vm.state.value.notice)
    }

    @Test fun `数据库写入流式前缀不丢增量且结束采用校验后的正文`() = uiTest {
        val deps = FakeDeps()
        val vm = vm(deps)
        runCurrent()
        vm.send("问题")
        vm.send("重复发送")
        runCurrent()
        assertEquals(listOf("问题"), deps.engine.requests)
        deps.engine.events.trySend(EngineEvent.AnswerDelta(7, "回答"))
        runCurrent()
        deps.messages.items.value = listOf(deps.message(7, "回答"))
        runCurrent()
        assertEquals("回答", vm.state.value.streaming[7])
        deps.engine.events.trySend(EngineEvent.AnswerDelta(7, "[9]"))
        runCurrent()
        assertEquals("回答[9]", vm.state.value.streaming[7])
        deps.messages.items.value = listOf(deps.message(7, "回答。"))
        deps.engine.events.trySend(EngineEvent.Done(7))
        deps.engine.events.close()
        runCurrent()
        assertEquals("回答。", vm.state.value.messages.single().content)
        assertTrue(vm.state.value.streaming.isEmpty())
        assertFalse(vm.state.value.sending)
    }
    @Test fun `失败结束发送并显示持久化错误正文`() = uiTest {
        val deps = FakeDeps()
        val vm = vm(deps)
        runCurrent()
        vm.send("问题")
        runCurrent()
        deps.engine.events.trySend(EngineEvent.Stage(EngineStage.RECALLING))
        deps.engine.events.trySend(EngineEvent.AnswerDelta(7, "半句"))
        runCurrent()
        assertEquals("正在回忆…", stageLabel(vm.state.value.stage))
        deps.messages.items.value = listOf(deps.message(7, "出错了"))
        deps.engine.events.trySend(EngineEvent.Failed(7, "服务暂时不可用"))
        deps.engine.events.close()
        runCurrent()
        assertEquals("出错了", vm.state.value.messages.single().content)
        assertEquals("服务暂时不可用", vm.state.value.error)
        assertTrue(vm.state.value.streaming.isEmpty())
        assertNull(vm.state.value.stage)
        assertFalse(vm.state.value.sending)
    }
    @Test fun `编辑使用文档向量及提供者模型并保持对话框直到保存完成`() = uiTest {
        val deps = FakeDeps()
        val vm = vm(deps)
        runCurrent()
        vm.edit(1)
        runCurrent()
        vm.saveEdit("  新事实  ", MemoryCategory.HEALTH)
        runCurrent()
        assertEquals(listOf("新事实"), deps.provider.documents)
        assertEquals("provider-model", deps.memories.editedModel)
        assertEquals("新事实", deps.memories.items.value.single().content)
        assertEquals(MemoryCategory.HEALTH, deps.memories.items.value.single().category)
        assertNull(vm.state.value.editing)
        assertFalse(vm.state.value.editBusy)
    }
    @Test fun `向量失败不写记忆且保留可重试的编辑框`() = uiTest {
        val deps = FakeDeps()
        deps.provider.fail = true
        val vm = vm(deps)
        runCurrent()
        vm.edit(1)
        runCurrent()
        vm.saveEdit("新事实", MemoryCategory.HEALTH)
        runCurrent()
        assertEquals("旧事实", deps.memories.items.value.single().content)
        assertNotNull(vm.state.value.editing)
        assertNotNull(vm.state.value.editError)
        assertFalse(vm.state.value.editBusy)
    }
    private fun day(value: String) = ZonedDateTime.parse("${value}T00:00:00+08:00[Asia/Taipei]").toInstant().toEpochMilli()

    @Test fun `记忆没有日程时按内容里的日期新建，改期后建议同步记忆`() = uiTest {
        val deps = FakeDeps()
        deps.memories.items.update { list -> list.map { it.copy(content = "用户表弟的生日是12月5日。") } }
        val vm = vm(deps)
        runCurrent()
        vm.scheduleMemory(1); runCurrent()
        val draft = vm.state.value.eventDraft!!
        assertEquals(0L, draft.event.id)
        assertEquals("表弟生日", draft.event.title)
        assertEquals(day("2026-12-05"), draft.event.startAt)
        vm.saveEvent(EventEdit(LocalDate.of(2026, 12, 5), null, true, null, false)); runCurrent()
        assertNull(vm.state.value.eventDraft)
        assertNull(vm.state.value.editing)
        assertEquals("--12-05", deps.memories.events.getValue(1).repeatMonthDay)

        // 再点一次是修改已有的日程，不会多出一条
        vm.scheduleMemory(1); runCurrent()
        assertEquals(1L, vm.state.value.eventDraft!!.event.id)
        vm.saveEvent(EventEdit(LocalDate.of(2026, 12, 8), null, true, "08:30", false)); runCurrent()
        assertEquals(day("2026-12-08"), deps.memories.events.values.single().startAt)
        assertEquals("08:30", deps.memories.events.values.single().remindDayBeforeAt)
        assertEquals("用户表弟的生日是12月8日。", vm.state.value.editSuggestion)
        vm.saveEdit(vm.state.value.editSuggestion!!, MemoryCategory.RELATION); runCurrent()
        assertNull(vm.state.value.editing)
        assertNull(vm.state.value.editSuggestion)
        assertNull(vm.state.value.eventDraft)
    }
    @Test fun `手动改了记忆里的日期会问日程要不要一起改`() = uiTest {
        val deps = FakeDeps()
        deps.memories.items.update { list -> list.map { it.copy(content = "用户表弟的生日是12月6日。") } }
        deps.memories.addEvent(MemoryEvent(0, 1, "表弟生日", null, day("2026-12-06"), "Asia/Taipei", true, emptyList(),
            EventStatus.UPCOMING, EventRepeat.YEARLY, repeatMonthDay = "--12-06", remindMuted = true))
        val vm = vm(deps)
        runCurrent()
        vm.edit(1); runCurrent()
        vm.saveEdit("用户表弟的生日是12月6日，喜欢乐高。", MemoryCategory.RELATION); runCurrent()
        assertNull(vm.state.value.eventDraft)
        vm.edit(1); runCurrent()
        vm.saveEdit("用户表弟的生日是12月5日。", MemoryCategory.RELATION); runCurrent()
        val draft = vm.state.value.eventDraft!!
        assertNotNull(draft.hint)
        assertEquals(1L, draft.event.id)
        assertEquals(day("2026-12-05"), draft.event.startAt)
        assertTrue(draft.event.remindMuted)
        vm.saveEvent(EventEdit(LocalDate.of(2026, 12, 5), null, true, null, true)); runCurrent()
        assertEquals("--12-05", deps.memories.events.values.single().repeatMonthDay)
        assertNull(vm.state.value.editing)
    }
    @Test fun `不能撤销时说明原因`() = uiTest {
        val deps = FakeDeps()
        deps.engine.undoResult = "请先撤销后面那次"
        val vm = vm(deps)
        vm.undo(7); runCurrent()
        assertEquals("请先撤销后面那次", vm.state.value.error)
        deps.engine.undoResult = null
        vm.undo(7); runCurrent()
        assertNull(vm.state.value.error)
    }
    @Test fun `换向量模型提示重建索引并在完成后清除`() = uiTest {
        val deps = FakeDeps()
        val vm = vm(deps)
        runCurrent()
        vm.updateSettings { it.copy(retrieval = Retrieval.CLOUD, embedModel = "new-model") }
        runCurrent()
        assertTrue(vm.state.value.needsReindex)
        vm.reindex()
        runCurrent()
        assertFalse(vm.state.value.needsReindex)
        assertEquals("1 / 1", vm.state.value.reindexProgress)
        assertFalse(vm.state.value.busy)
    }
    @Test fun `拉取模型保留合法的当前选择否则选首个模型`() = uiTest {
        val deps = FakeDeps()
        val vm = vm(deps)
        runCurrent()
        vm.pullModels()
        runCurrent()
        assertEquals(listOf("first", "second"), vm.state.value.settings.chatModels)
        assertEquals("first", vm.state.value.settings.chatModel)
        vm.updateSettings { it.copy(chatModel = "second") }
        runCurrent()
        vm.pullModels()
        runCurrent()
        assertEquals("second", vm.state.value.settings.chatModel)
    }
    @Test fun `备份关闭流且导入后提示重建索引`() = uiTest {
        val deps = FakeDeps()
        val vm = vm(deps)
        runCurrent()
        var closed = false
        val input = object : ByteArrayInputStream(byteArrayOf(1)) { override fun close() { closed = true; super.close() } }
        vm.importBackup { input }
        runCurrent()
        assertTrue(closed)
        assertTrue(vm.state.value.needsReindex)
        assertEquals("已导入 1 条记忆，需要重建索引", vm.state.value.notice)
        assertFalse(vm.state.value.busy)
    }
}

private class FakeDeps : UiDeps {
    val now = ZonedDateTime.parse("2026-10-10T09:00:00+08:00[Asia/Taipei]")
    override val time = TimeSource { now }
    override val engine = FakeEngine()
    override val messages = FakeMessages()
    override val memories = FakeMemories(now.toInstant().toEpochMilli())
    override val settings = FakeSettings()
    val provider = FakeEmbedding()
    override val embedding: () -> EmbeddingProvider = { provider }
    override val localModels = object : LocalModels {
        override val state = MutableStateFlow<LocalModelState>(LocalModelState.Ready)
        override fun install() = Unit
    }
    override val maintenance = object : DataMaintenance {
        override suspend fun reindex(onProgress: (Int, Int) -> Unit) { onProgress(0, 1); onProgress(1, 1) }
        override suspend fun export(out: OutputStream) { out.write(1) }
        override suspend fun import(input: InputStream): Int { input.read(); return 1 }
        override suspend fun probeSilicon(): Long = 142
        override suspend fun pullChatModels() = listOf("first", "second", "first")
    }
    fun message(id: Long, content: String) = ChatMessage(id, Role.ASSISTANT, content, now.toInstant().toEpochMilli(), MessageMeta())
}
private class FakeEngine : ChatEngine {
    val events = Channel<EngineEvent>(Channel.UNLIMITED)
    val requests = mutableListOf<String>()
    override fun handle(userText: String): Flow<EngineEvent> { requests += userText; return events.receiveAsFlow() }
    override suspend fun undo(assistantMessageId: Long): String? = undoResult
    var undoResult: String? = null
}
private class FakeMessages : MessageStore {
    val items = MutableStateFlow<List<ChatMessage>>(emptyList())
    override fun observeAll(): Flow<List<ChatMessage>> = items
    override suspend fun recent(limit: Int) = items.value.takeLast(limit)
    override suspend fun add(role: Role, content: String, meta: MessageMeta): Long = error("unused")
    override suspend fun update(id: Long, content: String, meta: MessageMeta) = Unit
    override suspend fun get(id: Long) = items.value.firstOrNull { it.id == id }
    override fun observeLatest(limit: Int): Flow<List<ChatMessage>> = items.map { it.takeLast(limit) }
    override fun observeCount(): Flow<Int> = items.map { it.size }
    override suspend fun search(query: String, limit: Int) = items.value.filter { it.content.contains(query) }.reversed().take(limit)
    override suspend fun countFrom(id: Long) = items.value.count { it.id >= id }
    override suspend fun clear() { items.value = emptyList() }
}
private class FakeSettings : SettingsRepository {
    override val settings = MutableStateFlow(AppSettings())
    private var chat: String? = null
    private var silicon: String? = null
    override suspend fun current() = settings.value
    override suspend fun update(transform: (AppSettings) -> AppSettings) { settings.value = transform(settings.value) }
    override suspend fun chatKey() = chat
    override suspend fun setChatKey(key: String) { chat = key }
    override suspend fun siliconKey() = silicon
    override suspend fun setSiliconKey(key: String) { silicon = key }
}
private class FakeEmbedding : EmbeddingProvider {
    override val modelId = "provider-model"
    var documents = emptyList<String>()
    var fail = false
    override suspend fun embedDocuments(texts: List<String>): List<FloatArray> {
        if (fail) throw ProviderException("offline", ProviderException.Kind.NETWORK)
        documents = texts
        return texts.map { floatArrayOf(1f) }
    }
    override suspend fun embedQuery(text: String): FloatArray = error("Editing must use document embeddings")
}
private class FakeMemories(now: Long) : MemoryStore {
    val items = MutableStateFlow(listOf(Memory(1, "旧事实", MemoryCategory.OTHER, now, now, false, true, null, null)))
    var editedModel: String? = null
    val events = linkedMapOf<Long, MemoryEvent>()
    override fun observeActive(): Flow<List<Memory>> = items
    override fun observeReplacedIds(): Flow<Set<Long>> = flowOf(emptySet())
    override suspend fun history(id: Long): List<Memory> = emptyList()
    override suspend fun get(id: Long) = items.value.firstOrNull { it.id == id }
    override suspend fun activeCount() = items.value.size
    override suspend fun add(content: String, category: MemoryCategory, sourceMessageId: Long?, vector: FloatArray, modelId: String): Long = error("unused")
    override suspend fun supersede(oldId: Long, content: String, category: MemoryCategory, sourceMessageId: Long?, vector: FloatArray, modelId: String): Long = error("unused")
    override suspend fun deactivate(id: Long) = Unit
    override suspend fun hardDelete(id: Long) = Unit
    override suspend fun restore(id: Long) = Unit
    override suspend fun setPinned(id: Long, pinned: Boolean) = Unit
    override suspend fun editContent(id: Long, content: String, category: MemoryCategory, vector: FloatArray, modelId: String) {
        editedModel = modelId
        assertArrayEquals(floatArrayOf(1f), vector, 0f)
        items.value = items.value.map { if (it.id == id) it.copy(content = content, category = category) else it }
    }
    override suspend fun searchByVector(query: FloatArray, modelId: String, limit: Int): List<RetrievedMemory> = emptyList()
    override suspend fun searchByKeyword(query: String, limit: Int): List<Memory> = emptyList()
    override suspend fun missingVectors(modelId: String, limit: Int): List<Memory> = emptyList()
    override suspend fun putVector(memoryId: Long, vector: FloatArray, modelId: String) = Unit
    override fun observeUpcomingEvents(fromMillis: Long): Flow<List<MemoryEvent>> = flowOf(emptyList())
    override suspend fun addEvent(event: MemoryEvent): Long = (events.size + 1L).also { events[it] = event.copy(id = it) }
    override suspend fun eventsBetween(fromMillis: Long, toMillis: Long): List<MemoryEvent> = emptyList()
    override suspend fun deleteEvent(id: Long) = Unit
    override suspend fun getEvent(id: Long): MemoryEvent? = events[id]
    override suspend fun eventsOf(memoryId: Long): List<MemoryEvent> = events.values.filter { it.memoryId == memoryId }
    override suspend fun updateEvent(event: MemoryEvent) { events[event.id] = event }
    override suspend fun activeUpcomingEvents(): List<MemoryEvent> = emptyList()
    override fun observeActiveUpcomingEvents(): Flow<List<MemoryEvent>> = flowOf(emptyList())
}
