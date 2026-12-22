package party.biatch.shiyi.engine

import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import party.biatch.shiyi.domain.*

/**
 * 用 eval/analysis_eval.py --record 录下的真实模型输出走完整引擎，核对最后留下的记忆与日程。
 * 场景见 resources/analysis/scenarios.json，人物日期均为虚构。
 */
class AnalysisReplayTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun resource(name: String) =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/analysis/$name")).readText()).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.flag(key: String) = this[key]?.jsonPrimitive?.boolean ?: false

    private class Outcome(val memories: List<String>, val events: List<String>, val warning: String?, val reply: String)

    private suspend fun run(scenario: JsonObject, output: String, start: LocalDateTime): Outcome {
        val now = start.atZone(zone)
        val memories = InMemoryMemoryStore()
        val messages = InMemoryMessageStore()
        scenario.getValue("memories").jsonArray.map { it.jsonObject }.forEach { item ->
            val memory = memories.seed(item.text("content"), MemoryCategory.valueOf(item.text("category")))
            val event = item["event"]?.jsonObject ?: return@forEach
            val at = LocalDateTime.parse(event.text("start"))
            memories.addEvent(MemoryEvent(0, memory.id, "日程", null, at.atZone(zone).toInstant().toEpochMilli(), zone.id,
                at.toLocalTime() == java.time.LocalTime.MIDNIGHT, emptyList(),
                if (event.flag("removed")) EventStatus.CANCELLED else EventStatus.UPCOMING,
                if (event.flag("yearly")) EventRepeat.YEARLY else EventRepeat.NONE,
                repeatMonthDay = java.time.MonthDay.from(at).toString().takeIf { event.flag("yearly") }))
        }
        val chat = FakeChatProvider().apply { analysis = output }
        DefaultChatEngine(messages, memories, chat, { FakeEmbedding() }, { FakeRerank() }, FakeSettings(), TimeSource { now }, FakeReminders())
            .handle(scenario.text("user")).toList()
        val events = memories.activeUpcomingEvents().map { event ->
            val time = java.time.Instant.ofEpochMilli(event.startAt).atZone(zone).toLocalDateTime()
            listOfNotNull(if (event.allDay) time.toLocalDate() else time, event.repeat.takeIf { it != EventRepeat.NONE },
                "静音".takeIf { event.remindMuted }, event.remindDayBeforeAt).joinToString(" ")
        }
        return Outcome(memories.rows.values.filter { it.active }.map { it.content }, events,
            messages.assistant().meta.remembered.firstNotNullOfOrNull { it.warning }, messages.assistant().content)
    }

    @Test fun recordedOutputsLeaveTheRightMemoriesAndSchedules() = runTest {
        val scenarios = resource("scenarios.json")
        val start = LocalDateTime.parse(scenarios.text("now"))
        val outputs = resource("recorded.json").getValue("outputs").jsonObject
        val birthday = "2026-12-05 YEARLY"
        val expected = mapOf(
            "改日期" to listOf(birthday), "无日程时重新记" to listOf(birthday), "加进日程" to listOf(birthday), "撤销后重记" to listOf(birthday),
            "补充内容日期不变" to listOf("2026-12-06 YEARLY"), "安排取消" to emptyList(), "安排改时间" to listOf("2026-10-18T09:00"),
            "前一天提醒" to listOf(birthday), "指定提醒时刻" to listOf("$birthday 08:30"), "不要提醒" to listOf("$birthday 静音"),
            "提前三天提醒" to listOf(birthday), "只去掉日程" to emptyList(), "删过日程后补充内容" to emptyList(),
            "删过日程后要求加回" to listOf(birthday), "新增时带提醒" to listOf("2026-10-24T14:00 21:00"),
            "新增农历生日" to listOf("2026-12-20 LUNAR_YEARLY"), "只是提问" to emptyList(), "忘掉" to listOf(birthday),
        )
        val items = scenarios.getValue("scenarios").jsonArray.map { it.jsonObject }
        assertEquals(expected.keys, items.map { it.text("name") }.toSet())
        for (scenario in items) for (output in outputs.getValue(scenario.text("name")).jsonArray) {
            val name = scenario.text("name")
            val result = run(scenario, output.jsonPrimitive.content, start)
            assertEquals("$name：${output.jsonPrimitive.content}", expected[name], result.events)
            // 提醒要求不能变成一条新记忆
            if ("提醒" in name && name != "新增时带提醒") assertEquals(name, 1, result.memories.size)
            when (name) {
                "安排取消" -> assertTrue(name, result.memories.isEmpty())
                "忘掉" -> assertEquals(name, listOf("用户表弟的生日是12月5日。"), result.memories)
                "只去掉日程" -> { assertEquals(name, 1, result.memories.size); assertEquals("日程已去掉，记忆还在。", result.reply) }
                "提前三天提醒" -> assertEquals(name, SchedulePlanner.REMIND_UNSUPPORTED, result.warning)
                "指定提醒时刻" -> assertEquals("已更新，日程：每年，下一次 12月5日 周六 全天，12月4日 08:30 提醒。", result.reply)
            }
        }
    }
}
