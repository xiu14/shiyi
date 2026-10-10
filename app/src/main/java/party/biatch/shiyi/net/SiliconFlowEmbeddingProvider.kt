package party.biatch.shiyi.net

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import party.biatch.shiyi.domain.EmbeddingProvider
import kotlin.math.sqrt

class SiliconFlowEmbeddingProvider(
    override val modelId: String,
    endpoint: EndpointSource,
    client: OkHttpClient = HttpClients.client,
) : EmbeddingProvider {
    private val http = ProviderHttp(endpoint, client)
    private val reducedDimensions = modelId.contains("4B", ignoreCase = true) || modelId.contains("8B", ignoreCase = true)

    override suspend fun embedDocuments(texts: List<String>): List<FloatArray> = providerOperation {
        texts.chunked(16).flatMap { batch ->
            val result = http.json("embeddings", buildJsonObject {
                put("model", modelId)
                put("input", JsonArray(batch.map(::JsonPrimitive)))
                put("encoding_format", "float")
                if (reducedDimensions) put("dimensions", 1024)
            })
            val entries = result.arrayValue("data").map { it.objectValue() }.sortedBy { it.indexValue("index") }
            if (entries.size != batch.size || entries.map { it.indexValue("index") } != batch.indices.toList()) badResponse()
            entries.map { entry ->
                val allValues = entry.arrayValue("embedding")
                val values = (if (reducedDimensions) allValues.take(1024) else allValues).map { it.numberValue() }
                if (values.isEmpty()) badResponse()
                val norm = sqrt(values.sumOf { it * it })
                if (!norm.isFinite() || norm == 0.0) badResponse()
                FloatArray(values.size) { index -> (values[index] / norm).toFloat() }
            }
        }
    }

    override suspend fun embedQuery(text: String): FloatArray =
        embedDocuments(listOf(QUERY_PREFIX + text)).single()

    companion object {
        const val QUERY_PREFIX = "Instruct: Given a user's question, retrieve the user's personal memories that answer the question\nQuery: "
    }
}
