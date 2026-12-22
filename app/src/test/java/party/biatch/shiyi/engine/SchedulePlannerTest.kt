package party.biatch.shiyi.engine

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test
import party.biatch.shiyi.domain.*

class SchedulePlannerTest {
    private val now = ZonedDateTime.parse("2026-10-10T19:30:00+08:00[Asia/Shanghai]")
    private fun event(start: String, allDay: Boolean = false, repeat: EventRepeat = EventRepeat.NONE) = MemoryEvent(
        1, 1, "日程", null, ZonedDateTime.parse(start).toInstant().toEpochMilli(), "Asia/Shanghai", allDay,
        emptyList(), EventStatus.UPCOMING, repeat = repeat,
    )
    private val checkup = event("2026-10-17T15:00:00+08:00")
    private val yearly = event("2026-12-06T00:00:00+08:00", allDay = true, repeat = EventRepeat.YEARLY).copy(repeatMonthDay = "--12-06")
    private val lunar = event("2026-12-11T00:00:00+08:00", allDay = true, repeat = EventRepeat.LUNAR_YEARLY).copy(lunarMonth = 11, lunarDay = 3)

    private fun update(old: String, new: String, previous: List<MemoryEvent>, input: EventInput? = null, userText: String = "") =
        SchedulePlanner.plan(MemoryOperation(OperationKind.UPDATE, 1, new, MemoryCategory.EVENT, input), old, previous, userText, now, AppSettings())

    @Test fun carriesScheduleWhenDatesAreUnchanged() {
        for ((old, new) in listOf(
            "用户10月17日15:00体检。" to "用户10月17日15:00体检，要空腹。",
            "用户10月17日15:00体检。" to "用户2026年10月17日下午3点体检。",
            "用户10月17日15:00体检。" to "用户要去体检，记得空腹。",
            "用户要去体检。" to "用户10月17日15点要去体检。",
        )) {
            val plan = update(old, new, listOf(checkup))
            assertEquals(new, listOf(checkup), plan.events)
            assertNull(new, plan.warning)
        }
        val birthday = update("用户妈妈的生日是农历十一月初三。", "用户妈妈的生日是农历冬月初三，生于1965年，喜欢吃长寿面。", listOf(lunar))
        assertEquals(listOf(lunar), birthday.events)
        assertNull(birthday.warning)
    }

    @Test fun dropsOldScheduleWhenContentDateChangedWithoutEvent() {
        for ((old, new, previous) in listOf(
            Triple("用户表弟的生日是12月6日。", "用户表弟的生日是12月5日。", yearly),
            Triple("用户10月17日15:00体检。", "用户10月17日16:00体检。", checkup),
            Triple("用户要去体检。", "用户10月18日体检。", checkup),
            Triple("用户2026年10月17日体检。", "用户2027年10月17日体检。", checkup),
            Triple("用户妈妈的生日是农历十一月初三。", "用户妈妈的生日是农历十一月初五。", lunar),
        )) {
            val plan = update(old, new, listOf(previous))
            assertTrue(new, plan.events.isEmpty())
            assertEquals(new, SchedulePlanner.DATE_CHANGED, plan.warning)
        }
    }

    @Test fun keepsScheduleButWarnsWhenAnotherDateIsAdded() {
        val plan = update("用户10月17日15:00体检。", "用户10月17日15:00体检，10月24日取报告。", listOf(checkup))
        assertEquals(listOf(checkup), plan.events)
        assertEquals(SchedulePlanner.DATE_ADDED, plan.warning)
    }

    @Test fun blankStartOnUpdateIsTreatedAsNotGiven() {
        val blank = EventInput("体检", null, "", false, null)
        assertEquals(listOf(checkup), update("用户10月17日15:00体检。", "用户10月17日15:00体检，要空腹。", listOf(checkup), blank).events)
    }

    @Test fun cancelledOneOffIsDroppedWithOrWithoutEvent() {
        val again = EventInput("体检", null, "2026-10-17T15:00", false, null)
        for (input in listOf(null, again)) {
            val plan = update("用户10月17日15:00体检。", "用户10月17日15:00的体检已取消。", listOf(checkup), input)
            assertTrue(plan.events.isEmpty())
            assertEquals(SchedulePlanner.CANCELLED, plan.warning)
        }
        // 每年的生日不因为「取消」二字消失
        assertEquals(listOf(yearly), update("用户表弟的生日是12月6日。", "用户表弟的生日是12月6日，今年聚餐取消。", listOf(yearly)).events)
    }

    @Test fun todaysAllDayEventIsCarriedButPastOnesAreNot() {
        val today = event("2026-10-10T00:00:00+08:00", allDay = true)
        val yesterday = event("2026-10-09T00:00:00+08:00", allDay = true)
        assertEquals(listOf(today), update("用户搬家。", "用户搬家，请了两个朋友。", listOf(today, yesterday)).events)
    }

    @Test fun newTimeKeepsReminderSettingsAndRepeat() {
        val old = yearly.copy(remindDayBeforeAt = "08:30")
        val plan = update("用户表弟的生日是12月6日。", "用户表弟的生日是12月5日。", listOf(old), EventInput("表弟生日", null, "2026-12-05", true, null))
        val event = plan.events.single()
        assertEquals(EventRepeat.YEARLY, event.repeat)
        assertEquals("08:30", event.remindDayBeforeAt)
        assertEquals(listOf(ZonedDateTime.parse("2026-12-04T08:30:00+08:00").toInstant().toEpochMilli()), event.remindAt)
    }

    @Test fun removedMarkerFollowsMemoryAndYieldsToNewDate() {
        val removed = checkup.copy(status = EventStatus.CANCELLED)
        val same = EventInput("体检", null, "2026-10-17T15:00", false, null)
        val kept = update("用户10月17日体检。", "用户10月17日体检，要空腹。", listOf(removed), same, "体检要空腹")
        assertTrue(kept.events.isEmpty())
        assertEquals(listOf(removed), kept.removed)
        assertEquals(1, update("用户10月17日体检。", "用户10月17日体检。", listOf(removed), same, "加进日程").events.size)
        assertEquals(1, update("用户10月17日体检。", "用户10月18日体检。", listOf(removed), same.copy(start = "2026-10-18"), "改到18号").events.size)
    }

    @Test fun normalizesDateSpellings() {
        assertEquals(setOf("12-5"), DateMentions.of("12月5日、2026-12-05、十二月五日").days)
        assertEquals(setOf("农历11-3"), DateMentions.of("农历十一月初三、冬月初三、农历11月3").days)
        assertEquals(setOf("农历8-23", "农历闰4-10"), DateMentions.of("八月廿三、农历闰四月初十").days)
        assertEquals(setOf("15:00", "9:30"), DateMentions.of("15:00、下午3点、下午三点、9点半").clocks)
        // 没有日期含义的数字不算
        assertEquals(DateMentions(emptySet(), emptySet(), emptySet()), DateMentions.of("每天吃1/2片，有一点过敏，尾号 6688"))
    }
}
