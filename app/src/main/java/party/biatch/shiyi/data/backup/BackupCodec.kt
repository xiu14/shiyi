package party.biatch.shiyi.data.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import party.biatch.shiyi.domain.*

@Serializable
data class BackupMemory(
    val id: Long, val content: String, val category: MemoryCategory,
    val createdAt: Long, val updatedAt: Long, val pinned: Boolean,
    val active: Boolean, val supersededBy: Long?, val sourceMessageId: Long?,
)

@Serializable
data class BackupEvent(
    val id: Long, val memoryId: Long, val title: String, val location: String?,
    val startAt: Long, val zoneId: String, val allDay: Boolean,
    val remindAt: List<Long>, val status: EventStatus,
    // 版本 2 新增；读版本 1 时取默认值
    val repeat: EventRepeat = EventRepeat.NONE,
    val lunarMonth: Int? = null, val lunarDay: Int? = null, val lunarLeap: Boolean = false,
    val remindDayBeforeAt: String? = null,
    val repeatMonthDay: String? = null,
    // 版本 3 新增
    val remindMuted: Boolean = false,
)

@Serializable
data class BackupMessage(
    val id: Long, val role: Role, val content: String,
    val createdAt: Long, val meta: MessageMeta,
)

@Serializable
data class BackupData(
    val exportedAt: Long,
    val memories: List<BackupMemory> = emptyList(),
    val events: List<BackupEvent> = emptyList(),
    val messages: List<BackupMessage> = emptyList(),
    val format: String = "shiyi-backup",
    val version: Int = BackupCodec.VERSION,
)

class BackupCodec {
    companion object {
        /** 2：事件加入每年重复、农历日期与单独的提醒时刻（0.3.0）；3：事件可设为不提醒（0.3.1）。 */
        const val VERSION = 3
        private val SUPPORTED = 1..VERSION
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(data: BackupData): String {
        validate(data)
        return json.encodeToString(data)
    }

    fun decode(value: String): BackupData {
        val root = try { json.parseToJsonElement(value).jsonObject }
        catch (error: Exception) { throw IllegalArgumentException("备份 JSON 格式无效", error) }
        require((root["format"] as? JsonPrimitive)?.contentOrNull == "shiyi-backup") { "不是拾忆备份文件" }
        val version = (root["version"] as? JsonPrimitive)?.intOrNull
        require(version in SUPPORTED) { "不支持的备份版本：${version ?: "缺失"}，当前支持版本 1–$VERSION" }
        val data = try { json.decodeFromJsonElement<BackupData>(root) }
        catch (error: Exception) { throw IllegalArgumentException("备份数据格式无效", error) }
        validate(data)
        return data
    }

    private fun validate(data: BackupData) {
        require(data.format == "shiyi-backup") { "不是拾忆备份文件" }
        require(data.version in SUPPORTED) { "不支持的备份版本：${data.version}，当前支持版本 1–$VERSION" }
        fun validIds(ids: List<Long>) = ids.all { it > 0 } && ids.distinct().size == ids.size
        require(validIds(data.memories.map { it.id }) && validIds(data.events.map { it.id }) &&
            validIds(data.messages.map { it.id })) { "备份包含重复或无效的 ID" }
        val memoryIds = data.memories.map { it.id }.toSet()
        require(data.events.all { it.memoryId in memoryIds }) { "备份事件引用的记忆不存在" }
        // Deleted messages and replacement memories can legitimately leave historical references.
    }
}
