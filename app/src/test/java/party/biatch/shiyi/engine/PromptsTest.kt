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
}
