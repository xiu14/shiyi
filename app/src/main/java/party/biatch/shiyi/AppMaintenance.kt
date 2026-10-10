package party.biatch.shiyi

import party.biatch.shiyi.data.backup.BackupManager
import party.biatch.shiyi.domain.ChatProvider
import party.biatch.shiyi.domain.DataMaintenance
import party.biatch.shiyi.domain.EmbeddingProvider
import party.biatch.shiyi.domain.MemoryStore
import java.io.InputStream
import java.io.OutputStream

class AppMaintenance(
    private val memories: MemoryStore,
    private val embedding: () -> EmbeddingProvider,
    private val backup: BackupManager,
    private val chat: ChatProvider,
) : DataMaintenance {

    override suspend fun reindex(onProgress: (done: Int, total: Int) -> Unit) {
        val provider = embedding()
        val total = memories.activeCount()
        var missing = memories.missingVectors(provider.modelId, Int.MAX_VALUE).size
        var done = total - missing
        onProgress(done, total)
        while (missing > 0) {
            val batch = memories.missingVectors(provider.modelId, BATCH)
            if (batch.isEmpty()) break
            val vectors = provider.embedDocuments(batch.map { it.content })
            batch.zip(vectors).forEach { (memory, vector) -> memories.putVector(memory.id, vector, provider.modelId) }
            done += batch.size
            missing -= batch.size
            onProgress(done, total)
        }
    }

    override suspend fun export(out: OutputStream) = backup.export(out)

    override suspend fun import(input: InputStream): Int = backup.import(input)

    override suspend fun probeSilicon(): Long {
        val start = System.nanoTime()
        embedding().embedQuery("连接测试")
        return (System.nanoTime() - start) / 1_000_000
    }

    override suspend fun pullChatModels(): List<String> = chat.listModels()

    private companion object {
        const val BATCH = 16
    }
}
