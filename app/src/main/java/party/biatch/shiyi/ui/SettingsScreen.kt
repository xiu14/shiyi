package party.biatch.shiyi.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.round
import party.biatch.shiyi.domain.LocalModelState
import party.biatch.shiyi.domain.Retrieval
import party.biatch.shiyi.domain.ThemeMode
import party.biatch.shiyi.domain.activeRelevanceThreshold

private val EmbedModels = listOf("Qwen/Qwen3-Embedding-0.6B", "Qwen/Qwen3-Embedding-4B", "Qwen/Qwen3-Embedding-8B")
private val RerankModels = listOf("Qwen/Qwen3-Reranker-0.6B", "Qwen/Qwen3-Reranker-4B")

@Composable
fun SettingsScreen(state: UiState, actions: UiActions = UiActions(), notificationsAllowed: Boolean = true, footer: @Composable () -> Unit = {}) {
    var clearDialog by remember { mutableStateOf(false) }
    var keyDialog by remember { mutableStateOf<Boolean?>(null) }
    var modelDialog by remember { mutableStateOf<Boolean?>(null) }
    var timeDialog by remember { mutableStateOf(false) }
    var baseUrl by rememberSaveable(state.settings.chatBaseUrl) { mutableStateOf(state.settings.chatBaseUrl) }
    val activeThreshold = state.settings.activeRelevanceThreshold
    var threshold by remember(activeThreshold) { mutableFloatStateOf(activeThreshold.toFloat()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageTitle("设置")
        PaperCard(Modifier.fillMaxWidth()) {
            SectionHeading("对话模型", "NEW API")
            OutlinedTextField(baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(), label = { Text("Base URL") }, singleLine = true,
                placeholder = { Text("https://你的服务地址") },
                enabled = !state.busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), shape = RoundedCornerShape(12.dp))
            if (baseUrl != state.settings.chatBaseUrl) TextButton(onClick = { actions.updateSettings { it.copy(chatBaseUrl = baseUrl.trim()) } }, enabled = !state.busy) { Text("保存地址") }
            KeyField(state.chatKeyMask, enabled = !state.busy) { keyDialog = true }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                MutedText("当前模型")
                OutlinedButton(onClick = actions.pullModels, enabled = !state.busy && baseUrl.trim() == state.settings.chatBaseUrl, contentPadding = PaddingValues(horizontal = 12.dp), shape = RoundedCornerShape(14.dp)) {
                    Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("拉取模型")
                }
            }
            HorizontalDivider(thickness = 0.5.dp)
            state.settings.chatModels.forEach { model ->
                ModelRadio(model, model == state.settings.chatModel, !state.busy) { actions.updateSettings { it.copy(chatModel = model) } }
            }
            if (state.settings.chatModels.isEmpty()) MutedText("填写地址和 Key 后拉取模型。", small = true)
        }
        PaperCard(Modifier.fillMaxWidth()) {
            val local = state.settings.retrieval == Retrieval.LOCAL
            SectionHeading("向量与重排", if (local) "本机" else "硅基流动")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(Retrieval.LOCAL to "本机运行", Retrieval.CLOUD to "硅基流动").forEachIndexed { index, (mode, label) ->
                    SegmentedButton(selected = state.settings.retrieval == mode, enabled = !state.busy,
                        onClick = { actions.updateSettings { it.copy(retrieval = mode) } },
                        shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(label) }
                }
            }
            if (local) {
                LocalModelStatus(state.localModels, actions.installModels)
            } else {
                KeyField(state.siliconKeyMask, enabled = !state.busy) { keyDialog = false }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    state.siliconStatus?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.weight(1f)) }
                    TextButton(onClick = actions.probe, enabled = !state.busy) { Text("测试连接") }
                }
                HorizontalDivider(thickness = 0.5.dp)
                ModelSelector("向量模型", state.settings.embedModel, enabled = !state.busy) { modelDialog = true }
                HorizontalDivider(thickness = 0.5.dp)
                ModelSelector("重排模型", state.settings.rerankModel, enabled = !state.busy) { modelDialog = false }
            }
            if (state.needsReindex) Text("需要重建索引", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
            HorizontalDivider(thickness = 0.5.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MutedText("相关度阈值")
                Text(String.format(Locale.ROOT, "%.2f", threshold), style = MaterialTheme.typography.bodyMedium)
            }
            Slider(value = threshold, onValueChange = { threshold = it }, valueRange = 0.1f..0.9f, steps = 15, enabled = !state.busy,
                onValueChangeFinished = {
                    val value = round(threshold * 20f).toDouble() / 20.0
                    actions.updateSettings { if (it.retrieval == Retrieval.LOCAL) it.copy(localRelevanceThreshold = value) else it.copy(relevanceThreshold = value) }
                })
        }
        PaperCard(Modifier.fillMaxWidth()) {
            SectionHeading("外观")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(ThemeMode.SYSTEM to "跟随系统", ThemeMode.LIGHT to "浅色", ThemeMode.DARK to "深色").forEachIndexed { index, (mode, label) ->
                    SegmentedButton(selected = state.settings.theme == mode, onClick = { actions.updateSettings { it.copy(theme = mode) } },
                        shape = SegmentedButtonDefaults.itemShape(index, 3)) { Text(label) }
                }
            }
        }
        PaperCard(Modifier.fillMaxWidth()) {
            SectionHeading("数据")
            ActionRow("重建向量索引", Icons.Outlined.Storage, state.reindexProgress, !state.busy, actions.reindex)
            HorizontalDivider(thickness = 0.5.dp)
            ActionRow("导出备份", Icons.Outlined.FileDownload, enabled = !state.busy, onClick = actions.exportBackup)
            HorizontalDivider(thickness = 0.5.dp)
            ActionRow("导入备份", Icons.Outlined.FileUpload, enabled = !state.busy, onClick = actions.importBackup)
            HorizontalDivider(thickness = 0.5.dp)
            ActionRow("清空对话记录", Icons.Outlined.DeleteSweep, enabled = !state.busy) { clearDialog = true }
        }
        PaperCard(Modifier.fillMaxWidth()) {
            SectionHeading("提醒")
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("前一天提醒", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { timeDialog = true }, enabled = !state.busy && state.settings.remindDayBefore, contentPadding = PaddingValues(0.dp)) { Text(state.settings.remindDayBeforeAt) }
                }
                ReminderSwitch(state.settings.remindDayBefore, !state.busy) { value -> actions.updateSettings { it.copy(remindDayBefore = value) } }
            }
            HorizontalDivider(thickness = 0.5.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("当天提前 1 小时", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                ReminderSwitch(state.settings.remindHourBefore, !state.busy) { value -> actions.updateSettings { it.copy(remindHourBefore = value) } }
            }
            HorizontalDivider(thickness = 0.5.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("通知权限", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                if (notificationsAllowed) Text("● 已允许", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                else TextButton(onClick = actions.requestNotifications) { Text("去允许") }
            }
            HorizontalDivider(thickness = 0.5.dp)
            ActionRow("后台与自启动", Icons.Outlined.BatteryChargingFull, onClick = actions.openAppSettings)
            MutedText("OPPO / ColorOS 请在应用信息里允许「自启动」，耗电管理选「允许后台运行」，否则可能收不到提醒。", small = true)
            HorizontalDivider(thickness = 0.5.dp)
            ActionRow("发送测试通知", Icons.Outlined.NotificationsActive, enabled = notificationsAllowed, onClick = actions.testNotification)
            MutedText("每个日程也可以在「日程」页点开，单独设置前一天提醒的时间。", small = true)
        }
        footer()
        if (state.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); MutedText("正在处理…") }
        state.notice?.let { MutedText(it) }
        state.error?.let { MutedText(it) }
    }
    keyDialog?.let { chat ->
        var key by remember(chat) { mutableStateOf("") }
        AlertDialog(onDismissRequest = { keyDialog = null }, title = { Text(if (chat) "对话模型 Key" else "硅基流动 Key") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(key, { key = it }, label = { Text("输入新的 Key") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
                MutedText("保存后由 Android Keystore 加密。", small = true)
            }
        }, confirmButton = { TextButton(onClick = { actions.saveKey(chat, key); key = ""; keyDialog = null }, enabled = key.isNotBlank()) { Text("保存") } },
            dismissButton = { TextButton(onClick = { key = ""; keyDialog = null }) { Text("取消") } })
    }
    modelDialog?.let { embedding ->
        AlertDialog(onDismissRequest = { modelDialog = null }, title = { Text(if (embedding) "向量模型" else "重排模型") }, text = {
            Column {
                (if (embedding) EmbedModels else RerankModels).forEach { model ->
                    ModelRadio(model, model == if (embedding) state.settings.embedModel else state.settings.rerankModel) {
                        actions.updateSettings { if (embedding) it.copy(embedModel = model) else it.copy(rerankModel = model) }
                        modelDialog = null
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { modelDialog = null }) { Text("关闭") } })
    }
    if (clearDialog) {
        AlertDialog(onDismissRequest = { clearDialog = false }, title = { Text("清空对话记录？") },
            text = { Text("只删除聊天记录，已记下的记忆和日程都会保留。清空后这些消息上的「撤销」也无法再用。") },
            confirmButton = { TextButton(onClick = { clearDialog = false; actions.clearChat() }) { Text("清空") } },
            dismissButton = { TextButton(onClick = { clearDialog = false }) { Text("取消") } })
    }
    if (timeDialog) {
        var time by remember { mutableStateOf(state.settings.remindDayBeforeAt) }
        val valid = time.matches(Regex("([01][0-9]|2[0-3]):[0-5][0-9]"))
        AlertDialog(onDismissRequest = { timeDialog = false }, title = { Text("前一天提醒时间") }, text = {
            OutlinedTextField(time, { time = it }, label = { Text("HH:mm") }, singleLine = true, isError = !valid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
        }, confirmButton = { TextButton(onClick = { actions.updateSettings { it.copy(remindDayBeforeAt = time) }; timeDialog = false }, enabled = valid) { Text("保存") } },
            dismissButton = { TextButton(onClick = { timeDialog = false }) { Text("取消") } })
    }
}

@Composable
private fun LocalModelStatus(models: LocalModelState, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Qwen3 Embedding / Reranker 0.6B", style = MaterialTheme.typography.bodyMedium)
        when (models) {
            LocalModelState.Ready -> Text("● 已就绪 · 在手机上运行，不需要 Key", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
            is LocalModelState.Installing -> {
                val fraction = if (models.total > 0) models.done.toFloat() / models.total else 0f
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                MutedText("首次启动正在解压模型 ${(fraction * 100).toInt()}%", small = true)
            }
            LocalModelState.Missing -> MutedText("手机上还没有模型。请安装带模型的完整安装包，或改用硅基流动。", small = true)
            is LocalModelState.Failed -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(models.message, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onRetry) { Text("重试") }
            }
        }
    }
}

@Composable
internal fun SectionHeading(title: String, tag: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        tag?.let { Tag(it) }
    }
}
@Composable
private fun KeyField(mask: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                MutedText("Key", small = true)
                if (mask.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Outlined.Lock, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.secondary)
                    Text("已加密", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                }
            }
            Text(mask.ifBlank { "点击输入 Key" }, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
@Composable
private fun ModelRadio(model: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable(enabled = enabled, onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        // 整行已是点击区域，单选框本身不再撑出 48dp 的最小触控尺寸
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            RadioButton(selected, onClick = null, enabled = enabled, modifier = Modifier.padding(end = 12.dp))
        }
        Text(model, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (selected) Text("当前", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    }
}
@Composable
private fun ModelSelector(label: String, model: String, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { MutedText(label, small = true); Text(model.substringAfter('/'), style = MaterialTheme.typography.bodyMedium) }
        Icon(Icons.Outlined.ChevronRight, "选择$label", tint = MaterialTheme.colorScheme.primary)
    }
}
@Composable
internal fun ActionRow(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, detail: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, onClick = onClick), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (detail != null) MutedText(detail, small = true) else Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
    }
}
@Composable
private fun ReminderSwitch(checked: Boolean, enabled: Boolean, onChecked: (Boolean) -> Unit) {
    Switch(checked, onChecked, enabled = enabled, colors = SwitchDefaults.colors(
        checkedTrackColor = MaterialTheme.colorScheme.secondary, checkedThumbColor = MaterialTheme.colorScheme.surface,
        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant, uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
        uncheckedBorderColor = MaterialTheme.colorScheme.outline,
    ))
}
