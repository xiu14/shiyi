package party.biatch.shiyi.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import party.biatch.shiyi.domain.*

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MemoryScreen(state: UiState, actions: UiActions = UiActions()) {
    var search by rememberSaveable { mutableStateOf("") }
    var categoryName by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Memory?>(null) }
    val visible = state.memories.filter { it.content.contains(search, ignoreCase = true) && (categoryName == null || it.category.name == categoryName) }
    val groups = groupMemories(visible, state.now)
    val latest = state.memories.maxOfOrNull { it.updatedAt }
    val lastUpdated = latest?.let { if (localDate(it, state.now.zone) == state.now.toLocalDate()) "今天" else monthDay(localDate(it, state.now.zone)) } ?: "暂无"
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { PageTitle("记忆", "${state.memories.size} 条 · 最近更新 $lastUpdated") }
        item {
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), placeholder = { Text("搜索你记住的事") },
                leadingIcon = { Icon(Icons.Outlined.Search, "搜索") }, singleLine = true, shape = RoundedCornerShape(28.dp))
        }
        item {
            Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterPill("全部", categoryName == null) { categoryName = null }
                MemoryCategory.entries.forEach { value -> FilterPill(value.label, categoryName == value.name) { categoryName = value.name } }
            }
        }
        if (groups.isEmpty()) item { MutedText(if (search.isNotBlank() || categoryName != null) "没有找到匹配的记忆。" else "还没有记忆。在对话里告诉我就行。", Modifier.padding(vertical = 24.dp)) }
        groups.forEach { group ->
            item(key = "group-${group.title}") {
                Text(group.title, Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            // A continuous paper surface per group, without individual elevated cards.
            item(key = "memories-${group.title}") {
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
                    Column {
                        group.memories.forEachIndexed { index, memory ->
                            var menu by remember(memory.id) { mutableStateOf(false) }
                            Row(Modifier.fillMaxWidth().combinedClickable(onClick = { menu = true }, onLongClick = { menu = true }).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (memory.pinned) Icon(Icons.Outlined.PushPin, "已置顶", Modifier.padding(start = 4.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                Column(Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(memory.content, style = MaterialTheme.typography.bodyLarge)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Tag(memory.category.label)
                                        MutedText(recordedLabel(memory.createdAt, state.now), small = true)
                                        if (memory.id in state.replacedIds) Surface(shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary), color = MaterialTheme.colorScheme.surface) {
                                            Text("已更新", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                                Box {
                                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreHoriz, "记忆操作", tint = MaterialTheme.colorScheme.primary) }
                                    DropdownMenu(menu, { menu = false }) {
                                        DropdownMenuItem(text = { Text(if (memory.pinned) "取消置顶" else "置顶") }, onClick = { menu = false; actions.pin(memory) })
                                        DropdownMenuItem(text = { Text(if (state.events.any { it.memoryId == memory.id }) "修改日程" else "加入日程") }, onClick = { menu = false; actions.scheduleMemory(memory.id) })
                                        DropdownMenuItem(text = { Text("编辑") }, onClick = { menu = false; actions.edit(memory.id) })
                                        DropdownMenuItem(text = { Text("删除", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; deleting = memory })
                                    }
                                }
                            }
                            if (index != group.memories.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.5.dp)
                        }
                    }
                }
            }
        }
        state.error?.let { item { MutedText(it, Modifier.padding(top = 12.dp)) } }
    }
    deleting?.let { memory ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除记忆？") }, text = { Text(memory.content) },
            confirmButton = { TextButton(onClick = { deleting = null; actions.delete(memory.id) }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}
