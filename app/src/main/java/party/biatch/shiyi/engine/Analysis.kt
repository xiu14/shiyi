package party.biatch.shiyi.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import party.biatch.shiyi.domain.MemoryCategory

internal enum class Intent { REMEMBER, ASK, BOTH, CHAT }
internal enum class OperationKind { ADD, UPDATE, DELETE }

/** 更新记忆时日程怎么处理；模型没写（null）时按有没有 event 和内容里的日期推断。 */
internal enum class ScheduleAction { KEEP, SET, REMOVE }

/** 用户在对话里对提醒的要求；没提到为 null。 */
internal sealed interface RemindRequest {
    /** 前一天提醒，没说时刻。 */
    data object DayBefore : RemindRequest
    /** 前一天的 [time]（HH:mm）提醒。 */
    data class DayBeforeAt(val time: String) : RemindRequest
    data object None : RemindRequest
    /** 提前其他天数等还做不到的要求，要告诉用户没有设成。 */
    data object Unsupported : RemindRequest
}

internal data class Analysis(
    val intent: Intent,
    val searchQuery: String,
    val operations: List<MemoryOperation> = emptyList(),
    val reply: String = "",
)

internal data class MemoryOperation(
    val kind: OperationKind,
    val targetId: Long?,
    val content: String,
    val category: MemoryCategory,
    val event: EventInput?,
    val schedule: ScheduleAction? = null,
    val remind: RemindRequest? = null,
)

internal data class EventInput(
    val title: String,
    val location: String?,
    val start: String,
    val allDay: Boolean,
    val weekday: String?,
    /** "yearly" 表示每年重复（生日、纪念日等），否则一次性。 */
    val repeat: String? = null,
    /** 用户说的是农历：只用下面的农历字段，公历由代码查表换算。 */
    val lunar: Boolean = false,
    val lunarYear: Int? = null,
    val lunarMonth: Int? = null,
    val lunarDay: Int? = null,
    val lunarLeap: Boolean = false,
    /** 农历事件的时刻 HH:mm，可省略。 */
    val time: String? = null,
)

internal object AnalysisParser {
    private val json = Json { isLenient = true }

    fun parse(raw: String, userText: String): Analysis {
        val fallback = Analysis(Intent.ASK, userText)
        val first = raw.indexOf('{')
        val last = raw.lastIndexOf('}')
        if (first < 0 || last < first) return fallback
        val root = try {
            json.parseToJsonElement(raw.substring(first, last + 1)) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return fallback
        val intent = when (root.string("intent")?.lowercase()) {
            "remember" -> Intent.REMEMBER
            "ask" -> Intent.ASK
            "both" -> Intent.BOTH
            "chat" -> Intent.CHAT
            else -> return fallback
        }
        val operations = (root["operations"] as? JsonArray).orEmpty().mapNotNull { value ->
            val operation = value as? JsonObject ?: return@mapNotNull null
            val kind = when (operation.string("op")?.lowercase()) {
                "add" -> OperationKind.ADD
                "update" -> OperationKind.UPDATE
                "delete" -> OperationKind.DELETE
                else -> return@mapNotNull null
            }
            val content = operation.string("content")?.trim().orEmpty()
            if (kind != OperationKind.DELETE && content.isBlank()) return@mapNotNull null
            val event = parseEvent(operation["event"], content)
            MemoryOperation(
                kind, (operation["target_id"] as? JsonPrimitive)?.longOrNull,
                content, MemoryCategory.fromKey(operation.string("category")), event,
                schedule = when (operation.string("schedule")?.lowercase()) {
                    "keep" -> ScheduleAction.KEEP
                    "set" -> ScheduleAction.SET
                    "remove" -> ScheduleAction.REMOVE
                    else -> null
                },
                remind = remind(operation.string("remind") ?: (operation["event"] as? JsonObject)?.string("remind")),
            )
        }
        return Analysis(
            intent, root.string("search_query")?.takeIf(String::isNotBlank) ?: userText,
            operations, root.string("reply").orEmpty(),
        )
    }

    private fun remind(value: String?): RemindRequest? = when (val text = value?.trim()?.lowercase().orEmpty()) {
        "", "null", "default" -> null
        "day_before" -> RemindRequest.DayBefore
        "none" -> RemindRequest.None
        else -> EventPlanner.parseClock(text)?.let { RemindRequest.DayBeforeAt("%02d:%02d".format(it.hour, it.minute)) }
            ?: RemindRequest.Unsupported
    }

    /** 没写、null 或空串算没提时间；写成字符串或数组等不合规的形式仍算给了时间，不能当成没提。 */
    private fun parseEvent(value: JsonElement?, content: String): EventInput? {
        val fields = value as? JsonObject ?: (value as? JsonArray)?.firstOrNull() as? JsonObject
        if (fields == null) {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
            if (text.isEmpty() || text.lowercase() in setOf("none", "null", "无")) return null
            return EventInput(content, null, text, allDay = false, weekday = null)
        }
        return EventInput(
            title = fields.string("title")?.takeIf(String::isNotBlank) ?: content,
            location = fields.string("location")?.takeIf(String::isNotBlank),
            start = fields.string("start").orEmpty(),
            allDay = (fields["all_day"] as? JsonPrimitive)?.booleanOrNull ?: false,
            weekday = fields.string("weekday"),
            repeat = fields.string("repeat")?.lowercase(),
            lunar = fields.string("calendar")?.lowercase() == "lunar",
            lunarYear = (fields["lunar_year"] as? JsonPrimitive)?.intOrNull,
            lunarMonth = (fields["lunar_month"] as? JsonPrimitive)?.intOrNull,
            lunarDay = (fields["lunar_day"] as? JsonPrimitive)?.intOrNull,
            lunarLeap = (fields["lunar_leap"] as? JsonPrimitive)?.booleanOrNull ?: false,
            time = fields.string("time")?.takeIf(String::isNotBlank),
        )
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
