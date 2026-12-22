package party.biatch.shiyi.engine

import java.time.Instant
import java.time.MonthDay
import java.time.ZoneId
import java.time.ZonedDateTime
import party.biatch.shiyi.domain.AppSettings
import party.biatch.shiyi.domain.EventRepeat
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.MemoryEvent

/**
 * 一次写入之后，新记忆名下应该有哪些日程。
 * [events] 是要登记的日程；[removed] 是用户手动删过的日程留下的标记，跟着记忆走，免得再提起时又被加回来。
 */
internal data class SchedulePlan(
    val events: List<MemoryEvent> = emptyList(),
    val removed: List<MemoryEvent> = emptyList(),
    val warning: String? = null,
)

internal object SchedulePlanner {
    const val DATE_CHANGED = "内容里的日期或时间变了，但没有得到新的日程时间，原来的日程没有保留，请再说一次新的时间"
    const val DATE_ADDED = "内容里提到了新的日期或时间，日程仍是原来的时间，如果要改请告诉我"
    const val CANCELLED = "安排已取消，原来的日程没有保留"

    private val cancelWords = Regex("取消|作废|不去了|不办了|不参加了")
    private val scheduleRequest = Regex("日程|日历|提醒|加[进入到上]|添加|恢复|重新")

    /** [oldContent]、[previous] 是被更新的旧记忆的内容和名下事件；新增记忆时为 null 和空。 */
    fun plan(
        operation: MemoryOperation, oldContent: String?, previous: List<MemoryEvent>,
        userText: String, now: ZonedDateTime, settings: AppSettings,
    ): SchedulePlan {
        val removed = previous.filter { it.status == EventStatus.CANCELLED }
        val old = previous.firstOrNull { it.status == EventStatus.UPCOMING }
        // 更新时带了 event 却没写时间，按没提时间处理，由内容里的日期判断变没变
        val input = operation.event?.takeUnless { oldContent != null && !it.lunar && it.start.isBlank() }
        if (input != null) {
            // 更新时漏写 repeat，不能把每年的生日变成一次性日程
            val repeat = input.repeat ?: "yearly".takeIf { old != null && old.repeat != EventRepeat.NONE }
            val planned = EventPlanner.plan(input.copy(repeat = repeat), userText, now, settings)
            // 给了时间却没认出来：日期可能正是这次要改的，套用旧日期是错的，留给用户按提示确认
            val event = planned.event ?: return SchedulePlan(removed = removed, warning = planned.warning)
            // 模型对有日期的记忆总会带上 event；用户删过同一天的日程、这次也没要求加，就不加回来
            if (removed.any { sameDay(it, event) } && !scheduleRequest.containsMatchIn(userText)) {
                return SchedulePlan(removed = removed)
            }
            if (old == null) return SchedulePlan(listOf(event), warning = planned.warning)
            if (old.repeat == EventRepeat.NONE && sameDay(old, event) && newlyCancelled(operation.content, oldContent.orEmpty())) {
                return SchedulePlan(removed = removed, warning = CANCELLED)
            }
            // 改时间不该丢掉用户单独设过的提醒
            val kept = event.copy(remindDayBeforeAt = old.remindDayBeforeAt, remindMuted = old.remindMuted)
            return SchedulePlan(listOf(kept.copy(remindAt = ReminderPlan.times(kept, settings, now))), warning = planned.warning)
        }
        return carryOver(operation.content, oldContent.orEmpty(), previous, removed, now)
    }

    /** 更新时没给时间：日期没变就沿用旧日程，否则旧记忆停用后日程和提醒都会消失。 */
    private fun carryOver(
        content: String, oldContent: String, previous: List<MemoryEvent>, removed: List<MemoryEvent>, now: ZonedDateTime,
    ): SchedulePlan {
        val pending = previous.filter {
            it.status == EventStatus.UPCOMING && (it.repeat != EventRepeat.NONE || EventSchedule.isPending(it, now))
        }
        if (pending.isEmpty()) return SchedulePlan(removed = removed)
        // 「取消」只对一次性安排有意义：生日记忆里的「取消」说的是别的事
        val kept = if (newlyCancelled(content, oldContent)) pending.filter { it.repeat != EventRepeat.NONE } else pending
        if (kept.isEmpty()) return SchedulePlan(removed = removed, warning = CANCELLED)

        val old = DateMentions.of(oldContent)
        val scheduled = kept.map { DateMentions.of(it) }.reduce(DateMentions::plus)
        // 每年重复的日程不看年份：「生于 1990 年」不是改日期
        val ignoreYears = kept.all { it.repeat != EventRepeat.NONE }
        val mentioned = DateMentions.of(content).let { if (ignoreYears) it.copy(years = emptySet()) else it }
        return when (compare(mentioned, old, scheduled)) {
            Change.NONE -> SchedulePlan(kept, removed)
            Change.ADDED -> SchedulePlan(kept, removed, DATE_ADDED)
            Change.REPLACED -> SchedulePlan(removed = removed, warning = DATE_CHANGED)
        }
    }

    private fun newlyCancelled(content: String, oldContent: String) =
        cancelWords.containsMatchIn(content) && !cancelWords.containsMatchIn(oldContent)

    private enum class Change { NONE, ADDED, REPLACED }

    private fun compare(new: DateMentions, old: DateMentions, scheduled: DateMentions): Change = listOf(
        Triple(new.days, old.days, scheduled.days),
        Triple(new.clocks, old.clocks, scheduled.clocks),
        Triple(new.years, old.years, scheduled.years),
    ).maxOf { (mentioned, before, event) ->
        // 日程自己的日期还在不在新内容里；旧内容没写日期时，以日程本身的时间为准
        val anchor = before.intersect(event).ifEmpty { before }
        val kept = if (anchor.isNotEmpty()) mentioned.containsAll(anchor) else event.isEmpty() || mentioned.any { it in event }
        when {
            (mentioned - before - event).isEmpty() -> Change.NONE
            kept -> Change.ADDED
            else -> Change.REPLACED
        }
    }

    private fun sameDay(a: MemoryEvent, b: MemoryEvent): Boolean = when {
        a.lunarMonth != null || b.lunarMonth != null ->
            a.lunarMonth == b.lunarMonth && a.lunarDay == b.lunarDay && a.lunarLeap == b.lunarLeap
        a.repeatMonthDay != null && b.repeatMonthDay != null -> a.repeatMonthDay == b.repeatMonthDay
        else -> date(a) == date(b)
    }

    private fun date(event: MemoryEvent) = Instant.ofEpochMilli(event.startAt).atZone(ZoneId.of(event.zoneId)).toLocalDate()
}

/** 一句话里提到的日期、时刻和年份，写法归一后用来比较「日期变没变」。 */
internal data class DateMentions(val days: Set<String>, val clocks: Set<String>, val years: Set<String>) {
    operator fun plus(other: DateMentions) =
        DateMentions(days + other.days, clocks + other.clocks, years + other.years)

    companion object {
        private val solarIso = Regex("""(\d{4})[-/](\d{1,2})[-/](\d{1,2})""")
        private val monthDay = Regex("""(农历|阴历|旧历)?\s*(闰)?(\d{1,2})月(\d{1,2})(?!\d)""")
        private val chineseMonthDay = Regex("(农历|阴历|旧历)?\\s*(闰)?(十[一二]?|[正一二三四五六七八九冬腊])月(初[一二三四五六七八九十]|[二三]?十[一二三四五六七八九]?|廿[一二三四五六七八九]?|[一二三四五六七八九](?=[日号]))([日号])?")
        private val year = Regex("""(\d{4})年""")
        private val clock = Regex("""(上午|早上|中午|下午|傍晚|晚上)?\s*(\d{1,2})(?:[:：](\d{2})|点(?:(半)|(\d{1,2})分?)?)""")
        private val chineseHour = Regex("(上午|早上|中午|下午|傍晚|晚上)(十[一二]?|[一二两三四五六七八九])点(半)?")

        fun of(text: String): DateMentions {
            val days = mutableSetOf<String>()
            val clocks = mutableSetOf<String>()
            val years = mutableSetOf<String>()
            solarIso.findAll(text).forEach { days += solar(it.groupValues[2].toInt(), it.groupValues[3].toInt()); years += it.groupValues[1] }
            year.findAll(text).forEach { years += it.groupValues[1] }
            monthDay.findAll(text).forEach {
                val month = it.groupValues[3].toInt(); val day = it.groupValues[4].toInt()
                days += if (it.groupValues[1].isNotEmpty() || it.groupValues[2].isNotEmpty()) lunar(month, day, it.groupValues[2].isNotEmpty()) else solar(month, day)
            }
            chineseMonthDay.findAll(text).forEach {
                val month = chineseNumber(it.groupValues[3]); val day = chineseNumber(it.groupValues[4])
                val isSolar = it.groupValues[5].isNotEmpty() && it.groupValues[1].isEmpty() && it.groupValues[2].isEmpty()
                days += if (isSolar) solar(month, day) else lunar(month, day, it.groupValues[2].isNotEmpty())
            }
            clock.findAll(text).forEach {
                val minute = if (it.groupValues[4].isNotEmpty()) 30 else (it.groupValues[3] + it.groupValues[5]).ifEmpty { "0" }.toInt()
                clocks += time(it.groupValues[1], it.groupValues[2].toInt(), minute)
            }
            chineseHour.findAll(text).forEach {
                clocks += time(it.groupValues[1], chineseNumber(it.groupValues[2]), if (it.groupValues[3].isNotEmpty()) 30 else 0)
            }
            return DateMentions(days, clocks, years)
        }

        fun of(event: MemoryEvent): DateMentions {
            val start = Instant.ofEpochMilli(event.startAt).atZone(ZoneId.of(event.zoneId))
            val days = buildSet {
                add(solar(start.monthValue, start.dayOfMonth))
                event.repeatMonthDay?.let(MonthDay::parse)?.let { add(solar(it.monthValue, it.dayOfMonth)) }
                event.lunarMonth?.let { m -> event.lunarDay?.let { d -> add(lunar(m, d, event.lunarLeap)) } }
            }
            return DateMentions(days, if (event.allDay) emptySet() else setOf(time("", start.hour, start.minute)), setOf("${start.year}"))
        }

        private fun solar(month: Int, day: Int) = "$month-$day"
        private fun lunar(month: Int, day: Int, leap: Boolean) = "农历${if (leap) "闰" else ""}$month-$day"
        private fun time(period: String, hour: Int, minute: Int): String {
            val afternoon = period in setOf("下午", "傍晚", "晚上") || (period == "中午" && hour < 11)
            return "%d:%02d".format(if (afternoon && hour < 12) hour + 12 else hour, minute)
        }

        private fun chineseNumber(text: String): Int {
            when (text) { "正" -> return 1; "冬" -> return 11; "腊" -> return 12; "两" -> return 2 }
            val plain = text.removePrefix("初").replace("廿", "二十")
            val ten = plain.indexOf('十')
            fun digit(value: String) = if (value.isEmpty()) 0 else "一二三四五六七八九".indexOf(value) + 1
            return if (ten < 0) digit(plain) else maxOf(1, digit(plain.substring(0, ten))) * 10 + digit(plain.substring(ten + 1))
        }
    }
}
