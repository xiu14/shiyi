package party.biatch.shiyi.domain

import kotlinx.coroutines.flow.Flow

/** 外观：跟随系统、固定浅色「纸本」、固定深色「夜色」。 */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** 向量与重排在哪里运行。 */
enum class Retrieval { LOCAL, CLOUD }

data class AppSettings(
    /** 不预填：用户在设置里填自己的 OpenAI 兼容服务地址。 */
    val chatBaseUrl: String = "",
    val chatModel: String = "",
    /** 最近一次「拉取模型」的结果，供设置页单选。 */
    val chatModels: List<String> = emptyList(),
    val retrieval: Retrieval = Retrieval.LOCAL,
    val siliconBaseUrl: String = "https://api.siliconflow.cn/v1",
    val embedModel: String = "Qwen/Qwen3-Embedding-0.6B",
    val rerankModel: String = "Qwen/Qwen3-Reranker-0.6B",
    /** 重排分数 ≥ 此值视为相关（评测：0.4）。 */
    val relevanceThreshold: Double = 0.40,
    /** 重排分数 < 此值直接判定无记录，不调用对话模型（评测：0.02）。 */
    val rejectThreshold: Double = 0.02,
    /** 本地 q4 重排逐条打分的阈值（eval/local/device_calibration.json）：0.15 时有答案 91.8% 标为相关，无答案 87.5% 低于它。 */
    val localRelevanceThreshold: Double = 0.15,
    /** 有答案问题的最低 top1 分为 0.0028，0.002 不会误拒。 */
    val localRejectThreshold: Double = 0.002,
    /** 前一天提醒的时刻，HH:mm。 */
    val remindDayBeforeAt: String = "20:00",
    val remindHourBefore: Boolean = true,
    val remindDayBefore: Boolean = true,
    val theme: ThemeMode = ThemeMode.SYSTEM,
)

/** 本地向量与硅基流动 Qwen3-Embedding-0.6B 的向量一致（逐条余弦 ≥ 0.9994），共用这个 modelId。 */
const val LOCAL_EMBED_MODEL = "Qwen/Qwen3-Embedding-0.6B"

/** 当前实际使用的向量模型；不同 modelId 的向量不可混用。 */
val AppSettings.activeEmbedModel get() = if (retrieval == Retrieval.LOCAL) LOCAL_EMBED_MODEL else embedModel
val AppSettings.activeRelevanceThreshold get() = if (retrieval == Retrieval.LOCAL) localRelevanceThreshold else relevanceThreshold
val AppSettings.activeRejectThreshold get() = if (retrieval == Retrieval.LOCAL) localRejectThreshold else rejectThreshold

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun current(): AppSettings
    suspend fun update(transform: (AppSettings) -> AppSettings)

    /** Key 用 Android Keystore AES-GCM 加密后存储；读取时解密。 */
    suspend fun chatKey(): String?
    suspend fun setChatKey(key: String)
    suspend fun siliconKey(): String?
    suspend fun setSiliconKey(key: String)
}
