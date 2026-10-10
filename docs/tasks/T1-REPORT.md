# T1 数据层实现报告

## 状态

实现与测试代码已完成；**任务卡验收未通过，Git 提交也被环境阻塞**。尚未执行编译或单元测试，代码和本报告保留在 worktree 中，未暂存、未提交。未修改 domain 契约、构建脚本或其他任务目录，未增加依赖。

## 实现

- `data/db/`：Room version 1、`exportSchema=true`，四张表、DAO、索引与外键级联删除；工厂 `AppDatabase.build(context)`，数据库文件 `shiyi.db`。
- `RoomMemoryStore(db, clock)`：新增、取代、恢复、软删除、硬删除、置顶、编辑、版本历史、缺失向量查询、事件操作。全部写操作进入 `withTransaction`，取代继承旧记忆的置顶状态；历史按直接前驱到更旧前驱遍历并防止循环。
- `VectorCodec`：float32 小端编解码、点积、L2 归一化。拒绝非有限数值、无效字节长度与维度不一致；零向量保持为零。
- 向量检索：按 modelId 缓存 ID 数组和平铺 FloatArray，最小堆选 top-k，相同分数按 ID 升序。数据库共享 Mutex 与修订号，仓库写入和备份导入均使所有仓库实例的缓存失效。编辑内容会删除该记忆所有旧模型向量，再写入当前模型向量。
- 关键词检索：按 Unicode 码点生成去重二元字串与单字，用参数化 LIKE 召回，只返回 active 记忆；以命中二元字串数量排序，再以单字命中数、更新时间和 ID 解同分。空白、标点分隔词串；候选条件分批，避免 SQLite 参数数量上限。
- `RoomMessageStore(db, clock)` 与 `MessageMetaCodec`：使用 `ignoreUnknownKeys=true`、`encodeDefaults=false`；`recent(limit)` 取最近 N 条后按时间正序返回。
- `DataStoreSettingsRepository(context, cipher)`：Preferences DataStore 文件名 `settings`，设置完整往返，模型列表以换行连接；也提供 `(DataStore<Preferences>, Cipher)` 构造以便 JVM 测试。设置更新保留密文，空白 Key 清除，解密失败返回 null。
- `SecretBox : Cipher`：AndroidKeyStore 别名 `shiyi_secret_v1`，AES-256/GCM、128 位认证标签、Base64(iv + ciphertext)，IV 为 12 字节。读取密文时不重新生成丢失的密钥。
- `BackupCodec`、`BackupData` 及 DTO：JSON format=`shiyi-backup`、version=1；只包含导出时间、记忆、事件、消息及消息元数据，不包含 Key、设置或向量。未知版本提供中文异常；校验各表 ID 正值与唯一性、事件关联记忆存在性；历史引用允许指向已硬删除的记录。
- `BackupManager(db, codec)`：事务内生成一致的导出快照；解码和校验完成后，在单个事务中覆盖数据并保留原 ID，清空旧向量。导入返回所有导入记忆的数量（包含历史记忆）。调用方持有的输入输出流不由管理器关闭。

## 单元测试

已新增 15 个 JUnit 测试，覆盖：

- 向量往返、小端字节、点积、归一化、零向量与大数值、无效输入；top-k 顺序、同分、边界与独立全排序对照。
- 中文 bigram 打分、单字、标点、去重、大小写、补充平面汉字与 LIKE 转义。
- 备份完整往返、ID/历史/消息元数据保留、格式无密钥或向量、未知版本中文说明、未知字段、非法格式、重复或无效 ID 与孤立事件。
- MessageMeta 完整往返、省略默认值、忽略未知字段。
- 使用假 Cipher 与真实 Preferences DataStore 验证默认设置、更新、换行模型列表、Key 密文存储、设置与 Key 相互独立、解密失败返回 null、清除 Key。

**以上测试尚未运行，不能视为通过。**

## 验收与检查

执行任务卡原命令（首次及最终重试均失败）：

```text
flock /root/.gradle/shiyi-build.lock ./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
```

失败发生在 Gradle 初始化阶段：

```text
Could not determine a usable wildcard IP for this machine.
```

追加 `--stacktrace` 确认根因：

```text
java.net.SocketException: Operation not permitted (Socket creation failed)
  at java.net.NetworkInterface.getNetworkInterfaces(...)
  at org.gradle.internal.remote.internal.inet.InetAddresses.analyzeNetworkInterfaces(...)
  at org.gradle.cache.internal.locklistener.FileLockCommunicator.<init>(...)
```

另使用相同离线/互斥命令追加 `--no-daemon --stacktrace`，仍失败；单次 daemon 在 `ServerSocketChannel.open` 因 `Operation not permitted` 无法启动。当前沙箱禁止本地 socket，且不允许权限提升。未尝试绕过权限限制，未修改构建配置。

可完成的检查：

- 本地 Python SQLite 对实体对应表结构执行全部 23 条 DAO SQL 的 `EXPLAIN`：通过。
- SQLite 检查 LIKE 中文候选查询、删除记忆后的向量和事件级联删除：通过。
- 对全部新增文件逐个执行 `git diff --no-index --check /dev/null <文件>`，并检查修改路径白名单：通过。

SQLite 检查不替代 Room 编译期校验或 Android 实机测试。

提交步骤尝试执行：

```text
git add app/src/main/java/party/biatch/shiyi/data app/src/test/java/party/biatch/shiyi/data docs/tasks/T1-REPORT.md
```

Git 因元数据目录只读失败：

```text
fatal: Unable to create '/root/workspace/memory-assistant/.git/worktrees/T1/index.lock': Read-only file system
```

因此无法执行 commit。待环境恢复后，在验收通过并补入 Room schema 后，用中文提交信息提交代码和报告，提交信息末尾保留：

```text
Co-Authored-By: Codex <noreply@openai.com>
```

## 偏离、未完成与风险

- 无契约修改，无路径越界。环境导致无法完成验收、暂存与提交；实现留在 worktree 供审阅，不能认定任务已验收。
- `app/schemas/` 尚未生成；需在能启动 Gradle 的环境执行上述验收命令，由 Room KSP 自动导出并提交 version 1 schema。
- Room 编译、15 个 JVM 测试和 APK 构建结果未知；集成者必须继续执行验收。
- 按任务卡未编写依赖设备的 Room DAO JVM 测试；AndroidKeyStore 加密与 Room 事务/Flow 实际运行仍需设备验证。
- 应用装配保持集成者负责：用同一个 AppDatabase 实例构造两个仓库与 BackupManager；数据写入统一经仓库或 BackupManager，直接 DAO 写入不参与仓库缓存修订号机制。
- `eventsBetween` 采用闭区间 `[fromMillis, toMillis]`；单字或 bigram 零命中时的排序细节及 `recent` 正序行为在契约未规定处作了上述选择。
