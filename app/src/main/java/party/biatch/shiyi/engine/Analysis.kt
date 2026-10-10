package party.biatch.shiyi.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import party.biatch.shiyi.domain.MemoryCategory

internal enum class Intent { REMEMBER, ASK, BOTH, CHAT }
internal enum class OperationKind { ADD, UPDATE, DELETE }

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
            val event = (operation["event"] as? JsonObject)?.let {
                EventInput(
                    title = it.string("title")?.takeIf(String::isNotBlank) ?: content,
                    location = it.string("location")?.takeIf(String::isNotBlank),
                    start = it.string("start").orEmpty(),
                    allDay = (it["all_day"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    weekday = it.string("weekday"),
                    repeat = it.string("repeat")?.lowercase(),
                    lunar = it.string("calendar")?.lowercase() == "lunar",
                    lunarYear = (it["lunar_year"] as? JsonPrimitive)?.intOrNull,
                    lunarMonth = (it["lunar_month"] as? JsonPrimitive)?.intOrNull,
                    lunarDay = (it["lunar_day"] as? JsonPrimitive)?.intOrNull,
                    lunarLeap = (it["lunar_leap"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    time = it.string("time")?.takeIf(String::isNotBlank),
                )
            }
            MemoryOperation(
                kind, (operation["target_id"] as? JsonPrimitive)?.longOrNull,
                content, MemoryCategory.fromKey(operation.string("category")), event,
            )
        }
        return Analysis(
            intent, root.string("search_query")?.takeIf(String::isNotBlank) ?: userText,
            operations, root.string("reply").orEmpty(),
        )
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
