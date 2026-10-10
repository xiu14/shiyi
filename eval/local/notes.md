# 评测过程记录

- 仅访问公开的 Hugging Face 文件/元数据和官方文档；不导入会读取密钥并包含请求代码的 `eval/run_eval.py`。
- `common.py` 通过 AST 仅提取原脚本的纯 `metrics()` 函数；缓存读取严格复制 payload、16 条分批、JSON 序列化方式和 SHA1 键。
- 系统 `python` 不存在，使用 Python 3.12 的 `python3`；虚拟环境为本目录 `.venv`。
- 官方与转换仓库的向量分词结果对全部 145 条输入完全一致。分词器默认会自动添加 `<|endoftext|>`（151643），虽然 `eos_token` 配置名称为 `<|im_end|>`（151645）。不要用后者判断前者是否已经追加。未手动追加任何结束符。
- 官方与转换仓库的重排分词结果、prefix 和 suffix 完全一致；yes=9693，no=2152。
- 向量评测逐条推理。初轮重排每批4条，先对三个本地向量版本与在线向量各自 top20 的并集打分（每个问题 23–31 条，共 1764 对）；初轮结果保存为 results_union.json。
- 性能实测单条循环与 batch4 的分数最大差：int8 0.447624，q4 0.019820。为了符合真实两阶段管线，正式评测改为每个本地向量版本各自的 top20，按原召回顺序分4条×5批，分别推理两种指令；仅复用 query、instruction 与整批候选集合完全相同的初轮缓存。
- 批内文档交换顺序与相同批次重新加载已实测检查，差值要求小于1e-5。正式缓存为 reranker_*_exact_scores.json，REPORT.md 和 results.json 的正式表只用这些结果；阈值不适用于其他 batch 策略。
- 仓库模型卡称重排图已融合 `GroupQueryAttention`，本次固定 revision 的两个实际文件都没有这个节点。int8 是 `DynamicQuantizeLinear` / `MatMulInteger`，q4 是 `MatMulNBits`，attention 保留为标准节点。推理以实际图为准，未修改图。
- 每次仅一个 ORT 模型进程，CPU EP，intra_op_num_threads=4、inter_op_num_threads=1、ORT_SEQUENTIAL、ORT_ENABLE_ALL；进程结束释放模型。
- ORT 出现无法持久化 telemetry device ID 的警告，推理正常；Transformers 提示没有 PyTorch，本次只用其分词器，不需要加载 PyTorch。
- 已有 eval 文件通过 SHA256 校验保持不变；不修改 App，不 git commit。
