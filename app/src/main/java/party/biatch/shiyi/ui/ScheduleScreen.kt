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
                    if (event.remindAt.isNotEmpty()) MutedText("提醒：" + event.remindAt.joinToString("、") { reminderText(it, zone, date) })
                    HorizontalDivider(Modifier.padding(top = 16.dp), thickness = 0.5.dp)
                }
            }
        }
    }
    editing?.let { event -> RemindTimeDialog(event, state.settings.remindDayBeforeAt, onDismiss = { editing = null }) { at ->
        actions.setEventRemind(event.id, at); editing = null
    } }
}

/** 单独设置某个日程「前一天提醒」的时刻，或恢复跟随默认。 */
@Composable
private fun RemindTimeDialog(event: MemoryEvent, defaultAt: String, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var custom by remember { mutableStateOf(event.remindDayBeforeAt != null) }
    var time by remember { mutableStateOf(event.remindDayBeforeAt ?: defaultAt) }
    val valid = !custom || time.matches(Regex("([01][0-9]|2[0-3]):[0-5][0-9]"))
    AlertDialog(onDismissRequest = onDismiss, title = { Text(event.title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MutedText("前一天提醒的时间")
            Row(Modifier.fillMaxWidth().clickable { custom = false }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(!custom, onClick = { custom = false }); Text("跟随默认（$defaultAt）")
            }
            Row(Modifier.fillMaxWidth().clickable { custom = true }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(custom, onClick = { custom = true }); Text("单独设置")
            }
            if (custom) OutlinedTextField(time, { time = it }, label = { Text("HH:mm") }, singleLine = true, isError = !valid)
        }
    }, confirmButton = { TextButton(onClick = { onSave(if (custom) time else null) }, enabled = valid) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
