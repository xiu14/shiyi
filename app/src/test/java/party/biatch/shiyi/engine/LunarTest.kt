package party.biatch.shiyi.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * 内置农历表逐月核对标准答案（eval/lunar/make_golden.py：sxtwl、lunardate、lunarcalendar 逐日取多数）。
 * 表和标准答案同源，这里验证的是编码与换算逻辑；来源本身的正确性由三方多数保证。
 */
class LunarTest {
    private val golden = Json.parseToJsonElement(javaClass.getResource("/lunar/months.json")!!.readText()).jsonObject
    private val months = golden.getValue("months").jsonArray.map { row ->
        val r = row.jsonArray
        Month(r[0].jsonPrimitive.int, r[1].jsonPrimitive.int, r[2].jsonPrimitive.int == 1,
            LocalDate.parse(r[3].jsonPrimitive.content), r[4].jsonPrimitive.int)
    }.filter { it.year <= 2098 } // 2099 年不完整，内置表到 2098

    private data class Month(val year: Int, val month: Int, val leap: Boolean, val first: LocalDate, val length: Int)

    @Test fun everyMonth1900To2098MatchesGolden() {
        val wrong = months.filter { m ->
            Lunar.toSolar(LunarDate(m.year, m.month, 1, m.leap)) != m.first ||
                Lunar.toSolar(LunarDate(m.year, m.month, m.length, m.leap)) != m.first.plusDays(m.length - 1L) ||
                (m.length == 29 && Lunar.toSolar(LunarDate(m.year, m.month, 30, m.leap)) != null) ||
                Lunar.fromSolar(m.first) != LunarDate(m.year, m.month, 1, m.leap)
        }
        assertEquals("与标准答案不一致的农历月：${wrong.take(10)}", emptyList<Month>(), wrong)
        assertEquals(2461, months.size)
        // 逐日抽查：每个月的每一天都能双向换回来
        for (m in months) for (d in 1..m.length) {
            val solar = m.first.plusDays(d - 1L)
            assertEquals(LunarDate(m.year, m.month, d, m.leap), Lunar.fromSolar(solar))
        }
    }

    @Test fun leapMonthsOnlyWhereGoldenHasThem() {
        val leapYears = months.filter { it.leap }.map { it.year to it.month }.toSet()
        for (year in 1900..2098) for (month in 1..12) {
            val exists = Lunar.toSolar(LunarDate(year, month, 1, leap = true)) != null
            assertEquals("$year 年闰 $month 月", (year to month) in leapYears, exists)
        }
    }

    @Test fun knownFestivals() {
        // 春节、中秋（国务院公布的放假日期）；2027、2030 年春节正是 ICU 算错的年份
        assertEquals(LocalDate.of(2027, 2, 6), Lunar.occurrence(2027, 1, 1, false))
        assertEquals(LocalDate.of(2030, 2, 3), Lunar.occurrence(2030, 1, 1, false))
        // 1987 年是闰六月（ICU 算成闰七月）
        assertEquals(LocalDate.of(1987, 7, 26), Lunar.toSolar(LunarDate(1987, 6, 1, true)))
        assertEquals(LocalDate.of(2025, 1, 29), Lunar.occurrence(2025, 1, 1, false))
        assertEquals(LocalDate.of(2026, 2, 17), Lunar.occurrence(2026, 1, 1, false))
        assertEquals(LocalDate.of(2024, 9, 17), Lunar.occurrence(2024, 8, 15, false))
        assertEquals(LocalDate.of(2025, 10, 6), Lunar.occurrence(2025, 8, 15, false))
        assertEquals(LocalDate.of(2026, 9, 25), Lunar.occurrence(2026, 8, 15, false))
    }

    @Test fun yearlyBirthdayDiffersEachYearAndFollowsConventions() {
        // 农历八月十五每年的公历日期都不同
        val dates = (2026..2030).map { Lunar.occurrence(it, 8, 15, false) }
        assertEquals(dates.size, dates.toSet().size)
        // 闰六月（2025 年有闰六月）在没有闰六月的年份过正常六月
        val leap = Lunar.occurrence(2025, 6, 10, leap = true)!!
        assertEquals(LunarDate(2025, 6, 10, true), Lunar.fromSolar(leap))
        assertEquals(LunarDate(2026, 6, 10, false), Lunar.fromSolar(Lunar.occurrence(2026, 6, 10, leap = true)!!))
        // 三十在小月过当月最后一天：找一个 29 天的腊月
        val shortDecember = months.first { it.month == 12 && !it.leap && it.length == 29 && it.year >= 2024 }
        assertEquals(shortDecember.first.plusDays(28), Lunar.occurrence(shortDecember.year, 12, 30, false))
    }

    @Test fun nextOccurrenceCrossesYearBoundary() {
        // 2026-10-11 之后的农历腊月初八在 2027 年 1 月
        val next = Lunar.next(12, 8, false, LocalDate.of(2026, 10, 11))!!
        assertEquals(LunarDate(2026, 12, 8, false), Lunar.fromSolar(next))
        assertEquals(2027, next.year)
        // 当天就是农历生日时返回当天
        val today = Lunar.occurrence(2026, 8, 15, false)!!
        assertEquals(today, Lunar.next(8, 15, false, today))
        assertEquals(Lunar.occurrence(2027, 8, 15, false), Lunar.next(8, 15, false, today.plusDays(1)))
    }

    @Test fun outsideTableReturnsNull() {
        assertEquals(null, Lunar.fromSolar(LocalDate.of(1899, 12, 31)))
        assertEquals(null, Lunar.occurrence(2099, 8, 15, false))
        assertEquals(LunarDate(1900, 1, 1, false), Lunar.fromSolar(LocalDate.of(1900, 1, 31)))
    }

    @Test fun labels() {
        assertEquals("农历八月十五", Lunar.label(8, 15, false))
        assertEquals("农历闰四月初一", Lunar.label(4, 1, true))
        assertEquals("农历腊月廿九", Lunar.label(12, 29, false))
        assertEquals("农历正月初十", Lunar.label(1, 10, false))
        assertEquals("农历冬月二十", Lunar.label(11, 20, false))
        assertEquals("农历三月三十", Lunar.label(3, 30, false))
    }
}
