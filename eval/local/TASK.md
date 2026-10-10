# 任务：评估手机本地 ONNX 向量 + 重排能否替代硅基流动 API

## 背景
App「拾忆」目前用硅基流动在线的 `Qwen/Qwen3-Embedding-0.6B`（向量）+ `Qwen/Qwen3-Reranker-0.6B`（重排）。
硅基流动账号已没有余额（接口返回 402），**本任务不得调用硅基流动 API**。
想知道：把这两个模型的 ONNX 量化版放到手机上本地跑（Android + onnxruntime），效果能不能替代在线版。
目标手机：OPPO Find X8（天玑 9400，16GB 内存）。本服务器：4 核、8GB 内存（和其他服务共用，可用约 3–4GB）、磁盘剩 18GB。

## 已有材料（只读，不要修改）
- `eval/dataset.json`：80 条个人记忆 + 65 个问题（49 个有答案，`gold` 是正确记忆 id；16 个无答案，多数是近义干扰）。
- `eval/run_eval.py`：在线评测脚本，定义了指标（Hit@1、Recall@5、All@5、MRR、拒答 AUC、最佳阈值与平衡准确率）和查询指令前缀 `INSTRUCT`。
- `eval/cache/`：在线评测时缓存的接口响应（向量与重排结果），键是请求 payload 的 sha1，见 `run_eval.py` 里的 `cached()`。**在线基线的向量就从这里读**（用和 `run_eval.py` 完全相同的 payload 计算 key），不要发请求。
- `eval/results/report.md`、`results.json`：在线基线结果。关键基线：`Qwen3-Embedding-0.6B +instruct → Qwen3-Reranker-0.6B`：Hit@1 0.980、Recall@5 0.990、拒答 AUC 0.926、最佳阈值 0.433、平衡准确率 0.928；有答案问题 top1 重排分中位 0.997，无答案中位 0.036。App 当前阈值：相关 ≥ 0.40，低于 0.02 直接拒答。
- `eval/README.md`：在线评测结论。

## 要做的事
所有新文件放在 `eval/local/`（脚本、虚拟环境 `eval/local/.venv`、模型缓存 `eval/local/models`、结果）。把 `HF_HOME` 设到 `eval/local/models`。

1. **准备模型**（优先这两个仓库，下载不了时试 `HF_ENDPOINT=https://hf-mirror.com` 或 ModelScope）：
   - 向量：`Qdrant/Qwen3-Embedding-0.6B-onnx`（int8 `onnx/model_quantized.onnx` 需要 onnxruntime ≥ 1.23）；如果有 4-bit 或其他 int8 版本也一起测。
   - 重排：`onnx-community/Qwen3-Reranker-0.6B-ONNX`（int8 `onnx/model_quantized.onnx`，以及 4-bit 版本）。
   - 记录每个模型文件的大小。
2. **严格按官方用法推理**（以 `Qwen/Qwen3-Embedding-0.6B`、`Qwen/Qwen3-Reranker-0.6B` 的模型卡为准，写清楚你采用的做法）：
   - 向量：最后一个 token 池化（注意 padding 方向）、L2 归一化；查询加和 `run_eval.py` 相同的 `Instruct: ...\nQuery: ` 前缀，文档不加；按模型卡确认是否需要在末尾追加结束符。
   - 重排：官方的 system / prefix / suffix 模板，打分 = 最后位置上 "yes" 与 "no" 两个 token 的 softmax 概率中 "yes" 的值。instruction 用官方默认值，再试一个针对个人记忆的版本（英文），对比哪个更好。
3. **评测**（指标和 `run_eval.py` 一致，用同样的 65 个问题）：
   - 本地向量单独；本地向量 → 本地重排（召回 20 取前 5）；各量化版本组合。
   - **向量一致性**：本地向量 vs 缓存的在线向量（80 条记忆 + 65 条查询）逐条余弦，给出均值 / 最小值。判断两者能否混用（即手机上已有的在线向量不重算能否直接用本地查询向量检索）。
   - **阈值重新校准**：给出本地重排下的建议 `relevanceThreshold` 和 `rejectThreshold`，以及按 App 当前阈值（0.40 / 0.02）时的召回率、拒答率。
   - 列出本地方案判错的问题（问题、top1 记忆、分数），并和在线基线比较。
4. **性能**（服务器 CPU，限制 `intra_op_num_threads=4`）：单句查询向量耗时、20 条候选重排耗时（单条循环与批处理都测）、模型加载后进程内存峰值（RSS）。基于这些数字粗估天玑 9400 上的耗时，并写明是估算。
5. **结论报告** `eval/local/REPORT.md`（中文，面向项目负责人）：开头直接给结论——**能否替代硅基流动**（能 / 有条件能 / 不能），推荐的模型与量化版本、阈值；然后是对比表格、判错样例、性能与体积、Android 落地需要注意的点（onnxruntime 版本、分词器、模型下载体积）、风险。

## 约束
- 不调用硅基流动或任何付费 API；不修改 `app/` 和 `eval/` 下已有文件，只在 `eval/local/` 里新增。
- 内存紧张：一次只加载必要的模型，评测按顺序跑，结束释放。
- 不要 git commit（`.git` 在沙箱中只读）。
- 过程中遇到的问题（下载失败、版本不兼容、和官方实现不一致的地方）如实写进报告。
