package party.biatch.shiyi.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.unit.*
import party.biatch.shiyi.domain.MemoryCategory
import party.biatch.shiyi.ui.theme.LocalShiyiColors

@Composable
fun PageTitle(title: String, subtitle: String? = null) {
    Column(Modifier.padding(top = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.displayLarge)
        subtitle?.let { MutedText(it) }
    }
}
@Composable
fun MutedText(text: String, modifier: Modifier = Modifier, small: Boolean = false) {
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = if (small) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium)
}
@Composable
fun PaperCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), tonalElevation = 0.dp) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}
@Composable
fun Tag(text: String) {
    Surface(shape = RoundedCornerShape(10.dp), color = LocalShiyiColors.current.sourceChip) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}
@Composable
fun FilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Surface(onClick = onClick, shape = RoundedCornerShape(14.dp),
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
            Box(Modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(text, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
@Composable
fun CitationBody(text: String) {
    val primary = MaterialTheme.colorScheme.primary
    val body = remember(text, primary) { buildAnnotatedString {
        parseCitationText(text).forEach { part ->
            if (part.index == null) append(part.text) else withStyle(SpanStyle(
                color = primary, fontSize = 11.sp, baselineShift = BaselineShift.Superscript,
            )) { append(part.text) }
        }
    } }
    Text(body, style = MaterialTheme.typography.bodyLarge)
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedOverlays(state: UiState, actions: UiActions) {
    state.editing?.let { memory ->
        var content by remember(memory.id, state.editSuggestion) { mutableStateOf(state.editSuggestion ?: memory.content) }
        var category by remember(memory.id) { mutableStateOf(memory.category) }
        AlertDialog(onDismissRequest = actions.closeEdit, title = { Text("编辑记忆") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                state.editSuggestion?.let { Text("日程改了，记忆里还是原来的日期。要一起改成下面这样吗？", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("内容") }, enabled = !state.editBusy)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MemoryCategory.entries.forEach { value -> FilterPill(value.label, value == category) { category = value } }
                }
                state.editError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (state.editBusy) MutedText("正在重算向量…")
            }
        }, confirmButton = {
            TextButton(onClick = { actions.saveEdit(content, category) }, enabled = content.isNotBlank() && !state.editBusy) { Text("保存") }
        }, dismissButton = { TextButton(onClick = actions.closeEdit, enabled = !state.editBusy) { Text("取消") } })
    }
    state.eventDraft?.let { draft ->
        EventDialog(draft, state.now, state.settings.remindDayBeforeAt, onDismiss = actions.closeEvent,
            onDelete = { actions.deleteEvent(draft.event.id) }, onSave = actions.saveEvent)
    }
    state.citation?.let { (citation, memory) ->
        ModalBottomSheet(onDismissRequest = actions.closeCitation, containerColor = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("引用记忆", style = MaterialTheme.typography.headlineMedium)
                Text(memory?.content ?: citation.summary, style = MaterialTheme.typography.bodyLarge)
                memory?.let { Tag(it.category.label) }
                MutedText("记录时间：${reminderText(memory?.createdAt ?: citation.recordedAt, state.now.zone)}")
                if (memory == null) MutedText("原记忆已删除，显示引用时的摘要。")
            }
        }
    }
}
