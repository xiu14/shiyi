package party.biatch.shiyi.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import party.biatch.shiyi.domain.*

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,
    val content: String,
    val createdAt: Long,
    val metaJson: String,
)

@Entity(tableName = "memories", indices = [Index("active")])
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val content: String,
    val category: String,
    val createdAt: Long,
    val updatedAt: Long,
    val pinned: Boolean = false,
    val active: Boolean = true,
    val supersededBy: Long? = null,
    val sourceMessageId: Long? = null,
) {
    fun toDomain() = Memory(id, content, MemoryCategory.fromKey(category), createdAt,
        updatedAt, pinned, active, supersededBy, sourceMessageId)
}

@Entity(
    tableName = "memory_vectors", primaryKeys = ["memoryId", "modelId"],
    foreignKeys = [ForeignKey(entity = MemoryEntity::class, parentColumns = ["id"],
        childColumns = ["memoryId"], onDelete = ForeignKey.CASCADE)],
)
data class VectorEntity(val memoryId: Long, val modelId: String, val dim: Int, val vector: ByteArray)

@Entity(
    tableName = "events", indices = [Index("memoryId"), Index("startAt")],
    foreignKeys = [ForeignKey(entity = MemoryEntity::class, parentColumns = ["id"],
        childColumns = ["memoryId"], onDelete = ForeignKey.CASCADE)],
)
data class EventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memoryId: Long,
    val title: String,
    val location: String?,
    val startAt: Long,
    val zoneId: String,
    val allDay: Boolean,
    val remindAtCsv: String,
    val status: String,
    // 版本 2 新增（Migrations.kt）
    @ColumnInfo(defaultValue = "NONE") val repeatRule: String = EventRepeat.NONE.name,
    val lunarMonth: Int? = null,
    val lunarDay: Int? = null,
    @ColumnInfo(defaultValue = "0") val lunarLeap: Boolean = false,
    val remindDayBeforeAt: String? = null,
    val repeatMonthDay: String? = null,
    // 版本 3 新增
    @ColumnInfo(defaultValue = "0") val remindMuted: Boolean = false,
) {
    fun toDomain() = MemoryEvent(id, memoryId, title, location, startAt, zoneId, allDay,
        if (remindAtCsv.isEmpty()) emptyList() else remindAtCsv.split(',').map(String::toLong),
        EventStatus.valueOf(status),
        EventRepeat.entries.firstOrNull { it.name == repeatRule } ?: EventRepeat.NONE,
        lunarMonth, lunarDay, lunarLeap, remindDayBeforeAt, repeatMonthDay, remindMuted)

    companion object {
        fun from(event: MemoryEvent) = EventEntity(event.id, event.memoryId, event.title,
            event.location, event.startAt, event.zoneId, event.allDay,
            event.remindAt.joinToString(","), event.status.name, event.repeat.name,
            event.lunarMonth, event.lunarDay, event.lunarLeap, event.remindDayBeforeAt, event.repeatMonthDay, event.remindMuted)
    }
}
