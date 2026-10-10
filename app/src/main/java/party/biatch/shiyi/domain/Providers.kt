package party.biatch.shiyi.domain

import kotlinx.coroutines.flow.Flow
import java.time.ZonedDateTime

data class ChatTurn(val role: String, val content: String)

data class ChatRequest(
    val model: String,
    val messages: List<ChatTurn>,
    val temperature: Double = 0.2,
    /** 要求模型输出 JSON 对象（OpenAI response_format=json_object）。部分模型不支持时实现方应自动降级为普通请求。 */
    val jsonMode: Boolean = false,
    val maxTokens: Int? = null,
)

/** 对话模型：OpenAI 兼容接口（NEW API）。 */
interface ChatProvider {
    suspend fun listModels(): List<String>
    suspend fun complete(request: ChatRequest): String
    /** 流式输出增量文本；结束即 Flow 完成，出错抛 ProviderException。 */
    fun stream(request: ChatRequest): Flow<String>
}

/** 向量模型。不同 modelId 的向量不可混用。 */
interface EmbeddingProvider {
    val modelId: String
    /** 被存储的记忆文本，不加指令前缀。返回已 L2 归一化的向量。 */
    suspend fun embedDocuments(texts: List<String>): List<FloatArray>
    /** 查询文本，实现方负责加 Qwen3 指令前缀。返回已 L2 归一化的向量。 */
    suspend fun embedQuery(text: String): FloatArray
}

data class RerankHit(val index: Int, val score: Double)

interface RerankProvider {
    /** 返回按分数降序排列的结果。 */
    suspend fun rerank(query: String, documents: List<String>, topN: Int? = null): List<RerankHit>
}

/** 第二期实现：AlarmManager 精确提醒。第一期使用 NoOp。 */
interface ReminderScheduler {
    fun schedule(event: MemoryEvent)
    fun cancel(eventId: Long)
}

object NoOpReminderScheduler : ReminderScheduler {
    override fun schedule(event: MemoryEvent) = Unit
    override fun cancel(eventId: Long) = Unit
}

fun interface TimeSource {
    fun now(): ZonedDateTime
}

class ProviderException(
    message: String,
    val kind: Kind,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** QUOTA：余额不足或额度用完（HTTP 402），和 Key 无效（AUTH）分开提示。 */
    enum class Kind { NETWORK, AUTH, QUOTA, RATE_LIMIT, SERVER, BAD_RESPONSE, NOT_CONFIGURED }
}
