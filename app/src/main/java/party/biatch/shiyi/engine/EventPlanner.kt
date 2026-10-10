package party.biatch.shiyi.engine

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import party.biatch.shiyi.domain.AppSettings
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.MemoryEvent

internal data class PlannedEvent(val event: MemoryEvent?, val warning: String?)

internal object EventPlanner {
    private val weekdayPattern = Regex("(?:周|星期|礼拜)([一二三四五六日天])")

    fun plan(input: EventInput, userText: String, now: ZonedDateTime, settings: AppSettings): PlannedEvent {
        val start = parseStart(input.start, input.allDay, now) ?: return PlannedEvent(
            null, "事件时间无法识别，请确认",
        )
        val assertedDays = weekdayPattern.findAll(input.weekday.orEmpty()).toList() +
            weekdayPattern.findAll(userText).toList()
        val mismatch = assertedDays.firstOrNull { weekdayNumber(it.groupValues[1]) != start.dayOfWeek.value }
        val warning = mismatch?.let {
            "${start.monthValue}月${start.dayOfMonth}日是${weekdayLabel(start.dayOfWeek)}，" +
                "不是周${if (it.groupValues[1] == "天") "日" else it.groupValues[1]}，请确认"
        }
        val reminderTimes = buildList {
            if (settings.remindDayBefore) {
                // 使用日历的前一天，避免跨夏令时切换时把一天固定当作 24 小时。
                val at = try {
                    LocalTime.parse(settings.remindDayBeforeAt)
                } catch (_: DateTimeParseException) {
                    LocalTime.of(20, 0)
                }
                add(start.toLocalDate().minusDays(1).atTime(at).atZone(now.zone).toInstant().toEpochMilli())
            }
            if (settings.remindHourBefore && !input.allDay) {
                add(start.minusHours(1).toInstant().toEpochMilli())
            }
        }.filter { it > now.toInstant().toEpochMilli() }.distinct().sorted()
        return PlannedEvent(
            MemoryEvent(
                id = 0, memoryId = 0, title = input.title, location = input.location,
                startAt = start.toInstant().toEpochMilli(), zoneId = now.zone.id,
                allDay = input.allDay, remindAt = reminderTimes, status = EventStatus.UPCOMING,
            ), warning,
        )
    }

    private fun parseStart(raw: String, allDay: Boolean, now: ZonedDateTime): ZonedDateTime? {
        val start = try {
            LocalDateTime.parse(raw).atZone(now.zone)
        } catch (_: DateTimeParseException) {
            try {
                OffsetDateTime.parse(raw).atZoneSameInstant(now.zone)
            } catch (_: DateTimeParseException) {
                if (!allDay) return null
                try {
                    LocalDate.parse(raw).atStartOfDay(now.zone)
                } catch (_: DateTimeParseException) {
                    return null
                }
            }
        }
        return if (allDay) start.toLocalDate().atStartOfDay(now.zone) else start
    }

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
