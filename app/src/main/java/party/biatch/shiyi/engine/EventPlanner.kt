package party.biatch.shiyi.engine

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.MonthDay
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import party.biatch.shiyi.domain.AppSettings
import party.biatch.shiyi.domain.EventRepeat
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.MemoryEvent

internal data class PlannedEvent(val event: MemoryEvent?, val warning: String?)

internal object EventPlanner {
    private val weekdayPattern = Regex("(?:周|星期|礼拜)([一二三四五六日天])")

    fun plan(input: EventInput, userText: String, now: ZonedDateTime, settings: AppSettings): PlannedEvent {
        val repeat = when {
            input.repeat != "yearly" -> EventRepeat.NONE
            input.lunar -> EventRepeat.LUNAR_YEARLY
            else -> EventRepeat.YEARLY
        }
        val parsed = if (input.lunar) null else parseStart(input.start, now)
        // 只给了日期没给时刻，就是全天，不管模型有没有标 all_day
        val solarAllDay = input.allDay || parsed?.dateOnly == true
        val solarStart = parsed?.at?.let { if (solarAllDay) it.toLocalDate().atStartOfDay(now.zone) else it }
        val monthDay = solarStart?.let(MonthDay::from)?.takeIf { repeat == EventRepeat.YEARLY }
        val start = if (input.lunar) lunarStart(input, repeat, now)
            else if (monthDay != null) nextYearly(monthDay, solarStart.toLocalTime(), solarAllDay, now) else solarStart
        if (start == null) {
            return PlannedEvent(null, if (input.lunar) "农历日期无法换算，请确认" else "事件时间无法识别，请确认")
        }
        // 农历和每年重复的日期由代码算出，用户说的星期只对一次性的公历事件做校验
        val warning = if (input.lunar || repeat != EventRepeat.NONE) null else weekdayWarning(input, userText, start)
        val event = MemoryEvent(
            id = 0, memoryId = 0, title = input.title, location = input.location,
            startAt = start.toInstant().toEpochMilli(), zoneId = now.zone.id,
            allDay = if (input.lunar) input.allDay || (input.time == null && !hasClock(input.start)) else solarAllDay,
            remindAt = emptyList(), status = EventStatus.UPCOMING, repeat = repeat,
            lunarMonth = input.lunarMonth.takeIf { input.lunar }, lunarDay = input.lunarDay.takeIf { input.lunar },
            lunarLeap = input.lunar && input.lunarLeap,
            repeatMonthDay = monthDay?.toString(),
        )
        return PlannedEvent(event.copy(remindAt = ReminderPlan.times(event, settings, now)), warning)
    }

    private fun weekdayWarning(input: EventInput, userText: String, start: ZonedDateTime): String? {
        val assertedDays = weekdayPattern.findAll(input.weekday.orEmpty()).toList() +
            weekdayPattern.findAll(userText).toList()
        val mismatch = assertedDays.firstOrNull { weekdayNumber(it.groupValues[1]) != start.dayOfWeek.value }
        return mismatch?.let {
            "${start.monthValue}月${start.dayOfMonth}日是${weekdayLabel(start.dayOfWeek)}，" +
                "不是周${if (it.groupValues[1] == "天") "日" else it.groupValues[1]}，请确认"
        }
    }

    /** 农历：模型只给出农历月日，公历日期查表换算。一次性事件给了农历年就用那一年，否则取下一次。 */
    private fun lunarStart(input: EventInput, repeat: EventRepeat, now: ZonedDateTime): ZonedDateTime? {
        val month = input.lunarMonth ?: return null
        val day = input.lunarDay ?: return null
        if (month !in 1..12 || day !in 1..30) return null
        val date = if (repeat == EventRepeat.NONE && input.lunarYear != null) {
            Lunar.toSolar(LunarDate(input.lunarYear, month, day, input.lunarLeap))
        } else {
            Lunar.next(month, day, input.lunarLeap, now.toLocalDate())
        } ?: return null
        val time = input.time?.let(::parseClock) ?: clockOf(input.start) ?: LocalTime.MIDNIGHT
        return date.atTime(time).atZone(now.zone)
    }

    private class ParsedStart(val at: ZonedDateTime, val dateOnly: Boolean)

    /** 日期写法 2026-11-28 15:00（空格分隔）先规范成 ISO。 */
    private val spacedDateTime = Regex("""^(\d{4}-\d{1,2}-\d{1,2}) +(\d)""")
    /** 只有月日：11-28、--11-28、11/28、11月28日。 */
    private val monthDayOnly = Regex("""^(?:--)?(\d{1,2})[-/月](\d{1,2})日?$""")

    /**
     * 模型给的 start：ISO 日期时间、带时区的日期时间、纯日期（全天），或只有月日（取今天起的下一次，全天）。
     * 认不出返回 null。
     */
    private fun parseStart(raw: String, now: ZonedDateTime): ParsedStart? {
        val text = raw.trim().replace(spacedDateTime, "$1T$2")
        if (text.isEmpty()) return null
        try { return ParsedStart(LocalDateTime.parse(text).atZone(now.zone), false) } catch (_: DateTimeParseException) {}
        try { return ParsedStart(OffsetDateTime.parse(text).atZoneSameInstant(now.zone), false) } catch (_: DateTimeParseException) {}
        try { return ParsedStart(LocalDate.parse(text).atStartOfDay(now.zone), true) } catch (_: DateTimeParseException) {}
        val match = monthDayOnly.matchEntire(text) ?: return null
        val monthDay = try {
            MonthDay.of(match.groupValues[1].toInt(), match.groupValues[2].toInt())
        } catch (_: java.time.DateTimeException) {
            return null
        }
        val today = now.toLocalDate()
        val date = monthDay.atYear(today.year).let { if (it.isBefore(today)) monthDay.atYear(today.year + 1) else it }
        return ParsedStart(date.atStartOfDay(now.zone), true)
    }

    private fun clockOf(raw: String): LocalTime? = try {
        LocalDateTime.parse(raw).toLocalTime()
    } catch (_: DateTimeParseException) {
        null
    }

    private fun hasClock(raw: String) = clockOf(raw) != null

    fun parseClock(raw: String): LocalTime? = try {
        LocalTime.parse(raw.trim().let { if (it.length == 4 && it[1] == ':') "0$it" else it })
    } catch (_: DateTimeParseException) {
        null
    }

    /** 公历每年的这一天；2 月 29 日在平年过 2 月 28 日。 */
    fun nextYearly(monthDay: MonthDay, time: LocalTime, allDay: Boolean, now: ZonedDateTime): ZonedDateTime {
        val today = now.toLocalDate()
        return (today.year..today.year + 1).asSequence()
            .map { monthDay.atYear(it).atTime(time).atZone(now.zone) }
            .first { occurrencePending(it, allDay, now) }
    }

    private fun occurrencePending(start: ZonedDateTime, allDay: Boolean, now: ZonedDateTime) =
        if (allDay) !start.toLocalDate().isBefore(now.toLocalDate()) else !start.isBefore(now)

    private fun weekdayNumber(value: String): Int = when (value) {
        "一" -> 1
        "二" -> 2
        "三" -> 3
        "四" -> 4
        "五" -> 5
        "六" -> 6
        else -> 7
    }

    fun weekdayLabel(day: DayOfWeek): String = "周" + "一二三四五六日"[day.value - 1]
}

/** 提醒时刻：前一天（单独设置的时刻，否则默认）与当天提前 1 小时，只保留未来的。 */
object ReminderPlan {
    fun times(event: MemoryEvent, settings: AppSettings, now: ZonedDateTime): List<Long> {
        if (event.remindMuted) return emptyList()
        val start = Instant.ofEpochMilli(event.startAt).atZone(ZoneId.of(event.zoneId))
        return buildList {
            if (settings.remindDayBefore) {
                val at = (event.remindDayBeforeAt ?: settings.remindDayBeforeAt).let(EventPlanner::parseClock)
                    ?: LocalTime.of(20, 0)
                // 使用日历的前一天，避免跨夏令时切换时把一天固定当作 24 小时。
                add(start.toLocalDate().minusDays(1).atTime(at).atZone(start.zone).toInstant().toEpochMilli())
            }
            if (settings.remindHourBefore && !event.allDay) add(start.minusHours(1).toInstant().toEpochMilli())
        }.filter { it > now.toInstant().toEpochMilli() }.distinct().sorted()
    }
}

/** 每年重复的事件过期后顺延到下一次。 */
object EventSchedule {
    /** 已过去的重复事件返回顺延后的事件（提醒已重算）；没过去或不重复返回 null。 */
    fun rollForward(event: MemoryEvent, settings: AppSettings, now: ZonedDateTime): MemoryEvent? {
        if (event.repeat == EventRepeat.NONE || event.status != EventStatus.UPCOMING) return null
        val zone = ZoneId.of(event.zoneId)
        val start = Instant.ofEpochMilli(event.startAt).atZone(zone)
        val local = now.withZoneSameInstant(zone)
        val pending = if (event.allDay) !start.toLocalDate().isBefore(local.toLocalDate()) else !start.isBefore(local)
        if (pending) return null
        val next = when (event.repeat) {
            EventRepeat.YEARLY -> {
                val monthDay = event.repeatMonthDay?.let(MonthDay::parse) ?: MonthDay.from(start)
                EventPlanner.nextYearly(monthDay, start.toLocalTime(), event.allDay, local)
            }
            EventRepeat.LUNAR_YEARLY -> {
                val month = event.lunarMonth ?: return null
                val day = event.lunarDay ?: return null
                // 当天已过去（定时事件）就从明天找
                val from = if (event.allDay) local.toLocalDate() else local.toLocalDate().plusDays(1)
                Lunar.next(month, day, event.lunarLeap, from)?.atTime(start.toLocalTime())?.atZone(zone) ?: return null
            }
            EventRepeat.NONE -> return null
        }
        val moved = event.copy(startAt = next.toInstant().toEpochMilli())
        return moved.copy(remindAt = ReminderPlan.times(moved, settings, now))
    }
}
