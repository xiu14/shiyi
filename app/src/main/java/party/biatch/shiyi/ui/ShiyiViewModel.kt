package party.biatch.shiyi.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.InputStream
import java.io.OutputStream
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import party.biatch.shiyi.domain.*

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
    /** 单独设置某个日程的提醒：前一天的时刻（null 跟随默认），或整条不提醒。 */
    val setEventRemind: (Long, String?, Boolean) -> Unit = { _, _, _ -> },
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
    fun setEventRemind(id: Long, at: String?, muted: Boolean) = operation {
        val event = deps.memories.getEvent(id) ?: error("Event missing")
        // 提醒时刻由提醒同步按新设置重算并登记（或取消）闹钟
        deps.memories.updateEvent(event.copy(remindDayBeforeAt = if (muted) event.remindDayBeforeAt else at, remindMuted = muted))
    }
    /** 只删日程（闹钟由提醒同步取消），所属记忆保留。 */
    fun deleteEvent(id: Long) = operation { deps.memories.deleteEvent(id) }
    fun undo(id: Long) = operation { deps.engine.undo(id) }
    fun pin(memory: Memory) = operation { deps.memories.setPinned(memory.id, !memory.pinned) }
    fun delete(id: Long) = operation { deps.memories.deactivate(id) }
    fun edit(id: Long) = operation {
        val memory = deps.memories.get(id) ?: error("Memory missing")
        if (memory.active) mutable.update { it.copy(editing = memory, editError = null) }
    }
    fun closeEdit() { if (!state.value.editBusy) mutable.update { it.copy(editing = null, editError = null) } }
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
                mutable.update { it.copy(editing = null) }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { mutable.update { it.copy(editError = friendlyError(error)) }
            } finally { mutable.update { it.copy(editBusy = false) } }
        }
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
