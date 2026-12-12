package party.biatch.shiyi.engine

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test
import party.biatch.shiyi.domain.AppSettings

class EventPlannerTest {
    private val now = ZonedDateTime.parse("2026-10-10T19:30:00+08:00[Asia/Shanghai]")
    private val input = EventInput("牙医复诊", "徐汇", "2026-10-17T15:00", false, "周六")
    private fun epoch(value: String) = ZonedDateTime.parse(value).toInstant().toEpochMilli()

    @Test fun checksActualWeekdayAgainstModelAndAllUserSpellings() {
        for (user in listOf("周五看牙医", "星期五看牙医", "礼拜五看牙医")) {
            assertEquals("10月17日是周六，不是周五，请确认", EventPlanner.plan(input, user, now, AppSettings()).warning)
        }
        assertEquals("10月17日是周六，不是周五，请确认", EventPlanner.plan(input.copy(weekday = "周五"), "看牙医", now, AppSettings()).warning)
        assertNull(EventPlanner.plan(input, "周六看牙医", now, AppSettings()).warning)
        assertNull(EventPlanner.plan(input.copy(start = "2026-10-18T15:00", weekday = "星期天"), "礼拜日", now, AppSettings()).warning)
    }

    @Test fun calculatesDayBeforeAtEightAndOneHourBefore() {
        val event = EventPlanner.plan(input, "", now, AppSettings()).event!!
        assertEquals(listOf(epoch("2026-10-16T20:00:00+08:00"), epoch("2026-10-17T14:00:00+08:00")), event.remindAt)
        assertEquals(epoch("2026-10-17T15:00:00+08:00"), event.startAt)
        assertEquals("Asia/Shanghai", event.zoneId)
    }

    @Test fun dropsPastAndExactlyNowReminders() {
        val event = EventPlanner.plan(input.copy(start = "2026-10-10T20:30"), "", now, AppSettings()).event!!
        assertTrue(event.remindAt.isEmpty())
        val tomorrow = EventPlanner.plan(input.copy(start = "2026-10-11T15:00"), "", now.plusHours(1), AppSettings()).event!!
        assertEquals(listOf(epoch("2026-10-11T14:00:00+08:00")), tomorrow.remindAt)
    }

    @Test fun dateWithoutClockIsAllDayEvenIfModelOmitsFlag() {
        val event = EventPlanner.plan(input.copy(start = "2026-10-17", allDay = false), "", now, AppSettings()).event!!
        assertTrue(event.allDay)
        assertEquals(epoch("2026-10-17T00:00:00+08:00"), event.startAt)
    }

    @Test fun acceptsMonthDayOnlyAndSpacedDateTime() {
        val yearly = EventInput("姐姐生日", null, "", false, null, repeat = "yearly")
        for (start in listOf("11-28", "--11-28", "11月28日", "11/28")) {
            val event = EventPlanner.plan(yearly.copy(start = start), "", now, AppSettings()).event
            assertNotNull(start, event)
            assertEquals(start, epoch("2026-11-28T00:00:00+08:00"), event!!.startAt)
            assertTrue(start, event.allDay)
            assertEquals("--11-28", event.repeatMonthDay)
        }
        // 只有月日的一次性事件取今天起的下一次：10 月 1 日已过，落到明年
        val past = EventPlanner.plan(input.copy(start = "10-01"), "", now, AppSettings()).event!!
        assertEquals(epoch("2027-10-01T00:00:00+08:00"), past.startAt)
        val spaced = EventPlanner.plan(input.copy(start = "2026-10-17 15:00"), "", now, AppSettings()).event!!
        assertEquals(epoch("2026-10-17T15:00:00+08:00"), spaced.startAt)
        assertFalse(spaced.allDay)
        assertNull(EventPlanner.plan(input.copy(start = "13-40"), "", now, AppSettings()).event)
    }

    @Test fun allDayOmitsHourReminderAndAcceptsDateOnly() {
        val event = EventPlanner.plan(input.copy(start = "2026-10-17", allDay = true), "", now, AppSettings()).event!!
        assertTrue(event.allDay)
        assertEquals(epoch("2026-10-17T00:00:00+08:00"), event.startAt)
        assertEquals(listOf(epoch("2026-10-16T20:00:00+08:00")), event.remindAt)
    }

    @Test fun observesReminderSettingsAndCustomTime() {
        val event = EventPlanner.plan(input, "", now, AppSettings(remindDayBeforeAt = "09:15", remindHourBefore = false)).event!!
        assertEquals(listOf(epoch("2026-10-16T09:15:00+08:00")), event.remindAt)
        assertTrue(EventPlanner.plan(input, "", now, AppSettings(remindDayBefore = false, remindHourBefore = false)).event!!.remindAt.isEmpty())
    }

    @Test fun invalidEventTimeProducesWarningRatherThanCrashing() {
        val result = EventPlanner.plan(input.copy(start = "下周五"), "", now, AppSettings())
        assertNull(result.event)
        assertEquals("事件时间无法识别，请确认", result.warning)
    }

    @Test fun dayBeforeUsesCalendarAcrossDaylightSavingChange() {
        val newYorkNow = ZonedDateTime.parse("2026-03-06T10:00:00-05:00[America/New_York]")
        val event = EventPlanner.plan(input.copy(start = "2026-03-08T15:00"), "", newYorkNow, AppSettings()).event!!
        assertEquals(listOf(epoch("2026-03-07T20:00:00-05:00"), epoch("2026-03-08T14:00:00-04:00")), event.remindAt)
    }
}
