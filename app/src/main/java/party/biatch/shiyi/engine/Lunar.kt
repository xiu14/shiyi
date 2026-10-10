package party.biatch.shiyi.engine

import java.time.LocalDate

/** 农历日期。[year] 是这个农历年正月初一所在的公历年。 */
data class LunarDate(val year: Int, val month: Int, val day: Int, val leap: Boolean)

/**
 * 农历与公历换算，查内置表 [LunarTable]（1900–2098），不让对话模型自己算。
 * 不用 android.icu 的 ChineseCalendar：它按天文公式现算，1900–2099 年有 11 个月与官方历书差一天，
 * 包括 2027、2030 年春节（Robolectric 的 ICU 72.1 实测）。
 */
object Lunar {
    private data class Month(val month: Int, val leap: Boolean, val first: LocalDate, val length: Int)
    private class Year(val year: Int, val months: List<Month>) {
        val first: LocalDate get() = months.first().first
        val end: LocalDate get() = months.last().let { it.first.plusDays(it.length.toLong()) }
    }

    private val years: List<Year> by lazy {
        val data = LunarTable.DATA
        List(data.size / 3) { index ->
            val leapMonth = data[index * 3 + 1]
            val bits = data[index * 3 + 2]
            var day = LocalDate.ofEpochDay(data[index * 3].toLong())
            val months = ArrayList<Month>(13)
            for (month in 1..12) {
                for (leap in if (month == leapMonth) listOf(false, true) else listOf(false)) {
                    val length = if (bits shr months.size and 1 == 1) 30 else 29
                    months += Month(month, leap, day, length)
                    day = day.plusDays(length.toLong())
                }
            }
            Year(LunarTable.FIRST_YEAR + index, months)
        }
    }

    val supported: ClosedRange<LocalDate> get() = years.first().first..years.last().end.minusDays(1)

    private fun year(lunarYear: Int): Year? = years.getOrNull(lunarYear - LunarTable.FIRST_YEAR)

    /** 超出 1900–2098 农历年范围时返回 null。 */
    fun fromSolar(date: LocalDate): LunarDate? {
        if (date !in supported) return null
        val year = years.last { !it.first.isAfter(date) }
        val month = year.months.last { !it.first.isAfter(date) }
        return LunarDate(year.year, month.month, (date.toEpochDay() - month.first.toEpochDay()).toInt() + 1, month.leap)
    }

    /** 精确换算；该农历日期不存在（没有这个闰月，或这个月只有 29 天）时返回 null。 */
    fun toSolar(date: LunarDate): LocalDate? {
        val month = year(date.year)?.months?.firstOrNull { it.month == date.month && it.leap == date.leap } ?: return null
        if (date.day !in 1..month.length) return null
        return month.first.plusDays(date.day - 1L)
    }

    /**
     * 某个农历年里「每年的这一天」对应的公历日期，按通行的过法：
     * 闰月生日在没有该闰月的年份过正常月；三十在只有 29 天的月份过廿九（当月最后一天）。
     * 超出内置表范围时返回 null。
     */
    fun occurrence(year: Int, month: Int, day: Int, leap: Boolean): LocalDate? {
        require(month in 1..12 && day in 1..30) { "农历日期不合法：$month 月 $day 日" }
        for (candidateLeap in listOfNotNull(true.takeIf { leap }, false)) {
            for (candidateDay in day downTo maxOf(1, day - 1)) {
                toSolar(LunarDate(year, month, candidateDay, candidateLeap))?.let { return it }
            }
        }
        return null
    }

    /** 不早于 [onOrAfter] 的下一次（农历每年重复）。 */
    fun next(month: Int, day: Int, leap: Boolean, onOrAfter: LocalDate): LocalDate? {
        val start = fromSolar(onOrAfter)?.year ?: return null
        return (start..start + 1).firstNotNullOfOrNull { year ->
            occurrence(year, month, day, leap)?.takeIf { !it.isBefore(onOrAfter) }
        }
    }

    private val monthNames = listOf("正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊")
    private val tens = listOf("初", "十", "廿", "三")
    private val digits = listOf("十", "一", "二", "三", "四", "五", "六", "七", "八", "九")

    /** 例：农历八月十五、农历闰四月初一、农历腊月廿九。 */
    fun label(month: Int, day: Int, leap: Boolean): String {
        val dayName = when (day) {
            10 -> "初十"
            20 -> "二十"
            30 -> "三十"
            else -> tens[day / 10] + digits[day % 10]
        }
        return "农历" + (if (leap) "闰" else "") + monthNames[month - 1] + "月" + dayName
    }
}
