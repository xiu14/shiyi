package party.biatch.shiyi.engine

import java.time.DateTimeException
import java.time.Instant
import java.time.MonthDay
import java.time.ZoneId
import java.time.ZonedDateTime
import party.biatch.shiyi.domain.AppSettings
import party.biatch.shiyi.domain.EventRepeat
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.Memory
import party.biatch.shiyi.domain.MemoryEvent

/**
 * 一次写入之后，新记忆名下应该有哪些日程。
 * [events] 是要登记的日程；[removed] 是用户手动删过的日程留下的标记，跟着记忆走，免得再提起时又被加回来。
 */
internal data class SchedulePlan(
    val events: List<MemoryEvent> = emptyList(),
    val removed: List<MemoryEvent> = emptyList(),
    val warning: String? = null,
    /** 用户这次要求去掉日程。 */
    val dropped: Boolean = false,
    /** 用户这次设了提醒，回复里要说明结果。 */
    val remindSet: Boolean = false,
)

internal object SchedulePlanner {
    const val DATE_CHANGED = "内容里的日期或时间变了，但没有得到新的日程时间，原来的日程没有保留，请再说一次新的时间"
    const val DATE_ADDED = "内容里提到了新的日期或时间，日程仍是原来的时间，如果要改请告诉我"
    const val CANCELLED = "安排已取消，原来的日程没有保留"
    const val REMIND_UNSUPPORTED = "目前只能设前一天提醒，这次的提醒要求没有设成"
    const val REMIND_WITHOUT_EVENT = "这件事不在日程里，提醒没有设成"
    const val REMIND_PASSED = "前一天的提醒时刻已经过了，这一次不会提醒"

    private val cancelWords = Regex("取消|作废|不去了|不办了|不参加了")
    private val scheduleRequest = Regex("日程|日历|提醒|加[进入到上回]|添加|恢复|重新")
    private val yearlyWords = Regex("生日|纪念日|忌日|周年")

    /** [oldContent]、[previous] 是被更新的旧记忆的内容和名下事件；新增记忆时为 null 和空。 */
    fun plan(
        operation: MemoryOperation, oldContent: String?, previous: List<MemoryEvent>,
        userText: String, now: ZonedDateTime, settings: AppSettings,
    ): SchedulePlan = remind(schedule(operation, oldContent, previous, userText, now, settings), operation.remind, settings, now)

    private fun schedule(
        operation: MemoryOperation, oldContent: String?, previous: List<MemoryEvent>,
        userText: String, now: ZonedDateTime, settings: AppSettings,
    ): SchedulePlan {
        val removed = previous.filter { it.status == EventStatus.CANCELLED }
        val pending = pending(previous, now)
        if (oldContent != null && operation.schedule == ScheduleAction.REMOVE) {
            return SchedulePlan(removed = removed + pending.map { it.copy(status = EventStatus.CANCELLED) }, dropped = pending.isNotEmpty())
        }
        // 说了沿用就不看顺手带上的 event；日期其实变了的，由下面的内容比较拦住
        if (operation.schedule == ScheduleAction.KEEP && pending.isNotEmpty()) {
            return carryOver(operation.content, oldContent.orEmpty(), pending, removed)
        }
        val old = previous.firstOrNull { it.status == EventStatus.UPCOMING }
        // 更新时带了 event 却没写时间，按没提时间处理，由内容里的日期判断变没变
        val input = operation.event?.takeUnless { oldContent != null && !it.lunar && it.start.isBlank() }
            ?: return carryOver(operation.content, oldContent.orEmpty(), pending, removed)
        // 更新时漏写 repeat，不能把每年的生日变成一次性日程
        val repeat = input.repeat ?: "yearly".takeIf { old != null && old.repeat != EventRepeat.NONE }
        val planned = EventPlanner.plan(input.copy(repeat = repeat), userText, now, settings)
        // 给了时间却没认出来：日期可能正是这次要改的，套用旧日期是错的，留给用户按提示确认
        val event = planned.event ?: return SchedulePlan(removed = removed, warning = planned.warning)
        if (old == null) {
            // 模型对有日期的记忆容易顺手带上 event；用户删过同一天的日程、这次也没要求加，就不加回来
            val unwanted = removed.any { sameDay(it, event) } && !scheduleRequest.containsMatchIn(userText)
            return if (unwanted) SchedulePlan(removed = removed) else SchedulePlan(listOf(event), warning = planned.warning)
        }
        if (old.repeat == EventRepeat.NONE && sameDay(old, event) && newlyCancelled(operation.content, oldContent.orEmpty())) {
            return SchedulePlan(removed = removed, warning = CANCELLED)
        }
        // 改时间不该丢掉用户单独设过的提醒
        val kept = event.copy(remindDayBeforeAt = old.remindDayBeforeAt, remindMuted = old.remindMuted)
        return SchedulePlan(listOf(kept.copy(remindAt = ReminderPlan.times(kept, settings, now))), warning = planned.warning)
    }

    private fun remind(plan: SchedulePlan, request: RemindRequest?, settings: AppSettings, now: ZonedDateTime): SchedulePlan {
        if (request == null) return plan
        fun warn(text: String) = plan.copy(warning = listOfNotNull(plan.warning, text).joinToString("；"))
        if (request == RemindRequest.Unsupported) return warn(REMIND_UNSUPPORTED)
        if (plan.events.isEmpty()) return if (request == RemindRequest.None) plan else warn(REMIND_WITHOUT_EVENT)
        val events = plan.events.map { event ->
            val changed = when (request) {
                RemindRequest.None -> event.copy(remindMuted = true)
                is RemindRequest.DayBeforeAt -> event.copy(remindMuted = false, remindDayBeforeAt = request.time)
                // 设置里关掉了前一天提醒时，用户点名要的这一条仍然提醒
                else -> event.copy(remindMuted = false,
                    remindDayBeforeAt = event.remindDayBeforeAt ?: settings.remindDayBeforeAt.takeUnless { settings.remindDayBefore })
            }
            changed.copy(remindAt = ReminderPlan.times(changed, settings, now))
        }
        val passed = request != RemindRequest.None && events.none { event -> event.remindAt.any { it < dayStart(event) } }
        return (if (passed) warn(REMIND_PASSED) else plan).copy(events = events, remindSet = true)
    }

    private fun dayStart(event: MemoryEvent) = date(event).atStartOfDay(ZoneId.of(event.zoneId)).toInstant().toEpochMilli()

    /** 还没过去的有效日程；每年重复的总算在内。 */
    fun pending(events: List<MemoryEvent>, now: ZonedDateTime) = events.filter {
        it.status == EventStatus.UPCOMING && (it.repeat != EventRepeat.NONE || EventSchedule.isPending(it, now))
    }

    /** 手动改了记忆内容后，名下日程的日期是不是对不上了。 */
    fun outdatedEvent(oldContent: String, newContent: String, events: List<MemoryEvent>, now: ZonedDateTime): MemoryEvent? =
        pending(events, now).firstOrNull { change(newContent, oldContent, listOf(it)) == Change.REPLACED }

    /**
     * 从记忆内容直接得出日程，不经过模型：只在内容里恰好有一个日期、最多一个时刻时给出。
     * 一次性的日期没写年份且今年已过，说不清是哪一年，不猜。
     */
    fun fromContent(content: String, now: ZonedDateTime): EventInput? {
        val mentions = DateMentions.of(content)
        val day = mentions.days.singleOrNull() ?: return null
        if (mentions.clocks.size > 1) return null
        val clock = mentions.clocks.singleOrNull()?.let(EventPlanner::parseClock)
        val yearly = yearlyWords.containsMatchIn(content)
        val input = EventInput(title(content), null, "", allDay = clock == null, weekday = null, repeat = if (yearly) "yearly" else "none")
        if (day.lunar) {
            return input.copy(lunar = true, lunarMonth = day.month, lunarDay = day.day, lunarLeap = day.leap, time = clock?.toString())
        }
        val monthDay = try { MonthDay.of(day.month, day.day) } catch (_: DateTimeException) { return null }
        val year = mentions.years.singleOrNull()?.toInt()?.takeUnless { yearly } ?: now.year
        val date = monthDay.atYear(year)
        if (!yearly && (date.isBefore(now.toLocalDate()) || !monthDay.isValidYear(year))) return null
        return input.copy(start = when {
            yearly -> "%02d-%02d".format(day.month, day.day) + clock?.let { " $it" }.orEmpty()
            clock != null -> date.atTime(clock).toString()
            else -> date.toString()
        })
    }

    /** 用户重说了一遍有日期的事，那条记忆却没有日程，而模型什么也没写：程序自己补上日程。 */
    fun missingSchedule(
        candidates: List<Memory>, events: Map<Long, List<MemoryEvent>>, userText: String, now: ZonedDateTime,
    ): MemoryOperation? {
        val said = DateMentions.of(userText).days
        return candidates.firstNotNullOfOrNull { memory ->
            if (events[memory.id].orEmpty().isNotEmpty() || DateMentions.of(memory.content).days.none { it in said }) return@firstNotNullOfOrNull null
            fromContent(memory.content, now)?.let {
                MemoryOperation(OperationKind.UPDATE, memory.id, memory.content, memory.category, it, ScheduleAction.SET)
            }
        }
    }

    /** 例：「用户表弟的生日是12月5日。」→「表弟生日」。 */
    fun title(content: String): String {
        val text = content.trim().removePrefix("用户").trimEnd('。', '！', '.')
        Regex("^(.{0,12}?)的?(生日|忌日|(?:结婚)?纪念日)").find(text)?.let { return it.groupValues[1] + it.groupValues[2] }
        return text.take(24)
    }

    /** 更新时没给时间：日期没变就沿用旧日程，否则旧记忆停用后日程和提醒都会消失。 */
    private fun carryOver(content: String, oldContent: String, pending: List<MemoryEvent>, removed: List<MemoryEvent>): SchedulePlan {
        if (pending.isEmpty()) return SchedulePlan(removed = removed)
        // 「取消」只对一次性安排有意义：生日记忆里的「取消」说的是别的事
        val kept = if (newlyCancelled(content, oldContent)) pending.filter { it.repeat != EventRepeat.NONE } else pending
        if (kept.isEmpty()) return SchedulePlan(removed = removed, warning = CANCELLED)
        return when (change(content, oldContent, kept)) {
            Change.NONE -> SchedulePlan(kept, removed)
            Change.ADDED -> SchedulePlan(kept, removed, DATE_ADDED)
            Change.REPLACED -> SchedulePlan(removed = removed, warning = DATE_CHANGED)
        }
    }

    private fun change(content: String, oldContent: String, events: List<MemoryEvent>): Change {
        // 每年重复的日程不看年份：「生于 1990 年」不是改日期
        val ignoreYears = events.all { it.repeat != EventRepeat.NONE }
        val mentioned = DateMentions.of(content).let { if (ignoreYears) it.copy(years = emptySet()) else it }
        return compare(mentioned, DateMentions.of(oldContent), events.map { DateMentions.of(it) }.reduce(DateMentions::plus))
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

/** 提到的某一天，公历或农历，不含年份。 */
internal data class MentionedDay(val month: Int, val day: Int, val lunar: Boolean = false, val leap: Boolean = false)

/** 一句话里提到的日期、时刻（H:mm）和年份，写法归一后用来比较「日期变没变」。 */
internal data class DateMentions(val days: Set<MentionedDay>, val clocks: Set<String>, val years: Set<String>) {
    operator fun plus(other: DateMentions) =
        DateMentions(days + other.days, clocks + other.clocks, years + other.years)

    companion object {
        private const val PERIOD = "凌晨|上午|早上|中午|下午|傍晚|晚上"
        private const val LUNAR = "农历|阴历|旧历"
        private val solarIso = Regex("""(\d{4})[-/](\d{1,2})[-/](\d{1,2})""")
        private val monthDay = Regex("""(?:($LUNAR)\s*)?(闰)?(\d{1,2})月(\d{1,2})(?!\d)""")
        private val chineseMonthDay = Regex("(?:($LUNAR)\\s*)?(闰)?(十[一二]?|[正一二三四五六七八九冬腊])月(初[一二三四五六七八九十]|[二三]?十[一二三四五六七八九]?|廿[一二三四五六七八九]?|[一二三四五六七八九](?=[日号]))([日号])?")
        private val year = Regex("""(\d{4})年""")
        private val clock = Regex("""(?:($PERIOD)\s*)?(\d{1,2})(?:[:：](\d{2})|点(?:(半)|(\d{1,2})分?)?)""")
        private val chineseHour = Regex("($PERIOD)(十[一二]?|[一二两三四五六七八九])点(半)?")

        fun of(text: String) = DateMentions(
            days = (solarIso.findAll(text).map(::isoDay) + monthDay.findAll(text).map(::numericDay) +
                chineseMonthDay.findAll(text).map(::chineseDay)).toSet(),
            clocks = (clock.findAll(text).map(::numericClock) + chineseHour.findAll(text).map(::chineseClock)).toSet(),
            years = (solarIso.findAll(text) + year.findAll(text)).map { it.groupValues[1] }.toSet(),
        )

        fun of(event: MemoryEvent): DateMentions {
            val start = startOf(event)
            val days = buildSet {
                add(MentionedDay(start.monthValue, start.dayOfMonth))
                event.repeatMonthDay?.let(MonthDay::parse)?.let { add(MentionedDay(it.monthValue, it.dayOfMonth)) }
                lunarDay(event)?.let(::add)
            }
            return DateMentions(days, if (event.allDay) emptySet() else setOf(time("", start.hour, start.minute)), setOf("${start.year}"))
        }

        /** 日程手动改期后，把记忆内容里原来的日期、时刻换成新的；内容里没有原来的日期则返回 null。 */
        fun replace(content: String, old: MemoryEvent, new: MemoryEvent): String? {
            val from = of(old)
            val start = startOf(new)
            val lunar = lunarDay(new)
            fun day(match: MatchResult, day: MentionedDay): String = when {
                day !in from.days -> match.value
                day.lunar && lunar != null -> Lunar.label(lunar.month, lunar.day, lunar.leap).let { if (match.groupValues[1].isEmpty()) it.removePrefix("农历") else it }
                day.lunar -> "${start.monthValue}月${start.dayOfMonth}日"
                else -> "${start.monthValue}月${start.dayOfMonth}" + if (match.value.last() in "日号") match.value.last() else ""
            }
            var text = solarIso.replace(content) { if (isoDay(it) in from.days) start.toLocalDate().toString() else it.value }
            text = monthDay.replace(text) { day(it, numericDay(it)) }
            text = chineseMonthDay.replace(text) { day(it, chineseDay(it)) }
            if (!old.allDay && !new.allDay) {
                val clockText = "%02d:%02d".format(start.hour, start.minute)
                text = clock.replace(text) { if (numericClock(it) in from.clocks) clockText else it.value }
                text = chineseHour.replace(text) { if (chineseClock(it) in from.clocks) clockText else it.value }
            }
            if (old.repeat == EventRepeat.NONE && new.repeat == EventRepeat.NONE) {
                text = year.replace(text) { if (it.groupValues[1] in from.years) "${start.year}年" else it.value }
            }
            return text.takeIf { it != content }
        }

        private fun startOf(event: MemoryEvent) = Instant.ofEpochMilli(event.startAt).atZone(ZoneId.of(event.zoneId))
        private fun lunarDay(event: MemoryEvent) = event.lunarMonth?.let { month ->
            event.lunarDay?.let { day -> MentionedDay(month, day, lunar = true, leap = event.lunarLeap) }
        }

        private fun isoDay(match: MatchResult) = MentionedDay(match.groupValues[2].toInt(), match.groupValues[3].toInt())
        private fun numericDay(match: MatchResult): MentionedDay {
            val leap = match.groupValues[2].isNotEmpty()
            return MentionedDay(match.groupValues[3].toInt(), match.groupValues[4].toInt(), match.groupValues[1].isNotEmpty() || leap, leap)
        }
        /** 「十二月五日」是公历写法，「冬月初三」「农历八月十五」是农历。 */
        private fun chineseDay(match: MatchResult): MentionedDay {
            val leap = match.groupValues[2].isNotEmpty()
            val solar = match.groupValues[5].isNotEmpty() && match.groupValues[1].isEmpty() && !leap
            return MentionedDay(chineseNumber(match.groupValues[3]), chineseNumber(match.groupValues[4]), !solar, leap)
        }
        private fun numericClock(match: MatchResult): String {
            val minute = if (match.groupValues[4].isNotEmpty()) 30 else (match.groupValues[3] + match.groupValues[5]).ifEmpty { "0" }.toInt()
            return time(match.groupValues[1], match.groupValues[2].toInt(), minute)
        }
        private fun chineseClock(match: MatchResult) =
            time(match.groupValues[1], chineseNumber(match.groupValues[2]), if (match.groupValues[3].isNotEmpty()) 30 else 0)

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
