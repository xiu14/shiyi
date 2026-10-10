package party.biatch.shiyi.engine

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test
import party.biatch.shiyi.domain.*

class PromptsTest {
    private val now = ZonedDateTime.parse("2026-10-10T19:30:00+08:00[Asia/Shanghai]")
    private val store = InMemoryMemoryStore()

    @Test fun ordinaryMemoriesIncludeCategoryRecordedDateAndCurrentTime() {
        val memory = store.seed().copy(createdAt = now.withMonth(3).withDayOfMonth(2).toInstant().toEpochMilli())
        val turns = Prompts.answer("我过敏吗？", listOf(RetrievedMemory(memory, 0.8)), 0.4, now)
        assertTrue(turns.first().content.contains("当前时间：2026-10-10 19:30 周六（Asia/Shanghai）"))
        assertTrue(turns.last().content.contains("[1]（相关）用户对青霉素过敏。（健康，记录于 3月2日）"))
        assertTrue(turns.first().content.contains("记录日期是记下事实的日期，不能当成事件发生时间"))
    }

    @Test fun allDayScheduleShowsDateWeekdayAndAllDayInsteadOfMidnight() {
        val memory = store.seed("用户10月17日参加活动。", MemoryCategory.EVENT)
        val event = MemoryEvent(1, memory.id, "活动", null,
            now.plusDays(7).toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli(),
            now.zone.id, true, emptyList(), EventStatus.UPCOMING)
        val prompt = Prompts.answer("下周安排？", emptyList(), 0.4, now,
            listOf(memory), mapOf(memory.id to listOf(event))).last().content
        assertTrue(prompt.contains("（事件时间：10月17日 周六 全天）"))
        assertFalse(prompt.contains("00:00"))
        assertTrue(prompt.contains("未来 60 天的日程（按时间排序）：\n[1]"))
    }

    @Test fun eventOutsideCurrentYearAndZoneIncludesYearAndZone() {
        val memory = store.seed("用户去纽约参加活动。", MemoryCategory.EVENT)
        val start = ZonedDateTime.parse("2027-01-01T15:00:00-05:00[America/New_York]")
        val event = MemoryEvent(1, memory.id, "活动", null, start.toInstant().toEpochMilli(),
            start.zone.id, false, emptyList(), EventStatus.UPCOMING)
        val prompt = Prompts.answer("活动在哪天？", listOf(RetrievedMemory(memory, 0.8)), 0.4, now,
            eventsByMemory = mapOf(memory.id to listOf(event))).last().content
        assertTrue(prompt.contains("2027年1月1日 周五 15:00（America/New_York）"))
    }

    @Test fun analysisForbidsModelLunarConversionAndUsesTenRecent() {
        val turns = Prompts.analysis(now, emptyList(), emptyList(), "妈妈生日是农历八月十五")
        val system = turns.first().content
        assertTrue(system.contains("不要自己把农历换算成公历"))
        assertTrue(system.contains("\"repeat\":\"yearly\"") || system.contains("event.repeat 用 \"yearly\""))
        assertTrue(turns.last().content.contains("最近 10 条消息"))
    }

    @Test fun lunarYearlyEventShowsLunarLabelAndNextDate() {
        val memory = store.seed("用户妈妈的生日是农历八月十五。", MemoryCategory.RELATION)
        val event = MemoryEvent(1, memory.id, "妈妈生日", null,
            ZonedDateTime.parse("2027-09-15T00:00:00+08:00[Asia/Shanghai]").toInstant().toEpochMilli(),
            now.zone.id, true, emptyList(), EventStatus.UPCOMING, EventRepeat.LUNAR_YEARLY, 8, 15, false)
        val prompt = Prompts.answer("妈妈生日哪天？", listOf(RetrievedMemory(memory, 0.9)), 0.4, now,
            eventsByMemory = mapOf(memory.id to listOf(event))).last().content
        assertTrue(prompt, prompt.contains("（事件时间：农历八月十五，每年，下一次 2027年9月15日 周三 全天）"))
    }

    @Test fun answerIncludesResolvedQueryOnlyWhenDifferent() {
        val with = Prompts.answer("那他电话多少？", emptyList(), 0.4, now, resolvedQuery = "房东的电话是多少").last().content
        assertTrue(with.endsWith("结合最近对话，用户问的是：\n房东的电话是多少"))
        val same = Prompts.answer("房东电话多少？", emptyList(), 0.4, now, resolvedQuery = "房东电话多少？").last().content
        assertFalse(same.contains("结合最近对话"))
    }
}
