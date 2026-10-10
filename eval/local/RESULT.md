# 本地 ONNX 向量 + 重排评测结论（2026-10-10）

Codex 按 [TASK.md](TASK.md) 执行，在正式复算的最后阶段（社区 q4 向量 × q4 重排，已判定不采用）被中止，未生成 REPORT.md。
以下数字由 [summarize_exact.py](summarize_exact.py) 从已完成的正式分数 `reranker_*_exact_scores.json` 算出（Qdrant int8 向量各自召回 20 条，按召回顺序 4 条一批重排）。过程记录见 [notes.md](notes.md)。

## 结论：能替代硅基流动

推荐：向量 `Qdrant/Qwen3-Embedding-0.6B-onnx` 的 `onnx/model_quantized.onnx`；重排 `onnx-community/Qwen3-Reranker-0.6B-ONNX` 的 `onnx/model_q4.onnx`，官方默认指令。

| 配置 | Hit@1 | Recall@5 | 拒答 AUC | 平衡准确率（最佳阈值） |
|---|---|---|---|---|
| 在线 E0.6B → R0.6B | 0.980 | 0.990 | 0.926 | 0.928（0.433） |
| 本地 Qdrant int8 向量单独 | 0.959 | 0.983 | 0.838 | 0.815 |
| 本地 Qdrant int8 → R-q4 默认指令 | **0.980** | **0.990** | **0.932** | 0.897（0.188） |
| 本地 Qdrant int8 → R-q4 个人记忆指令 | 0.939 | 0.986 | 0.958 | 0.908（0.737） |
| 本地 Qdrant int8 → R-int8 默认指令 | 0.837 | 0.976 | 0.782 | 0.732 |

- 向量一致性：Qdrant int8 与在线向量逐条余弦均值 0.99960、最低 0.99940，已有在线向量可直接沿用，不必重算。社区 int8 / q4 向量均值约 0.861 / 0.940，不可混用。
- 阈值（R-q4 默认指令）：相关阈值建议 0.19；直接拒答阈值建议 0.002（沿用 0.02 会把「聚餐能给我倒杯酒吗？」分数 0.003 直接拒答）。按 App 现阈值 0.40 / 0.02：有答案问题标为相关 83.7%，无答案直接拒答 56.2%。
- R-int8 是动态量化，分数随同批其他候选变化（batch4 与逐条最大差 0.448），不采用；R-q4 最大差 0.020，阈值仍只适用于 4 条一批。

## 体积与性能（服务器 4 核 CPU，intra_op 4 线程）

| 模型 | 文件大小 | 加载 | 耗时（中位） | 加载后 RSS |
|---|---|---|---|---|
| Qdrant int8 向量 | 1121 MB | 3.8 s | 单句查询 1.4 s | 1.2 GiB |
| R-q4 重排 | 995 MB | 9.4 s | 20 条 batch4×5 11.3 s | 1.4 GiB |

天玑 9400 估算（未实测）：查询向量 0.7–3 s，20 条重排 5–20 s。重排是主要耗时，落地时只重排前 8–10 条。

## Android 落地要点

- onnxruntime ≥ 1.23（Qdrant int8 需要）；向量用最后一个 token 池化 + L2 归一化。
- 向量分词器会自动追加 `<|endoftext|>`（151643），不能漏也不能重复追加；不要用 `eos_token`（`<|im_end|>`）判断。
- 重排模板见 `common.py` 的 PREFIX / SUFFIX，yes=9693、no=2152，分数取两者 softmax 中的 yes。
- 首次需下载约 2.1 GB 模型。

## 手机实现的校准（calibrate_device.py）

App 实际做法：Qdrant int8 向量召回后只取前 10 条，用改造过的重排图 `model_q4_yesno.onnx`（[export_reranker.py](export_reranker.py)：lm_head 前只取最后一个位置，只输出 [no, yes]）逐条打分。

- 改造图与原 q4 图逐条打分最大差 2.8e-17；逐条打分与 4 条一批最大差 0.050。
- 65 题：Hit@1 0.980、Recall@5 0.983、拒答 AUC 0.932，与上表一致。
- 阈值：直接拒答 0.002（有答案题最低 top1 分 0.0028，无误拒），相关 0.15（有答案 91.8% 标为相关，无答案 87.5% 低于它）。
- 服务器每条 0.44 s（原图 0.52 s）；App 推理代码在 JVM 上实测：查询向量 1.0 s，重排 10 条 5.3 s。
- Kotlin 分词器与 Python tokenizers 在 27 条样本上逐 token 一致；JVM 上向量余弦 > 0.9999、重排分数差 < 1e-4（`LocalRuntimeTest`）。
