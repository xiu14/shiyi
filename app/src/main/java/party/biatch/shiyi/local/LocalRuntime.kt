package party.biatch.shiyi.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import party.biatch.shiyi.domain.EmbeddingProvider
import party.biatch.shiyi.domain.LOCAL_EMBED_MODEL
import party.biatch.shiyi.domain.ProviderException
import party.biatch.shiyi.domain.RerankHit
import party.biatch.shiyi.domain.RerankProvider
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.math.sqrt

/** 本地模型文件：名称、大小与 sha256 固定在代码里，安装和加载都按这份清单校验。 */
data class ModelFile(val name: String, val size: Long, val sha256: String)

object LocalModelFiles {
    val VOCAB = ModelFile("vocab.json", 2_776_833, "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910")
    val MERGES = ModelFile("merges.txt", 1_671_853, "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5")
    /** Qdrant/Qwen3-Embedding-0.6B-onnx 的 onnx/model_quantized.onnx。 */
    val EMBEDDING = ModelFile("embedding.onnx", 1_120_604_114, "b39d0623bfc7d2dfc2dcc0d32152c5c5b8d61e9e74679e8222dcce5cf32486b9")
    /** onnx-community/Qwen3-Reranker-0.6B-ONNX 的 model_q4.onnx，经 eval/local/export_reranker.py 改为只输出 [no, yes]。 */
    val RERANKER = ModelFile("reranker.onnx", 995_231_122, "3a360f65b182032535fb0b31eb0bb818798ed39f4292a391c98a7bab94d5bccd")
    val ALL = listOf(VOCAB, MERGES, EMBEDDING, RERANKER)
    val TOTAL_BYTES = ALL.sumOf { it.size }
}

/**
 * 懒加载并持有 ONNX 会话。两个模型加载后约占 2.6 GB 原生内存；[release] 释放。
 * 推理逐条执行（batch 1）：阈值按这种方式校准（eval/local/device_calibration.json）。
 */
class LocalRuntime(private val dir: File, private val threads: Int = 4) {
    private val env = OrtEnvironment.getEnvironment()
    private val lock = Mutex()
    private var tokenizer: QwenTokenizer? = null
    private var embedding: OrtSession? = null
    private var reranker: OrtSession? = null

    private fun options() = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setInterOpNumThreads(1)
        setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        // 推理间隙不让线程空转，省电
        addConfigEntry("session.intra_op.allow_spinning", "0")
    }

    private fun file(spec: ModelFile): String {
        val f = File(dir, spec.name)
        if (!f.isFile || f.length() != spec.size) {
            throw ProviderException("本地模型未安装", ProviderException.Kind.NOT_CONFIGURED)
        }
        return f.path
    }

    private fun tokenizer() = tokenizer ?: QwenTokenizer.load(File(file(LocalModelFiles.VOCAB)), File(file(LocalModelFiles.MERGES)))
        .also { tokenizer = it }

    private fun embeddingSession() = embedding ?: env.createSession(file(LocalModelFiles.EMBEDDING), options()).also { embedding = it }
    private fun rerankerSession() = reranker ?: env.createSession(file(LocalModelFiles.RERANKER), options()).also { reranker = it }

    /** 预先加载，避免第一次提问时等待十几秒。 */
    suspend fun warmUp() {
        infer { tokenizer(); embeddingSession(); rerankerSession() }
    }

    suspend fun release() = lock.withLock {
        embedding?.close(); reranker?.close()
        embedding = null; reranker = null; tokenizer = null
    }

    private suspend fun <T> infer(block: () -> T): T = withContext(Dispatchers.Default) {
        lock.withLock {
            try {
                block()
            } catch (e: OrtException) {
                throw ProviderException("本地模型推理失败：${e.message}", ProviderException.Kind.BAD_RESPONSE, e)
            } catch (e: OutOfMemoryError) {
                throw ProviderException("内存不足，无法运行本地模型", ProviderException.Kind.SERVER, e)
            }
        }
    }

    /** Qwen3-Embedding：末尾追加 <|endoftext|>，取最后一个 token 的隐藏状态并 L2 归一化。 */
    suspend fun embed(text: String): FloatArray = infer {
        val ids = tokenizer().encode(text).take(MAX_TOKENS - 1) + QwenTokenizer.ENDOFTEXT
        val n = ids.size.toLong()
        val inputs = mapOf(
            "input_ids" to longTensor(ids.map(Int::toLong).toLongArray(), n),
            "attention_mask" to longTensor(LongArray(ids.size) { 1 }, n),
        )
        try {
            embeddingSession().run(inputs).use { result ->
                val hidden = (result[0] as OnnxTensor).floatBuffer
                val dim = hidden.remaining() / ids.size
                val vector = FloatArray(dim) { hidden.get((ids.size - 1) * dim + it) }
                val norm = sqrt(vector.sumOf { it.toDouble() * it }).toFloat()
                if (!norm.isFinite() || norm == 0f) throw ProviderException("本地向量无效", ProviderException.Kind.BAD_RESPONSE)
                FloatArray(dim) { vector[it] / norm }
            }
        } finally {
            inputs.values.forEach(OnnxTensor::close)
        }
    }

    /** Qwen3-Reranker 官方模板；分数 = softmax([no, yes]) 中 yes 的概率。 */
    suspend fun score(query: String, document: String): Double = infer {
        val tok = tokenizer()
        val body = tok.encode("<Instruct>: $INSTRUCTION\n<Query>: $query\n<Document>: $document")
        val prefix = tok.encode(PREFIX)
        val suffix = tok.encode(SUFFIX)
        val ids = (prefix.asList() + body.asList().take(MAX_TOKENS - prefix.size - suffix.size) + suffix.asList())
        val n = ids.size.toLong()
        val inputs = HashMap<String, OnnxTensor>()
        inputs["input_ids"] = longTensor(ids.map(Int::toLong).toLongArray(), n)
        inputs["attention_mask"] = longTensor(LongArray(ids.size) { 1 }, n)
        inputs["position_ids"] = longTensor(LongArray(ids.size) { it.toLong() }, n)
        try {
            val session = rerankerSession()
            for (name in session.inputNames) {
                if (name.startsWith("past_key_values.")) {
                    inputs[name] = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1, KV_HEADS, 0, HEAD_DIM))
                }
            }
            session.run(inputs, setOf("yes_no_logits")).use { result ->
                val logits = (result[0] as OnnxTensor).floatBuffer
                val no = logits.get(0).toDouble()
                val yes = logits.get(1).toDouble()
                1.0 / (1.0 + exp(no - yes))
            }
        } finally {
            inputs.values.forEach(OnnxTensor::close)
        }
    }

    private fun longTensor(values: LongArray, n: Long) = OnnxTensor.createTensor(env, LongBuffer.wrap(values), longArrayOf(1, n))

    companion object {
        const val MAX_TOKENS = 1024
        const val KV_HEADS = 8L
        const val HEAD_DIM = 128L
        const val INSTRUCTION = "Given a web search query, retrieve relevant passages that answer the query"
        const val PREFIX = "<|im_start|>system\nJudge whether the Document meets the requirements based on the Query and the Instruct provided. Note that the answer can only be \"yes\" or \"no\".<|im_end|>\n<|im_start|>user\n"
        const val SUFFIX = "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }
}

/** 与硅基流动 Qwen3-Embedding-0.6B 共用 modelId，已有向量无需重建。 */
class LocalEmbeddingProvider(private val runtime: LocalRuntime) : EmbeddingProvider {
    override val modelId = LOCAL_EMBED_MODEL
    override suspend fun embedDocuments(texts: List<String>) = texts.map { runtime.embed(it) }
    override suspend fun embedQuery(text: String) = runtime.embed(QUERY_PREFIX + text)

    companion object {
        const val QUERY_PREFIX = "Instruct: Given a user's question, retrieve the user's personal memories that answer the question\nQuery: "
    }
}

/** 只重排向量召回的前 [maxCandidates] 条：手机上每条约 0.3–1 秒。 */
class LocalRerankProvider(private val runtime: LocalRuntime, private val maxCandidates: Int = 10) : RerankProvider {
    override suspend fun rerank(query: String, documents: List<String>, topN: Int?): List<RerankHit> {
        val hits = documents.take(maxCandidates).mapIndexed { index, doc -> RerankHit(index, runtime.score(query, doc)) }
            .sortedByDescending { it.score }
        return if (topN != null) hits.take(topN) else hits
    }
}
