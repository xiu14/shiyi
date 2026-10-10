# T3 对话引擎：分析 → 写入 → 检索闸门 → 回答 → 引用校验

## 可修改路径
- `app/src/main/java/party/biatch/shiyi/engine/**`
- `app/src/test/java/party/biatch/shiyi/engine/**`
- `docs/tasks/T3-REPORT.md`

只依赖 `domain/` 接口；测试用自己写的假实现（FakeChatProvider、FakeEmbedding、FakeRerank、InMemoryMemoryStore、InMemoryMessageStore）。

## 要实现
`class DefaultChatEngine(messages: MessageStore, memories: MemoryStore, chat: ChatProvider, embedding: () -> EmbeddingProvider, rerank: () -> RerankProvider, settings: SettingsRepository, time: TimeSource, reminders: ReminderScheduler) : ChatEngine`

流程（详见 `docs/ARCHITECTURE.md`）：
1. 存用户消息，发 `UserSaved`。先建一条空的助手消息拿到 id，后续都更新它。
2. `Stage(ANALYZING)`：用原文 `embedQuery` → `searchByVector(limit=8)`；向量失败就用 `searchByKeyword`。
3. **分析调用**：`chat.complete(jsonMode=true, temperature=0)`。提示词放 `engine/Prompts.kt`，必须包含：
   - 当前时间：`2026-10-10 19:30 周六（Asia/Shanghai）` 这种格式，星期由代码算；
   - 最近 6 条消息；候选记忆（`#id 内容（分类，记录于 M月d日）`）；用户原文。
   - 输出 JSON：
     ```json
     {"intent":"remember|ask|both|chat",
      "search_query":"改写后的检索问题，如「用户能否喝酒」",
      "operations":[{"op":"add|update|delete","target_id":12,"content":"用户对青霉素过敏。","category":"PROFILE|PREFERENCE|HEALTH|RELATION|EVENT|OTHER",
                     "event":{"title":"牙医复诊","location":"徐汇","start":"2026-10-17T15:00","all_day":false,"weekday":"周六"}}],
      "reply":"仅 remember/chat 时给用户的简短中文回复"}
     ```
   - 规则：记忆内容写成以「用户」为主语的一句话事实；只记录用户明确说出的信息，不推测；与候选记忆描述同一事实且有变化时用 `update`+`target_id`；用户说「忘掉/删除…」用 `delete`；相对日期按当前时间换算成绝对日期。
   - 解析要宽容：去掉 ```json 代码块包裹、截取第一个 `{` 到最后一个 `}`；解析失败就当 `intent=ask`、`search_query=原文`、无写入。
4. **写入**（`Stage(SAVING)`）：`embedDocuments` 后调用 `add` / `supersede` / `deactivate`；`target_id` 不在候选里则忽略该操作。
   - 事件：用 `zoneId=time.now().zone` 解析 `start`；**代码计算星期**，与模型给的 `weekday` 或用户原文里出现的「周X / 星期X / 礼拜X」不一致时，`RememberedItem.warning = "10月17日是周六，不是周五，请确认"`。
   - 提醒时间：若 `remindDayBefore`，取前一天的 `remindDayBeforeAt`（HH:mm）；若 `remindHourBefore` 且不是全天事件，再加开始前 1 小时；只保留晚于现在的时间。写入 `addEvent` 并 `reminders.schedule`。
5. **提问**（intent 为 ask/both）：`Stage(RECALLING)`
   - 查询 = `search_query` 或原文 → `embedQuery` → `searchByVector(limit=20)` → `rerank`。
   - 如果问题像在问日程（包含「安排、日程、计划、哪天、什么时候、几号、下周、明天、这周、下个月」等），另外把 `eventsBetween(now, now+60天)` 对应的记忆并入候选（去重）。
   - 闸门：最高分 < `rejectThreshold` → 助手内容固定为「我没有关于这个的记录。要现在告诉我吗？」，`meta.noRecord=true`，**不调用对话模型**。
   - 否则取分数 ≥ `rejectThreshold` 的前 5 条，编号 1..n，标注「相关」（≥ `relevanceThreshold`）或「弱相关」。`Stage(ANSWERING)` → `chat.stream(temperature=0.2)`，逐段发 `AnswerDelta`。回答提示词规则：只能依据编号记忆；每个事实后标 `[n]`；人物、关系、时间与问题不完全一致（例如问奶奶但只有外婆的记录）就视为没有记录，并说明有哪条相近记录；不确定就说没有记录；不要编造；简短。
   - 重排失败时退化为向量分数，并在回答末尾不加说明（UI 根据 `meta.error` 显示）；向量也失败时用关键词检索，`meta.error="检索服务不可用，结果可能不完整"`。
6. **引用校验** `CitationValidator`：抽取 `[n]` / `[n][m]` / `[n,m]`；不在 1..n 内的标记删除；有效的转成 `Citation(index, memoryId, summary=记忆内容截取前 16 字, recordedAt=createdAt)`，按首次出现顺序去重。回答含「没有…记录」且没有有效引用时 `noRecord=true`。
7. 最终 `messages.update(assistantId, content, meta)`，`meta.model=当前模型`，发 `Done`。任何 `ProviderException` → 助手内容「出错了：<中文原因>」+ `meta.error`，发 `Failed`。
8. **撤销** `undo(id)`：对 `meta.remembered` 逆序：新增的 → `hardDelete`；有 `replacedMemoryId` 的 → `hardDelete` 新的 + `restore` 旧的；有事件的 → `reminders.cancel`。设 `meta.undone=true`。重复撤销无副作用。

## 验收命令
```
flock /root/.gradle/shiyi-build.lock ./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
```
测试至少覆盖：星期校验与警告文案；提醒时间计算（前一天 20:00、提前 1 小时、过去的时间丢弃、全天事件）；分析 JSON 宽容解析（代码块、前后有杂文、坏 JSON）；闸门低于阈值时 FakeChatProvider 的 stream 没被调用；引用校验（越界、重复、合并写法）；update 走 supersede；撤销恢复旧记忆；向量失败退化为关键词。

## 约束
- 不引入新依赖；不改 `domain/`。
- 所有面向用户的文案是中文。
