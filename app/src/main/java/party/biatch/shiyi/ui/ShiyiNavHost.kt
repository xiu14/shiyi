package party.biatch.shiyi.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.*
import java.time.format.DateTimeFormatter
import party.biatch.shiyi.update.UpdateViewModel
import party.biatch.shiyi.reminder.Reminders
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.MemoryEvent
import java.time.ZonedDateTime

/** 「发送测试通知」用的示例：明天 15:00。 */
private fun sampleEvent(now: ZonedDateTime) = MemoryEvent(
    id = 0, memoryId = 0, title = "拾忆提醒测试", location = null,
    startAt = now.plusDays(1).withHour(15).withMinute(0).toInstant().toEpochMilli(), zoneId = now.zone.id,
    allDay = false, remindAt = emptyList(), status = EventStatus.UPCOMING,
)

private data class Tab(val route: String, val label: String, val icon: ImageVector)
private val Tabs = listOf(
    Tab("chat", "对话", Icons.Outlined.ChatBubbleOutline),
    Tab("memories", "记忆", Icons.Outlined.MenuBook),
    Tab("schedule", "日程", Icons.Outlined.CalendarToday),
    Tab("settings", "设置", Icons.Outlined.Settings),
)

@Composable
fun ShiyiNavHost(deps: UiDeps) {
    val vm: ShiyiViewModel = viewModel(factory = viewModelFactory { initializer { ShiyiViewModel(deps) } })
    val updater: UpdateViewModel = viewModel()
    val update by updater.state.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val context = LocalContext.current
    val resolver = context.contentResolver
    var notificationsAllowed by remember { mutableStateOf(Reminders.canNotify(context)) }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = Reminders.canNotify(context)
    }
    val openAppSettings = {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }
    // 从系统设置回来时刷新通知权限状态
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) notificationsAllowed = Reminders.canNotify(context)
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    // 第一次打开时请求一次通知权限（Android 13 起需要运行时授权）
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { vm.exportBackup { resolver.openOutputStream(it) } }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> pendingImport = uri }
    val actions = UiActions(
        send = vm::send, updateSettings = vm::updateSettings, undo = vm::undo, edit = vm::edit,
        saveEdit = vm::saveEdit, closeEdit = vm::closeEdit, pin = vm::pin, delete = vm::delete,
        citation = vm::citation, closeCitation = vm::closeCitation, saveKey = vm::saveKey,
        pullModels = vm::pullModels, probe = vm::probe, reindex = vm::reindex,
        exportBackup = { exportLauncher.launch("shiyi-backup-${state.now.format(DateTimeFormatter.ofPattern("yyyyMMdd"))}.json") },
        importBackup = { importLauncher.launch(arrayOf("application/json")) },
        installModels = vm::installModels,
        loadOlder = vm::loadOlder, search = vm::search, jumpTo = vm::jumpTo, scrolled = vm::scrolled,
        clearChat = vm::clearChat, openEvent = vm::openEvent, scheduleMemory = vm::scheduleMemory, saveEvent = vm::saveEvent,
        closeEvent = vm::closeEvent, deleteEvent = vm::deleteEvent,
        requestNotifications = { if (Build.VERSION.SDK_INT >= 33) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) else openAppSettings() },
        testNotification = { Reminders.notify(context, sampleEvent(state.now), state.now) },
        openAppSettings = openAppSettings,
    )
    Scaffold(containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.statusBars,
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.navigationBarsPadding()) {
                    HorizontalDivider(thickness = 0.5.dp)
                    Row(Modifier.fillMaxWidth().height(64.dp)) {
                        Tabs.forEach { tab ->
                            val selected = (entry?.destination?.route ?: "chat") == tab.route
                            val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            Column(Modifier.weight(1f).fillMaxHeight().selectable(selected = selected, role = androidx.compose.ui.semantics.Role.Tab, onClick = {
                                nav.navigate(tab.route) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
                            }), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.width(20.dp).height(2.dp).background(if (selected) color else MaterialTheme.colorScheme.surface))
                                Spacer(Modifier.height(10.dp))
                                Icon(tab.icon, tab.label, Modifier.size(22.dp), tint = color)
                                Spacer(Modifier.height(4.dp))
                                Text(tab.label, style = MaterialTheme.typography.labelSmall, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = color)
                            }
                        }
                    }
                }
            }
        }) { padding ->
        // 先消费掉 Scaffold 已经让出的底部空间（导航栏），键盘弹出时 imePadding 只补差额，输入框贴着键盘
        NavHost(navController = nav, startDestination = "chat",
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding()) {
            composable("chat") { ChatScreen(state, actions) }
            composable("memories") { MemoryScreen(state, actions) }
            composable("schedule") { ScheduleScreen(state, actions) }
            composable("settings") {
                SettingsScreen(state, actions, notificationsAllowed) { AboutCard(update, onCheck = { updater.check(manual = true) }, onOpen = updater::openDialog) }
            }
        }
    }
    SharedOverlays(state, actions)
    UpdateDialog(update, onUpdate = updater::update, onDismiss = updater::dismiss)
    pendingImport?.let { uri ->
        AlertDialog(onDismissRequest = { pendingImport = null }, title = { Text("导入备份？") },
            text = { Text("导入会覆盖现有数据。Key 不在备份中；导入后需要重建索引。") },
            confirmButton = { TextButton(onClick = { pendingImport = null; vm.importBackup { resolver.openInputStream(uri) } }, enabled = !state.busy) { Text("覆盖并导入") } },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text("取消") } })
    }
}
