package party.biatch.shiyi

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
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
import party.biatch.shiyi.domain.MemoryStore
import party.biatch.shiyi.domain.MessageStore
import party.biatch.shiyi.domain.NoOpReminderScheduler
import party.biatch.shiyi.domain.RerankProvider
import party.biatch.shiyi.domain.SettingsRepository
import party.biatch.shiyi.domain.TimeSource
import party.biatch.shiyi.engine.DefaultChatEngine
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
}

class AppContainer(app: Application) : UiDeps {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val db = AppDatabase.build(app)

    override val settings: SettingsRepository = DataStoreSettingsRepository(app)
    override val memories: MemoryStore = RoomMemoryStore(db)
    override val messages: MessageStore = RoomMessageStore(db)
    override val time = TimeSource { ZonedDateTime.now() }

    /** 向量 / 重排模型可在设置里切换；非挂起的 provider 工厂从这份快照取当前模型。 */
    private val snapshot: StateFlow<AppSettings> =
        settings.settings.stateIn(scope, SharingStarted.Eagerly, AppSettings())

    private val chat = OpenAiChatProvider({ Endpoint(settings.current().chatBaseUrl, settings.chatKey()) })
    private val siliconEndpoint = suspend { Endpoint(settings.current().siliconBaseUrl, settings.siliconKey()) }

    private var embeddingCache: EmbeddingProvider? = null
    private var rerankCache: RerankProvider? = null

    override val embedding: () -> EmbeddingProvider = {
        synchronized(this) {
            val model = snapshot.value.embedModel
            embeddingCache?.takeIf { it.modelId == model }
                ?: SiliconFlowEmbeddingProvider(model, siliconEndpoint).also { embeddingCache = it }
        }
    }

    private var rerankModel: String? = null
    private val rerank: () -> RerankProvider = {
        synchronized(this) {
            val model = snapshot.value.rerankModel
            rerankCache?.takeIf { rerankModel == model }
                ?: SiliconFlowRerankProvider(model, siliconEndpoint).also { rerankCache = it; rerankModel = model }
        }
    }

    override val engine: ChatEngine = DefaultChatEngine(
        messages, memories, chat, embedding, rerank, settings, time, NoOpReminderScheduler,
    )

    override val maintenance: DataMaintenance =
        AppMaintenance(memories, embedding, BackupManager(db, BackupCodec()), chat)
}
