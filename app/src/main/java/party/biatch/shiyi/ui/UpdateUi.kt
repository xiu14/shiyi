package party.biatch.shiyi.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import party.biatch.shiyi.update.UpdateUiState

/** 设置页底部「关于」分组：当前版本 + 检查更新。 */
@Composable
fun AboutCard(state: UpdateUiState, onCheck: () -> Unit, onOpen: () -> Unit) {
    PaperCard(Modifier.fillMaxWidth()) {
        SectionHeading("关于")
        val available = state.available
        val detail = when {
            state.checking -> "正在检查…"
            available != null -> "有新版本 ${available.versionName}"
            else -> "当前版本 ${state.currentVersion}"
        }
        ActionRow("检查更新", Icons.Outlined.SystemUpdate, detail, !state.checking && state.progress == null,
            if (available != null) onOpen else onCheck)
        state.message?.takeIf { !state.showDialog }?.let { MutedText(it, small = true) }
    }
}

@Composable
fun UpdateDialog(state: UpdateUiState, onUpdate: () -> Unit, onDismiss: () -> Unit) {
    val info = state.available ?: return
    if (!state.showDialog) return
    val downloading = state.progress != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("发现新版本 ${info.versionName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (info.changelog.isNotBlank()) Text(info.changelog, style = MaterialTheme.typography.bodyMedium)
                MutedText("当前 ${state.currentVersion} · 安装包 ${"%.1f".format(info.size / 1048576.0)} MB", small = true)
                state.progress?.let { value ->
                    if (value >= 0f) LinearProgressIndicator(progress = { value }, Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                state.message?.let { MutedText(it, small = true) }
            }
        },
        confirmButton = {
            TextButton(onClick = onUpdate, enabled = !downloading) {
                Text(when { downloading -> "下载中…"; state.downloaded != null -> "安装"; else -> "立即更新" })
            }
        },
        dismissButton = { if (!downloading) TextButton(onClick = onDismiss) { Text("稍后") } },
    )
}
