package party.biatch.shiyi.engine

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test
import party.biatch.shiyi.domain.AppSettings
import party.biatch.shiyi.domain.EventRepeat

/** 每年重复（公历 / 农历）与单独提醒时刻。农历日期常量由 sxtwl（寿星天文历）独立算出。 */
class RecurrenceTest {
    private val now = ZonedDateTime.parse("2026-10-10T19:30:00+08:00[Asia/Shanghai]")
    private fun epoch(value: String) = ZonedDateTime.parse(value).toInstant().toEpochMilli()
    private val lunarBirthday = EventInput("妈妈生日", null, "", allDay = true, weekday = null,
        repeat = "yearly", lunar = true, lunarMonth = 8, lunarDay = 15)

    @Test fun lunarBirthdayUsesTableNotModelAndSkipsPastThisYear() {
        // 今年的农历八月十五是 9 月 25 日，已经过了，下一次是 2027-09-15；模型给的公历日期一律不用
        val planned = EventPlanner.plan(lunarBirthday.copy(start = "2026-10-01"), "妈妈生日是农历八月十五", now, AppSettings())
        val event = planned.event!!
        assertNull(planned.warning)
        assertEquals(EventRepeat.LUNAR_YEARLY, event.repeat)
        assertEquals(8 to 15, event.lunarMonth to event.lunarDay)
        assertTrue(event.allDay)
        assertEquals(epoch("2027-09-15T00:00:00+08:00"), event.startAt)
        assertEquals(listOf(epoch("2027-09-14T20:00:00+08:00")), event.remindAt)
    }

    @Test fun lunarBirthdayRollsForwardToDifferentSolarDateEachYear() {
        var event = EventPlanner.plan(lunarBirthday, "", now, AppSettings()).event!!.copy(id = 1)
        val expected = listOf("2027-09-15", "2028-10-03", "2029-09-22")
        val seen = mutableListOf(java.time.Instant.ofEpochMilli(event.startAt).atZone(now.zone).toLocalDate().toString())
        repeat(2) {
            // 过了生日当天的第二天
            val after = java.time.Instant.ofEpochMilli(event.startAt).atZone(now.zone).plusDays(1).withHour(9)
            assertNull("当天还没过不应顺延", EventSchedule.rollForward(event, AppSettings(), after.minusDays(1)))
            event = EventSchedule.rollForward(event, AppSettings(), after)!!
            seen += java.time.Instant.ofEpochMilli(event.startAt).atZone(now.zone).toLocalDate().toString()
            assertEquals(listOf(event.startAt - 4 * 3_600_000L), event.remindAt) // 前一天 20:00
        }
        assertEquals(expected, seen)
    }

    @Test fun lunarDecemberBirthdayCrossesIntoNextSolarYear() {
        val event = EventPlanner.plan(lunarBirthday.copy(lunarMonth = 12, lunarDay = 8), "", now, AppSettings()).event!!
        assertEquals(epoch("2027-01-15T00:00:00+08:00"), event.startAt)
        val next = EventSchedule.rollForward(event, AppSettings(), ZonedDateTime.parse("2027-01-16T08:00:00+08:00[Asia/Shanghai]"))!!
        assertEquals(epoch("2028-01-04T00:00:00+08:00"), next.startAt)
    }

    @Test fun leapMonthBirthdayFallsBackToRegularMonth() {
        // 2025 年有闰六月；2026 年没有，过正常的六月初十（2026-07-23）
        val start = ZonedDateTime.parse("2026-01-01T09:00:00+08:00[Asia/Shanghai]")
        val event = EventPlanner.plan(lunarBirthday.copy(lunarMonth = 6, lunarDay = 10, lunarLeap = true), "", start, AppSettings()).event!!
        assertEquals(epoch("2026-07-23T00:00:00+08:00"), event.startAt)
        assertTrue(event.lunarLeap)
    }

    @Test fun oneOffLunarEventWithYearAndTime() {
        val input = lunarBirthday.copy(title = "回老家", repeat = "none", lunarYear = 2027, lunarMonth = 1, lunarDay = 2, time = "10:00", allDay = false)
        val event = EventPlanner.plan(input, "", now, AppSettings()).event!!
        assertEquals(EventRepeat.NONE, event.repeat)
        assertFalse(event.allDay)
        assertEquals(epoch("2027-02-07T10:00:00+08:00"), event.startAt) // 2027 春节 2 月 6 日，初二 2 月 7 日
    }

    @Test fun invalidLunarDateWarnsInsteadOfGuessing() {
        val planned = EventPlanner.plan(lunarBirthday.copy(lunarMonth = 13), "", now, AppSettings())
        assertNull(planned.event)
        assertEquals("农历日期无法换算（13月15日），没有加入日程，请确认", planned.warning)
    }

    @Test fun solarYearlyTakesNextOccurrenceAndFeb29FallsBackTo28() {
        val birthday = EventInput("爸爸生日", null, "2020-03-08", allDay = true, weekday = null, repeat = "yearly")
        val event = EventPlanner.plan(birthday, "", now, AppSettings()).event!!
        assertEquals(EventRepeat.YEARLY, event.repeat)
        assertEquals(epoch("2027-03-08T00:00:00+08:00"), event.startAt)
        // 星期只对一次性事件校验
        assertNull(EventPlanner.plan(birthday.copy(weekday = "周一"), "", now, AppSettings()).warning)

        val leapDay = EventPlanner.plan(birthday.copy(start = "2024-02-29"), "", now, AppSettings()).event!!
        assertEquals(epoch("2027-02-28T00:00:00+08:00"), leapDay.startAt)
        val in2028 = EventSchedule.rollForward(leapDay, AppSettings(), ZonedDateTime.parse("2027-03-01T08:00:00+08:00[Asia/Shanghai]"))!!
        assertEquals(epoch("2028-02-29T00:00:00+08:00"), in2028.startAt)
    }

    @Test fun timedYearlyRollsAfterStartPasses() {
        val anniversary = EventPlanner.plan(EventInput("纪念日晚餐", null, "2026-10-20T19:00", false, null, repeat = "yearly"), "", now, AppSettings()).event!!
        assertEquals(epoch("2026-10-20T19:00:00+08:00"), anniversary.startAt)
        assertNull(EventSchedule.rollForward(anniversary, AppSettings(), ZonedDateTime.parse("2026-10-20T18:59:00+08:00[Asia/Shanghai]")))
        val next = EventSchedule.rollForward(anniversary, AppSettings(), ZonedDateTime.parse("2026-10-20T19:01:00+08:00[Asia/Shanghai]"))!!
        assertEquals(epoch("2027-10-20T19:00:00+08:00"), next.startAt)
        assertEquals(listOf(epoch("2027-10-19T20:00:00+08:00"), epoch("2027-10-20T18:00:00+08:00")), next.remindAt)
    }

    @Test fun oneOffEventsNeverRoll() {
        val event = EventPlanner.plan(EventInput("体检", null, "2026-10-12T09:00", false, null), "", now, AppSettings()).event!!
        assertNull(EventSchedule.rollForward(event, AppSettings(), now.plusDays(10)))
    }

    @Test fun perEventDayBeforeTimeOverridesDefault() {
        val event = EventPlanner.plan(EventInput("牙医复诊", null, "2026-10-17T15:00", false, null), "", now, AppSettings()).event!!
        assertEquals(epoch("2026-10-16T20:00:00+08:00"), event.remindAt.first())
        val custom = event.copy(remindDayBeforeAt = "09:30")
        assertEquals(listOf(epoch("2026-10-16T09:30:00+08:00"), epoch("2026-10-17T14:00:00+08:00")), ReminderPlan.times(custom, AppSettings(), now))
        // 默认改成 21:00 时，没单独设置的跟着变，单独设置的不变
        val settings = AppSettings(remindDayBeforeAt = "21:00")
        assertEquals(epoch("2026-10-16T21:00:00+08:00"), ReminderPlan.times(event, settings, now).first())
        assertEquals(epoch("2026-10-16T09:30:00+08:00"), ReminderPlan.times(custom, settings, now).first())
        // 关掉前一天提醒后单独时刻也不提醒
        assertEquals(listOf(epoch("2026-10-17T14:00:00+08:00")), ReminderPlan.times(custom, AppSettings(remindDayBefore = false), now))
    }

    @Test fun mutedEventHasNoReminders() {
        val event = EventPlanner.plan(EventInput("牙医复诊", null, "2026-10-17T15:00", false, null), "", now, AppSettings()).event!!
        assertTrue(ReminderPlan.times(event.copy(remindMuted = true), AppSettings(), now).isEmpty())
        // 每年重复的日程不提醒时，顺延后也不提醒
        val birthday = EventPlanner.plan(lunarBirthday, "", now, AppSettings()).event!!.copy(remindMuted = true)
        val next = EventSchedule.rollForward(birthday, AppSettings(), ZonedDateTime.parse("2027-09-16T08:00:00+08:00[Asia/Shanghai]"))!!
        assertTrue(next.remindAt.isEmpty())
        assertTrue(next.remindMuted)
    }
}
