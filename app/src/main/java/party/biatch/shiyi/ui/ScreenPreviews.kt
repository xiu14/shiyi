package party.biatch.shiyi.ui

import android.content.res.Configuration
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import java.time.*
import party.biatch.shiyi.domain.*
import party.biatch.shiyi.ui.theme.ShiyiTheme

private val PreviewNow = ZonedDateTime.of(2026, 10, 10, 9, 41, 0, 0, ZoneId.of("Asia/Shanghai"))
private fun stamp(month: Int, day: Int, hour: Int = 9, minute: Int = 0) = PreviewNow.withMonth(month).withDayOfMonth(day).withHour(hour).withMinute(minute).toInstant().toEpochMilli()
private val PreviewMemories = listOf(
    Memory(1, "对青霉素过敏", MemoryCategory.HEALTH, stamp(3, 2), stamp(3, 2), true, true, null, null),
    Memory(2, "妈妈有高血压，每天吃氨氯地平", MemoryCategory.HEALTH, stamp(4, 11), stamp(4, 11), true, true, null, null),
    Memory(3, "牙医复诊", MemoryCategory.EVENT, stamp(10, 10), stamp(10, 10), false, true, null, null),
    Memory(4, "住在上海徐汇区（原杭州）", MemoryCategory.PROFILE, stamp(10, 8), stamp(10, 8), false, true, null, null),
    Memory(5, "不吃香菜，微辣刚好", MemoryCategory.PREFERENCE, stamp(6, 2), stamp(6, 2), false, true, null, null),
    Memory(6, "好友陈默在深圳做设计师，生日 7 月 3 日", MemoryCategory.RELATION, stamp(5, 20), stamp(5, 20), false, true, null, null),
    Memory(7, "喜欢冰美式，下午三点后不喝咖啡", MemoryCategory.PREFERENCE, stamp(5, 3), stamp(5, 3), false, true, null, null),
)
internal val PreviewState = UiState(
    now = PreviewNow, memories = PreviewMemories, replacedIds = setOf(4),
    settings = AppSettings(chatBaseUrl = "https://api.example.com/v1", chatModel = "claude-sonnet-5-5", chatModels = listOf("claude-sonnet-5-5", "gpt-5.6-sol", "deepseek-v4", "qwen3.5-max")),
    chatKeyMask = "sk-••••3f2a", siliconKeyMask = "sk-••••1a2b", siliconStatus = "● 已连接 · 142 ms", reindexProgress = "128 / 128",
    localModels = LocalModelState.Ready,
    messages = listOf(
        ChatMessage(1, Role.USER, "我下周六（10月17日）下午三点要去看牙医，在徐汇那家。", stamp(10, 10), MessageMeta()),
        ChatMessage(2, Role.ASSISTANT, "好的，我已经帮你记下了。", stamp(10, 10), MessageMeta(remembered = listOf(RememberedItem(3, "牙医复诊", MemoryCategory.EVENT, eventId = 1, eventStartAt = stamp(10, 17, 15), eventLocation = "徐汇", remindAt = listOf(stamp(10, 16, 20)))))),
        ChatMessage(3, Role.USER, "我对什么过敏来着？", stamp(10, 10), MessageMeta()),
        ChatMessage(4, Role.ASSISTANT, "你对青霉素过敏 [1]，另外芒果会让你嘴唇发痒 [2]。", stamp(10, 10), MessageMeta(citations = listOf(Citation(1, 1, "青霉素过敏", stamp(3, 2)), Citation(2, 8, "芒果嘴唇发痒", stamp(6, 18))))),
        ChatMessage(5, Role.USER, "我女朋友生日是哪天？", stamp(10, 10), MessageMeta()),
        ChatMessage(6, Role.ASSISTANT, "我没有这方面的记录。要现在告诉我吗？", stamp(10, 10), MessageMeta(noRecord = true)),
        ChatMessage(7, Role.USER, "我妈生日是农历九月廿一", stamp(10, 10), MessageMeta()),
        ChatMessage(8, Role.ASSISTANT, "记下了，每年提前一天提醒你。", stamp(10, 10), MessageMeta(remembered = listOf(RememberedItem(11, "用户妈妈的生日是农历九月廿一。", MemoryCategory.RELATION,
            eventId = 4, eventStartAt = stamp(10, 30, 0), remindAt = listOf(stamp(10, 29, 20)), eventLunar = "农历九月廿一", eventRepeat = EventRepeat.LUNAR_YEARLY, eventAllDay = true)))),
    ),
    events = listOf(
        MemoryEvent(1, 3, "牙医复诊", "徐汇美奥口腔", stamp(10, 17, 15), "Asia/Shanghai", false, listOf(stamp(10, 16, 20), stamp(10, 17, 14)), EventStatus.UPCOMING),
        MemoryEvent(2, 9, "陈默的婚礼", "深圳", stamp(10, 25), "Asia/Shanghai", true, listOf(stamp(10, 24, 20)), EventStatus.UPCOMING),
        MemoryEvent(3, 10, "飞东京 · 5天", null, stamp(11, 8), "Asia/Shanghai", true, listOf(stamp(11, 7, 20)), EventStatus.UPCOMING),
        MemoryEvent(4, 11, "妈妈生日", null, stamp(10, 30, 0), "Asia/Shanghai", true, listOf(stamp(10, 29, 20)), EventStatus.UPCOMING,
            EventRepeat.LUNAR_YEARLY, 9, 21, false),
        // 今年的农历八月十八（9 月 28 日）已过，顺延到 2027-09-18
        MemoryEvent(5, 12, "周晚晴生日", null, ZonedDateTime.of(2027, 9, 18, 0, 0, 0, 0, PreviewNow.zone).toInstant().toEpochMilli(), "Asia/Shanghai", true,
            listOf(ZonedDateTime.of(2027, 9, 17, 20, 0, 0, 0, PreviewNow.zone).toInstant().toEpochMilli()), EventStatus.UPCOMING, EventRepeat.LUNAR_YEARLY, 8, 18, false),
    ),
)
@Preview(name = "对话 · 浅色", widthDp = 360, heightDp = 780)
@Preview(name = "对话 · 深色", widthDp = 360, heightDp = 780, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ChatPreview() { ShiyiTheme { Surface { ChatScreen(PreviewState) } } }
@Preview(name = "记忆 · 浅色", widthDp = 360, heightDp = 780)
@Preview(name = "记忆 · 深色", widthDp = 360, heightDp = 780, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun MemoryPreview() { ShiyiTheme { Surface { MemoryScreen(PreviewState) } } }
@Preview(name = "日程 · 浅色", widthDp = 360, heightDp = 780)
@Preview(name = "日程 · 深色", widthDp = 360, heightDp = 780, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SchedulePreview() { ShiyiTheme { Surface { ScheduleScreen(PreviewState) } } }
@Preview(name = "设置 · 浅色", widthDp = 360, heightDp = 780)
@Preview(name = "设置 · 深色", widthDp = 360, heightDp = 780, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsPreview() { ShiyiTheme { Surface { SettingsScreen(PreviewState) } } }
