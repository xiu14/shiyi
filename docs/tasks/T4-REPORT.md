# T4 界面实现报告

## 实现范围

完整阅读架构、工作流、T4 任务卡、全部 domain 文件、round2 设计令牌与 round3 五张定稿图后，实现以下内容：

- `ui/theme/ShiyiTheme.kt`：纸本浅色与夜色深色 Material3 主题、`ShiyiColors` / CompositionLocal、字号与行高、受限字形的标题和日历字体。
- `ui/UiDeps.kt`、`ui/ShiyiViewModel.kt`：仅依赖 domain 的注入入口与页面状态；观察消息、有效记忆、取代标记、设置和即将到来的事件。时间来自 `TimeSource`，每分钟刷新日程查询。
- `ui/ShiyiNavHost.kt`：四项底部导航、顶部短指示条、导航状态保存、系统栏与键盘 inset、备份文档选择器、覆盖导入确认。
- 对话页：日期分隔、模型选择、用户气泡、无气泡助手正文、事件与事实确认卡、警告、撤销、编辑、引用胶囊与底部面板、上标引用、实时增量、阶段与错误提示、记忆数量和发送状态。
- 记忆页：本地内容搜索、全部分类筛选、置顶 / 本周 / 更早分组、记录日期与已更新标记；点击、长按或右侧菜单执行置顶、编辑、确认删除。
- 日程页：年月与七日日期条、默认选中今天、按事件时区显示日期 / 时间 / 地点 / 提醒列表、空状态。选择另一日期后显示从该日起的安排；第一期无通知预览卡片。
- 设置页：Base URL 编辑与显式保存、掩码 Key 与密码输入对话框、拉取并单选对话模型、硅基流动连接测试、三个向量模型 / 两个重排模型、0.05 步长阈值滑杆、重建进度、JSON 备份导入导出、提醒开关与时间。
- `ui/ScreenPreviews.kt`：四个页面各有浅色和深色 Preview，全部使用固定假数据。
- `MainActivity.kt`：按任务卡使用 `as? UiDeps`；容器尚未接入时显示「拾忆 · 等待依赖集成」。

编辑时先调用 `embedDocuments`，再用该提供者实际的 `modelId` 调用 `editContent`；失败保留编辑框且不写内容。流式增量按助手消息 ID 暂存，数据库刷新不会清掉增量前缀；收到 Done / Failed 后读取持久化正文并移除暂存，避免遮住引擎最终的引用校验结果。维护操作使用 IO dispatcher，并关闭备份输入输出流。

## 测试

新增 17 个 JVM 测试：

- `UiFormatTest`（10 个）：今天 / 昨天 / 更早日期分隔、时区午夜与跨年、记录日期标签、引用序号与日期、摘要按 Unicode 码点截断 / 空白规整、正整数引用解析与溢出保护、按更新日期分组 / 置顶优先 / 失效过滤 / 空组省略、Key 掩码。
- `ShiyiViewModelTest`（7 个）：增量前缀与最终正文、重复发送拦截、失败恢复、编辑使用文档向量与实际模型、编辑失败不写、切换模型与重建进度、模型拉取保留选择、导入关闭流与重建提示。

验收命令：

```sh
flock /root/.gradle/shiyi-build.lock ./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
```

实际结果（2026-10-10）：`BUILD SUCCESSFUL in 1m 28s`，43 个任务执行完成。`:app:testDebugUnitTest` 与 `:app:assembleDebug` 均通过。

已核对 JUnit XML：`UiFormatTest` 10 个、`ShiyiViewModelTest` 7 个，共 17 个测试，失败 / 错误 / 跳过均为 0。Debug APK 已生成于 `app/build/outputs/apk/debug/app-debug.apk`。`git diff --check` 通过，修改与新增文件全部在任务白名单内。

前次运行曾因沙箱禁用本地 socket 导致 Gradle 启动失败；本次恢复后重新执行完整指定命令，以上结果来自真实 Gradle 构建与测试。构建中的 MenuBook 图标弃用提示及两项原生库无法 strip 的提示不影响验收通过。

## 边界、偏离与集成

- 仅修改任务卡白名单中的 UI、MainActivity、UI 测试和本报告；未改 domain、构建脚本、字体文件或其他任务目录，未引入依赖。
- 无需修改 domain 契约。Key 加密由 `SettingsRepository` 实现负责；UI 只保存掩码，不将明文写入 ViewModel 状态、日志或可保存状态。
- Base URL 使用「保存地址」明确提交；存在未保存地址时禁用拉取模型，避免用旧地址发起请求。
- 待 Claude 集成：让现有 `AppContainer` 实现 `UiDeps`，接入数据、网络、引擎、维护与时间实现。当前空容器的安全转换警告属于任务卡要求的预期占位行为。
- 真机交互与定稿截图对照尚未进行；当前 AppContainer 占位使四页在正式入口中的联调依赖集成完成。
- 「需要重建索引」为当前 ViewModel 会话状态；切换向量模型或导入后提示，重建成功后清除，未新增持久化字段。
- 按恢复运行时的最新指令，不执行 git add / git commit，交由 Claude 审阅后提交。
