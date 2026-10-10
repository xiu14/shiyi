package party.biatch.shiyi.ui

import java.time.*
import java.time.temporal.TemporalAdjusters
import party.biatch.shiyi.domain.*

fun localDate(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
fun monthDay(date: LocalDate): String = "${date.monthValue}月${date.dayOfMonth}日"
fun weekday(date: LocalDate): String = "周" + "一二三四五六日"[date.dayOfWeek.value - 1]
fun dateSeparator(millis: Long, now: ZonedDateTime): String {
    val date = localDate(millis, now.zone)
    val prefix = when (date) { now.toLocalDate() -> "今天 · "; now.toLocalDate().minusDays(1) -> "昨天 · "; else -> "" }
    return "$prefix${monthDay(date)} ${weekday(date)}"
}
fun recordedLabel(millis: Long, now: ZonedDateTime): String =
    if (localDate(millis, now.zone) == now.toLocalDate()) "今天记录" else "${monthDay(localDate(millis, now.zone))}记录"
fun shortSummary(text: String, maxCodePoints: Int = 14): String {
    require(maxCodePoints > 0)
    val flat = text.replace(Regex("\\s+"), " ").trim()
    return if (flat.codePointCount(0, flat.length) <= maxCodePoints) flat else flat.substring(0, flat.offsetByCodePoints(0, maxCodePoints)) + "…"
}
fun citationLabel(citation: Citation, zone: ZoneId): String {
    val index = if (citation.index in 1..20) (0x2460 + citation.index - 1).toChar().toString() else "(${citation.index})"
    return "$index ${shortSummary(citation.summary)} · ${monthDay(localDate(citation.recordedAt, zone))}"
}
data class CitationPart(val text: String, val index: Int? = null)
fun parseCitationText(text: String): List<CitationPart> {
    val parts = mutableListOf<CitationPart>()
    var cursor = 0
    Regex("\\[([1-9][0-9]*)]").findAll(text).forEach { match ->
        val index = match.groupValues[1].toIntOrNull() ?: return@forEach
        if (match.range.first > cursor) parts += CitationPart(text.substring(cursor, match.range.first))
        parts += CitationPart(match.value, index)
        cursor = match.range.last + 1
    }
    if (cursor < text.length) parts += CitationPart(text.substring(cursor))
    return parts
}
data class MemoryGroup(val title: String, val memories: List<Memory>)
fun groupMemories(memories: List<Memory>, now: ZonedDateTime): List<MemoryGroup> {
    val monday = now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val sorted = memories.filter { it.active }.sortedByDescending { it.updatedAt }
    val (pinned, unpinned) = sorted.partition { it.pinned }
    val (week, earlier) = unpinned.partition { localDate(it.updatedAt, now.zone) in monday..monday.plusDays(6) }
    return listOf(MemoryGroup("置顶", pinned), MemoryGroup("本周", week), MemoryGroup("更早", earlier)).filter { it.memories.isNotEmpty() }
}
fun timeText(millis: Long, zone: ZoneId): String = Instant.ofEpochMilli(millis).atZone(zone).toLocalTime().toString().take(5)
fun reminderText(millis: Long, zone: ZoneId, eventDay: LocalDate? = null, currentYear: Int? = null): String {
    val date = localDate(millis, zone)
    if (eventDay != null && date == eventDay) return "当天 ${timeText(millis, zone)}"
    val year = if (currentYear != null && date.year != currentYear) "${date.year}年" else ""
    return "$year${monthDay(date)} ${timeText(millis, zone)}"
}
fun maskKey(key: String?): String = if (key.isNullOrBlank()) "" else "sk-••••${key.takeLast(4)}"
fun stageLabel(stage: EngineStage?): String = when (stage) {
    EngineStage.ANALYZING -> "正在理解…"; EngineStage.RECALLING -> "正在回忆…"
    EngineStage.ANSWERING -> "正在回答…"; EngineStage.SAVING -> "正在记下…"; null -> ""
}
/** 服务端错误优先显示网络层给出的中文说明（含服务端原因，已隐去 Key），否则按类别给通用文案。 */
fun friendlyError(error: Throwable): String = (error as? ProviderException)?.message?.takeIf { it.isNotBlank() } ?: when ((error as? ProviderException)?.kind) {
    ProviderException.Kind.AUTH -> "密钥无效，请检查 Key。"
    ProviderException.Kind.QUOTA -> "余额不足或额度已用完，请充值。"
    ProviderException.Kind.NETWORK -> "连接失败，请检查网络和服务地址。"
    ProviderException.Kind.RATE_LIMIT -> "请求过于频繁，请稍后再试。"
    ProviderException.Kind.SERVER -> "服务暂时不可用，请稍后再试。"
    ProviderException.Kind.BAD_RESPONSE -> "服务返回的数据无法识别。"
    ProviderException.Kind.NOT_CONFIGURED -> "请先填写服务地址和 Key。"
    else -> "操作失败，请检查设置后重试。"
}

/** 「已记下」卡片的时间说明：农历日期带上换算出的公历，每年重复标出来。 */
fun eventWhen(item: RememberedItem, now: ZonedDateTime): String {
    val zone = now.zone
    val start = item.eventStartAt ?: return ""
    val date = localDate(start, zone)
    val clock = if (item.eventAllDay) "" else " ${timeText(start, zone)}"
    val year = if (date.year != now.year) "${date.year}年" else ""
    val solar = "$year${monthDay(date)} ${weekday(date)}$clock"
    val text = item.eventLunar?.let { "$it（$solar）" } ?: solar
    return if (item.eventRepeat != EventRepeat.NONE) "每年 · $text" else text
}

/** 日程的日期说明，例：「农历八月十五 · 每年」；普通日程返回 null。 */
fun eventRepeatLabel(event: MemoryEvent): String? {
    val lunar = event.lunarMonth?.let { m -> event.lunarDay?.let { d -> party.biatch.shiyi.engine.Lunar.label(m, d, event.lunarLeap) } }
    val repeat = if (event.repeat != EventRepeat.NONE) "每年" else null
    return listOfNotNull(lunar, repeat).joinToString(" · ").ifEmpty { null }
}

/** 搜索结果摘要：命中处前后各留一些字。 */
fun searchSnippet(content: String, query: String, context: Int = 24): String {
    val flat = content.replace(Regex("\\s+"), " ").trim()
    val at = flat.indexOf(query.trim(), ignoreCase = true)
    if (at < 0 || flat.length <= context * 3) return flat
    val start = maxOf(0, at - context)
    val end = minOf(flat.length, at + query.length + context * 2)
    return (if (start > 0) "…" else "") + flat.substring(start, end) + (if (end < flat.length) "…" else "")
}
