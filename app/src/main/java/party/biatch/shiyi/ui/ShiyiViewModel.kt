package party.biatch.shiyi.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.InputStream
import java.io.OutputStream
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import party.biatch.shiyi.domain.*
import party.biatch.shiyi.engine.DateMentions
import party.biatch.shiyi.engine.EventPlanner
import party.biatch.shiyi.engine.EventSchedule
import party.biatch.shiyi.engine.SchedulePlanner

data class UiState(
    val now: ZonedDateTime,
    val messages: List<ChatMessage> = emptyList(),
    val memories: List<Memory> = emptyList(),
    val replacedIds: Set<Long> = emptySet(),
    val events: List<MemoryEvent> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val streaming: Map<Long, String> = emptyMap(),
    val sending: Boolean = false,
    val stage: EngineStage? = null,
    val error: String? = null,
    val chatKeyMask: String = "",
    val siliconKeyMask: String = "",
    val busy: Boolean = false,
    val notice: String? = null,
    val siliconStatus: String? = null,
    val reindexProgress: String? = null,
    val needsReindex: Boolean = false,
    val editing: Memory? = null,
    /** 日程改期后建议的新内容；null 表示从原内容开始编辑。 */
    val editSuggestion: String? = null,
    /** 日程对话框；null 表示没打开。 */
    val eventDraft: EventDraft? = null,
    val editBusy: Boolean = false,
    val editError: String? = null,
    val citation: Pair<Citation, Memory?>? = null,
    val localModels: LocalModelState = LocalModelState.Missing,
    /** 对话页窗口之外还有更早的消息。 */
    val hasOlderMessages: Boolean = false,
    /** null 表示不在搜索。 */
    val searchQuery: String? = null,
    val searchResults: List<ChatMessage> = emptyList(),
    /** 点了搜索结果后，对话页滚动到这条消息。 */
    val scrollToMessageId: Long? = null,
)

/** Callback defaults let previews render the same screens without repositories. */
data class UiActions(
    val send: (String) -> Unit = {},
    val updateSettings: ((AppSettings) -> AppSettings) -> Unit = {},
    val undo: (Long) -> Unit = {},
    val edit: (Long) -> Unit = {},
    val saveEdit: (String, MemoryCategory) -> Unit = { _, _ -> },
    val closeEdit: () -> Unit = {},
    val pin: (Memory) -> Unit = {},
    val delete: (Long) -> Unit = {},
    val citation: (Citation) -> Unit = {},
    val closeCitation: () -> Unit = {},
    val saveKey: (Boolean, String) -> Unit = { _, _ -> },
    val pullModels: () -> Unit = {},
    val probe: () -> Unit = {},
    val reindex: () -> Unit = {},
    val exportBackup: () -> Unit = {},
    val importBackup: () -> Unit = {},
    val installModels: () -> Unit = {},
    val loadOlder: () -> Unit = {},
    val search: (String?) -> Unit = {},
    val jumpTo: (Long) -> Unit = {},
    val scrolled: () -> Unit = {},
    val clearChat: () -> Unit = {},
    val openEvent: (Long) -> Unit = {},
    /** 打开某条记忆的日程；还没有就新建。 */
    val scheduleMemory: (Long) -> Unit = {},
    val saveEvent: (EventEdit) -> Unit = {},
    val closeEvent: () -> Unit = {},
    val deleteEvent: (Long) -> Unit = {},
    val requestNotifications: () -> Unit = {},
    val testNotification: () -> Unit = {},
    val openAppSettings: () -> Unit = {},
)

private const val PAGE = 60
private const val SEARCH_LIMIT = 50

@OptIn(ExperimentalCoroutinesApi::class)
class ShiyiViewModel(private val deps: UiDeps, private val workDispatcher: CoroutineDispatcher = Dispatchers.IO) : ViewModel() {
    private val mutable = MutableStateFlow(UiState(now = deps.time.now()))
    val state: StateFlow<UiState> = mutable.asStateFlow()
    private val messageLimit = MutableStateFlow(PAGE)
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            combine(messageLimit.flatMapLatest { deps.messages.observeLatest(it) }, deps.messages.observeCount()) { messages, total ->
                messages to (total > messages.size)
            }.collect { (messages, older) -> mutable.update { it.copy(messages = messages, hasOlderMessages = older) } }
        }
        viewModelScope.launch { deps.memories.observeActive().collect { value -> mutable.update { it.copy(memories = value) } } }
        viewModelScope.launch { deps.memories.observeReplacedIds().collect { value -> mutable.update { it.copy(replacedIds = value) } } }
        viewModelScope.launch { deps.settings.settings.collect { value -> mutable.update { it.copy(settings = value) } } }
        viewModelScope.launch { deps.localModels.state.collect { value -> mutable.update { it.copy(localModels = value) } } }
        viewModelScope.launch {
            flow { while (currentCoroutineContext().isActive) { emit(deps.time.now()); delay(60_000) } }
                .onEach { now -> mutable.update { it.copy(now = now) } }
                .flatMapLatest { now -> deps.memories.observeUpcomingEvents(now.toInstant().toEpochMilli()) }
                .collect { value -> mutable.update { it.copy(events = value.sortedBy { event -> event.startAt }) } }
        }
        operation { refreshKeyMasks() }
    }

    fun send(text: String) {
        if (text.isBlank() || state.value.sending) return
        mutable.update { it.copy(sending = true, error = null, streaming = emptyMap()) }
        viewModelScope.launch {
            try {
                deps.engine.handle(text.trim()).collect { event -> when (event) {
                    is EngineEvent.Stage -> mutable.update { it.copy(stage = event.stage) }
                    is EngineEvent.AnswerDelta -> mutable.update { current -> current.copy(streaming = current.streaming + (event.assistantMessageId to (current.streaming[event.assistantMessageId].orEmpty() + event.text))) }
                    is EngineEvent.Failed -> {
                        event.assistantMessageId?.let { finishStream(it) }
                        mutable.update { it.copy(error = event.message) }
                    }
                    is EngineEvent.Done -> finishStream(event.assistantMessageId)
                    is EngineEvent.UserSaved -> Unit
                } }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { mutable.update { it.copy(error = friendlyError(error)) }
            } finally { mutable.update { it.copy(sending = false, stage = null, streaming = emptyMap()) } }
        }
    }

    private suspend fun finishStream(id: Long) {
        // Done is emitted after persistence, which may have corrected citation markers.
        // Read that final version instead of leaving an unvalidated stream over it.
        val final = deps.messages.get(id)
        mutable.update { current -> current.copy(
            messages = if (final == null) current.messages else current.messages.filterNot { it.id == id } + final,
            streaming = current.streaming - id,
        ) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) = operation {
        deps.settings.update { old -> transform(old).also { new ->
            if (new.activeEmbedModel != old.activeEmbedModel) mutable.update { it.copy(needsReindex = true) }
        } }
    }
    fun installModels() = deps.localModels.install()
    fun loadOlder() { if (state.value.hasOlderMessages) messageLimit.update { it + PAGE } }
    fun search(query: String?) {
        searchJob?.cancel()
        mutable.update { it.copy(searchQuery = query, searchResults = if (query.isNullOrBlank()) emptyList() else it.searchResults) }
        if (query.isNullOrBlank()) return
        searchJob = viewModelScope.launch {
            delay(250)
            val results = withContext(workDispatcher) { deps.messages.search(query, SEARCH_LIMIT) }
            mutable.update { if (it.searchQuery == query) it.copy(searchResults = results) else it }
        }
    }
    fun jumpTo(id: Long) = operation {
        // 把这条消息纳入窗口，再让对话页滚过去
        val needed = deps.messages.countFrom(id) + 10
        messageLimit.update { maxOf(it, needed) }
        mutable.update { it.copy(searchQuery = null, searchResults = emptyList(), scrollToMessageId = id) }
    }
    fun scrolled() { mutable.update { it.copy(scrollToMessageId = null) } }
    fun clearChat() = maintenance {
        deps.messages.clear()
        messageLimit.value = PAGE
        mutable.update { it.copy(notice = "对话记录已清空，记忆不受影响") }
    }
    fun openEvent(id: Long) = operation {
        val event = deps.memories.getEvent(id) ?: error("Event missing")
        openEvent(event)
    }
    private suspend fun openEvent(event: MemoryEvent, hint: String? = null) {
        val source = deps.memories.get(event.memoryId)?.content
        mutable.update { it.copy(eventDraft = EventDraft(event, source, hint)) }
    }
    fun scheduleMemory(memoryId: Long) = operation {
        val memory = deps.memories.get(memoryId) ?: error("Memory missing")
        val now = deps.time.now()
        val existing = SchedulePlanner.pending(deps.memories.eventsOf(memoryId), now).firstOrNull()
        openEvent(existing ?: suggestEvent(memory, now) ?: MemoryEvent(
            0, memoryId, SchedulePlanner.title(memory.content), null,
            now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli(), now.zone.id,
            allDay = true, remindAt = emptyList(), status = EventStatus.UPCOMING,
        ))
    }
    /** 按记忆内容里的日期给出日程；内容里没有明确日期时为 null。 */
    private suspend fun suggestEvent(memory: Memory, now: ZonedDateTime): MemoryEvent? = SchedulePlanner.fromContent(memory.content, now)
        ?.let { EventPlanner.plan(it, "", now, deps.settings.current()).event }?.copy(memoryId = memory.id)
    fun saveEvent(edit: EventEdit) = operation {
        val draft = state.value.eventDraft ?: return@operation
        val old = if (draft.event.id == 0L) null else deps.memories.getEvent(draft.event.id) ?: error("Event missing")
        // 以对话框里的日程为准：从记忆内容得出的农历月日也在里面
        val base = draft.event
        val event = EventSchedule.edit(
            base.copy(remindDayBeforeAt = if (edit.muted) base.remindDayBeforeAt else edit.remindAt, remindMuted = edit.muted),
            edit.date, edit.time, edit.yearly, deps.settings.current(), deps.time.now(),
        )
        // 闹钟由提醒同步按新的日程登记或取消
        if (old == null) deps.memories.addEvent(event) else deps.memories.updateEvent(event)
        mutable.update { it.copy(eventDraft = null) }
        // 日期改了，记忆里还写着原来的日期：打开编辑框，填好建议的内容让用户确认
        val memory = deps.memories.get(event.memoryId)?.takeIf { it.active } ?: return@operation
        val suggestion = old?.let { DateMentions.replace(memory.content, it, event) } ?: return@operation
        mutable.update { it.copy(editing = memory, editSuggestion = suggestion, editError = null) }
    }
    fun closeEvent() { mutable.update { it.copy(eventDraft = null) } }
    /** 只删日程（闹钟由提醒同步取消），所属记忆保留。 */
    fun deleteEvent(id: Long) = operation {
        deps.memories.deleteEvent(id)
        mutable.update { it.copy(eventDraft = null) }
    }
    fun undo(id: Long) = operation {
        val reason = deps.engine.undo(id)
        mutable.update { it.copy(error = reason) }
    }
    fun pin(memory: Memory) = operation { deps.memories.setPinned(memory.id, !memory.pinned) }
    fun delete(id: Long) = operation { deps.memories.deactivate(id) }
    fun edit(id: Long) = operation {
        val memory = deps.memories.get(id) ?: error("Memory missing")
        if (memory.active) mutable.update { it.copy(editing = memory, editSuggestion = null, editError = null) }
    }
    fun closeEdit() { if (!state.value.editBusy) mutable.update { it.copy(editing = null, editSuggestion = null, editError = null) } }
    fun saveEdit(content: String, category: MemoryCategory) {
        val memory = state.value.editing ?: return
        if (content.isBlank() || state.value.editBusy) return
        mutable.update { it.copy(editBusy = true, editError = null) }
        viewModelScope.launch {
            try {
                withContext(workDispatcher) {
                    val provider = deps.embedding()
                    val vector = provider.embedDocuments(listOf(content.trim())).single()
                    // Persist with the model actually used, even if settings change during the call.
                    deps.memories.editContent(memory.id, content.trim(), category, vector, provider.modelId)
                }
                mutable.update { it.copy(editing = null, editSuggestion = null) }
                withContext(workDispatcher) { checkSchedule(memory, content.trim()) }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { mutable.update { it.copy(editError = friendlyError(error)) }
            } finally { mutable.update { it.copy(editBusy = false) } }
        }
    }
    /** 手动改了记忆里的日期，名下日程还是原来的：打开日程对话框，填好新日期让用户确认。 */
    private suspend fun checkSchedule(old: Memory, content: String) {
        val now = deps.time.now()
        val event = SchedulePlanner.outdatedEvent(old.content, content, deps.memories.eventsOf(old.id), now) ?: return
        val suggested = suggestEvent(old.copy(content = content), now)?.let {
            it.copy(id = event.id, title = event.title, location = event.location,
                remindDayBeforeAt = event.remindDayBeforeAt, remindMuted = event.remindMuted,
                repeat = when {
                    it.repeat != EventRepeat.NONE || event.repeat == EventRepeat.NONE -> it.repeat
                    it.lunarMonth != null -> EventRepeat.LUNAR_YEARLY
                    else -> EventRepeat.YEARLY
                })
        }
        openEvent(suggested ?: event, "记忆里的日期改了，日程要一起改吗？")
    }
    fun citation(citation: Citation) = operation {
        val memory = deps.memories.get(citation.memoryId)
        mutable.update { it.copy(citation = citation to memory) }
    }
    fun closeCitation() { mutable.update { it.copy(citation = null) } }
    private suspend fun refreshKeyMasks() {
        val chat = maskKey(deps.settings.chatKey())
        val silicon = maskKey(deps.settings.siliconKey())
        mutable.update { it.copy(chatKeyMask = chat, siliconKeyMask = silicon) }
    }
    fun saveKey(chat: Boolean, key: String) = operation {
        if (chat) deps.settings.setChatKey(key.trim()) else deps.settings.setSiliconKey(key.trim())
        refreshKeyMasks()
        mutable.update { it.copy(notice = "Key 已加密保存", siliconStatus = if (chat) it.siliconStatus else null) }
    }
    fun pullModels() = maintenance {
        val models = deps.maintenance.pullChatModels().distinct()
        deps.settings.update { old -> old.copy(chatModels = models, chatModel = old.chatModel.takeIf { it in models } ?: models.firstOrNull().orEmpty()) }
        mutable.update { it.copy(notice = if (models.isEmpty()) "没有可用的对话模型" else "已拉取 ${models.size} 个模型") }
    }
    fun probe() = maintenance {
        mutable.update { it.copy(siliconStatus = null) }
        val millis = deps.maintenance.probeSilicon()
        mutable.update { it.copy(siliconStatus = "● 已连接 · $millis ms") }
    }
    fun reindex() = maintenance {
        mutable.update { it.copy(reindexProgress = "0 / ${it.memories.size}") }
        deps.maintenance.reindex { done, total -> mutable.update { it.copy(reindexProgress = "$done / $total") } }
        mutable.update { it.copy(needsReindex = false, notice = "向量索引已重建") }
    }
    fun exportBackup(open: () -> OutputStream?) = maintenance {
        (open() ?: error("Output unavailable")).use { deps.maintenance.export(it) }
        mutable.update { it.copy(notice = "备份已导出") }
    }
    fun importBackup(open: () -> InputStream?) = maintenance {
        val count = (open() ?: error("Input unavailable")).use { deps.maintenance.import(it) }
        mutable.update { it.copy(needsReindex = true, notice = "已导入 $count 条记忆，需要重建索引") }
    }
    private fun maintenance(block: suspend () -> Unit) {
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, notice = null) }
        operation(maintenance = true) { try { block() } finally { mutable.update { it.copy(busy = false) } } }
    }
    private fun operation(maintenance: Boolean = false, block: suspend () -> Unit) {
        viewModelScope.launch {
            try { withContext(workDispatcher) { block() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutable.update { if (maintenance) it.copy(notice = friendlyError(error)) else it.copy(error = friendlyError(error)) } }
        }
    }
}
