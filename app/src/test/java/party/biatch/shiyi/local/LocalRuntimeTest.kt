package party.biatch.shiyi.local

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 用桌面版 onnxruntime 跑 App 的推理代码，对照 Python 结果。需要约 3 GB 内存，默认跳过：
 * SHIYI_LOCAL_MODELS=1 ./gradlew :app:testDebugUnitTest --tests '*LocalRuntimeTest*' --rerun
 */
class LocalRuntimeTest {
    private val root = File("../eval/local/models")
    private val golden by lazy {
        Json.parseToJsonElement(javaClass.getResource("/local-models/golden.json")!!.readText()).jsonObject
    }

    private fun runtime(): LocalRuntime {
        assumeTrue("设置 SHIYI_LOCAL_MODELS=1 运行", System.getenv("SHIYI_LOCAL_MODELS") == "1")
        val dir = Files.createTempDirectory("shiyi-models").toFile().apply { deleteOnExit() }
        mapOf(
            LocalModelFiles.VOCAB to "embedding_qdrant/vocab.json",
            LocalModelFiles.MERGES to "embedding_qdrant/merges.txt",
            LocalModelFiles.EMBEDDING to "embedding_qdrant/onnx/model_quantized.onnx",
            LocalModelFiles.RERANKER to "reranker/onnx/model_q4_yesno.onnx",
        ).forEach { (spec, source) ->
            Files.createSymbolicLink(File(dir, spec.name).toPath(), File(root, source).absoluteFile.toPath())
        }
        return LocalRuntime(dir)
    }

    @Test fun matchesPythonVectorsAndScores() = runBlocking {
        val runtime = runtime()
        val embedding = LocalEmbeddingProvider(runtime)
        for (item in golden.getValue("embedding_vectors").jsonArray) {
            val o = item.jsonObject
            val expected = o.getValue("vector").jsonArray.map { it.jsonPrimitive.double }
            val actual = o["text"]?.let { embedding.embedDocuments(listOf(it.jsonPrimitive.content)).single() }
                ?: embedding.embedQuery(o.getValue("query").jsonPrimitive.content)
            val cosine = expected.indices.sumOf { expected[it] * actual[it] }
            assertTrue("余弦 $cosine", cosine > 0.9999)
        }
        // 按问题分组走 scoreAll（共享开头的 KV 缓存），对照 Python 的整段计算结果
        val pairs = golden.getValue("rerank_scores").jsonArray.map { it.jsonObject }
        for ((query, group) in pairs.groupBy { it.getValue("query").jsonPrimitive.content }) {
            val expected = group.map { it.getValue("score").jsonPrimitive.double }
            val scores = runtime.scoreAll(query, group.map { it.getValue("document").jsonPrimitive.content })
            scores.forEachIndexed { i, score ->
                assertEquals(expected[i], score, 1e-4)
            }
        }
        val query = "我对什么过敏来着？"
        val docs = List(10) { "用户对第 $it 种东西过敏，需要注意饮食和用药。" }
        var start = System.nanoTime()
        embedding.embedQuery(query)
        val embedMs = (System.nanoTime() - start) / 1e6
        start = System.nanoTime()
        LocalRerankProvider(runtime).rerank(query, docs)
        println("本地推理耗时：查询向量 ${embedMs.toInt()} ms，重排 10 条 ${((System.nanoTime() - start) / 1e6).toInt()} ms")
        runtime.release()
    }
}
