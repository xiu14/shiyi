package party.biatch.shiyi.local

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import party.biatch.shiyi.AppContainer
import party.biatch.shiyi.ShiyiApp
import party.biatch.shiyi.domain.LocalModelState

/**
 * 在真机上验证完整安装包：解压完成、向量与重排结果对照服务器标准答案、记录耗时。
 * 用 App 自己的 LocalRuntime（反射取私有字段），不额外再加载一份模型。
 * adb shell am instrument -w party.biatch.shiyi.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class DeviceLocalModelsTest {
    private fun report(message: String) {
        Log.i(TAG, message)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("stream", "$message\n") })
    }

    @Test fun bundledModelsRunAndMatchServer() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<ShiyiApp>()
        val container = app.container
        var start = System.nanoTime()
        val state = withTimeout(15 * 60_000L) {
            container.localModels.state.first { it == LocalModelState.Ready || it is LocalModelState.Failed || it == LocalModelState.Missing }
        }
        report("模型状态 $state，等待 ${(System.nanoTime() - start) / 1_000_000} ms")
        assertEquals(LocalModelState.Ready, state)

        val runtime = AppContainer::class.java.getDeclaredField("runtime").apply { isAccessible = true }.get(container) as LocalRuntime
        start = System.nanoTime()
        runtime.warmUp()
        report("加载（或等待预加载）${(System.nanoTime() - start) / 1_000_000} ms")

        val golden = Json.parseToJsonElement(
            InstrumentationRegistry.getInstrumentation().context.assets.open("golden.json").bufferedReader().readText(),
        ).jsonObject
        val embedding = LocalEmbeddingProvider(runtime)
        for (item in golden.getValue("embedding_vectors").jsonArray) {
            val o = item.jsonObject
            val expected = o.getValue("vector").jsonArray.map { it.jsonPrimitive.double }
            val actual = o["text"]?.let { embedding.embedDocuments(listOf(it.jsonPrimitive.content)).single() }
                ?: embedding.embedQuery(o.getValue("query").jsonPrimitive.content)
            val cosine = expected.indices.sumOf { expected[it] * actual[it] }
            report("向量余弦 ${"%.6f".format(cosine)}")
            assertTrue("余弦 $cosine", cosine > 0.999)
        }
        // 按问题分组走 scoreAll（共享开头的 KV 缓存），对照 Python 的整段计算结果
        val pairs = golden.getValue("rerank_scores").jsonArray.map { it.jsonObject }
        for ((query, group) in pairs.groupBy { it.getValue("query").jsonPrimitive.content }) {
            val expected = group.map { it.getValue("score").jsonPrimitive.double }
            val scores = runtime.scoreAll(query, group.map { it.getValue("document").jsonPrimitive.content })
            scores.forEachIndexed { i, score ->
                report("重排 期望 ${"%.4f".format(expected[i])} 实际 ${"%.4f".format(score)}")
                assertEquals(expected[i], score, 1e-3)
            }
        }

        val query = "我对什么过敏来着？"
        val docs = listOf(
            "用户对青霉素过敏。", "用户的猫土豆对鸡肉过敏，只能吃鱼肉猫粮。", "用户酒精过敏，喝酒会起红疹，所以不喝酒。",
            "用户有慢性鼻炎，春天花粉季会加重。", "用户每天早上7点起床。", "用户的房东姓赵，电话尾号6688。",
            "用户能吃辣但不能太辣，微辣刚好。", "用户的鞋码是42码。", "用户上下班坐地铁9号线。", "用户妈妈的生日是3月8日。",
        )
        val embedTimes = List(5) { start = System.nanoTime(); embedding.embedQuery(query); (System.nanoTime() - start) / 1_000_000 }
        report("查询向量耗时 ${embedTimes.joinToString()} ms")
        repeat(2) {
            start = System.nanoTime()
            val hits = LocalRerankProvider(runtime).rerank(query, docs)
            report("重排 10 条耗时 ${(System.nanoTime() - start) / 1_000_000} ms，第一名：${docs[hits.first().index]}（${"%.3f".format(hits.first().score)}）")
        }
        val memory = android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }
        report("进程 PSS ${memory.totalPss / 1024} MB")
    }

    private companion object { const val TAG = "ShiyiDeviceTest" }
}
