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

    private fun request(schedule: ScheduleAction? = null, remind: RemindRequest? = null, content: String = "用户表弟的生日是12月6日。",
        input: EventInput? = null, previous: List<MemoryEvent> = listOf(yearly), settings: AppSettings = AppSettings()) = SchedulePlanner.plan(
        MemoryOperation(OperationKind.UPDATE, 1, content, MemoryCategory.RELATION, input, schedule, remind),
        "用户表弟的生日是12月6日。", previous, "", now, settings)
    private fun epoch(value: String) = ZonedDateTime.parse(value).toInstant().toEpochMilli()

    @Test fun explicitActionDecidesWhatHappensToSchedule() {
        val removed = request(ScheduleAction.REMOVE)
        assertTrue(removed.events.isEmpty())
        assertTrue(removed.dropped)
        assertEquals(EventStatus.CANCELLED, removed.removed.single().status)
        // 说沿用时不看顺手带上的 event；但内容里的日期变了，不能照旧
        val stray = EventInput("表弟生日", null, "2026-12-20", true, null)
        assertEquals(listOf(yearly), request(ScheduleAction.KEEP, input = stray).events)
        assertEquals(SchedulePlanner.DATE_CHANGED, request(ScheduleAction.KEEP, content = "用户表弟的生日是12月5日。").warning)
    }

    @Test fun remindRequestsChangeOnlyTheReminder() {
        val at = request(ScheduleAction.KEEP, RemindRequest.DayBeforeAt("08:30"))
        assertEquals("08:30", at.events.single().remindDayBeforeAt)
        assertEquals(yearly.startAt, at.events.single().startAt)
        assertEquals(listOf(epoch("2026-12-05T08:30:00+08:00")), at.events.single().remindAt)
        assertTrue(at.remindSet)
        val none = request(ScheduleAction.KEEP, RemindRequest.None).events.single()
        assertTrue(none.remindMuted)
        assertTrue(none.remindAt.isEmpty())
        // 静音过的，点名要就恢复；设置里的总开关关着时不提醒，但要说明
        val muted = request(ScheduleAction.KEEP, RemindRequest.DayBefore, previous = listOf(yearly.copy(remindMuted = true)))
        assertEquals(listOf(epoch("2026-12-05T20:00:00+08:00")), muted.events.single().remindAt)
        val off = request(ScheduleAction.KEEP, RemindRequest.DayBefore, settings = AppSettings(remindDayBefore = false))
        assertTrue(off.events.single().remindAt.isEmpty())
        assertEquals(SchedulePlanner.REMIND_OFF, off.warning)
    }

    @Test fun unmetRemindRequestsAreReported() {
        val unsupported = request(ScheduleAction.KEEP, RemindRequest.Unsupported)
        assertEquals(listOf(yearly), unsupported.events)
        assertEquals(SchedulePlanner.REMIND_UNSUPPORTED, unsupported.warning)
        assertFalse(unsupported.remindSet)
        assertEquals(SchedulePlanner.REMIND_WITHOUT_EVENT, request(ScheduleAction.KEEP, RemindRequest.DayBefore, previous = emptyList()).warning)
        val tomorrow = event("2026-10-11T00:00:00+08:00", allDay = true)
        assertEquals(SchedulePlanner.REMIND_PASSED, SchedulePlanner.plan(
            MemoryOperation(OperationKind.UPDATE, 1, "用户明天搬家。", MemoryCategory.EVENT, null, ScheduleAction.KEEP, RemindRequest.DayBeforeAt("08:00")),
            "用户明天搬家。", listOf(tomorrow), "", now, AppSettings()).warning)
    }

    @Test fun userAddedScheduleSurvivesUpdatesDespiteOldRemovedMarker() {
        val same = EventInput("表弟生日", null, "2026-12-06", true, null, repeat = "yearly")
        val plan = request(ScheduleAction.SET, input = same, previous = listOf(yearly.copy(status = EventStatus.CANCELLED), yearly))
        assertEquals("--12-06", plan.events.single().repeatMonthDay)
    }

    @Test fun derivesScheduleFromContentOnlyWhenUnambiguous() {
        fun event(content: String) = SchedulePlanner.fromContent(content, now)?.let { EventPlanner.plan(it, "", now, AppSettings()).event }
        val birthday = event("用户表弟的生日是12月5日。")!!
        assertEquals("表弟生日", birthday.title)
        assertEquals(EventRepeat.YEARLY, birthday.repeat)
        assertEquals(epoch("2026-12-05T00:00:00+08:00"), birthday.startAt)
        assertEquals(EventRepeat.LUNAR_YEARLY, event("用户舅舅的生日是农历冬月十二。")!!.repeat)
        val meeting = event("用户10月17日15:00在徐汇看牙医。")!!
        assertEquals(epoch("2026-10-17T15:00:00+08:00"), meeting.startAt)
        assertFalse(meeting.allDay)
        assertEquals("--02-29", event("用户表弟的生日是2月29日。")!!.repeatMonthDay)
        for (content in listOf("用户喜欢茶。", "用户10月3日看过牙医。", "用户12月1日到12月5日出差。", "用户13月40日搬家。")) assertNull(content, event(content))
    }

    @Test fun replacesOnlyTheOldDateInContent() {
        val moved = yearly.copy(startAt = epoch("2026-12-08T00:00:00+08:00"), repeatMonthDay = "--12-08")
        assertEquals("用户表弟的生日是12月8日，10月1日买过礼物。", DateMentions.replace("用户表弟的生日是12月6日，10月1日买过礼物。", yearly, moved))
        assertNull(DateMentions.replace("用户表弟喜欢乐高。", yearly, moved))
        val later = checkup.copy(startAt = epoch("2027-01-08T09:30:00+08:00"))
        assertEquals("用户2027年1月8日09:30体检。", DateMentions.replace("用户2026年10月17日下午3点体检。", checkup, later))
        val lunarMoved = lunar.copy(startAt = epoch("2026-12-20T00:00:00+08:00"), lunarDay = 12)
        assertEquals("用户妈妈的生日是农历冬月十二。", DateMentions.replace("用户妈妈的生日是农历十一月初三。", lunar, lunarMoved))
    }

    @Test fun manualEditKeepsRepeatRulesConsistent() {
        fun edit(event: MemoryEvent, date: String, time: String? = null, repeat: Boolean = true) = EventSchedule.edit(
            event, java.time.LocalDate.parse(date), time?.let(java.time.LocalTime::parse), repeat, AppSettings(), now)
        val moved = edit(yearly, "2026-12-08")
        assertEquals("--12-08", moved.repeatMonthDay)
        assertEquals(listOf(epoch("2026-12-07T20:00:00+08:00")), moved.remindAt)
        // 每年重复的选到过去或很远的年份，都落到下一次
        assertEquals(epoch("2027-03-01T00:00:00+08:00"), edit(yearly, "2026-03-01").startAt)
        assertEquals(epoch("2026-12-08T00:00:00+08:00"), edit(yearly, "2030-12-08").startAt)
        // 农历日程按那天的农历月日重复；日期没动时原来的农历月日不变
        val lunarMoved = edit(lunar, "2026-12-20")
        assertEquals(EventRepeat.LUNAR_YEARLY, lunarMoved.repeat)
        assertEquals(Lunar.fromSolar(java.time.LocalDate.parse("2026-12-20"))!!.day, lunarMoved.lunarDay)
        assertEquals(epoch("2026-12-20T00:00:00+08:00"), lunarMoved.startAt)
        assertEquals(3, edit(lunar, "2026-12-11").lunarDay)
        // 改成一次性、带时刻
        val once = edit(yearly, "2026-12-08", "15:00", repeat = false)
        assertEquals(EventRepeat.NONE, once.repeat)
        assertNull(once.repeatMonthDay)
        assertFalse(once.allDay)
        assertEquals(epoch("2026-12-08T15:00:00+08:00"), once.startAt)
    }

    @Test fun normalizesDateSpellings() {
        fun days(text: String) = DateMentions.of(text).days
        assertEquals(setOf(MentionedDay(12, 5)), days("12月5日、2026-12-05、十二月五日"))
        assertEquals(setOf(MentionedDay(11, 3, lunar = true)), days("农历十一月初三、冬月初三、农历11月3"))
        assertEquals(setOf(MentionedDay(8, 23, lunar = true), MentionedDay(4, 10, lunar = true, leap = true)), days("八月廿三、农历闰四月初十"))
        assertEquals(setOf("15:00", "9:30"), DateMentions.of("15:00、下午3点、下午三点、9点半").clocks)
        // 没有日期含义的数字不算
        assertEquals(DateMentions(emptySet(), emptySet(), emptySet()), DateMentions.of("每天吃1/2片，有一点过敏，尾号 6688"))
    }
}
