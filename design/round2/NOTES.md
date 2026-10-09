# Round 2 最终设计说明

## 设计方向

「拾忆」第 2 轮采用一套双主题设计系统：浅色沿用 A「纸本」的暖米白纸张感，深色沿用 C「夜色」的深墨蓝与暖金。B「静谧」只贡献信息组织方式：AI 回复直接落在页面背景上，不使用气泡；用户消息保留单侧暖色气泡。

界面原则是私密、可信、安静、克制、有温度。所有卡片使用细描边与纯色层级，不使用 Material 默认大阴影、霓虹、强渐变或机器人形象。以 360dp 宽 Android 画布为设计基准，本轮 PNG 按 3× 输出为 1080 × 2340 px。

## Compose 主题颜色

建议在 Material 3 `ColorScheme` 外保留 `MemoryColors` 扩展，用于纸面、用户气泡、引用胶囊和暖金状态。

### Light / Paper

| Token | Hex | Material 3 / 用途 |
|---|---:|---|
| `background` | `#F5F0E6` | `background`，页面底色 |
| `surface` | `#FCF8F0` | `surface`，卡片、输入框、通知预览 |
| `surfaceVariant` | `#F0E8DB` | 次级纸面、轻状态底 |
| `onBackground` | `#24221F` | `onBackground`，主墨色 |
| `onSurface` | `#24221F` | `onSurface` |
| `onSurfaceVariant` | `#746D63` | 次级文字、说明、未选中导航 |
| `outline` | `#DED5C6` | 1dp 描边、分隔线 |
| `primary` | `#8C6B4F` | 暖棕强调、选中态、操作文字 |
| `onPrimary` | `#FCF8F0` | 暖棕上的文字或图标 |
| `secondary` | `#63745E` | 成功、连接、开关开启 |
| `userBubble` | `#E9DFCF` | 用户消息；比 A 首轮加深一档 |
| `sourceChip` | `#EFE5D7` | 引用、分类、事件小标签 |
| `error` | `#8A5B50` | 警示或破坏性操作，仅按需使用 |

### Dark / Night

| Token | Hex | Material 3 / 用途 |
|---|---:|---|
| `background` | `#10161D` | `background`，深墨蓝页面底色 |
| `surface` | `#192129` | `surface`，卡片、输入框 |
| `surfaceVariant` | `#202A33` | 二级表面 |
| `onBackground` | `#ECE7DE` | 主文字，避免纯白眩光 |
| `onSurface` | `#ECE7DE` | 卡片主文字 |
| `onSurfaceVariant` | `#9EA7AD` | 次级文字 |
| `outline` | `#313D47` | 蓝灰描边、分隔线 |
| `primary` | `#D1A36F` | 暖金强调、选中态、发送按钮 |
| `onPrimary` | `#10161D` | 暖金上的图标 |
| `secondary` | `#7E9B83` | 成功、连接、开关开启 |
| `userBubble` | `#3A3026` | 暖炭色用户消息 |
| `sourceChip` | `#3A3026` | 暗琥珀引用与事件标签 |
| `error` | `#D1907D` | 深色警示文字，仅按需使用 |

暗色模式不直接反相。背景、表面、文字、描边、强调色均使用上表的固定值；禁止使用纯黑 `#000000`、纯白 `#FFFFFF` 或外发光。

## 字体与 Type Scale

字体族建议：

- `BrandSerif`：思源宋体 / `Noto Serif CJK SC` SemiBold，仅用于应用名「拾忆」与需要气质的一级大标题；日历大号日期也使用该字体。
- `AppSans`：思源黑体 / `Noto Sans CJK SC`，Android 端可优先 HarmonyOS Sans；正文 Regular，标题 Medium / SemiBold。
- 拉丁模型名、URL、时间与数字使用 `AppSans` 的等宽数字特性：`FontFeatureSettings("tnum")`。

建议 Compose `Typography`：

| Token | Size / Line height | Weight | 用途 |
|---|---|---|---|
| `displayLarge` | 28sp / 34sp | Serif SemiBold | 「拾忆」、页面一级标题 |
| `headlineLarge` | 22sp / 28sp | Sans SemiBold | 卡片大标题、事件标题 |
| `headlineMedium` | 20sp / 26sp | Sans SemiBold | 分组与重要设置标题 |
| `titleLarge` | 18sp / 24sp | Sans Medium | 记忆事实、通知标题 |
| `titleMedium` | 16sp / 22sp | Sans Medium | 列表标题、模型名 |
| `bodyLarge` | 16sp / 25.6sp | Sans Regular | 对话正文；固定 1.6 行高 |
| `bodyMedium` | 14sp / 21sp | Sans Regular | 卡片说明、提醒时间 |
| `labelLarge` | 13sp / 18sp | Sans Medium | 按钮、筛选标签 |
| `labelMedium` | 12sp / 16sp | Sans Medium | 分类、事件、状态 |
| `labelSmall` | 11sp / 15sp | Sans Regular | 日期、字段标签、辅助信息 |
| `calendarDay` | 30sp / 32sp | Serif SemiBold | 日历块日期数字 |

中文默认字距为 `0sp`；大标题可使用 `-0.2sp`，标签可使用 `0.2sp`。不使用全局粗体模拟，只有一级标题、选中导航和关键事件名称使用 SemiBold。

## 间距与布局

以 4dp 为最小单位、8dp 为主基线：

```kotlin
object Spacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 20.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 40.dp
}
```

- 页面水平安全边距：`24.dp`。
- 状态栏下方到页面标题：`16.dp`。
- 对话消息间距：`12–16.dp`；完整对话组间距：`20–24.dp`。
- 卡片内边距：主卡 `16.dp`，紧凑列表 `12–16.dp`。
- 列表事实与元信息：`8.dp`。
- 页面内容底部为导航栏预留至少 `88.dp`，并使用 `WindowInsets.navigationBars` 处理手势区。
- 触控目标最小 `48.dp`；视觉较小的标签或图标需由透明点击区域补足。

## 圆角、描边与层级

```kotlin
object Shapes {
    val tag = RoundedCornerShape(10.dp)
    val chip = RoundedCornerShape(14.dp)
    val message = RoundedCornerShape(18.dp)
    val card = RoundedCornerShape(18.dp)
    val search = RoundedCornerShape(28.dp)
    val input = RoundedCornerShape(28.dp)
}
```

- 用户消息使用不对称气泡：主圆角 `18.dp`，右下角 `6.dp`。
- 「已记下」卡片：`18.dp`；日历块：`12.dp`。
- 列表分组卡片：`14–16.dp`。
- 引用来源：高度 `28.dp`，圆角 `14.dp`，同一行横向排列。
- 默认描边：`1.dp`，颜色为当前主题 `outline`；内部发丝分隔线可用 `0.5.dp`。
- 默认 elevation 为 `0.dp`。仅在需要从同色背景中分离浮层时允许 `1.dp`，不使用明显投影。

## 组件规格

### 对话

- AI 回复：无背景、无头像，直接排在 `background` 上；`bodyLarge`、1.6 行高。
- 用户消息：右对齐，最大宽度约屏幕的 76%，使用 `userBubble`。
- 日期分隔：居中 `labelSmall`，左右各一段 `outline` 发丝线。
- 模型切换：高度 `32.dp`，1dp 描边，圆角 `16.dp`。
- 输入框：高度 `48.dp`，发送圆按钮 `36.dp`；上方状态使用 `labelSmall`。

### 「已记下」确认卡片

- 左侧日历块约 `48 × 52.dp`：月份 10sp，日期 30sp Serif SemiBold。
- 右侧只保留两行：`牙医复诊 · 徐汇` 与 `周五 15:00 · 10月16日 20:00 提醒`。
- 「事件」为右上角 10–11sp 极小标签；「编辑」「撤销」是文字按钮，不使用填充底。
- 卡片使用 1dp 描边、0dp elevation。

### 记忆列表

- 分组使用连续纸面列表，而不是每条独立悬浮卡片。
- 置顶记忆左侧增加 `2.dp` 暖棕短轨；更新记忆使用空心「已更新」小标记。
- 事实行使用 `titleLarge`，分类和日期使用 `labelMedium / labelSmall`。

### 日程与系统通知预览

- 周日期条为七等分，选中日使用 `primary` 实心底；日期数字使用 Serif。
- 时间线轨道 `0.5–1.dp`，节点为背景填充 + `primary` 描边。
- 通知预览卡片遵循 Android 通知的信息顺序，但用拾忆纸本令牌重绘；操作按钮为 1dp 轻描边胶囊。

### 设置

- 连接卡片为 1dp 纸面描边，无 elevation。
- 输入值、模型名和延迟数字使用等宽数字；敏感 Key 始终掩码，锁形图标与「已加密」使用成功色。
- 单选圆点直径 `20.dp`，内点 `8.dp`；开关建议直接深度定制 Material 3 `Switch` 颜色，不使用默认紫色。
- 阈值滑杆的活动轨与拇指使用 `primary`，非活动轨使用 `outline`。

## 图标风格

- 统一使用线性图标，推荐 Phosphor Icons `Regular` 或 Material Symbols `Rounded` 的 `weight=300` 版本。
- 标准尺寸 `20.dp`，底部导航 `22.dp`，状态图标 `16–18.dp`。
- 线宽视觉目标约 `1.5dp`；端点圆润，不混用实心 Material 默认图标。
- 日历、对话、书本、提醒、设置等图标必须来自同一图标族。

## 底部导航

- 4 项固定顺序：`对话 / 记忆 / 日程 / 设置`。
- 内容高度 `64.dp`，另加系统手势 inset；背景使用当前主题 `nav/surface`，顶部 `0.5dp` 描边。
- 每项图标 `22.dp`，文字 `11sp Medium`，图标与文字间距 `4dp`。
- 选中项使用浅色 `#8C6B4F`、深色 `#D1A36F`；导航顶部居中放置 `20 × 2dp` 小指示条。
- 未选中项使用 `onSurfaceVariant`，不使用底部大色块或 Material 默认 indicator pill。

## 导出清单与状态

- `01-chat-light.png`：对话首页，浅色纸本主题。
- `02-chat-dark.png`：同屏深色夜色主题。
- `03-memory-light.png`：记忆库。
- `04-schedule-light.png`：日程、时间线与通知预览。
- `05-settings-light.png`：模型连接、向量与重排、数据及提醒设置。

全部导出为 `1080 × 2340 px`、RGB PNG，包含状态栏、四项底部导航与手势条。所有文案均由确定性排版生成，没有使用生成式图片文字。
