package party.biatch.shiyi.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import party.biatch.shiyi.domain.ChatRequest
import party.biatch.shiyi.domain.ChatTurn
import party.biatch.shiyi.domain.ProviderException
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

class ProvidersTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private val key = "test-secret-never-log"
    private val chatRequest = ChatRequest("chat-model", listOf(ChatTurn("user", "你好")), maxTokens = 42)
    private val source: EndpointSource = { Endpoint(server.url("/").toString(), key) }
    private val completion = """{"choices":[{"message":{"content":"回答"}}]}"""

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        client = HttpClients.client.newBuilder()
            .dispatcher(Dispatcher())
            .connectionPool(ConnectionPool())
            .build()
    }

    @After fun tearDown() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        server.shutdown()
        client.dispatcher.executorService.shutdown()
    }

    @Test fun normalizesBaseUrls() {
        assertEquals("https://api.example.com/v1", normalizeBaseUrl(" https://api.example.com/ "))
        assertEquals("https://api.siliconflow.cn/v1", normalizeBaseUrl("https://api.siliconflow.cn/v1/"))
        assertEquals("https://example.com/proxy/v1", normalizeBaseUrl("https://example.com/proxy///"))
        assertEquals("https://example.com/v11/v1", normalizeBaseUrl("https://example.com/v11"))
        assertEquals("https://example.com/v1?route=chat", normalizeBaseUrl("https://example.com/v1/?route=chat"))
        assertEquals("", normalizeBaseUrl("  "))
    }

    @Test fun clientTimeoutsAndSharedResources() {
        assertEquals(15000, HttpClients.client.connectTimeoutMillis)
        assertEquals(60000, HttpClients.client.readTimeoutMillis)
        assertEquals(30000, HttpClients.client.writeTimeoutMillis)
        assertEquals(120000, HttpClients.streamingClient.readTimeoutMillis)
        assertSame(HttpClients.client.connectionPool, HttpClients.streamingClient.connectionPool)
        assertSame(HttpClients.client.dispatcher, HttpClients.streamingClient.dispatcher)
    }

    @Test fun modelsAreDistinctSortedAndAuthenticated() = runBlocking<Unit> {
        enqueue("""{"data":[{"id":"z","ignored":1},{"id":"a"},{"id":"z"}],"extra":true}""")
        assertEquals(listOf("a", "z"), chat().listModels())
        val request = takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer $key", request.getHeader("Authorization"))
    }

    @Test fun completeSendsRequestFieldsAndRetriesUnsupportedJsonModeOnce() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"unsupported response_format"}}"""))
        enqueue(completion)
        assertEquals("回答", chat().complete(chatRequest.copy(jsonMode = true)))
        val first = body(takeRequest())
        val second = body(takeRequest())
        assertEquals(JsonPrimitive(false), first["stream"])
        assertEquals("json_object", (first["response_format"] as JsonObject).stringValue("type"))
        assertFalse(second.containsKey("response_format"))
        assertEquals(first - "response_format", second)
        assertEquals("chat-model", first.stringValue("model"))
        assertEquals(JsonPrimitive(42), first["max_tokens"])
        assertEquals(JsonPrimitive(0.2), first["temperature"])
        assertEquals("你好", (first.arrayValue("messages")[0] as JsonObject).stringValue("content"))
    }

    @Test fun jsonModeFallbackIsOnlyOnce() = runBlocking<Unit> {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(400).setBody("response_format unsupported")) }
        expectKind(ProviderException.Kind.BAD_RESPONSE) { chat().complete(chatRequest.copy(jsonMode = true)) }
        assertEquals(2, server.requestCount)
    }

    @Test fun unrelated400DoesNotRetry() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(400).setBody("model unavailable"))
        expectKind(ProviderException.Kind.BAD_RESPONSE) { chat().complete(chatRequest.copy(jsonMode = true)) }
        assertEquals(1, server.requestCount)
    }

    @Test fun unsupportedFieldLateInErrorStillTriggersFallback() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(400).setBody("x".repeat(220) + " response_format unsupported"))
        enqueue(completion)
        assertEquals("回答", chat().complete(chatRequest.copy(jsonMode = true)))
        assertEquals(2, server.requestCount)
    }

    @Test fun streamBuffersSplitJsonUtf8AndIgnoresHeartbeatsAndReasoning() = runBlocking<Unit> {
        val sse = ": heartbeat\n" +
            "event: message\n" +
            "data: {}\n\n" +
            "data: {\"choices\":[]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"秘密推理\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":null}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\r\n\r\n" +
            "data:{\"choices\":[{\"delta\":{\"content\":\"世界\"}}]}\n\n" +
            "data: [DONE]\n\ndata: invalid-json\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setChunkedBody(sse, 1).throttleBody(7, 1, TimeUnit.MILLISECONDS))
        assertEquals(listOf("你好", "世界"), withTimeout(5000) { chat().stream(chatRequest).toList() })
        val request = takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("text/event-stream", request.getHeader("Accept"))
        assertEquals("Bearer $key", request.getHeader("Authorization"))
        assertEquals(JsonPrimitive(true), body(request)["stream"])
    }

    @Test fun streamAllowsEofWithoutDone() = runBlocking<Unit> {
        enqueue("data: {\"choices\":[{\"delta\":{\"content\":\"尾行\"}}]}")
        assertEquals(listOf("尾行"), chat().stream(chatRequest).toList())
    }

    @Test fun malformedStreamIsBadResponse() = runBlocking<Unit> {
        enqueue("data: broken-json\n")
        expectKind(ProviderException.Kind.BAD_RESPONSE) { chat().stream(chatRequest).toList() }
    }

    @Test fun streamNeverRetries429() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(429).setBody("limited"))
        expectKind(ProviderException.Kind.RATE_LIMIT) { chat().stream(chatRequest).toList() }
        assertEquals(1, server.requestCount)
    }

    @Test fun streamErrorChunkIsServerFailureWithRedactedTruncatedMessage() = runBlocking<Unit> {
        val message = "密钥 $key 不可用 " + "长".repeat(220)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: {\"error\":{\"message\":\"$message\",\"type\":\"upstream_error\"}}\n\ndata: [DONE]\n"))
        val error = expectKind(ProviderException.Kind.SERVER) { chat().stream(chatRequest).toList() }
        assertEquals("模型服务出错：" + message.replace(key, "[已隐藏]").take(200), error.message)
        assertFalse(error.message!!.contains(key))
        assertNull(error.cause)
        assertEquals(1, server.requestCount)
    }

    @Test fun streamFallsBackToSingleCompletionForJsonResponse() = runBlocking<Unit> {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json; charset=utf-8").setBody(completion))
        assertEquals(listOf("回答"), chat().stream(chatRequest).toList())
        assertEquals(JsonPrimitive(true), body(takeRequest())["stream"])
        assertEquals(1, server.requestCount)
    }

    @Test fun streamJsonFallbackRejectsMissingContent() = runBlocking<Unit> {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{\"choices\":[{\"message\":{}}]}"))
        expectKind(ProviderException.Kind.BAD_RESPONSE) { chat().stream(chatRequest).toList() }
    }

    @Test fun streamPreservesDownstreamExceptionsForSseAndJson() = runBlocking<Unit> {
        for (json in listOf(false, true)) {
            for (original in listOf(IllegalArgumentException("收集者失败"), IOException("收集者 IO 失败"))) {
                if (json) {
                    server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(completion))
                } else {
                    enqueue("data: {\"choices\":[{\"delta\":{\"content\":\"回答\"}}]}\n\ndata: [DONE]\n")
                }
                try {
                    // 与 flowOn 使用相同 dispatcher，直接验证 emit 向下游传播异常的路径。
                    withContext(Dispatchers.IO) { chat().stream(chatRequest).collect { throw original } }
                    fail("预期下游异常")
                } catch (error: Exception) {
                    assertEquals(original.javaClass, error.javaClass)
                    assertEquals(original.message, error.message)
                    // 协程栈恢复可能复制异常；原始异常仍须保留在 cause 链中。
                    assertSame(original, generateSequence(error as Throwable) { it.cause }.last())
                }
            }
        }
    }

    @Test fun maps402ToQuotaWithoutRetryAndRedactsKey() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(402)
            .setBody("{\"error\":{\"message\":\"Insufficient Balance $key\"}}"))
        val error = expectKind(ProviderException.Kind.QUOTA) { chat().complete(chatRequest) }
        assertEquals("余额不足或额度已用完：Insufficient Balance [已隐藏]", error.message)
        assertFalse(error.message!!.contains(key))
        assertEquals(1, server.requestCount)
    }

    @Test fun maps401And403WithoutRetryAndRedactsKey() = runBlocking<Unit> {
        for (status in listOf(401, 403)) {
            server.enqueue(MockResponse().setResponseCode(status)
                .setBody("""{"error":{"message":"密钥 $key 无效 ${"长".repeat(220)}"}}"""))
            val error = expectKind(ProviderException.Kind.AUTH) { chat().listModels() }
            assertFalse(error.message!!.contains(key))
            assertTrue(error.message!!.contains("认证失败"))
            assertTrue(error.message!!.length < 240)
            assertNull(error.cause)
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun maps429AfterOneRetry() = runBlocking<Unit> {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(429).setBody("rate limit")) }
        expectKind(ProviderException.Kind.RATE_LIMIT) { chat().listModels() }
        assertEquals(2, server.requestCount)
    }

    @Test fun mapsServerFailureAfterOneRetry() = runBlocking<Unit> {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(503).setBody("down")) }
        expectKind(ProviderException.Kind.SERVER) { chat().complete(chatRequest) }
        assertEquals(2, server.requestCount)
    }

    @Test fun transientFailuresRetryAndRecover() = runBlocking<Unit> {
        for (status in listOf(429, 500)) {
            server.enqueue(MockResponse().setResponseCode(status))
            enqueue(completion)
            assertEquals("回答", chat().complete(chatRequest))
        }
        assertEquals(4, server.requestCount)
    }

    @Test fun invalidOrMissingFieldsMapToBadResponse() = runBlocking<Unit> {
        for (payload in listOf("invalid", "{}", "[]", "{\"data\":[{}]}", "{\"data\":[{\"id\":7}]}")) {
            enqueue(payload)
            expectKind(ProviderException.Kind.BAD_RESPONSE) { chat().listModels() }
        }
        for (payload in listOf("{}", "{\"choices\":[]}", "{\"choices\":[{\"message\":{\"content\":null}}]}")) {
            enqueue(payload)
            expectKind(ProviderException.Kind.BAD_RESPONSE) { chat().complete(chatRequest) }
        }
        assertEquals(8, server.requestCount)
    }

    @Test fun timeoutMapsToNetwork() = runBlocking<Unit> {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val fastClient = client.newBuilder().readTimeout(100, TimeUnit.MILLISECONDS).build()
        withTimeout(3000) {
            expectKind(ProviderException.Kind.NETWORK) { OpenAiChatProvider(source, fastClient).listModels() }
        }
    }

    @Test fun unconfiguredProvidersNeverSendRequests() = runBlocking<Unit> {
        for (config in listOf(Endpoint("  ", key), Endpoint(server.url("/").toString(), null),
            Endpoint(server.url("/").toString(), "  "))) {
            val endpoint: EndpointSource = { config }
            val chat = OpenAiChatProvider(endpoint, client)
            expectKind(ProviderException.Kind.NOT_CONFIGURED) { chat.listModels() }
            expectKind(ProviderException.Kind.NOT_CONFIGURED) { chat.complete(chatRequest) }
            expectKind(ProviderException.Kind.NOT_CONFIGURED) { chat.stream(chatRequest).toList() }
            expectKind(ProviderException.Kind.NOT_CONFIGURED) {
                SiliconFlowEmbeddingProvider("0.6B", endpoint, client).embedQuery("查询")
            }
            expectKind(ProviderException.Kind.NOT_CONFIGURED) {
                SiliconFlowRerankProvider("0.6B", endpoint, client).rerank("查询", listOf("文档"))
            }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun readsLatestEndpointForEveryRequestIncludingRetry() = runBlocking<Unit> {
        var reads = 0
        val endpoint: EndpointSource = { reads++; Endpoint(server.url("/gateway/").toString(), "key-$reads") }
        server.enqueue(MockResponse().setResponseCode(500))
        enqueue("{\"data\":[]}")
        enqueue("{\"data\":[]}")
        val chat = OpenAiChatProvider(endpoint, client)
        chat.listModels()
        chat.listModels()
        assertEquals(3, reads)
        for (index in 1..3) {
            val request = takeRequest()
            assertEquals("Bearer key-$index", request.getHeader("Authorization"))
            assertEquals("/gateway/v1/models", request.path)
        }
    }

    @Test fun baseUrlQueryParametersDoNotBecomePartOfEndpointPath() = runBlocking<Unit> {
        enqueue("{\"data\":[]}")
        val endpoint: EndpointSource = { Endpoint(server.url("/v1/?route=chat").toString(), key) }
        OpenAiChatProvider(endpoint, client).listModels()
        assertEquals("/v1/models?route=chat", takeRequest().path)
    }

    @Test fun embeddingQueryHasPrefixAndDocumentsDoNotAndResultsAreSortedNormalized() = runBlocking<Unit> {
        enqueue("{\"data\":[{\"index\":0,\"embedding\":[3,4]}]}")
        val embedding = embedding()
        val query = embedding.embedQuery("钥匙在哪？")
        assertArrayEquals(floatArrayOf(0.6f, 0.8f), query, 0.00001f)
        val queryRequest = takeRequest()
        assertEquals("Bearer $key", queryRequest.getHeader("Authorization"))
        assertEquals("/v1/embeddings", queryRequest.path)
        val queryBody = body(queryRequest)
        assertEquals(SiliconFlowEmbeddingProvider.QUERY_PREFIX + "钥匙在哪？", queryBody.arrayValue("input")[0].jsonPrimitive.content)
        assertEquals("float", queryBody.stringValue("encoding_format"))
        assertFalse(queryBody.containsKey("dimensions"))
        enqueue("{\"data\":[{\"index\":1,\"embedding\":[0,2]},{\"index\":0,\"embedding\":[2,0]}]}")
        val documents = embedding.embedDocuments(listOf("记忆一", "记忆二"))
        assertArrayEquals(floatArrayOf(1f, 0f), documents[0], 0f)
        assertArrayEquals(floatArrayOf(0f, 1f), documents[1], 0f)
        assertEquals(listOf("记忆一", "记忆二"), body(takeRequest()).arrayValue("input").map { it.jsonPrimitive.content })
    }

    @Test fun embeddingBatchesAtMost16DocumentsAndPreservesGlobalOrder() = runBlocking<Unit> {
        for (size in listOf(16, 16, 1)) {
            enqueue("{\"data\":[" + (0 until size).reversed().joinToString(",") {
                "{\"index\":$it,\"embedding\":[${it + 1},1]}"
            } + "]}")
        }
        val texts = (0..32).map { "记忆$it" }
        val vectors = embedding().embedDocuments(texts)
        assertEquals(33, vectors.size)
        for ((batchIndex, size) in listOf(16, 16, 1).withIndex()) {
            val input = body(takeRequest()).arrayValue("input").map { it.jsonPrimitive.content }
            assertEquals(texts.drop(batchIndex * 16).take(size), input)
        }
        assertArrayEquals(vectors[0], vectors[16], 0f)
        assertTrue(vectors[15][0] > vectors[0][0])
    }

    @Test fun largeEmbeddingModelsRequestDimensionsAndTruncateBeforeNormalization() = runBlocking<Unit> {
        for (model in listOf("Qwen/Qwen3-Embedding-4B", "Qwen/Qwen3-Embedding-8B")) {
            val values = List(1024) { "1" } + List(1024) { "100" }
            enqueue("{\"data\":[{\"index\":0,\"embedding\":[${values.joinToString(",")}]}]}")
            val vector = embedding(model).embedDocuments(listOf("记忆")).single()
            assertEquals(1024, vector.size)
            assertEquals(1.0, sqrt(vector.sumOf { it.toDouble() * it }), 0.000001)
            assertEquals(1f / 32, vector[0], 0f)
            assertEquals(JsonPrimitive(1024), body(takeRequest())["dimensions"])
        }
    }

    @Test fun smallModelDoesNotTruncateAndLargeModelAcceptsShorterVector() = runBlocking<Unit> {
        enqueue("{\"data\":[{\"index\":0,\"embedding\":[${List(1025) { "1" }.joinToString(",")}]}]}")
        assertEquals(1025, embedding().embedQuery("问题").size)
        enqueue("{\"data\":[{\"index\":0,\"embedding\":[3,4]}]}")
        assertArrayEquals(floatArrayOf(0.6f, 0.8f), embedding("4B").embedQuery("问题"), 0.000001f)
    }

    @Test fun invalidEmbeddingIndicesOrVectorsAreBadResponse() = runBlocking<Unit> {
        for (data in listOf("[]", "[{\"index\":1,\"embedding\":[1]}]", "[{\"index\":0,\"embedding\":[]}]",
            "[{\"index\":0,\"embedding\":[0,0]}]", "[{\"index\":0,\"embedding\":[\"1\"]}]")) {
            enqueue("{\"data\":$data}")
            expectKind(ProviderException.Kind.BAD_RESPONSE) { embedding().embedQuery("问题") }
        }
        enqueue("{\"data\":[{\"index\":0,\"embedding\":[1]},{\"index\":0,\"embedding\":[1]}]}")
        expectKind(ProviderException.Kind.BAD_RESPONSE) { embedding().embedDocuments(listOf("一", "二")) }
    }

    @Test fun rerankSortsScoresAndSendsTopN() = runBlocking<Unit> {
        enqueue("{\"results\":[{\"index\":0,\"relevance_score\":0.1},{\"index\":2,\"relevance_score\":0.9},{\"index\":1,\"relevance_score\":0.4}]}")
        val hits = rerank().rerank("问题", listOf("一", "二", "三"), topN = 3)
        assertEquals(listOf(2, 1, 0), hits.map { it.index })
        assertEquals(listOf(0.9, 0.4, 0.1), hits.map { it.score })
        val request = takeRequest()
        assertEquals("Bearer $key", request.getHeader("Authorization"))
        assertEquals("/v1/rerank", request.path)
        val body = body(request)
        assertEquals("rerank-model", body.stringValue("model"))
        assertEquals("问题", body.stringValue("query"))
        assertEquals(JsonPrimitive(false), body["return_documents"])
        assertEquals(JsonPrimitive(3), body["top_n"])
        assertEquals(3, body.arrayValue("documents").size)
    }

    @Test fun rerankOmitsOptionalTopN() = runBlocking<Unit> {
        enqueue("{\"results\":[]}")
        assertTrue(rerank().rerank("问题", listOf("文档")).isEmpty())
        assertFalse(body(takeRequest()).containsKey("top_n"))
    }

    @Test fun invalidRerankResultsAreBadResponse() = runBlocking<Unit> {
        for (results in listOf("[{}]", "[{\"index\":2,\"relevance_score\":0.4}]", "[{\"index\":0,\"relevance_score\":\"0.4\"}]",
            "[{\"index\":0,\"relevance_score\":0.4},{\"index\":0,\"relevance_score\":0.2}]")) {
            enqueue("{\"results\":$results}")
            expectKind(ProviderException.Kind.BAD_RESPONSE) { rerank().rerank("问题", listOf("文档")) }
        }
    }

    @Test fun emptyDocumentListsDoNotSendRequests() = runBlocking<Unit> {
        assertTrue(embedding().embedDocuments(emptyList()).isEmpty())
        assertTrue(rerank().rerank("问题", emptyList()).isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test fun cancelsStreamWhileBlockedReadingBody() = runBlocking<Unit> {
        // 声明尚未发送完的 body，让客户端等下一行；不使用服务端 sleep，便于可靠关闭。
        server.enqueue(MockResponse().setBody("data: {\"choices\":[{\"delta\":{\"content\":\"开始\"}}]}\n\n")
            .setHeader("Content-Length", 10000))
        val startedCall = CompletableDeferred<Call>()
        val firstDelta = CompletableDeferred<String>()
        val observedClient = client.newBuilder().eventListener(object : EventListener() {
            override fun callStart(call: Call) { startedCall.complete(call) }
        }).build()
        val provider = OpenAiChatProvider(source, observedClient)
        val job = launch { provider.stream(chatRequest).onEach { firstDelta.complete(it) }.toList() }
        assertEquals("开始", withTimeout(3000) { firstDelta.await() })
        withTimeout(2000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertTrue(startedCall.await().isCanceled())
    }

    @Test fun cancelsNonStreamingCallBeforeHeaders() = runBlocking<Unit> {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val result = async { chat().complete(chatRequest) }
        withContext(Dispatchers.IO) { takeRequest() }
        withTimeout(2000) { result.cancelAndJoin() }
        assertTrue(result.isCancelled)
    }

    private fun chat() = OpenAiChatProvider(source, client)
    private fun embedding(model: String = "Qwen/Qwen3-Embedding-0.6B") = SiliconFlowEmbeddingProvider(model, source, client)
    private fun rerank() = SiliconFlowRerankProvider("rerank-model", source, client)
    private fun enqueue(payload: String) { server.enqueue(MockResponse().setBody(payload)) }
    private fun takeRequest(): RecordedRequest = server.takeRequest(3, TimeUnit.SECONDS) ?: error("未收到请求")
    private fun body(request: RecordedRequest): JsonObject = providerJson.parseToJsonElement(request.body.readUtf8()).objectValue()

    private suspend fun expectKind(kind: ProviderException.Kind, block: suspend () -> Unit): ProviderException {
        try { block() } catch (error: ProviderException) {
            assertEquals(kind, error.kind)
            return error
        } catch (error: CancellationException) { throw error }
        throw AssertionError("预期 ProviderException: $kind")
    }
}
