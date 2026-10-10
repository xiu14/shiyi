# T2 网络层实现报告

## 状态

实现与测试源码已完成；**验收未通过、尚未提交**，两项均被执行环境阻塞。不能将本任务标记为已验收。

## 实现内容

- `HttpClients.kt`：共享 OkHttp 客户端（连接 15 秒、读取 60 秒、写入 30 秒），流式客户端共享连接池与 dispatcher，读取超时 120 秒；提供 `Endpoint`、挂起配置源与 base URL 规范化。
- `ProviderHttp.kt`：每次 HTTP 请求（包括重试与分批）读取最新配置；设置 Bearer 认证；非流式 429/5xx 等待 500ms 后重试一次；统一中文异常映射、服务端错误截取与密钥脱敏；协程取消时取消 call，并关闭 response。
- `OpenAiChatProvider.kt`：模型列表去重排序；普通补全与 JSON 模式，400 明确指出 `response_format` 不支持时降级一次；SSE 按完整 UTF-8 行解析，跳过心跳、推理与空增量，处理 `[DONE]` 和 EOF。
- `SiliconFlowEmbeddingProvider.kt`：文档按最多 16 条分批、按 index 恢复顺序；查询加指定前缀；4B/8B 请求 1024 维并在必要时先截断，再做 L2 归一化，输出 FloatArray。
- `SiliconFlowRerankProvider.kt`：发送 query/documents、`return_documents=false` 与可选 top_n，读取 index/score 并按分数降序返回。
- `ProvidersTest.kt`：写入 31 个 JUnit/MockWebServer 测试，覆盖任务卡指定协议，以及动态配置、失败重试上限、异常字段、空输入和取消场景。

## 测试覆盖（源码已写，未运行）

- URL 规范化及子路径/查询参数；共享客户端超时和连接池。
- models 解析、排序去重、Authorization 格式；complete 请求字段与 response_format 降级、最多一次降级。
- SSE 单字节分包、UTF-8、心跳、reasoning_content、空内容、DONE、EOF、非法 JSON、流式不重试。
- 401/403、429、5xx、超时、JSON/缺字段的错误映射；错误内容截取与密钥脱敏。
- 未配置不发请求；每次请求/重试读取最新配置。
- embedding 查询前缀、文档原文、分批、index 排序、L2 归一化、4B/8B 截断与维度请求。
- rerank 排序、可选 top_n、无效结果；流式读取中与非流式等响应头时取消 call。

## 验收与阻塞

已执行任务卡原定命令：

```sh
flock /root/.gradle/shiyi-build.lock ./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
```

退出码 1，在编译和单元测试启动前失败：`Could not determine a usable wildcard IP for this machine.`

使用同一命令加 `--stacktrace` 确认根因：`java.net.SocketException: Operation not permitted (Socket creation failed)`，发生于 `NetworkInterface.getNetworkInterfaces` / Gradle 文件锁通信初始化。再尝试同一离线、加锁命令加 `--no-daemon`，单次 daemon 同样在创建本地监听 socket 时失败。当前沙箱禁止本地 socket，Gradle 和 MockWebServer 均无法正常运行。未改构建脚本、未下载依赖、未绕过沙箱。

尝试暂存实现与测试：

```sh
git add app/src/main/java/party/biatch/shiyi/net app/src/test/java/party/biatch/shiyi/net
```

失败：`fatal: Unable to create '/root/workspace/memory-assistant/.git/worktrees/T2/index.lock': Read-only file system`。报告写入后再次尝试将上述目录和本报告一起暂存、提交，仍无法创建该锁文件。尚无提交产生。

静态检查：所有新增文件的 `git diff --no-index --check` 无空白错误；新增文件路径均在任务卡白名单内。该检查不能替代 Kotlin 编译与测试。

## 偏离、未完成与风险

- 无契约偏离，未修改 domain、构建脚本或其他任务目录，无新增依赖。
- 零向量、空向量、缺失/重复/越界 embedding index 与非法 rerank index/分数拒绝为 BAD_RESPONSE；空文档集合直接返回空结果，不发请求。
- 未完成：在允许本地 socket 的环境中跑通验收命令；在 worktree Git 元数据可写时提交实现、测试与本报告。源码尚未编译，31 个测试的运行结果尚未验证，也没有可供验收的 APK 构建结果。
- 待提交中文信息建议：`实现 T2 网络层与协议测试并记录验收阻塞`，末行必须保留 `Co-Authored-By: Codex <noreply@openai.com>`。
- AppContainer 注入和真实服务联调属于集成阶段，不在本任务可修改范围内。
