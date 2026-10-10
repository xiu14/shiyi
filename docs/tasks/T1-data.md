# T1 数据层：Room、设置与密钥、备份

## 可修改路径
- `app/src/main/java/party/biatch/shiyi/data/**`
- `app/src/test/java/party/biatch/shiyi/data/**`
- `app/schemas/**`（Room 自动导出）
- `docs/tasks/T1-REPORT.md`

## 要实现
1. **Room**（`data/db/`）：`AppDatabase`（version 1，exportSchema=true）
   - `messages(id PK auto, role TEXT, content TEXT, createdAt INTEGER, metaJson TEXT)`
   - `memories(id PK auto, content, category TEXT(枚举名), createdAt, updatedAt, pinned, active, supersededBy NULL, sourceMessageId NULL)`，索引 `active`
   - `memory_vectors(memoryId, modelId, dim, vector BLOB)`，主键 `(memoryId, modelId)`，外键 → memories ON DELETE CASCADE
   - `events(id PK auto, memoryId FK CASCADE, title, location NULL, startAt, zoneId, allDay, remindAtCsv TEXT, status TEXT)`，索引 `startAt`
   - DAO 与实体放 `data/db/`；`fun build(context): AppDatabase` 工厂。
2. **`RoomMemoryStore : MemoryStore`**（`domain/Engine.kt`），构造 `(db: AppDatabase, clock: () -> Long = System::currentTimeMillis)`。
   - 向量编码：float32 小端字节；工具放 `data/VectorCodec.kt`（`encode/decode/dot/l2normalize`）。
   - `searchByVector`：取该 modelId 的全部 active 向量，在内存里点积（向量已归一化），取 top-k。用一个按 modelId 缓存的矩阵（`FloatArray` 平铺 + id 数组），任何写操作后失效；用 `Mutex` 保护。
   - `searchByKeyword`：中文没有分词，用查询的**二元字串（bigram）**加单字做 `LIKE` 候选，再按命中 bigram 数排序；纯工具函数单独可测。
   - `supersede` / `restore` / `hardDelete` / `deactivate` 语义见接口注释；所有写操作放 `withTransaction`。
   - `observeUpcomingEvents(from)`：status=UPCOMING 且 startAt ≥ from，按 startAt 升序。
3. **`RoomMessageStore : MessageStore`**：`metaJson` 用 kotlinx.serialization（`Json { ignoreUnknownKeys = true; encodeDefaults = false }`）。
4. **设置与密钥**（`data/settings/`）
   - `SecretBox`：AndroidKeyStore 生成 AES-256 密钥（别名 `shiyi_secret_v1`），`AES/GCM/NoPadding`，输出 `base64(iv ‖ ciphertext)`。
   - `DataStoreSettingsRepository : SettingsRepository`：Preferences DataStore（文件名 `settings`）。`chatModels` 用 `\n` 连接存储。Key 存的是 SecretBox 密文；解密失败返回 null（不要崩溃）。
   - 把 SecretBox 抽象成接口 `Cipher`（encrypt/decrypt String），便于 JVM 测试用假实现。
5. **备份**（`data/backup/`）
   - `BackupCodec`：纯函数，`encode(BackupData): String` / `decode(String): BackupData`，JSON 格式 `{ "format":"shiyi-backup", "version":1, "exportedAt":..., "memories":[...], "events":[...], "messages":[...] }`，**不含 Key 与向量**。未知版本抛出带中文说明的异常。
   - `BackupManager(db, codec)`：`export(out)`、`import(input): Int`（事务内清空并写入，保留原 id）。

## 验收命令
```
flock /root/.gradle/shiyi-build.lock ./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
```
单元测试至少覆盖：VectorCodec 往返与点积、top-k 排序、bigram 关键词打分、BackupCodec 往返与未知版本、MessageMeta JSON 往返。
（Room 需要设备才能测，DAO 本身不写 JVM 测试，但 SQL 要能通过 Room 编译期校验。）

## 约束
- 不引入新依赖（已有：Room 2.6.1、DataStore 1.1.1、kotlinx-serialization 1.7.3、coroutines）。
- 不改 `domain/`。需要的私有模型放在 `data/` 内。
