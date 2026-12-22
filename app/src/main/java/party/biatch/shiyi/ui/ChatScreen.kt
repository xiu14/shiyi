package party.biatch.shiyi.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import party.biatch.shiyi.domain.*
import party.biatch.shiyi.ui.theme.*

@Composable
fun ChatScreen(state: UiState, actions: UiActions = UiActions()) {
    var draft by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var modelsOpen by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val messages = state.messages.sortedWith(compareBy<ChatMessage> { it.createdAt }.thenBy { it.id })
    val pending = state.streaming.filterKeys { id -> messages.none { it.id == id } }
    // 行：日期分隔 + 消息；加载更早的消息时前面插入行，按 key 保持当前位置
    val rows = buildList {
        messages.forEachIndexed { index, message ->
            if (index == 0 || localDate(messages[index - 1].createdAt, state.now.zone) != localDate(message.createdAt, state.now.zone)) add(message.id to true)
            add(message.id to false)
        }
    }
    // 只有新消息或流式输出时才滚到底；加载更早的消息不动
    LaunchedEffect(messages.lastOrNull()?.id, state.streaming) {
        if (state.scrollToMessageId == null && list.layoutInfo.totalItemsCount > 0) list.animateScrollToItem(list.layoutInfo.totalItemsCount - 1)
    }
    LaunchedEffect(state.scrollToMessageId, rows.size) {
        val target = state.scrollToMessageId ?: return@LaunchedEffect
        val index = rows.indexOf(target to false)
        if (index >= 0) { list.scrollToItem(index); actions.scrolled() }
    }
    val atTop by remember { derivedStateOf { list.firstVisibleItemIndex == 0 } }
    LaunchedEffect(atTop, state.hasOlderMessages) { if (atTop && state.hasOlderMessages) actions.loadOlder() }
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("拾忆", style = MaterialTheme.typography.displayLarge)
            Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
                Surface(onClick = { modelsOpen = true }, modifier = Modifier.height(32.dp), shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
                    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(state.settings.chatModel.ifBlank { "选择模型" }, style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                        Icon(Icons.Outlined.ExpandMore, contentDescription = "切换对话模型", Modifier.size(20.dp))
                    }
                }
                DropdownMenu(expanded = modelsOpen, onDismissRequest = { modelsOpen = false }) {
                    if (state.settings.chatModels.isEmpty()) DropdownMenuItem(text = { Text("请在设置中拉取模型") }, onClick = { modelsOpen = false }, enabled = false)
                    state.settings.chatModels.forEach { model -> DropdownMenuItem(text = { Text(model) }, onClick = {
                        modelsOpen = false; actions.updateSettings { it.copy(chatModel = model) }
                    }) }
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { actions.search(if (state.searchQuery == null) "" else null) }) {
                Icon(if (state.searchQuery == null) Icons.Outlined.Search else Icons.Outlined.Close,
                    if (state.searchQuery == null) "搜索聊天记录" else "关闭搜索", tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (state.searchQuery != null) {
            SearchPane(state, actions, Modifier.weight(1f))
            return@Column
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            if (messages.isEmpty() && pending.isEmpty()) item { MutedText("告诉我你想记住的事，我会帮你记下。") }
            items(rows, key = { (id, date) -> if (date) "date-$id" else "message-$id" }) { (id, date) ->
                val message = messages.first { it.id == id }
                if (date) DateDivider(dateSeparator(message.createdAt, state.now))
                else MessageRow(message, state.streaming[message.id] ?: message.content, state, actions)
            }
            pending.forEach { (id, text) -> item(key = "stream-$id") { CitationBody(text) } }
            if (state.sending) item(key = "stage") { MutedText(stageLabel(state.stage), small = true) }
            state.error?.let { error -> item(key = "error") { MutedText(error) } }
        }
        MutedText("已记住 ${state.memories.size} 条", Modifier.padding(bottom = 8.dp), small = true)
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.text.BasicTextField(
                    value = draft, onValueChange = { draft = it }, modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface), maxLines = 4,
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                    decorationBox = { inner -> if (draft.isEmpty()) MutedText("告诉我你想记住的事…"); inner() },
                )
                IconButton(onClick = { val text = draft; draft = ""; actions.send(text) }, enabled = draft.isNotBlank() && !state.sending, modifier = Modifier.size(48.dp)) {
                    Box(Modifier.size(36.dp).background(if (draft.isNotBlank() && !state.sending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Outlined.Send, "发送", Modifier.size(20.dp), tint = if (draft.isNotBlank() && !state.sending) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SearchPane(state: UiState, actions: UiActions, modifier: Modifier) {
    val query = state.searchQuery.orEmpty()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(query, { actions.search(it) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp),
            placeholder = { Text("搜索聊天记录") }, leadingIcon = { Icon(Icons.Outlined.Search, null) })
        LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (query.isNotBlank() && state.searchResults.isEmpty()) item { MutedText("没有找到包含「$query」的消息", small = true) }
            items(state.searchResults, key = { it.id }) { message ->
                Surface(onClick = { actions.jumpTo(message.id) }, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        MutedText((if (message.role == Role.USER) "我 · " else "拾忆 · ") + dateSeparator(message.createdAt, state.now) + " " + timeText(message.createdAt, state.now.zone), small = true)
                        Text(searchSnippet(message.content, query), style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                    }
                }
            }
        }
    }
}

@Composable
private fun DateDivider(text: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        HorizontalDivider(Modifier.weight(1f), thickness = 0.5.dp)
        MutedText(text, small = true)
        HorizontalDivider(Modifier.weight(1f), thickness = 0.5.dp)
    }
}
@Composable
private fun MessageRow(message: ChatMessage, content: String, state: UiState, actions: UiActions) {
    if (message.role == Role.USER) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Surface(Modifier.align(Alignment.CenterEnd).widthIn(max = maxWidth * 0.76f),
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp),
                color = LocalShiyiColors.current.userBubble) {
                Text(content, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (content.isNotBlank()) CitationBody(content)
            message.meta.remembered.forEach { item ->
                val current = state.memories.firstOrNull { it.id == item.memoryId }
                RememberedCard(item, current, message.meta.undone, state, onEdit = { actions.edit(item.memoryId) }, onUndo = { actions.undo(message.id) })
            }
            if (message.meta.deleted.isNotEmpty()) DeletedCard(message.meta.deleted, message.meta.undone,
                // 同一条回复里有「已记下」卡片时，撤销放在那里，一次撤销整条
                onUndo = { actions.undo(message.id) }.takeIf { message.meta.remembered.isEmpty() })
            if (message.meta.citations.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                message.meta.citations.forEach { citation ->
                    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                        Surface(onClick = { actions.citation(citation) }, shape = RoundedCornerShape(14.dp), color = LocalShiyiColors.current.sourceChip) {
                            Row(Modifier.heightIn(min = 28.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                MutedText(citationLabel(citation, state.now.zone), small = true)
                                Icon(Icons.Outlined.ChevronRight, "查看引用", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
            message.meta.error?.let { MutedText(it, small = true) }
        }
    }
}
@Composable
private fun RememberedCard(item: RememberedItem, current: Memory?, undone: Boolean, state: UiState, onEdit: () -> Unit, onUndo: () -> Unit) {
    PaperCard(Modifier.fillMaxWidth().alpha(if (undone) 0.5f else 1f)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            item.eventStartAt?.let { timestamp ->
                val date = localDate(timestamp, state.now.zone)
                Surface(shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
                    Column(Modifier.width(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().background(LocalShiyiColors.current.sourceChip).padding(vertical = 3.dp), contentAlignment = Alignment.Center) { Text("${date.monthValue}月", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
                        Text("${date.dayOfMonth}", style = CalendarDay, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (undone) "已撤销" else "已记下", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    Spacer(Modifier.weight(1f)); Tag((current?.category ?: item.category).label)
                }
                Text((current?.content ?: item.content) + (item.eventLocation?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                item.eventStartAt?.let { timestamp ->
                    val date = localDate(timestamp, state.now.zone)
                    val reminders = item.remindAt.joinToString("、") { reminderText(it, state.now.zone, date, state.now.year) }
                    MutedText(eventWhen(item, state.now) + if (reminders.isNotBlank()) " · $reminders 提醒" else "")
                }
            }
        }
        item.warning?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        if (!undone) {
            HorizontalDivider(thickness = 0.5.dp)
            Row(Modifier.fillMaxWidth().height(32.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                CardAction("编辑", enabled = current?.active == true, onClick = onEdit)
                VerticalDivider(Modifier.height(14.dp), thickness = 0.5.dp)
                CardAction("撤销", onClick = onUndo)
            }
        }
    }
}

@Composable
private fun DeletedCard(items: List<DeletedItem>, undone: Boolean, onUndo: (() -> Unit)?) {
    PaperCard(Modifier.fillMaxWidth().alpha(if (undone) 0.5f else 1f)) {
        Text(if (undone) "已撤销，记忆已恢复" else "已删除", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
        items.forEach { Text(it.content, style = MaterialTheme.typography.bodyLarge) }
        if (!undone && onUndo != null) {
            HorizontalDivider(thickness = 0.5.dp)
            Row(Modifier.fillMaxWidth().height(32.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                CardAction("撤销", onClick = onUndo)
            }
        }
    }
}

@Composable
private fun CardAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(label, Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelLarge,
        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
}
