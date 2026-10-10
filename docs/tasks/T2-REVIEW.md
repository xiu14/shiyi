# T2 审阅意见（第 1 轮）

Claude 在沙箱外跑了验收命令：31 个测试里 25 个失败。业务代码整体质量很好，下面按优先级列出。

## 必须修改

1. **测试互相干扰（25 个失败的原因）**：`ProvidersTest.tearDown()` 调用了 `client.dispatcher.executorService.shutdown()`，而 `client` 是 `HttpClients.client.newBuilder().build()` 建出来的，**和全局单例共用同一个 Dispatcher 与 ConnectionPool**。第一个测试结束后共享线程池就被关掉了，后面的测试全部报 `java.io.InterruptedIOException: executor rejected`（被映射成 NETWORK）。
   修法：每个测试用独立的 `Dispatcher()` 和 `ConnectionPool()`（例如 `HttpClients.client.newBuilder().dispatcher(Dispatcher()).connectionPool(ConnectionPool()).build()`），tearDown 只关自己的。

2. **流式响应里的错误块**：NEW API 有时 HTTP 200 开流后，在 SSE 里发 `data: {"error":{"message":"...","type":"..."}}`。现在没有 `choices` 就 `continue`，结果是静默返回空回答。改为：块里有 `error` 字段就抛 `ProviderException(SERVER, "模型服务出错：<message 前 200 字，隐去 Key>")`。

3. **非 SSE 的流式响应**：个别渠道会忽略 `stream=true`，直接返回普通 JSON（`Content-Type: application/json`）。这种情况把整段解析成非流式响应，`emit` 一次 `choices[0].message.content`。

4. **HTTP 402**：实测 `ds/deepseek-v4-pro` 返回 `402 Insufficient Balance`。映射为 `AUTH`，文案「余额不足或额度已用完」，后面照常附服务端信息。

## 建议修改

5. `stream()` 里的 `emit` 被包在 `providerOperation` 的 try/catch 里，下游收集者抛出的异常（例如 IllegalArgumentException）会被误转成 BAD_RESPONSE，违反 Flow 的异常透明性。把「读取并解析」和「emit」分开：只对读取和解析做异常映射。

## 补充测试

- 对第 2、3、4 条各补一个 MockWebServer 用例。
- 修完后全量验收命令必须真正跑通：`flock /root/.gradle/shiyi-build.lock ./gradlew --offline :app:testDebugUnitTest :app:assembleDebug`。
