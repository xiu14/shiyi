# 拾忆 · 架构（第一期）

包名 `party.biatch.shiyi`，单模块 `:app`，Kotlin + Compose Material3，minSdk 26 / targetSdk 36。

## 分层与包

| 包 | 内容 | 依赖 |
|---|---|---|
| `domain/` | 模型、接口（契约），**只由 Claude 修改** | 无 |
| `data/` | Room 数据库、`MemoryStore` / `MessageStore` 实现、设置与密钥存储、备份 | domain |
| `net/` | NEW API 对话（OpenAI 兼容）、硅基流动向量与重排 | domain |
| `engine/` | `ChatEngine` 实现：分析 → 写入 → 检索 → 重排闸门 → 回答 → 引用校验 | domain（只用接口） |
| `ui/` | 主题、四个页面、ViewModel | domain（只用接口） |
| `reminder/` | 第二期：AlarmManager 提醒 | domain |
| 根 | `ShiyiApp` / `AppContainer`（手动注入）、`MainActivity` | 全部 |

engine 和 ui 只依赖 domain 接口，可以用假实现测试，彼此并行开发。

## 一条消息的处理流程

1. 存用户消息。
2. 用原文做向量召回（top 8），作为「可能相关的已有记忆」。
3. **分析调用**（对话模型，JSON 输出）：意图（记录 / 提问 / 两者 / 闲聊）、检索用改写查询、写入操作（新增 / 更新 / 删除，含事件的 ISO 时间与星期）。
4. 执行写入：算向量，新增或取代旧记忆；事件用代码校验星期，不一致就在卡片上提示；按设置计算提醒时间（第一期只记录，不调度）。
5. 若是提问：改写查询 → 向量召回 top 20 → Reranker → 闸门：
   - 最高分 < `rejectThreshold`（0.02）：直接回复「没有记录」，**不调用对话模型**；
   - 否则取前 5 条（标注「相关」或「弱相关」）交给对话模型流式回答，要求用 `[n]` 标注引用。
6. 引用校验：回答里的 `[n]` 必须对应提供的记忆，否则删除该标记；没有任何有效引用且不是拒答时，标记为未引用。
7. 结果写回 messages.metaJson（`MessageMeta`），UI 以数据库为准渲染。

## 关键约定

- 时间：epoch 毫秒 + `zoneId`；「现在」只从 `TimeSource` 取。星期一律由代码计算。
- 向量：float32、L2 归一化；按 `modelId` 存，换模型后重建索引。查询加 Qwen3 指令前缀，文档不加。
- Key：Android Keystore AES-GCM 加密，不进备份、不进日志。
- 评测依据：`eval/README.md`（Embedding-0.6B + Reranker-0.6B，阈值 0.4 / 0.02）。
