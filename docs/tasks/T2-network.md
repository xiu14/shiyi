# T2 网络层：NEW API 对话 + 硅基流动向量 / 重排

## 可修改路径
- `app/src/main/java/party/biatch/shiyi/net/**`
- `app/src/test/java/party/biatch/shiyi/net/**`
- `docs/tasks/T2-REPORT.md`

## 要实现（接口见 `domain/Providers.kt`）
配置通过挂起函数注入，每次请求时读取，便于设置页修改后立即生效：
```kotlin
data class Endpoint(val baseUrl: String, val apiKey: String?)
typealias EndpointSource = suspend () -> Endpoint
```

1. `HttpClients`：共享一个 `OkHttpClient`（connect 15s、read 60s、write 30s）；流式请求用 `newBuilder().readTimeout(120s)`。
2. `normalizeBaseUrl(raw)`：去首尾空白和末尾 `/`；如果路径不以 `/v1` 结尾就补上 `/v1`。例：`https://api.example.com/` → `https://api.example.com/v1`；`https://api.siliconflow.cn/v1/` → `https://api.siliconflow.cn/v1`。
3. **`OpenAiChatProvider(endpoint: EndpointSource, client)` : ChatProvider**
   - `listModels`：`GET /models`，取 `data[].id`，去重后按字母排序。
   - `complete`：`POST /chat/completions`，`stream=false`；`jsonMode=true` 时带 `response_format: {"type":"json_object"}`。若返回 400 且错误信息里含 `response_format`，**去掉该字段重试一次**。返回 `choices[0].message.content`。
   - `stream`：`stream=true`，解析 SSE：逐行读取，只处理 `data:` 行，`[DONE]` 结束；取 `choices[0].delta.content`（忽略 `reasoning_content`、空字符串、没有 choices 的心跳块）。要能处理一行 JSON 被拆在多个网络包里的情况（按行缓冲）。用 `callbackFlow` 或 `flow { }` + `Dispatchers.IO`，取消协程时关闭 call。
4. **`SiliconFlowEmbeddingProvider(modelId, endpoint, client)` : EmbeddingProvider**
   - `POST /embeddings`，`encoding_format: "float"`，每批最多 16 条，按 `data[].index` 排序。
   - modelId 含 `4B` 或 `8B` 时带 `dimensions: 1024`；若返回维度仍大于 1024，就本地截断到前 1024 维。结果一律 L2 归一化。
   - `embedQuery` 加前缀：`"Instruct: Given a user's question, retrieve the user's personal memories that answer the question\nQuery: " + text`。`embedDocuments` 不加。
5. **`SiliconFlowRerankProvider(modelId, endpoint, client)` : RerankProvider**
   - `POST /rerank`，body `{model, query, documents, return_documents:false, top_n?}`；读取 `results[].index / relevance_score`，按分数降序返回。
6. **错误映射** → `ProviderException.Kind`：IOException/超时 → NETWORK；401/403 → AUTH；429 → RATE_LIMIT；5xx → SERVER；JSON 解析失败或缺字段 → BAD_RESPONSE；baseUrl 为空或 key 为空 → NOT_CONFIGURED（不发请求）。异常信息用中文且**绝不包含 Key**；可以带上服务端返回的错误信息前 200 个字符。非流式请求遇到 429/5xx 退避重试 1 次（500ms）。
7. JSON 一律用 kotlinx.serialization（`Json { ignoreUnknownKeys = true; explicitNulls = false }`）。

## 验收命令
```
flock /root/.gradle/shiyi-build.lock ./gradlew --offline :app:testDebugUnitTest :app:assembleDebug
```
用 `MockWebServer`（已在 testImplementation）覆盖：normalizeBaseUrl、models 解析、complete 的 response_format 降级重试、SSE 分包和心跳、401/429/5xx 映射、embedding 前缀与归一化与截断、rerank 排序、Authorization 头格式（`Bearer <key>`）、未配置时不发请求。

## 约束
- 不引入新依赖（OkHttp 4.12、kotlinx-serialization 1.7.3、coroutines 1.9）。
- 不改 `domain/`。
