package party.biatch.shiyi.net

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import party.biatch.shiyi.domain.RerankHit
import party.biatch.shiyi.domain.RerankProvider

class SiliconFlowRerankProvider(
    private val modelId: String,
    endpoint: EndpointSource,
    client: OkHttpClient = HttpClients.client,
) : RerankProvider {
    private val http = ProviderHttp(endpoint, client)

    override suspend fun rerank(query: String, documents: List<String>, topN: Int?): List<RerankHit> = providerOperation {
        require(topN == null || topN > 0)
        if (documents.isEmpty()) return@providerOperation emptyList()
        val response = http.json("rerank", buildJsonObject {
            put("model", modelId)
            put("query", query)
            put("documents", JsonArray(documents.map(::JsonPrimitive)))
            put("return_documents", false)
            topN?.let { put("top_n", it) }
        })
        val hits = response.arrayValue("results").map {
            val result = it.objectValue()
            val index = result.indexValue("index")
            if (index !in documents.indices) badResponse()
            RerankHit(index, (result["relevance_score"] ?: badResponse()).numberValue())
        }
        if (hits.map { it.index }.distinct().size != hits.size) badResponse()
        hits.sortedByDescending { it.score }
    }
}
