package party.biatch.shiyi.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import party.biatch.shiyi.domain.ProviderException
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resumeWithException

@OptIn(ExperimentalSerializationApi::class)
internal val providerJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

internal class HttpFailure(val status: Int, val detail: String) : Exception() {
    fun asProviderException(): ProviderException {
        val (kind, message) = when (status) {
            401, 403 -> ProviderException.Kind.AUTH to "认证失败，请检查 API 密钥"
            402 -> ProviderException.Kind.QUOTA to "余额不足或额度已用完"
            429 -> ProviderException.Kind.RATE_LIMIT to "请求过于频繁，请稍后重试"
            in 500..599 -> ProviderException.Kind.SERVER to "服务端暂时不可用，请稍后重试"
            else -> ProviderException.Kind.BAD_RESPONSE to "服务请求失败（HTTP $status）"
        }
        return ProviderException(if (detail.isBlank()) message else "$message：${detail.take(200)}", kind)
    }
}

internal suspend fun <T> providerOperation(block: suspend () -> T): T {
    try {
        return block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpFailure) {
        throw e.asProviderException()
    } catch (e: IOException) {
        coroutineContext.ensureActive()
        // 不携带底层异常：它可能包含 URL、请求头或服务端回显的密钥。
        throw ProviderException("网络连接失败或超时，请稍后重试", ProviderException.Kind.NETWORK)
    } catch (e: SerializationException) {
        badResponse()
    } catch (e: IllegalArgumentException) {
        badResponse()
    }
}

internal fun badResponse(): Nothing =
    throw ProviderException("服务返回的数据格式不正确或缺少必要字段", ProviderException.Kind.BAD_RESPONSE)

internal class ProviderHttp(private val endpoint: EndpointSource, private val client: OkHttpClient) {
    suspend fun json(path: String, body: JsonObject? = null): JsonObject = withContext(Dispatchers.IO) {
        for (attempt in 0..1) {
            try {
                return@withContext response(path, body) { response, _ ->
                    val text = response.body?.string() ?: badResponse()
                    providerJson.parseToJsonElement(text).objectValue()
                }
            } catch (e: HttpFailure) {
                if (attempt == 0 && (e.status == 429 || e.status in 500..599)) {
                    delay(500)
                } else {
                    throw e
                }
            }
        }
        error("unreachable")
    }

    suspend fun <T> response(path: String, body: JsonObject?, read: suspend (Response, String) -> T): T {
        val config = endpoint()
        val key = config.apiKey?.trim()
        val base = normalizeBaseUrl(config.baseUrl)
        if (base.isBlank() || key.isNullOrBlank()) {
            throw ProviderException("请先配置服务地址和 API 密钥", ProviderException.Kind.NOT_CONFIGURED)
        }
        val url = base.toHttpUrlOrNull()?.newBuilder()?.addPathSegments(path)?.build()
            ?: throw ProviderException("服务地址格式不正确", ProviderException.Kind.NOT_CONFIGURED)
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer $key")
            .header("Accept", if (body?.get("stream") == JsonPrimitive(true)) "text/event-stream" else "application/json")
            .apply { if (body != null) post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())) }
            .build()
        return coroutineScope {
            val call = client.newCall(request)
            // 此子协程在父协程取消时立即取消 call，包括阻塞的 body/SSE 读取。
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.awaitResponse().use { response ->
                    if (!response.isSuccessful) {
                        val raw = response.body?.string().orEmpty()
                        throw HttpFailure(response.code, serverDetail(raw, key))
                    }
                    read(response, key)
                }
            } finally {
                cancellation.cancel()
            }
        }
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, value, _ -> value.close() }
        }
    })
}

internal fun serverDetail(raw: String, key: String): String {
    val text = try {
        val root = providerJson.parseToJsonElement(raw) as? JsonObject
        val error = root?.get("error")
        ((error as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull
            ?: (error as? JsonPrimitive)?.contentOrNull
            ?: (root?.get("message") as? JsonPrimitive)?.contentOrNull ?: raw
    } catch (_: SerializationException) { raw }
    val escapedKey = JsonPrimitive(key).toString().removeSurrounding("\"")
    return text.replace(key, "[已隐藏]").replace(escapedKey, "[已隐藏]")
}

internal fun JsonElement.objectValue(): JsonObject = this as? JsonObject ?: badResponse()
internal fun JsonObject.arrayValue(name: String): JsonArray = this[name] as? JsonArray ?: badResponse()
internal fun JsonObject.stringValue(name: String): String {
    val value = this[name] as? JsonPrimitive ?: badResponse()
    return if (value.isString) value.content else badResponse()
}
internal fun JsonObject.indexValue(name: String): Int {
    val value = this[name] as? JsonPrimitive ?: badResponse()
    return if (!value.isString) value.intOrNull ?: badResponse() else badResponse()
}
internal fun JsonElement.numberValue(): Double {
    val value = this as? JsonPrimitive ?: badResponse()
    return if (!value.isString) value.doubleOrNull?.takeIf { it.isFinite() } ?: badResponse() else badResponse()
}
