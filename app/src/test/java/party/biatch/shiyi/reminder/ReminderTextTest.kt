package party.biatch.shiyi.reminder

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test
import party.biatch.shiyi.domain.EventRepeat
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.MemoryEvent

class ReminderTextTest {
    private fun at(value: String) = ZonedDateTime.parse("$value+08:00[Asia/Shanghai]")
    private val dentist = MemoryEvent(1, 1, "牙医复诊", "徐汇", at("2026-10-17T15:00:00").toInstant().toEpochMilli(),
        "Asia/Shanghai", false, emptyList(), EventStatus.UPCOMING)

    @Test fun dayBeforeAndHourBefore() {
        assertEquals("明天 15:00 · 10月17日 周六 · 徐汇", Reminders.describe(dentist, at("2026-10-16T20:00:00")))
        assertEquals("1 小时后 15:00 · 10月17日 周六 · 徐汇", Reminders.describe(dentist, at("2026-10-17T14:00:00")))
        assertEquals("30 分钟后 15:00 · 10月17日 周六 · 徐汇", Reminders.describe(dentist, at("2026-10-17T14:30:00")))
    }

    @Test fun lunarYearlyBirthday() {
        val birthday = MemoryEvent(2, 2, "妈妈生日", null, at("2027-09-15T00:00:00").toInstant().toEpochMilli(),
            "Asia/Shanghai", true, emptyList(), EventStatus.UPCOMING, EventRepeat.LUNAR_YEARLY, 8, 15, false)
        assertEquals("明天 · 农历八月十五（9月15日 周三） · 每年", Reminders.describe(birthday, at("2027-09-14T20:00:00")))
    }
}
