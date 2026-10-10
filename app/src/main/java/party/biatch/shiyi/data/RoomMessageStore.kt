package party.biatch.shiyi.data

import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import party.biatch.shiyi.data.db.AppDatabase
import party.biatch.shiyi.data.db.MessageEntity
import party.biatch.shiyi.domain.*

object MessageMetaCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    fun encode(meta: MessageMeta): String = json.encodeToString(meta)
    fun decode(value: String): MessageMeta = json.decodeFromString(value)
}

class RoomMessageStore(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) : MessageStore {
    private val messages = db.messageDao()
    private fun MessageEntity.toDomain() = ChatMessage(id, Role.valueOf(role), content,
        createdAt, MessageMetaCodec.decode(metaJson))

    override fun observeAll() = messages.observeAll().map { rows -> rows.map { it.toDomain() } }
    override suspend fun recent(limit: Int) = if (limit <= 0) emptyList() else
        messages.recent(limit).asReversed().map { it.toDomain() }
    override suspend fun add(role: Role, content: String, meta: MessageMeta) = db.write {
        messages.insert(MessageEntity(role = role.name, content = content,
            createdAt = clock(), metaJson = MessageMetaCodec.encode(meta)))
    }
    override suspend fun update(id: Long, content: String, meta: MessageMeta) = db.write {
        messages.update(id, content, MessageMetaCodec.encode(meta))
    }
    override suspend fun get(id: Long) = messages.get(id)?.toDomain()
}
