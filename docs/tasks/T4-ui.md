# T4 界面：主题 + 对话 / 记忆 / 日程 / 设置

## 可修改路径
- `app/src/main/java/party/biatch/shiyi/ui/**`
- `app/src/main/java/party/biatch/shiyi/MainActivity.kt`
- `app/src/main/res/**`（除 `res/font/noto_serif_sc_semibold.otf` 外，可新增 drawable、字符串）
- `app/src/test/java/party/biatch/shiyi/ui/**`
- `docs/tasks/T4-REPORT.md`

## 设计依据（必须先看）
- 定稿图：`design/round3/01-chat-light.png`、`02-chat-dark.png`、`03-memory-light.png`、`04-schedule-light.png`、`05-settings-light.png`
- 设计令牌：`design/round2/NOTES.md`（颜色 hex、字号、间距、圆角、导航规格，照此翻译）
- 标题衬线字体：`R.font.noto_serif_sc_semibold`，**只含这些字形**：「拾忆记日程设置月年周一二三四五六日今天明0123456789·:：」。只能用于应用名、页面大标题、日历块数字、周日期条数字；其他文字用 `FontFamily.Default`。

## 要实现
1. **主题** `ui/theme/`：`ShiyiTheme(darkTheme = isSystemInDarkTheme())`，Material3 `ColorScheme` + 扩展 `ShiyiColors`（userBubble、sourceChip 等），`CompositionLocal` 提供。Typography 按 NOTES.md。
2. **导航** `ui/ShiyiNavHost.kt`：底部 4 项「对话 / 记忆 / 日程 / 设置」，样式照定稿（轻、同色系、选中项顶部短横条）。
3. **依赖入口**：定义
   ```kotlin
   interface UiDeps { val engine: ChatEngine; val messages: MessageStore; val memories: MemoryStore
                      val settings: SettingsRepository; val maintenance: DataMaintenance
                      val embedding: () -> EmbeddingProvider; val time: TimeSource }
   ```
   放 `ui/UiDeps.kt`；`MainActivity` 从 `(application as ShiyiApp).container` 取（集成阶段 Claude 让 `AppContainer` 实现 `UiDeps`；**本任务里在 MainActivity 中用 `as? UiDeps` 取，取不到就显示一个占位文字，保证能编译**）。ViewModel 用 `viewModelFactory { initializer { ... } }` 构造。
4. **对话页**：
   - 顶栏：「拾忆」+ 模型胶囊（点开下拉，选项来自 `settings.chatModels`，选择后 `update { it.copy(chatModel=...) }`）。
   - 列表数据来自 `messages.observeAll()`；同一天的第一条消息上方显示日期分隔「今天 · 10月10日 周六」（今天 / 昨天 / M月d日 周X）。
   - 用户消息：右侧气泡；助手消息：无气泡正文。
   - 助手消息的 `meta.remembered` → 「已记下」卡片：事件类显示日历块（月 + 衬线大号日）+ 标题 + 「周六 15:00 · 10月16日 20:00 提醒」；非事件类显示一句话 + 分类标签；`warning` 用醒目但克制的样式显示；按钮「编辑」（打开编辑对话框，保存时重算向量并 `editContent`）「撤销」（`engine.undo`）。`undone=true` 时卡片变灰并显示「已撤销」。
   - `meta.citations` → 横向引用胶囊「① 青霉素过敏 · 3月2日」，点击弹出底部面板显示完整记忆与记录时间。正文中的 `[n]` 渲染为小号上标样式（AnnotatedString）。
   - 流式回答：订阅 `engine.handle()` 的 `AnswerDelta` 在对应助手消息位置实时拼接；`Stage` 显示一行淡色状态（「正在理解…」「正在回忆…」「正在回答…」「正在记下…」）。
   - 输入框上方状态行：「已记住 N 条」（`memories.observeActive()` 的数量）；输入框占位「告诉我你想记住的事…」；发送中禁用发送按钮。
   - `meta.error` 显示为淡色错误提示。
5. **记忆页**：大标题「记忆」+「N 条 · 最近更新 今天」；搜索框（本地过滤 content）；分类筛选胶囊；分组「置顶 / 本周 / 更早」；每条：一句话 + 分类标签 + 「M月d日记录」（今天记录的写「今天记录」）；被取代过的显示「已更新」。长按或右侧菜单：置顶/取消置顶、编辑、删除（确认对话框 → `deactivate`）。
6. **日程页**：大标题「日程」+ 年月；横向周日期条（今天选中）；时间线来自 `memories.observeUpcomingEvents(now)`：日期列（衬线）+ 圆点 + 内容（时间、标题、地点、提醒时间列表）。空状态文案「还没有记下的安排。在对话里告诉我就行。」。第一期不做通知预览卡片。
7. **设置页**：分组同定稿。
   - 对话模型：Base URL 输入框；Key 输入框（已保存时显示 `sk-••••后4位` 与「已加密」，点击可重新输入）；「拉取模型」→ `maintenance.pullChatModels()`，结果写入 `chatModels`，单选设为 `chatModel`；失败显示中文错误。
   - 向量与重排：Key 输入框；「测试连接」→ `maintenance.probeSilicon()` 显示「● 已连接 · 142 ms」或错误；向量模型三选一、重排模型二选一（切换向量模型后提示「需要重建索引」）；相关度阈值滑杆 0.1–0.9（步长 0.05）。
   - 数据：重建向量索引（进度「37 / 128」）、导出备份（`ActivityResultContracts.CreateDocument("application/json")`，文件名 `shiyi-backup-yyyyMMdd.json`）、导入备份（`OpenDocument`，确认对话框说明会覆盖现有数据）。
   - 提醒：前一天提醒开关 + 时间（默认 20:00）、当天提前 1 小时开关；下方小字「第二期启用系统通知」。
8. 每个页面写 `@Preview`（浅色 + 深色），用假数据。

## 验收命令
```
flock /root/.gradle/shiyi-build.lock ./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
```
单元测试覆盖纯函数：日期分隔文案（今天/昨天/M月d日 周X）、「M月d日记录」、引用胶囊文案截断、`[n]` 上标解析、记忆分组（置顶/本周/更早）。

## 约束
- 不引入新依赖（已有 Compose BOM 2024.10.01、material3、icons-extended、navigation-compose、lifecycle）。
- 不改 `domain/`；不碰 `data/ net/ engine/`。
- 中文文案严格按本卡与定稿图。
