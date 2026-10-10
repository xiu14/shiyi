# 拾忆（Shiyi）

个人记忆助手 Android App：在对话里告诉它关于你的事，它抽取成记忆存在本机并向量化；之后提问时**只依据已记录的记忆回答并标注出处**，查不到就说没有记录。

- 包名 `party.biatch.shiyi`，minSdk 26 / targetSdk 36，Kotlin + Compose Material3
- 对话模型：NEW API（OpenAI 兼容，`/v1/models` 拉取后可随时切换）
- 向量 / 重排：硅基流动 Qwen3-Embedding-0.6B + Qwen3-Reranker-0.6B（依据 [eval/README.md](eval/README.md)）
- 数据：Room 本地存储，向量在本机做暴力余弦检索；Key 用 Android Keystore 加密
- 架构与流程见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，模块说明见 `docs/tasks/`

## 构建与测试

```bash
./gradlew --offline :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew --offline :app:testDebugUnitTest      # 单元测试 + 截图测试（输出 design/screenshots/）
```

真实 API 端到端评测（80 条记忆、65 个问题、4 个写入场景，约 8 分钟）：

```bash
SHIYI_LIVE=1 ./gradlew --offline :app:testDebugUnitTest --tests '*LiveEvalTest*' --rerun
# 可选：SHIYI_LIVE_MODEL=<NEW API 模型名>  SHIYI_LIVE_LIMIT=<只跑前 N 题>
# 报告：eval/results/live-<模型>.md；Key 读取 /root/.config/newapi/api-key 与 /root/.config/siliconflow/api-key
```

## 首次使用

1. 设置 → 对话模型：地址已预填 `https://api.example.com`，填 Key，点「拉取模型」并选一个（实测 `硅基流动/deepseek-ai/DeepSeek-V4-Flash` 最快）。
2. 设置 → 向量与重排：填硅基流动 Key，点「测试连接」。
3. 回到对话页开始说。

## 第二期（已留接口）

- `ReminderScheduler`：AlarmManager 精确提醒（事件前一天 20:00、提前 1 小时），开机 / 改时间后重排；ColorOS 自启动与电池白名单引导。当前为 `NoOpReminderScheduler`，提醒时间已计算并存储。
- `EmbeddingProvider`：手机本地 Qwen3-Embedding-0.6B（与云端同一向量空间），离线检索。
- App 内检查更新（接 filesite 的 `/api/version/shiyi`）。
