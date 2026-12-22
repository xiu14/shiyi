# 拾忆（Shiyi）

个人记忆助手 Android App。你在对话里告诉它关于自己的事，它把这些事整理成一句话的记忆，存在手机本地。之后你提问时，它**只依据记下的内容回答，并用 [n] 标出出处**；查不到就说没有记录，不会编造。带日期的事（日程、生日、纪念日）会自动生成日程并按时提醒。

- 包名 `party.biatch.shiyi`，minSdk 26 / targetSdk 36，Kotlin + Compose Material3
- 对话模型：任意 OpenAI 兼容服务（如 NEW API），在设置里填地址和 Key，拉取模型后可以随时切换
- 检索：Qwen3-Embedding-0.6B 召回，Qwen3-Reranker-0.6B 重排，并用重排分数判断有没有记录。默认在**手机本地**用 onnxruntime 运行，不需要 Key；也可以改用硅基流动的接口。选型依据见 [eval/README.md](eval/README.md) 和 [eval/local/RESULT.md](eval/local/RESULT.md)
- 日程：支持农历和每年重复，前一天（时刻可设）与提前 1 小时提醒；错过的提醒在 12 小时内补发。可以在对话里说「前一天早上八点提醒我」「别提醒了」，也可以在日程页点开改日期、时刻、重复和提醒，或在记忆页把一条记忆加入日程
- 数据：Room 本地存储，向量在本机做暴力余弦检索；Key 用 Android Keystore 加密，不进备份
- 架构与一条消息的处理流程见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，各模块说明见 `docs/tasks/`

## 安装

从 [Releases](https://github.com/xiu14/shiyi/releases) 下载 `shiyi-v<版本>.apk`。之后 App 启动时会检查更新，也可以在设置 →「关于」里手动检查。

Release 里的安装包**不含本地模型**。模型约 2.1 GB，超过 GitHub 单个文件的上限，需要自己打带模型的完整包（见下文）。也可以在设置里把检索改成「硅基流动」。模型解压到手机上以后，换装不带模型的安装包也不会被删掉。

OPPO / ColorOS 手机要在 应用信息 → 拾忆 里打开**自启动**，否则 App 不在后台时，闹钟拉不起它，提醒会晚到（等下次打开 App 时补发）。

## 首次使用

1. 设置 → 对话模型：填服务地址和 Key，点「拉取模型」，再选一个模型。
2. 设置 → 向量与重排：用本地模型时确认显示「已就绪」；用硅基流动时填 Key，再点「测试连接」。
3. 回到对话页开始说。

## 构建与发布

构建在 GitHub Actions 上跑（[.github/workflows/build.yml](.github/workflows/build.yml)）：

- 推送 `main`：跑单元测试，打 debug APK，在 Actions 的产物里下载。
- 发布新版本：先改 `app/build.gradle.kts` 的 `versionCode`（必须比线上大）和 `versionName`，提交后打带注释的标签并推送。标签注释就是 App 里显示的更新说明：

  ```bash
  git tag -a v0.4.0 -m "更新说明" && git push origin main v0.4.0
  ```

  工作流会建 Release，附带 APK 和 `version.json`，并设为 latest。

签名用的是仓库 secret `DEBUG_KEYSTORE_B64`（debug.keystore 的 base64），必须和手机上已安装版本的签名一致，否则无法覆盖安装。没有这个 secret 时，构建照常进行，发布会直接失败。

本地有 Android SDK 时也可以直接构建：

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug        # 单元测试 + 截图测试（输出 design/screenshots/）
./gradlew :app:assembleDebug -Pshiyi.bundleModels=true      # 带模型的完整包，模型放在 eval/local/models/（见 app/build.gradle.kts）
```

改了分析提示词（`Prompts.kt`）后，用真实模型跑一遍日程与提醒的场景，再把输出录下来，单元测试 `AnalysisReplayTest` 会用它们走完整引擎：

```bash
SHIYI_LIVE_BASE_URL=<对话服务地址> python3 -I eval/analysis_eval.py --model <模型名> --runs 3    # 只看结果
SHIYI_LIVE_BASE_URL=<对话服务地址> python3 -I eval/analysis_eval.py --model <模型名> --record    # 更新 recorded.json
```

真实 API 端到端评测（80 条记忆、65 个问题、4 个写入场景，约 8 分钟）：

```bash
SHIYI_LIVE=1 SHIYI_LIVE_BASE_URL=<对话服务地址> ./gradlew :app:testDebugUnitTest --tests '*LiveEvalTest*' --rerun
# 可选：SHIYI_LIVE_MODEL=<模型名>  SHIYI_LIVE_LIMIT=<只跑前 N 题>
# 报告：eval/results/live-<模型>.md；Key 读取 /root/.config/newapi/api-key 与 /root/.config/siliconflow/api-key
```
