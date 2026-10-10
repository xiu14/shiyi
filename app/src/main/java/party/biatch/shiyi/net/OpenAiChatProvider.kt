package party.biatch.shiyi.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import party.biatch.shiyi.domain.ChatProvider
import party.biatch.shiyi.domain.ChatRequest
import party.biatch.shiyi.domain.ProviderException
import okhttp3.OkHttpClient
import kotlin.coroutines.coroutineContext

class OpenAiChatProvider(
    endpoint: EndpointSource,
    client: OkHttpClient = HttpClients.client,
) : ChatProvider {
    private val http = ProviderHttp(endpoint, client)
    private val streamingHttp = ProviderHttp(endpoint, HttpClients.streaming(client))

    override suspend fun listModels(): List<String> = providerOperation {
        http.json("models").arrayValue("data")
            .map { it.objectValue().stringValue("id") }.distinct().sorted()
    }

    override suspend fun complete(request: ChatRequest): String = providerOperation {
        val result = try {
            http.json("chat/completions", request.body(stream = false))
        } catch (e: HttpFailure) {
            if (request.jsonMode && e.status == 400 && e.detail.contains("response_format", ignoreCase = true)) {
                http.json("chat/completions", request.body(stream = false, jsonMode = false))
            } else throw e
        }
        completionContent(result)
    }

    override fun stream(request: ChatRequest): Flow<String> = flow {
        streamingHttp.response("chat/completions", request.body(stream = true)) { response, key ->
            val body = response.body ?: badResponse()
            val subtype = body.contentType()?.subtype
            if (subtype == "json" || subtype?.endsWith("+json") == true) {
                val result = providerJson.parseToJsonElement(body.string()).objectValue()
                checkStreamError(result, key)
                emit(completionContent(result))
                return@response
            }
            val source = body.source()
            while (true) {
                coroutineContext.ensureActive()
                // Okio 会缓冲完整行，网络包边界不影响 JSON 或 UTF-8 字符。
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                if (data.isEmpty()) continue
                val chunk = providerJson.parseToJsonElement(data).objectValue()
                checkStreamError(chunk, key)
                val choices = chunk["choices"]
                if (choices == null || choices == JsonNull) continue
                val choice = (choices as? JsonArray ?: badResponse()).firstOrNull()?.objectValue() ?: continue
                val delta = choice["delta"]
                if (delta == null || delta == JsonNull) continue
                val deltaObject = delta.objectValue()
                val content = deltaObject["content"]
                if (content == null || content == JsonNull) continue
                val value = deltaObject.stringValue("content")
                if (value.isNotEmpty()) emit(value)
            }
        }
    }.catch { error ->
        // Flow.catch 只处理上游异常，下游 emit/collect 抛出的异常保持原样。
        providerOperation { throw error }
    }.flowOn(Dispatchers.IO)
}

private fun completionContent(result: JsonObject): String {
    val choice = result.arrayValue("choices").firstOrNull()?.objectValue() ?: badResponse()
    return (choice["message"] ?: badResponse()).objectValue().stringValue("content")
}

private fun checkStreamError(chunk: JsonObject, key: String) {
    if (chunk.containsKey("error")) {
        val detail = serverDetail(chunk.toString(), key).take(200)
        throw ProviderException(
            if (detail.isBlank()) "模型服务出错" else "模型服务出错：$detail",
            ProviderException.Kind.SERVER,
        )
    }
}

private fun ChatRequest.body(stream: Boolean, jsonMode: Boolean = this.jsonMode): JsonObject = buildJsonObject {
    put("model", model)
    put("messages", JsonArray(messages.map { turn ->
        buildJsonObject { put("role", turn.role); put("content", turn.content) }
    }))
    put("temperature", temperature)
    put("stream", stream)
    maxTokens?.let { put("max_tokens", it) }
    if (jsonMode) put("response_format", buildJsonObject { put("type", "json_object") })
}
