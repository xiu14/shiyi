# T3 对话引擎实现报告

## 状态

实现与测试代码已完成；**验收尚未通过，编译与测试均未实际执行；Git 提交也未完成**。当前执行沙箱禁止创建本地 socket，Gradle 在启动阶段失败；worktree 对应的 Git 元数据目录实际以只读文件系统挂载，无法暂存。需要在允许 Gradle 本地通信且 Git 元数据可写的环境中重新验收并提交，再判断是否可合并。

## 修改范围

仅新增 `app/src/main/java/party/biatch/shiyi/engine/`、`app/src/test/java/party/biatch/shiyi/engine/` 下文件及本报告。未修改 domain 契约、构建脚本、依赖或其他任务目录。

## 已实现

- `DefaultChatEngine`：先持久化用户与空助手消息；分析原文 top 8 召回；执行新增、更新、软删除；提问时以改写查询 top 20 召回、日程事件并入、重排与阈值闸门；流式增量；最终回答及元数据持久化；完成或失败事件。
- `Prompts`：代码计算当前星期，包含时区、最近六条历史消息、候选 id/分类/记录日期和原文；明确事实写入、日期换算、仅依据编号记忆回答与人物/关系/时间一致性规则。
- `AnalysisParser`：允许代码块与前后说明文字，截取首个 `{` 至最后一个 `}`；坏 JSON、缺少或未知意图安全退回原文提问且不写入；忽略未知操作及空内容。
- `EventPlanner`：使用 `TimeSource` 的时区解析 ISO 时间；校验模型与原文中的周/星期/礼拜；生成指定中文警告；按本地日历计算前一天提醒，计算提前一小时提醒，丢弃不晚于现在的提醒，全天事件省略小时提醒。
- `CitationValidator`：处理相邻与合并引用，移除零、负数、过大及越界索引；有效引用按首次出现顺序去重，记录记忆 id、前 16 字与创建时间；无有效引用的「没有…记录」回答设为拒答。
- 检索向量失败时用关键词兜底，元数据保存指定降级提示；重排失败用召回分数，提示只写元数据。重排结果校验索引、有限分数及重复索引，按分数排序后取至多五条。
- 新增及更新结果逐步保存元数据，后续回答失败或回答阶段取消仍可撤销。撤销逆序删除新记忆、恢复旧记忆、取消新事件提醒并写入 `undone`；重复撤销无副作用。处理与撤销用同一实例级互斥锁串行执行，协程取消继续传播。

## 测试

新增 36 个 JUnit 测试，以及任务卡指定的 FakeChatProvider、FakeEmbedding、FakeRerank、InMemoryMemoryStore、InMemoryMessageStore 等测试替身。

覆盖任务卡全部最低测试要求，并增加阈值等于边界、空召回、前五条排序与编号、分析提示词内容、both 先写后检索、非法目标忽略、日程并入与去重、重排降级、两种检索服务同时失败、非法重排结果、六种 ProviderException、流式失败后撤销、协程取消、撤销逆序、无引用拒答和跨夏令时提醒等用例。**这些测试尚未运行，不能视为通过。**

实际执行的验收命令：

```bash
flock /root/.gradle/shiyi-build.lock ./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
```

退出码 1，Gradle 启动报错：

```text
Could not determine a usable wildcard IP for this machine.
```

同一命令追加 `--stacktrace` 后确认根因是：

```text
java.net.SocketException: Operation not permitted (Socket creation failed)
at java.net.NetworkInterface.getNetworkInterfaces
```

追加 `--no-daemon -Dorg.gradle.jvmargs= --stacktrace` 再试，Gradle 仍需启动单次守护进程，并在 `ServerSocketChannel.open` 处因 `Operation not permitted` 失败。三次均未进入任务执行阶段。没有改动构建文件或绕过沙箱。

对每个新增文件执行 `git diff --no-index --check /dev/null <文件>` 静态空白检查；此项不等同于 Kotlin 编译或单元测试验收。

## 提交阻塞

已尝试 `git add` 指定的两个 engine 目录与本报告，失败信息：

```text
fatal: Unable to create '/root/workspace/memory-assistant/.git/worktrees/T3/index.lock': Read-only file system
```

worktree 的 `.git` 指向上述目录。未修改 Git 配置、未使用替代索引绕过限制，文件保留在工作区，尚无新提交。解除环境限制并成功验收后，应将上述白名单文件一起提交，建议中文提交信息为：

```text
实现 T3 对话引擎与日期提醒、引用校验及撤销测试

Co-Authored-By: Codex <noreply@openai.com>
```

## 契约限制、实现选择与风险

1. `RememberedItem` 无删除操作类型；任务卡撤销仅规定新增与取代的逆操作。因此 delete 调用 `deactivate`，不伪装成 remembered 新增项；删除记录的持久化撤销未实现。如需撤销删除，需要架构负责人补充契约。
2. 架构要求无有效引用且非拒答时「标记为未引用」，但 `MessageMeta` 无对应字段。此时保持 `citations=[]`、`noRecord=false`；UI 可从两者推断，未擅自添加字段。
3. `searchByKeyword` 只返回排序后的记忆，没有分数。在向量和重排均失败时，使用 `1 / 排名` 作为兜底分数并保留降级错误；它不是校准过的相关性分数。仅由事件并入、没有向量分数的候选使用 0，重排不可用时不会凭空通过默认拒答闸门。
4. 无法解析的事件时间保留事实记忆与「事件时间无法识别，请确认」警告，不创建事件；无效提醒时刻回退到默认 20:00。有效的全天事件按当地零点记录。
5. 数据接口没有跨记忆与消息的事务能力。逐步元数据持久化能保留已成功记录的变更，但不能保证进程在写入中途终止时跨存储原子性；多实例并发、撤销较旧的更新后又存在后续更新等场景仍需集成层明确策略。
6. 第一阶段调度器为 NoOp。本实现按任务卡调度新增事件并在撤销时取消；替换/软删除旧事件的实际提醒策略不在任务卡中，第二阶段需补齐旧事件提醒生命周期。
7. 未完成项是验收命令成功运行，以及代码、测试、报告的 Git 暂存与提交。尚未获得编译器与测试执行结果，也未做真实服务或设备联调。
