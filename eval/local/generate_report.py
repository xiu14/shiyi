"""Generate tables and exhaustive errors from measured artifacts."""
from common import *
from datetime import datetime
from zoneinfo import ZoneInfo

LABELS={'online_embedding':'在线 E0.6B +instruct','online':'在线 E0.6B → R0.6B','qdrant_int8':'E-Qdrant-int8','community_int8':'E-community-int8','community_q4':'E-community-q4','reranker_int8':'R-int8','reranker_q4':'R-q4','default':'默认指令','personal':'个人记忆指令'}
def label(s):
    for a,b in LABELS.items():s=s.replace(a,b)
    return s
def table(headers, rows):
    def esc(x):return str(x).replace('|','\\|').replace('\n',' ')
    return '\n'.join(['| '+' | '.join(headers)+' |','|'+'---|'*len(headers)]+['| '+' | '.join(esc(x) for x in row)+' |' for row in rows])
def f(x,n=3):return f'{x:.{n}f}'
def pct(x):return f'{x*100:.1f}%'
def mib(x):return f'{x/1024**2:.1f}'
def peak(p):return max(p['rss_peak_bytes'],p.get('rss_peak_after_load_sampled_bytes',0),p.get('rss_current_bytes',0))
def main():
    results=json.loads((HERE/'results.json').read_text())
    assert results['scoring_mode']=='actual_recall20_batch4', 'Finish exact_rerank before generating the final report.'
    cons=json.loads((HERE/'vector_consistency.json').read_text())
    manifest=json.loads((HERE/'model_manifest.json').read_text())
    rows=results['rows']; thresholds=results['thresholds']
    # Prefer online-vector compatibility when selecting a deployable fallback.
    candidates=[r for r in rows if r['configuration'].startswith('qdrant_int8 →')]
    online=rows[0]
    # The dataset is coarse: one positive + one negative classification error
    # changes balanced accuracy by ~0.04145. This is an engineering tolerance,
    # not a statistical claim of equivalence.
    bal_floor=online['平衡准确率']-(1/49+1/16)/2
    qualified_candidates=[r for r in candidates if r['Hit@1']>=online['Hit@1']-1/49-1e-9 and r['平衡准确率']>=bal_floor-1e-9]
    best=max(qualified_candidates or candidates,key=lambda r:(r['平衡准确率'],r['Hit@1'],r['拒答AUC']))
    name=best['configuration']; th=thresholds[name]
    relevance=th['suggested_relevance']['threshold']; reject=th['suggested_reject']['threshold']
    qualified=best['Hit@1']>=online['Hit@1']-1/49-1e-9 and best['平衡准确率']>=bal_floor-1e-9
    verdict='有条件能' if qualified else '不能'
    rr='reranker_q4' if 'reranker_q4' in name else 'reranker_int8'
    ins='personal' if name.endswith('personal') else 'default'
    rr_perf=json.loads((HERE/(rr+'_perf.json')).read_text())
    emb_perf=json.loads((HERE/'qdrant_int8_perf.json').read_text())
    bench_key='personal_batch4x5' if ins=='personal' and 'personal_batch4x5' in rr_perf else 'batch4x5'
    total_s=(emb_perf['single_query']['median_ms']+rr_perf[bench_key]['median_ms'])/1000
    compare_default=next(r for r in rows if r['configuration']==f'qdrant_int8 → {rr} / default')
    compare_personal=next(r for r in rows if r['configuration']==f'qdrant_int8 → {rr} / personal')
    lines=[f'**结论：{verdict}。**', '',
           (f'在这 65 个问题上，推荐候选为 **{label(name)}**，Hit@1={best["Hit@1"]:.3f}、Recall@5={best["Recall@5"]:.3f}、拒答 AUC={best["拒答AUC"]:.3f}、最佳平衡准确率={best["平衡准确率"]:.3f}。'
            + ('检索质量接近在线基线；正式替换仍以 Find X8 的 ARM64 兼容性、耗时和热稳定性实测通过为条件。' if qualified else '指定量化方案尚不能视作在线向量与重排的等价替代；以下推荐仅作为必须离线时的候选，不建议直接替换当前线上检索闸门。')),
           f'向量推荐 Qdrant 的 `onnx/model_quantized.onnx`（仅权重 int8，1024 维），其与在线缓存的逐条余弦均值 0.999602、最低 0.999402，本数据集上可保留已有在线记忆向量。重排候选为 onnx-community 的 `{VARIANTS[rr][1]}`，采用{LABELS[ins]}。',
           f'样本内校准建议：`relevanceThreshold={relevance:.8g}`，`rejectThreshold={reject:.8g}`（严格小于 reject 才直接拒答）。阈值仅适用于本报告模板与批处理方式，必须在独立问题集重新验证。', '',
           f'建议相关阈值下，有答案问题通过 {th["suggested_relevance"]["positive_pass"]}/49，无答案问题被标为低相关 {th["suggested_relevance"]["negative_reject"]}/16；建议直接拒答阈值下，有答案通过 {th["suggested_reject"]["positive_pass"]}/49、无答案直接挡住 {th["suggested_reject"]["negative_reject"]}/16。通过只代表分数过线，不保证答案正确。', '',
           f'性能是另一个条件：该组合热态“单句向量+20条重排”在服务器约 **{total_s:.2f} 秒**；Find X8 CPU 仅粗估 **{total_s*.5:.1f}–{total_s*2:.1f} 秒**，不是手机实测。'+('本方案需要接受这个响应成本，或后续通过实际图优化与真机验证降低它；本报告没有证明手机会快于 API。' if qualified else '此速度与精度结果共同限制直接替换；本报告没有证明手机会快于 API。'), '',
           f'评测始于 2026-10-10；报告生成于 {datetime.now(ZoneInfo("Asia/Taipei")).isoformat(timespec="seconds")}。数据为 80 条合成个人记忆、65 个原始问题（49 个有答案、16 个无答案），没有查询改写或 SQL 日程补充。本任务评估向量与重排，未评估回答模型。所有在线基线来自既有缓存，未调用硅基流动或付费推理 API。', '',
           '## 效果对比', '',
           'E 为 Qwen3-Embedding-0.6B，R 为 Qwen3-Reranker-0.6B。向量查询均带原脚本的个人记忆 instruct 前缀，文档不带前缀；重排 Query 字段使用原始问题，另在 Instruct 字段分别传入默认或个人记忆指令。向量召回 20 条，再重排取前 5。', '',
           table(['配置','Hit@1','Recall@5','All@5','MRR','拒答 AUC','最佳相关阈值','平衡准确率'],[[label(r['configuration'])]+[f(r[k]) for k in ['Hit@1','Recall@5','All@5','MRR','拒答AUC','最佳阈值','平衡准确率']] for r in rows]), '',
           'Hit@1、Recall@5、All@5、MRR 只统计 49 个有答案问题；Recall@5 对每个问题按命中的 gold 比例取平均。AUC 严格复用原脚本 `P(正例 top1 > 负例 top1)`，同分不计半分；最佳阈值在全部观测分数中按平衡准确率选取，分数等于阈值视为通过。指标由原脚本纯函数的 AST 提取执行，未导入其网络或密钥代码。', '',
           '默认指令与个人记忆指令的作用必须和量化版本一起看。工程判断先要求 Hit@1 相对基线最多少 1 个正确问题、最佳平衡准确率下降不超过额外错判一个正例及一个负例的量级（约0.0415）；满足时按平衡准确率、Hit@1、AUC 的顺序选兼容历史向量的候选，不满足时只选最好的离线退路。这是本报告的工程判断，不是统计等价检验，也不代表跨数据集最优。完整正负例分数中位数如下。', '',
           f'对于推荐的 {LABELS[rr]}，默认指令的 Hit@1 / AUC / 最佳平衡准确率为 {compare_default["Hit@1"]:.3f} / {compare_default["拒答AUC"]:.3f} / {compare_default["平衡准确率"]:.3f}；个人记忆指令为 {compare_personal["Hit@1"]:.3f} / {compare_personal["拒答AUC"]:.3f} / {compare_personal["平衡准确率"]:.3f}。综合检索正确性与拒答能力，推荐{LABELS[ins]}；更强的语义约束并不保证排名更好。', '',
           '本次重排 int8 的速度优势伴随明显的检索损失，正式组合的数值见上表；其动态量化还对 batch 分组敏感，循环与 batch4 的单对最大分差达到 0.447624。q4 的对应最大分差为 0.019820，同样需要固定推理方式，但在推荐组合中检索排名更接近在线缓存。量化名称和文件大小本身不足以判断哪版适合替代。', '',
           table(['配置','有答案 top1 中位','无答案 top1 中位','最优阈值召回率','最优阈值拒答率'],[[label(r['configuration']),f(r['正例top1分(中位)'],6),f(r['负例top1分(中位)'],6),pct(r['阈值下召回']),pct(r['阈值下拒答'])] for r in rows if '→' in r['configuration'] or r['configuration']=='online']), '',
           '## 在线向量能否继续用', '',
           table(['本地向量','145 条余弦均值 / 最低','记忆均值 / 最低','查询均值 / 最低','混用 Hit@1','混用 Recall@5','混用 top1 与在线一致率'],[[label(v),f(c['all_mean'],6)+' / '+f(c['all_min'],6),f(c['memories_mean'],6)+' / '+f(c['memories_min'],6),f(c['queries_mean'],6)+' / '+f(c['queries_min'],6),f(c['mixed_metrics']['Hit@1']),f(c['mixed_metrics']['Recall@5']),pct(c['mixed_top1_agreement_with_online'])] for v,c in cons.items()]), '',
           '混用指“本地查询向量 × 缓存在线记忆向量”，两端均 L2 归一化。E-Qdrant-int8 的 65 个问题 top1 与在线纯向量检索全部一致，混用 Recall@20=1.000；可在本模型、维度、指令与分词保持一致时渐进迁移，无需立即重算这批在线向量。真实的大库及接近并列的候选仍可能换序，不能推断所有历史向量完全互换。社区 int8 与 q4 的漂移明显，混用 top1 下降，若选择它们应重建全库向量并按模型版本隔离索引。', '',
           '## 阈值重新校准', '',
           '这里的“召回率”是有答案问题的 top1 分数通过阈值的比例，和 Recall@5 不同；“拒答率”是无答案问题低于阈值的比例。App 0.40 标为相关、0.02 以下才不调用回答模型；中间区间仍会交给回答模型，因此不能把 0.40 的拒答率当成实际直接拒答率。', '',
           table(['配置','当前 0.40 召回 / 拒答','当前 0.02 召回 / 拒答','建议相关阈值','建议相关召回 / 拒答','建议直接拒答阈值','建议直接拒答召回 / 拒答'],[[label(r['configuration']),pct(thresholds[r['configuration']]['current_relevance']['recall'])+' / '+pct(thresholds[r['configuration']]['current_relevance']['rejection']),pct(thresholds[r['configuration']]['current_reject']['recall'])+' / '+pct(thresholds[r['configuration']]['current_reject']['rejection']),f(thresholds[r['configuration']]['suggested_relevance']['threshold'],8),pct(thresholds[r['configuration']]['suggested_relevance']['recall'])+' / '+pct(thresholds[r['configuration']]['suggested_relevance']['rejection']),f(thresholds[r['configuration']]['suggested_reject']['threshold'],8),pct(thresholds[r['configuration']]['suggested_reject']['recall'])+' / '+pct(thresholds[r['configuration']]['suggested_reject']['rejection'])] for r in rows if '→' in r['configuration'] or r['configuration']=='online']), '',
           '效果表“最佳阈值”是在全部观测分数中最大化平衡准确率的精确值；这里的建议相关阈值则从当前 App 滑块可设的 0.10–0.90、步长0.05中选最佳平衡准确率，同分优先提高正例通过率。直接拒答阈值选择“样本内直接挡住最多 1/49 个有答案问题”时可用的最高观测正例阈值，限制不超过建议相关阈值，再向下取两位有效数字（top1通过率至少 48/49）。这是明确的工程取舍，不保证转给回答模型的记忆正确或覆盖全部 gold，不能用于要求零漏答的场景。rejectThreshold 当前未暴露在该滑块，需要后续接入本地检索时写入设置，本任务未改 App。每种配置的完整阈值曲线在 `results.json` 中。校准与评测用同一小样本，指标有乐观偏差，不能把这些概率当成统计置信度。', '',
           'App 还会逐条过滤候选再取 5 条，因此即使 top1 通过，低分的其他正确记忆仍可能被过滤。此处“直接拒答”只模拟无 SQL 补充事件的检索分支。', '',
           f'推荐组合按建议直接拒答阈值逐条过滤后的 gold Recall@5 为 {results["app_filtered"][name]["suggested_reject"]["gold_Recall@5"]:.3f}；在线基线按当前 reject=0.02 过滤后的对应指标为 {results["app_filtered"]["online"]["current_reject"]["gold_Recall@5"]:.3f}。两者均应与未过滤的检索 Recall@5 分开判断。', '',
           table(['配置','当前 reject=0.02 过滤后 gold Recall@5','建议 reject 过滤后 gold Recall@5','建议相关阈值下 gold Recall@5'],[[label(r['configuration']),f(results['app_filtered'][r['configuration']]['current_reject']['gold_Recall@5']),f(results['app_filtered'][r['configuration']]['suggested_reject']['gold_Recall@5']),f(results['app_filtered'][r['configuration']]['suggested_relevance']['gold_Recall@5'])] for r in rows if '→' in r['configuration'] or r['configuration']=='online']), '',
           '## 判错问题与在线比较', '',
           f'以下列出推荐候选 **{label(name)}** 的全部错误：包括 top1 错误、top5 漏 gold、建议相关阈值下的漏答/误相关、建议直接拒答的漏答。无答案问题不以“top1 存在”本身判错，而以是否超过相关阈值判错。所有其他量化组合的完整错误表见 [ERRORS.md](ERRORS.md)，逐题 top20 与原始分数见 [results.json](results.json)。', '',
           table(['问题 / gold','错误','本地 top1 记忆','本地分数','在线 top1 / 分数'],[[e['question']+' / '+','.join(e['gold']), '；'.join(e['issues']),e['top1'][0]+'：'+e['memory'],f(e['top1'][1],8),e['online_top1'][0]+' / '+f(e['online_top1'][1],8)] for e in results['errors'][name]]), '',
           '该数据集中的“奶奶/外婆”“爸爸/妈妈”“绝育/疫苗”是刻意构造的近义干扰。在线基线也不等于真值，尤其不能根据高重排分数推断一个未记录的事实。日程查询与隐含意图问题的处理需要在 App 层补充；本评测不提前应用这些修正。', '',
           '## 官方推理做法与实现核对', '',
           '向量：采用 [Qwen 官方模型卡](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B) 的 Transformers 路径，左侧 padding，取最后一个有效 token 的隐状态，再做 L2 归一化；查询前缀严格为原脚本的 `Instruct: ...\\nQuery: `，保留冒号后空格，文档不加前缀。最大长度 8192，本数据实际仅 6–38 tokens，无截断。分词器默认 `add_special_tokens=True` 会在末尾自动追加 **`<|endoftext|>` / 151643**；不额外追加。注意 `eos_token` 配置的 `<|im_end|>` / 151645 不是此处池化的结束 token。两个转换仓库与官方分词器的全部 145 条输入 token IDs 完全一致。', '',
           '重排：采用 [Qwen 官方模型卡](https://huggingface.co/Qwen/Qwen3-Reranker-0.6B) 的 Transformers 示例，按 prefix + body + suffix 逐段编码、拼接。system 要求根据 Query、Instruct 判断 Document，只回答 yes/no；body 使用 `<Instruct>:`、`<Query>:`、`<Document>:`，各字段之间一个换行；suffix 包含 assistant 和空的 think 块，末尾精确保留两个换行。左侧 padding，位置编号按 attention_mask 累积有效长度，空 KV-cache 的 shape 为 `[batch,8,0,128]`。', '',
           '在最后位置取 `yes=9693` 和 `no=2152` 的两个 logits，减去两者最大值后做 softmax，取 yes 概率；没有对全词表取 softmax，也没有用生成文本或分类器近似。默认英文 instruction 与官方一致；个人记忆 instruction 为本次编写：', '',
           '默认：`'+DEFAULT+'`。', '',
           '> '+PERSONAL, '',
           '向量查询指令：`'+INSTRUCT+'`。重排 prefix/body/suffix 的精确 Python 字符串如下，`\\n` 表示换行：', '',
           '```python\nprefix = '+repr(PREFIX)+'\nbody = f"<Instruct>: {instruction}\\n<Query>: {query}\\n<Document>: {document}"\nsuffix = '+repr(SUFFIX)+'\n```', '',
           '精确模板与推理代码见 [common.py](common.py) 和 [worker.py](worker.py)，两种重排指令及向量分词核对见 [audit.json](audit.json)，Android 可逐项比对的输入与 token IDs 见 [tokenizer_fixtures.json](tokenizer_fixtures.json)。重排没有自动添加向量模型的 endoftext。没有改 ONNX 图、没有裁剪 logits head、没有生成额外 token。', '',
           '初轮为减少 CPU 计算，对各向量版本候选 top20 的并集打分（23–31 条，共 1764 对）；性能测试发现 int8 单条与 batch 分数差异较大，因此正式结果改为**每个向量版本各自按召回分数排序的 20 条，每批4条×5批**进行重排，没有让额外候选影响正式打分。只有 query、instruction 和完整4条 batch 集合一致的缓存才复用；已另测批内交换顺序与重新加载的分数差异小于 1e-5。', '',
           '正式结果覆盖 3 种向量 × 2 种重排 × 2 种指令 × 65 个问题 × 20 条。不同向量召回即使包含相同文档，动态 int8 也可能因分组不同产生不同分数；每种组合必须分别校准。阈值不能移到逐条推理、不同长度分桶或其他 batch size。正式缓存为 `reranker_*_exact_scores.json`，初轮并集缓存保留便于核对；本报告表格只采用正式缓存。', '',
           '## 性能、RSS 与模型体积', '',
           '服务器为共享的 4 vCPU Intel Xeon Cascadelake、约 8 GB 总内存。测试使用 CPUExecutionProvider、ORT 1.31.0、intra_op_num_threads=4、inter_op_num_threads=1、顺序执行；每次仅加载一个模型，每轮独立进程退出释放内存。单句查询向量热态重复 5 次，20 条重排各路径预热后重复 3 次，以中位数报告；耗时包含分词、输入组装、ORT 推理与打分。加载时间单列，仅计 ORT session 创建，不含此前的 tokenizer 初始化或首次下载。', '',
           f'若两模型均从未加载，推荐组合的 ORT 加载时间加热态计算时间在服务器简单相加约 {(emb_perf["load_ms"]+rr_perf["load_ms"])/1000+total_s:.2f} 秒，尚未计分词器初始化与其他 App 开销。若为节省内存而每次卸载、再加载，会反复支付这项成本；手机的闪存读取和初始化不能直接套用 CPU 热态估算倍率。', '',
           'RSS 是整个 Python 进程的内存，不是 ONNX 文件大小。总峰值取 ru_maxrss、当前 RSS 与加载后采样峰值的最大观测值，包含加载阶段临时副本；加载后峰值为 20ms 采样（有则报告），实际短时峰值可能略高。模型尺寸为实际下载字节数，MB 使用十进制、MiB 使用二进制。', '',
           table(['模型 / 文件','实际 bytes','MB','MiB'],[[label(v)+' / '+filename,manifest[repo]['files']['onnx/'+filename]['bytes'],f(manifest[repo]['files']['onnx/'+filename]['bytes']/1e6,1),mib(manifest[repo]['files']['onnx/'+filename]['bytes'])] for v,(repo,filename) in VARIANTS.items()]), '',
           table(['向量版本','加载 s','单句查询 ms（中位）','加载后 RSS MiB','进程总峰值 MiB','左右长度混批 vs 单条余弦'],[[label(v),f(p['load_ms']/1000),f(p['single_query']['median_ms'],1),mib(p['rss_loaded_bytes']),mib(peak(p)),', '.join(f(x,6) for x in p['batch_vs_single_cosines'])] for v in ['qdrant_int8','community_int8','community_q4'] for p in [json.loads((HERE/(v+'_perf.json')).read_text())]]), '',
           table(['重排版本','加载 s','20 条循环 s','每批4条×5批 s','加载后 RSS MiB','进程总峰值 MiB','循环与 batch4 分数最大差'],[[label(v),f(p['load_ms']/1000),f(p['loop20']['median_ms']/1000),f(p['batch4x5']['median_ms']/1000),mib(p['rss_loaded_bytes']),mib(peak(p)),f(p['loop_vs_batch4_max_abs_diff'],8)] for v in ['reranker_int8','reranker_q4'] for p in [json.loads((HERE/(v+'_perf.json')).read_text())]]), '',
           '20 条性能查询为“我对什么过敏来着？”，候选为该问题固定并集前 20 条；两种模型使用同一组候选，上表为默认指令。向量性能也使用第一个问题及其 instruct（31 tokens），没有把整个问题集均值当成单句耗时。一次完整 batch20 的执行情况与额外内存估算如下。', '',
           table(['重排版本','batch20','仅 full logits 内存估算 MiB','加载后采样峰值 MiB'],[[label(v),f(p['batch20']['median_ms']/1000)+' s' if 'batch20' in p else p.get('batch20_skipped_reason','未测'),mib(p['batch20_estimated_full_logits_bytes']),mib(p['rss_peak_after_load_sampled_bytes']) if 'rss_peak_after_load_sampled_bytes' in p else '本轮未采样；总峰值见上表'] for v in ['reranker_int8','reranker_q4'] for p in [json.loads((HERE/(v+'_perf.json')).read_text())]]), '',
           table(['正式 recall20 重排进程','加载后 RSS MiB','加载后20ms采样峰值 MiB','进程总峰值 MiB','相同 batch 复用分差','batch 内交换顺序分差'],[[label(v),mib(p['rss_loaded_bytes']),mib(p['rss_peak_after_load_sampled_bytes']),mib(peak(p)),f(p['same_batch_cache_max_abs_diff'],8),f(p['batch_permutation_max_abs_diff'],8)] for v in ['reranker_int8','reranker_q4'] for p in [json.loads((HERE/(v+'_exact_stats.json')).read_text())]]), '',
           '手机粗估：没有 Find X8 真机数据。仅用于排期，假设天玑 9400 ARM64 CPU 热态同一工作量为本服务器的 **0.5–2 倍耗时**；这是人为设定的宽范围，未用 NPU/GPU 宣称加速，也不是置信区间。不同 ARM kernel、batch、共享负载、内存带宽、功耗与降频可使真实结果落在范围外。', '',
           table(['配置','服务器热态单次','Find X8 CPU 估算'],[[label(v)+' 单句向量',f(p['single_query']['median_ms']/1000)+' s',f(p['single_query']['median_ms']/1000*.5)+'–'+f(p['single_query']['median_ms']/1000*2)+' s'] for v in ['qdrant_int8','community_int8','community_q4'] for p in [json.loads((HERE/(v+'_perf.json')).read_text())]]+[[label(v)+' 20 条 batch4',f(p['batch4x5']['median_ms']/1000)+' s',f(p['batch4x5']['median_ms']/1000*.5)+'–'+f(p['batch4x5']['median_ms']/1000*2)+' s'] for v in ['reranker_int8','reranker_q4'] for p in [json.loads((HERE/(v+'_perf.json')).read_text())]]), '',
           table(['另测个人记忆指令','服务器20条 batch4','Find X8 CPU 估算'],[[label(v),f(p['personal_batch4x5']['median_ms']/1000)+' s',f(p['personal_batch4x5']['median_ms']/1000*.5)+'–'+f(p['personal_batch4x5']['median_ms']/1000*2)+' s'] for v in ['reranker_int8','reranker_q4'] for p in [json.loads((HERE/(v+'_perf.json')).read_text())] if 'personal_batch4x5' in p]), '',
           '重排会重复编码固定 system、instruction 与 query，还输出每个位置的全词表 logits；仅读取 yes/no 并不会省去 lm_head 的计算。可作为后续独立优化尝试只投影最后位置的 yes/no 或缓存 prefix，但本次没有实施，也没有把可能的加速计入上述结果。', '',
           '在线基线的既有延迟记录为单句 E0.6B 约 0.791 s、20 条 R0.6B 约 1.044 s（服务器经代理访问硅基流动，合计约 1.835 s）。这仅用于背景对比，和本次共享 CPU 测试的负载、后端算力及网络条件不同，不能作为手机端加速比。本任务没有重测 API。', '',
           '## Android 落地与风险', '',
           '1. 使用 `com.microsoft.onnxruntime:onnxruntime-android` 的完整 ARM64 包开始验证。Qdrant int8 文件使用 bits=8 的 MatMulNBits，仓库明确要求 ORT≥1.23；本次实际验证 1.31.0 x86_64。Android 上必须验证相同版本、算子、bit-width 与 block_size=32 的加载和数值结果，不能仅凭“支持 ONNX”或版本号认定兼容。[Qdrant 模型卡](https://huggingface.co/Qdrant/Qwen3-Embedding-0.6B-onnx)、[ORT mobile 文档](https://onnxruntime.ai/docs/tutorials/mobile/)。', '',
           '2. ARM 内核存在版本差异：ORT 的 [ARM64 8-bit MatMulNBits 修复与 fp16 支持 PR](https://github.com/microsoft/onnxruntime/pull/27692) 在 2026 年仍修复多个平台问题。当前评测采用 fp32 激活，不应把该 PR 的其他芯片 fp16 加速倍数套到 Find X8。按官方部署流程，量化模型先测 CPU EP；NNAPI/XNNPACK 的支持算子表不涵盖所有本图的 contrib 算子，启用它们也可能分区并回落 CPU，不能保证使用天玑 NPU。[NNAPI 支持表](https://onnxruntime.ai/docs/execution-providers/NNAPI-ExecutionProvider.html)、[XNNPACK 支持表](https://onnxruntime.ai/docs/execution-providers/Xnnpack-ExecutionProvider.html)。', '',
           '3. 移植完整 Qwen tokenizer.json 的 BPE、特殊 token 与 post_processor；不要只复制 vocab 或自行按字符切分。保存本报告分词样例与 suffix token IDs，逐字核对空格、换行、末尾 endoftext、left padding、position_ids；两种模型的 post_processor 不同。[官方向量卡](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B)、[官方重排卡](https://huggingface.co/Qwen/Qwen3-Reranker-0.6B)。', '',
           '4. 首次模型下载应独立于 APK，写入 App 私有文件目录后校验 SHA256、固定 revision，支持断点续传与原子切换。模型+分词资源组合的实际体积见下方；“4-bit”不等于模型只占原始大小的四分之一，因为词嵌入等大矩阵仍可能是 fp32。本次所有文件和摘要在 [model_manifest.json](model_manifest.json)。', '',
           '5. 不在 UI 线程推理；默认每批4条、4个 intra-op threads 起步，不请求不用的 KV-cache 输出，适时释放会话与张量；避免把完整全位置 logits 额外复制成 Java 多维数组。16 GB 是整机容量，不是 App 内存配额；两模型长期同驻、首次加载瞬态、系统后台、热降频与低电量都要用真机持续测试。向量和重排分别加载会增加冷启动延迟，两者同驻则需要实测并发内存，本报告没有验证同驻。', '',
           '本次记忆很短，8192 只是复用官方示例的截断上限，不是已验证的手机工作长度。现有重排图每个位置输出 151669 个 float32：单条8192 tokens仅 logits 就约4.97 GB，每批4条约19.88 GB，已超过目标手机总内存。手机端必须控制实际输入长度，或先完成只输出末位置 yes/no 的图优化并重新验证；本报告的短文本 RSS 和耗时不能外推到长 OCR 或长记忆。', '',
           '6. 不把本地重排分数当校准概率。65 个合成问题和 16 个无答案样本不足以保证上线拒答率，阈值选择和指令选择均使用同一批问题。动态 int8 batching 的数值敏感性、人物关系干扰、间接意图和时间查询均可能使高分错误或低分漏答持续存在。上手机后固定模型、模板、batch 策略与阈值为一个版本，再做独立真实记忆测试。', '',
           '## 问题记录与可复现产物', '',
           '公开 Hugging Face 主站下载全部成功，没有使用镜像或 ModelScope。Python 系统命令需用 python3；使用本目录隔离虚拟环境。ORT telemetry 持久化警告不影响推理；Transformers 未安装 PyTorch，但本任务只使用分词器，推理全部由 ORT 完成。', '',
           '转换重排仓库模型卡声称已有 GroupQueryAttention 融合，但本次固定 revision 的两个实际 ONNX 文件图都不含该节点；int8 实际为 DynamicQuantizeLinear/MatMulInteger，q4 为 MatMulNBits，文件中的 attention 为标准图。这是仓库文字与下载文件之间的不一致；运行时仍启用 ORT 全部图优化，未另行确认其最终融合结果，没有借用卡上性能。图摘要在 `models/reranker/*_graph.json`。[转换仓库](https://huggingface.co/onnx-community/Qwen3-Reranker-0.6B-ONNX)。', '',
           '本次额外向量量化版本选取社区 signed int8 与 fp32 激活的 q4；没有测试所有仓库中的 fp16、q4f16、bnb4、uint8 等文件，也没有加载 PyTorch 原始全精度权重。结论仅覆盖表中的 3 种向量 × 2 种重排 × 2 种重排指令，以及实际下载的固定 revisions。', '',
           '在线缓存未记录服务端真实精度、内部模板和批处理方式，因此与本地的差别不能全部归因于“量化损失”。本地分词与官方模板已经核对，但没有在本服务器加载原始全精度 PyTorch 重排权重作为控制组；目前能确认的是这些固定 ONNX 文件按官方输入协议的实测效果与 API 缓存的差异。', '',
           '准确性与阈值：[results.json](results.json)、[ERRORS.md](ERRORS.md)；逐条余弦：[vector_consistency.json](vector_consistency.json)；向量缓存：各版本 `.npy`；正式重排缓存：`reranker_*_exact_scores.json`，初轮缓存：`reranker_*_scores.json`；性能原始样本：`*_perf.json`；复用校验与正式进程 RSS：`*_exact_stats.json`；官方卡与分词器快照：`models/official_*`；固定 revision 与文件 SHA256：`model_manifest.json`；环境版本：`requirements.lock.txt`；分词与只读校验：`audit.json`。', '',
           '复现（在项目根目录；仅 prepare 会下载公开模型文件）：', '',
           '```bash\npython3 -m venv eval/local/.venv\neval/local/.venv/bin/pip install --no-cache-dir -r eval/local/requirements.lock.txt\nHF_HOME="$PWD/eval/local/models" eval/local/.venv/bin/python eval/local/prepare.py\neval/local/.venv/bin/python eval/local/worker.py qdrant_int8\neval/local/.venv/bin/python eval/local/pipeline.py\neval/local/.venv/bin/python eval/local/exact_pipeline.py\n```', '',
           '所有新脚本、虚拟环境、模型与结果均在 `eval/local/`；原有 eval 文件 SHA256 校验未变，不修改 App，不 git commit。']
    # Actual combination download (minimal JSON tokenizer + both configs).
    eroot=manifest['embedding_qdrant']['files'];rroot=manifest['reranker']['files']
    size=eroot['onnx/model_quantized.onnx']['bytes']+rroot['onnx/'+VARIANTS[rr][1]]['bytes']
    extras=sum(root[k]['bytes'] for root in [eroot,rroot] for k in ['config.json','tokenizer.json','tokenizer_config.json','special_tokens_map.json'])
    lines.insert(lines.index('## Android 落地与风险'),f'推荐候选两模型合计 {size/1e9:.3f} GB，加两套 tokenizer.json 与必要配置约 {(size+extras)/1e9:.3f} GB（{(size+extras)/1024**3:.3f} GiB）；未计 App、ORT native 库和下载临时文件。\n')
    (HERE/'REPORT.md').write_text('\n'.join(lines)+'\n')
    errors=['# 所有配置完整判错表','', '分数来自未过滤的 top1；相关阈值为当前滑块可设网格中的最佳平衡准确率，直接拒答阈值最多漏 1/49 正例并向下取两位有效数字。']
    for key,errs in results['errors'].items():
        errors += ['', '## '+label(key), '', table(['问题 / gold','错误','本地 top1','本地分数','在线 top1','在线分数'],[[e['question']+' / '+','.join(e['gold']),'；'.join(e['issues']),e['top1'][0]+'：'+e['memory'],f(e['top1'][1],8),e['online_top1'][0]+'：'+e['online_memory'],f(e['online_top1'][1],8)] for e in errs])]
    (HERE/'ERRORS.md').write_text('\n'.join(errors)+'\n')
    print('recommended',name,'verdict',verdict,'thresholds',relevance,reject)

if __name__=='__main__':main()
