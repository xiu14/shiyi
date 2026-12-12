package party.biatch.shiyi

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import party.biatch.shiyi.data.RoomMemoryStore
import party.biatch.shiyi.data.RoomMessageStore
import party.biatch.shiyi.data.backup.BackupCodec
import party.biatch.shiyi.data.backup.BackupManager
import party.biatch.shiyi.data.db.AppDatabase
import party.biatch.shiyi.data.settings.DataStoreSettingsRepository
import party.biatch.shiyi.domain.AppSettings
import party.biatch.shiyi.domain.ChatEngine
import party.biatch.shiyi.domain.DataMaintenance
import party.biatch.shiyi.domain.EmbeddingProvider
import party.biatch.shiyi.domain.LocalModelState
import party.biatch.shiyi.domain.LocalModels
import party.biatch.shiyi.domain.Retrieval
import party.biatch.shiyi.domain.MemoryStore
import party.biatch.shiyi.domain.MessageStore
import party.biatch.shiyi.domain.RerankProvider
import party.biatch.shiyi.domain.SettingsRepository
import party.biatch.shiyi.domain.TimeSource
import party.biatch.shiyi.engine.DefaultChatEngine
import party.biatch.shiyi.local.BundledModels
import party.biatch.shiyi.local.LocalEmbeddingProvider
import party.biatch.shiyi.local.LocalRerankProvider
import party.biatch.shiyi.local.LocalRuntime
import party.biatch.shiyi.reminder.AlarmReminderScheduler
import party.biatch.shiyi.reminder.ReminderSync
import party.biatch.shiyi.reminder.Reminders
import party.biatch.shiyi.net.Endpoint
import party.biatch.shiyi.net.OpenAiChatProvider
import party.biatch.shiyi.net.SiliconFlowEmbeddingProvider
import party.biatch.shiyi.net.SiliconFlowRerankProvider
import party.biatch.shiyi.ui.UiDeps
import java.time.ZonedDateTime

class ShiyiApp : Application() {
    /** 手动依赖注入容器。 */
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 进入后台且系统内存紧张时释放约 2.6 GB 的模型内存，下次提问重新加载
        if (level >= TRIM_MEMORY_MODERATE) container.releaseLocalModels()
    }
}

@OptIn(FlowPreview::class)
class AppContainer(private val app: Application) : UiDeps {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val db = AppDatabase.build(app)

    override val settings: SettingsRepository = DataStoreSettingsRepository(app)
    private val roomMemories = RoomMemoryStore(db)
    override val memories: MemoryStore = roomMemories
    override val messages: MessageStore = RoomMessageStore(db)
    override val time = TimeSource { ZonedDateTime.now() }

    /** 向量 / 重排模型可在设置里切换；非挂起的 provider 工厂从这份快照取当前模型。 */
    private val snapshot: StateFlow<AppSettings> =
        settings.settings.stateIn(scope, SharingStarted.Eagerly, AppSettings())

    private val chat = OpenAiChatProvider({ Endpoint(settings.current().chatBaseUrl, settings.chatKey()) })
    private val siliconEndpoint = suspend { Endpoint(settings.current().siliconBaseUrl, settings.siliconKey()) }

    private val bundled = BundledModels(app, scope)
    override val localModels: LocalModels = bundled
    private val runtime = LocalRuntime(bundled.dir)
    private val localEmbedding = LocalEmbeddingProvider(runtime)
    private val localRerank = LocalRerankProvider(runtime)

    /** 界面打开过。闹钟、开机广播在后台拉起进程时不预加载模型，免得 2 GB 内存让系统直接杀掉进程。 */
    private val foreground = MutableStateFlow(false)

    fun onForeground() { foreground.value = true }

    init {
        // 模型就绪、选择本机运行且界面打开时预加载，避免第一次提问等十几秒
        scope.launch {
            combine(bundled.state, snapshot, foreground) { models, config, visible ->
                visible && models == LocalModelState.Ready && config.retrieval == Retrieval.LOCAL
            }.distinctUntilChanged().filter { it }
                .collect { runCatching { runtime.warmUp() } }
        }
    }

    fun releaseLocalModels() { scope.launch { runtime.release() } }

    /** 日程 → 系统闹钟；事件、记忆或提醒设置有变化就整体同步一次。 */
    val reminderSync = ReminderSync(app, memories, settings, time)

    init {
        Reminders.ensureChannel(app)
        scope.launch {
            // 一次性补回更新记忆时丢在旧记忆名下的日程；补回后事件流变化会触发下面的提醒同步
            val repairs = app.getSharedPreferences("repairs", Context.MODE_PRIVATE)
            if (!repairs.getBoolean(CARRY_OVER_EVENTS, false)) {
                runCatching { roomMemories.carryOverSupersededEvents(System.currentTimeMillis()) }
                    .onSuccess { repairs.edit().putBoolean(CARRY_OVER_EVENTS, true).apply() }
            }
        }
        scope.launch {
            combine(
                memories.observeActiveUpcomingEvents(),
                settings.settings.map { Triple(it.remindDayBefore, it.remindHourBefore, it.remindDayBeforeAt) }.distinctUntilChanged(),
            ) { _, _ -> Unit }.debounce(800).collect { runCatching { reminderSync.sync() } }
        }
    }

    private var embeddingCache: EmbeddingProvider? = null
    private var rerankCache: RerankProvider? = null

    override val embedding: () -> EmbeddingProvider = {
        synchronized(this) {
            if (snapshot.value.retrieval == Retrieval.LOCAL) return@synchronized localEmbedding
            val model = snapshot.value.embedModel
            embeddingCache?.takeIf { it.modelId == model }
                ?: SiliconFlowEmbeddingProvider(model, siliconEndpoint).also { embeddingCache = it }
        }
    }

    private var rerankModel: String? = null
    private val rerank: () -> RerankProvider = {
        synchronized(this) {
            if (snapshot.value.retrieval == Retrieval.LOCAL) return@synchronized localRerank
            val model = snapshot.value.rerankModel
            rerankCache?.takeIf { rerankModel == model }
                ?: SiliconFlowRerankProvider(model, siliconEndpoint).also { rerankCache = it; rerankModel = model }
        }
    }

    override val engine: ChatEngine = DefaultChatEngine(
        messages, memories, chat, embedding, rerank, settings, time, AlarmReminderScheduler(scope, reminderSync),
    )

    override val maintenance: DataMaintenance =
        AppMaintenance(memories, embedding, BackupManager(db, BackupCodec()), chat)

    private companion object {
        const val CARRY_OVER_EVENTS = "carry_over_superseded_events"
    }
}
