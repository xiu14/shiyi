package party.biatch.shiyi.local

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** 对照 eval/local/calibrate_device.py 用 Python tokenizers 生成的标准答案。词表不在仓库里，缺失时跳过。 */
class QwenTokenizerTest {
    private val models = File("../eval/local/models/embedding_qdrant")
    private val golden by lazy {
        Json.parseToJsonElement(javaClass.getResource("/local-models/golden.json")!!.readText()).jsonObject
    }

    private fun tokenizer(): QwenTokenizer {
        assumeTrue("缺少 eval/local/models 词表", File(models, "vocab.json").isFile)
        return QwenTokenizer.load(File(models, "vocab.json"), File(models, "merges.txt"))
    }

    @Test fun embeddingTextsMatchPythonWithEndOfText() {
        val tok = tokenizer()
        for (item in golden.getValue("embedding_tokens").jsonArray) {
            val text = item.jsonObject.getValue("text").jsonPrimitive.content
            val expected = item.jsonObject.getValue("ids").jsonArray.map { it.jsonPrimitive.int }.toIntArray()
            assertArrayEquals(text, expected, tok.encode(text) + QwenTokenizer.ENDOFTEXT)
        }
    }

    @Test fun rerankTemplateMatchesPython() {
        val tok = tokenizer()
        for (item in golden.getValue("rerank_tokens").jsonArray) {
            val o = item.jsonObject
            val query = o.getValue("query").jsonPrimitive.content
            val doc = o.getValue("document").jsonPrimitive.content
            val expected = o.getValue("ids").jsonArray.map { it.jsonPrimitive.int }.toIntArray()
            val actual = tok.encode(LocalRuntime.PREFIX) +
                tok.encode("<Instruct>: ${LocalRuntime.INSTRUCTION}\n<Query>: $query\n<Document>: $doc") +
                tok.encode(LocalRuntime.SUFFIX)
            assertArrayEquals(query, expected, actual)
        }
    }
}
