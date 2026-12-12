package party.biatch.shiyi.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.*
import java.time.temporal.TemporalAdjusters
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.MemoryEvent
import party.biatch.shiyi.ui.theme.BrandSerif

@Composable
fun ScheduleScreen(state: UiState, actions: UiActions = UiActions()) {
    var editing by remember { mutableStateOf<MemoryEvent?>(null) }
    var selectedDay by rememberSaveable(state.now.toLocalDate().toString()) { mutableStateOf(state.now.toLocalDate().toString()) }
    val selected = LocalDate.parse(selectedDay)
    val firstDay = state.now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
    // Today initially shows all upcoming events; choosing another day starts the timeline there.
    val events = state.events.filter { it.status == EventStatus.UPCOMING && !localDate(it.startAt, ZoneId.of(it.zoneId)).isBefore(selected) }.sortedBy { it.startAt }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                PageTitle("日程")
                MutedText("${selected.year}年${selected.monthValue}月")
            }
        }
        item {
            HorizontalDivider(thickness = 0.5.dp)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(7) { index ->
                    val date = firstDay.plusDays(index.toLong())
                    val chosen = date == selected
                    Surface(onClick = { selectedDay = date.toString() }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp),
                        color = if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent,
                        contentColor = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) {
                        Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(weekday(date), style = MaterialTheme.typography.labelSmall)
                            Text("${date.dayOfMonth}", fontFamily = BrandSerif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp)
            Spacer(Modifier.height(24.dp))
        }
        if (events.isEmpty()) item { MutedText("还没有记下的安排。在对话里告诉我就行。", Modifier.padding(vertical = 24.dp)) }
        items(events, key = { it.id }) { event ->
            val zone = ZoneId.of(event.zoneId)
            val date = localDate(event.startAt, zone)
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clickable { editing = event }) {
                Column(Modifier.width(84.dp).padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // 每年重复的日程今年已过时显示的是明年，不在今年的都标出年份
                    if (date.year != state.now.year) MutedText("${date.year}年", small = true)
                    Text(monthDay(date), fontFamily = BrandSerif, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, softWrap = false)
                    MutedText(weekday(date), small = true)
                }
                Box(Modifier.width(16.dp).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                    Box(Modifier.padding(top = 9.dp).size(9.dp).background(MaterialTheme.colorScheme.background, CircleShape).border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape))
                }
                Column(Modifier.weight(1f).padding(start = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text((if (event.allDay) "全天" else timeText(event.startAt, zone)) + "  ${event.title}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    eventRepeatLabel(event)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary) }
                    event.location?.takeIf { it.isNotBlank() }?.let { MutedText(it) }
                    if (event.remindMuted) MutedText("不提醒")
                    else if (event.remindAt.isNotEmpty()) MutedText("提醒：" + event.remindAt.joinToString("、") { reminderText(it, zone, date, state.now.year) })
                    HorizontalDivider(Modifier.padding(top = 16.dp), thickness = 0.5.dp)
                }
            }
        }
    }
    editing?.let { event ->
        val source = state.memories.firstOrNull { it.id == event.memoryId }?.content
        RemindTimeDialog(event, source, state.settings.remindDayBeforeAt, onDismiss = { editing = null },
            onDelete = { actions.deleteEvent(event.id); editing = null }) { at, muted ->
            actions.setEventRemind(event.id, at, muted); editing = null
        }
    }
}

private enum class RemindChoice { DEFAULT, CUSTOM, MUTED }

/** 单独设置某个日程的提醒：跟随默认、单独设置前一天的时刻，或不提醒；也可以删除这个日程。 */
@Composable
private fun RemindTimeDialog(event: MemoryEvent, source: String?, defaultAt: String, onDismiss: () -> Unit,
    onDelete: () -> Unit, onSave: (String?, Boolean) -> Unit) {
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = onDismiss, title = { Text("删除「${event.title}」？") },
            text = { Text("只删除这个日程和它的提醒，记忆会保留。") },
            confirmButton = { TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
        return
    }
    var choice by remember { mutableStateOf(when {
        event.remindMuted -> RemindChoice.MUTED
        event.remindDayBeforeAt != null -> RemindChoice.CUSTOM
        else -> RemindChoice.DEFAULT
    }) }
    var time by remember { mutableStateOf(event.remindDayBeforeAt ?: defaultAt) }
    val valid = choice != RemindChoice.CUSTOM || time.matches(Regex("([01][0-9]|2[0-3]):[0-5][0-9]"))
    AlertDialog(onDismissRequest = onDismiss, title = { Text(event.title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            source?.let { MutedText("来自记忆：$it", small = true) }
            MutedText("提醒")
            listOf(RemindChoice.DEFAULT to "前一天 $defaultAt（默认）", RemindChoice.CUSTOM to "前一天，单独设置时间", RemindChoice.MUTED to "不提醒，只记下").forEach { (option, label) ->
                Row(Modifier.fillMaxWidth().clickable { choice = option }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(choice == option, onClick = { choice = option }); Text(label)
                }
            }
            if (choice == RemindChoice.CUSTOM) OutlinedTextField(time, { time = it }, label = { Text("HH:mm") }, singleLine = true, isError = !valid)
            TextButton(onClick = { confirmDelete = true }, contentPadding = PaddingValues(0.dp)) {
                Text("删除这个日程", color = MaterialTheme.colorScheme.error)
            }
        }
    }, confirmButton = { TextButton(onClick = {
        onSave(if (choice == RemindChoice.CUSTOM) time else null, choice == RemindChoice.MUTED)
    }, enabled = valid) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
