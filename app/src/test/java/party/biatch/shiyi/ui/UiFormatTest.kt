package party.biatch.shiyi.ui

import org.junit.Assert.*
import org.junit.Test
import java.time.*
import party.biatch.shiyi.domain.*

class UiFormatTest {
    private val now = ZonedDateTime.of(2026, 10, 10, 0, 15, 0, 0, ZoneId.of("Asia/Taipei"))
    private fun stamp(date: String) = ZonedDateTime.parse(date).toInstant().toEpochMilli()
    private fun memory(id: Long, date: String, pinned: Boolean = false, active: Boolean = true) = Memory(
        id, "$id", MemoryCategory.OTHER, stamp(date), stamp(date), pinned, active, null, null,
    )
    @Test fun `日期分隔按本地日期区分今天昨天和更早`() {
        assertEquals("今天 · 10月10日 周六", dateSeparator(stamp("2026-10-09T17:00:00Z"), now))
        assertEquals("昨天 · 10月9日 周五", dateSeparator(stamp("2026-10-09T15:59:00Z"), now))
        assertEquals("10月4日 周日", dateSeparator(stamp("2026-10-04T12:00:00+08:00"), now))
    }
    @Test fun `昨天跨越年份`() {
        val newYear = now.withMonth(1).withDayOfMonth(1)
        assertEquals("昨天 · 12月31日 周三", dateSeparator(stamp("2025-12-31T23:00:00+08:00"), newYear))
    }
    @Test fun `记录标签包含记录两字`() {
        assertEquals("今天记录", recordedLabel(now.toInstant().toEpochMilli(), now))
        assertEquals("3月2日记录", recordedLabel(stamp("2026-03-02T12:00:00+08:00"), now))
    }
    @Test fun `引用胶囊含序号摘要记录日期`() {
        assertEquals("① 青霉素过敏 · 3月2日", citationLabel(Citation(1, 4, "青霉素过敏", stamp("2026-03-02T12:00:00+08:00")), now.zone))
        assertEquals("(21) 摘要 · 3月2日", citationLabel(Citation(21, 4, "摘要", stamp("2026-03-02T12:00:00+08:00")), now.zone))
    }
    @Test fun `摘要按码点截断并压平空白`() {
        assertEquals("一二三…", shortSummary("一二三四五", 3))
        assertEquals("😀一…", shortSummary("😀一二", 2))
        assertEquals("短 摘要", shortSummary("  短\n摘要  "))
        assertEquals("一二三", shortSummary("一二三", 3))
    }
    @Test fun `引用解析保留正文并只标注正整数方括号`() {
        val input = "过敏[1]，偏好[12]。[0][-1][x]"
        val parts = parseCitationText(input)
        assertEquals(input, parts.joinToString("") { it.text })
        assertEquals(listOf(1, 12), parts.mapNotNull { it.index })
        assertEquals(CitationPart("[1]", 1), parseCitationText("[1]").single())
        assertEquals(listOf(1, 2), parseCitationText("[1][2]").mapNotNull { it.index })
        assertEquals(emptyList<CitationPart>(), parseCitationText(""))
    }
    @Test fun `引用溢出不误删文本`() {
        val input = "[99999999999999] 和 [2]"
        assertEquals(input, parseCitationText(input).joinToString("") { it.text })
        assertEquals(listOf(2), parseCitationText(input).mapNotNull { it.index })
    }
    @Test fun `置顶优先本周从周一开始且排除失效记忆`() {
        val groups = groupMemories(listOf(
            memory(1, "2026-03-02T12:00:00+08:00", pinned = true),
            memory(2, "2026-10-05T00:00:00+08:00"),
            memory(3, "2026-10-04T23:59:00+08:00"),
            memory(4, "2026-10-10T00:00:00+08:00", active = false),
            memory(5, "2026-10-09T12:00:00+08:00"),
        ), now)
        assertEquals(listOf("置顶", "本周", "更早"), groups.map { it.title })
        assertEquals(listOf(listOf(1L), listOf(5L, 2L), listOf(3L)), groups.map { it.memories.map(Memory::id) })
    }
    @Test fun `本周根据更新日期且省略空组`() {
        val old = memory(1, "2026-01-01T12:00:00+08:00").copy(updatedAt = now.toInstant().toEpochMilli())
        assertEquals("本周", groupMemories(listOf(old), now).single().title)
        assertTrue(groupMemories(emptyList(), now).isEmpty())
    }
    @Test fun `密钥仅暴露最后四位`() {
        assertEquals("", maskKey(null))
        assertEquals("sk-••••abcd", maskKey("sk-very-secret-abcd"))
    }

    @Test fun providerErrorsShowServerReasonInsteadOfGenericKeyMessage() {
        val quota = party.biatch.shiyi.domain.ProviderException("余额不足或额度已用完：Sorry, your account balance is insufficient", party.biatch.shiyi.domain.ProviderException.Kind.QUOTA)
        assertEquals("余额不足或额度已用完：Sorry, your account balance is insufficient", friendlyError(quota))
        assertEquals("余额不足或额度已用完，请充值。", friendlyError(party.biatch.shiyi.domain.ProviderException("", party.biatch.shiyi.domain.ProviderException.Kind.QUOTA)))
    }

    @Test fun nextYearDatesShowYear() {
        val now = java.time.ZonedDateTime.parse("2026-10-11T04:13:00+08:00[Asia/Shanghai]")
        val next = java.time.ZonedDateTime.parse("2027-09-18T00:00:00+08:00[Asia/Shanghai]").toInstant().toEpochMilli()
        val item = RememberedItem(1, "用户朋友周晚晴的生日是农历八月十八。", MemoryCategory.RELATION, eventStartAt = next,
            eventLunar = "农历八月十八", eventRepeat = EventRepeat.LUNAR_YEARLY, eventAllDay = true)
        assertEquals("每年 · 农历八月十八（2027年9月18日 周六）", eventWhen(item, now))
        val thisYear = item.copy(eventStartAt = java.time.ZonedDateTime.parse("2026-11-24T00:00:00+08:00[Asia/Shanghai]").toInstant().toEpochMilli(), eventLunar = "农历十月十六")
        assertEquals("每年 · 农历十月十六（11月24日 周二）", eventWhen(thisYear, now))
        val remind = java.time.ZonedDateTime.parse("2027-09-17T20:00:00+08:00[Asia/Shanghai]").toInstant().toEpochMilli()
        assertEquals("2027年9月17日 20:00", reminderText(remind, now.zone, null, 2026))
        assertEquals("9月17日 20:00", reminderText(remind, now.zone, null, 2027))
    }
}
