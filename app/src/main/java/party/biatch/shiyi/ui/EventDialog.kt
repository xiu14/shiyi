package party.biatch.shiyi.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.*
import java.time.*
import party.biatch.shiyi.domain.EventRepeat
import party.biatch.shiyi.domain.MemoryEvent
import party.biatch.shiyi.engine.EventPlanner
import party.biatch.shiyi.engine.Lunar

/** 正在编辑的日程；[event] 的 id 为 0 表示给记忆新加日程，尚未保存。 */
data class EventDraft(val event: MemoryEvent, val source: String?, val hint: String? = null)

/** 日程对话框保存的内容。[time] 为 null 是全天；[remindAt] 是单独的前一天提醒时刻，null 跟随默认。 */
data class EventEdit(val date: LocalDate, val time: LocalTime?, val yearly: Boolean, val remindAt: String?, val muted: Boolean)

private enum class RemindChoice { DEFAULT, CUSTOM, MUTED }

/** 改日程的日期、时刻、每年重复和提醒，也可以删除。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventDialog(draft: EventDraft, now: ZonedDateTime, defaultAt: String, onDismiss: () -> Unit, onDelete: () -> Unit, onSave: (EventEdit) -> Unit) {
    val event = draft.event
    var confirmDelete by remember(event) { mutableStateOf(false) }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = onDismiss, title = { Text("删除「${event.title}」？") },
            text = { Text("只删除这个日程和它的提醒，记忆会保留。") },
            confirmButton = { TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
        return
    }
    val form = remember(event) { EventForm(event, defaultAt) }
    var picking by remember(event) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(event.title) },
        text = { EventFormBody(form, draft, now, defaultAt, onPickDate = { picking = true }, onDelete = { confirmDelete = true }) },
        confirmButton = { TextButton(onClick = { form.result()?.let(onSave) }, enabled = form.error(now) == null) { Text(if (event.id == 0L) "加入日程" else "保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
    if (picking) {
        // DatePicker 用 UTC 零点表示一天，与时区无关
        val picker = rememberDatePickerState(initialSelectedDateMillis = form.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { picking = false },
            confirmButton = { TextButton(onClick = {
                picker.selectedDateMillis?.let { form.date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                picking = false
            }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("取消") } }) { DatePicker(picker) }
    }
}

/** 对话框里还没保存的内容。 */
internal class EventForm(private val event: MemoryEvent, defaultAt: String) {
    private val start = Instant.ofEpochMilli(event.startAt).atZone(ZoneId.of(event.zoneId))
    val lunar = event.lunarMonth != null
    var date by mutableStateOf(start.toLocalDate())
    var allDay by mutableStateOf(event.allDay)
    var time by mutableStateOf(if (event.allDay) "09:00" else "%02d:%02d".format(start.hour, start.minute))
    var yearly by mutableStateOf(event.repeat != EventRepeat.NONE)
    var remindAt by mutableStateOf(event.remindDayBeforeAt ?: defaultAt)
    private var choice by mutableStateOf(when {
        event.remindMuted -> RemindChoice.MUTED
        event.remindDayBeforeAt != null -> RemindChoice.CUSTOM
        else -> RemindChoice.DEFAULT
    })
    val custom get() = choice == RemindChoice.CUSTOM
    val choices = listOf("前一天 $defaultAt（默认）" to RemindChoice.DEFAULT, "前一天，单独设置时间" to RemindChoice.CUSTOM, "不提醒，只记下" to RemindChoice.MUTED)
        .map { (label, value) -> Triple(label, { choice == value }, { choice = value }) }

    /** 农历日程换到别的日期后，按那天的农历月日重复。 */
    fun lunarLabel(): String? = if (!lunar) null else if (date == start.toLocalDate()) Lunar.label(event.lunarMonth!!, event.lunarDay ?: 1, event.lunarLeap)
        else Lunar.fromSolar(date)?.let { Lunar.label(it.month, it.day, it.leap) }

    fun error(now: ZonedDateTime): String? {
        val clock = if (allDay) null else parse(time) ?: return "时间写成 HH:mm，例如 09:00"
        if (custom && parse(remindAt) == null) return "提醒时间写成 HH:mm，例如 20:00"
        val local = now.withZoneSameInstant(start.zone)
        val past = if (clock == null) date.isBefore(local.toLocalDate()) else date.atTime(clock).isBefore(local.toLocalDateTime())
        return if (past && !yearly) "这个时间已经过去了" else null
    }

    fun result(): EventEdit? {
        val clock = if (allDay) null else parse(time) ?: return null
        return EventEdit(date, clock, yearly, remindAt.takeIf { custom }, choice == RemindChoice.MUTED)
    }

    private fun parse(value: String) = value.trim().takeIf { it.matches(Regex("([01]?[0-9]|2[0-3]):[0-5][0-9]")) }?.let(EventPlanner::parseClock)
}

@Composable
internal fun EventFormBody(form: EventForm, draft: EventDraft, now: ZonedDateTime, defaultAt: String, onPickDate: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        draft.hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
        draft.source?.let { MutedText("来自记忆：$it", small = true) }
        OutlinedButton(onClick = onPickDate, modifier = Modifier.fillMaxWidth()) {
            Text("${form.date.year}年${monthDay(form.date)} ${weekday(form.date)}")
        }
        FormSwitch("全天", form.allDay) { form.allDay = it }
        if (!form.allDay) OutlinedTextField(form.time, { form.time = it }, Modifier.fillMaxWidth(), label = { Text("时间 HH:mm") }, singleLine = true)
        FormSwitch(if (form.yearly) form.lunarLabel()?.let { "每年 · $it" } ?: "每年重复" else "每年重复", form.yearly) { form.yearly = it }
        MutedText("提醒")
        form.choices.forEach { (label, selected, select) ->
            Row(Modifier.fillMaxWidth().clickable { select() }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected(), onClick = { select() }); Text(label)
            }
        }
        if (form.custom) OutlinedTextField(form.remindAt, { form.remindAt = it }, Modifier.fillMaxWidth(), label = { Text("提醒时间 HH:mm") }, singleLine = true)
        form.error(now)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        if (draft.event.id != 0L) TextButton(onClick = onDelete, contentPadding = PaddingValues(0.dp)) {
            Text("删除这个日程", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun FormSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Switch(checked, onCheckedChange = onChange)
    }
}
