package party.biatch.shiyi.domain

import kotlinx.serialization.Serializable

/** 时间统一用 epoch 毫秒；需要日历语义时配合 zoneId。 */

@Serializable
enum class MemoryCategory(val label: String) {
    PROFILE("个人资料"),
    PREFERENCE("偏好"),
    HEALTH("健康"),
    RELATION("人际"),
    EVENT("事件"),
    OTHER("其他");

    companion object {
        fun fromKey(key: String?): MemoryCategory =
            entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: OTHER
    }
}

data class Memory(
    val id: Long,
    val content: String,
    val category: MemoryCategory,
    val createdAt: Long,
    val updatedAt: Long,
    val pinned: Boolean,
    /** false 表示已被更新取代或已删除，仍保留用于历史与撤销。 */
    val active: Boolean,
    /** 被哪条新记忆取代；用于查看历史版本。 */
    val supersededBy: Long?,
    val sourceMessageId: Long?,
)

@Serializable
enum class EventStatus { UPCOMING, DONE, CANCELLED }

data class MemoryEvent(
    val id: Long,
    val memoryId: Long,
    val title: String,
    val location: String?,
    val startAt: Long,
    val zoneId: String,
    val allDay: Boolean,
    /** 相对 startAt 的提前量（分钟），例如前一天 20:00 由调度器换算。 */
    val remindAt: List<Long>,
    val status: EventStatus,
)

/** 检索命中：记忆 + 重排分数（没有重排时为向量相似度）。 */
data class RetrievedMemory(
    val memory: Memory,
    val score: Double,
)

/** 对话里展示的引用。index 从 1 开始，对应回答中的 [n]。 */
@Serializable
data class Citation(
    val index: Int,
    val memoryId: Long,
    val summary: String,
    val recordedAt: Long,
)

/** 一次写入操作的结果，用于「已记下」卡片和撤销。 */
@Serializable
data class RememberedItem(
    val memoryId: Long,
    val content: String,
    val category: MemoryCategory,
    /** 若此条是更新，则为被取代的旧记忆 id。撤销时恢复它。 */
    val replacedMemoryId: Long? = null,
    val eventId: Long? = null,
    val eventStartAt: Long? = null,
    val eventLocation: String? = null,
    val remindAt: List<Long> = emptyList(),
    /** 日期校验失败等需要用户留意的提示，例如「10月17日是周六，不是周五」。 */
    val warning: String? = null,
)

@Serializable
enum class Role { USER, ASSISTANT }

/** 存在 messages.metaJson 里，UI 据此渲染卡片、引用和状态。 */
@Serializable
data class MessageMeta(
    val remembered: List<RememberedItem> = emptyList(),
    val citations: List<Citation> = emptyList(),
    /** 回答是「没有记录」类的拒答。 */
    val noRecord: Boolean = false,
    /** 「已记下」已被用户撤销。 */
    val undone: Boolean = false,
    /** 生成该回答使用的对话模型。 */
    val model: String? = null,
    /** 出错时的说明（如网络失败），UI 显示为淡色提示。 */
    val error: String? = null,
)

data class ChatMessage(
    val id: Long,
    val role: Role,
    val content: String,
    val createdAt: Long,
    val meta: MessageMeta,
)
