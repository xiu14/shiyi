package party.biatch.shiyi.domain

import kotlinx.coroutines.flow.Flow

data class AppSettings(
    val chatBaseUrl: String = "https://api.example.com",
    val chatModel: String = "",
    /** 最近一次「拉取模型」的结果，供设置页单选。 */
    val chatModels: List<String> = emptyList(),
    val siliconBaseUrl: String = "https://api.siliconflow.cn/v1",
    val embedModel: String = "Qwen/Qwen3-Embedding-0.6B",
    val rerankModel: String = "Qwen/Qwen3-Reranker-0.6B",
    /** 重排分数 ≥ 此值视为相关（评测：0.4）。 */
    val relevanceThreshold: Double = 0.40,
    /** 重排分数 < 此值直接判定无记录，不调用对话模型（评测：0.02）。 */
    val rejectThreshold: Double = 0.02,
    /** 前一天提醒的时刻，HH:mm。 */
    val remindDayBeforeAt: String = "20:00",
    val remindHourBefore: Boolean = true,
    val remindDayBefore: Boolean = true,
)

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
