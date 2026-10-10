package party.biatch.shiyi.data.backup

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import party.biatch.shiyi.data.MessageMetaCodec
import party.biatch.shiyi.data.db.*
import party.biatch.shiyi.domain.Role
import java.io.InputStream
import java.io.OutputStream

class BackupManager(private val db: AppDatabase, private val codec: BackupCodec) {
    suspend fun export(out: OutputStream) = withContext(Dispatchers.IO) {
        val data = db.withTransaction {
            BackupData(
                exportedAt = System.currentTimeMillis(),
                memories = db.memoryDao().all().map { BackupMemory(it.id, it.content,
                    party.biatch.shiyi.domain.MemoryCategory.fromKey(it.category), it.createdAt,
                    it.updatedAt, it.pinned, it.active, it.supersededBy, it.sourceMessageId) },
                events = db.eventDao().all().map { row -> row.toDomain().let {
                    BackupEvent(it.id, it.memoryId, it.title, it.location, it.startAt,
                        it.zoneId, it.allDay, it.remindAt, it.status, it.repeat,
                        it.lunarMonth, it.lunarDay, it.lunarLeap, it.remindDayBeforeAt, it.repeatMonthDay, it.remindMuted)
                } },
                messages = db.messageDao().all().map { BackupMessage(it.id, Role.valueOf(it.role),
                    it.content, it.createdAt, MessageMetaCodec.decode(it.metaJson)) },
            )
        }
        out.write(codec.encode(data).toByteArray(Charsets.UTF_8))
        out.flush()
    }

    suspend fun import(input: InputStream): Int = withContext(Dispatchers.IO) {
        val data = codec.decode(input.readBytes().toString(Charsets.UTF_8))
        db.write {
            db.eventDao().clear()
            db.memoryDao().clear() // ON DELETE CASCADE clears vectors too.
            db.messageDao().clear()
            data.memories.forEach { db.memoryDao().insert(MemoryEntity(it.id, it.content,
                it.category.name, it.createdAt, it.updatedAt, it.pinned, it.active,
                it.supersededBy, it.sourceMessageId)) }
            data.events.forEach { db.eventDao().insert(EventEntity(it.id, it.memoryId,
                it.title, it.location, it.startAt, it.zoneId, it.allDay,
                it.remindAt.joinToString(","), it.status.name, it.repeat.name,
                it.lunarMonth, it.lunarDay, it.lunarLeap, it.remindDayBeforeAt, it.repeatMonthDay, it.remindMuted)) }
            data.messages.forEach { db.messageDao().insert(MessageEntity(it.id, it.role.name,
                it.content, it.createdAt, MessageMetaCodec.encode(it.meta))) }
            data.memories.size
        }
    }
}
