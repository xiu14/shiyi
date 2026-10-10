"""按手机实现方式校准：Qdrant int8 向量召回 → 前 10 条 → yes/no 重排图逐条（batch 1）打分。

1. 改造图与原 q4 图逐条打分对比（应只有浮点误差）；
2. 65 题指标与阈值，结果写 device_calibration.json；
3. 给 Kotlin 测试的标准答案写 app/src/test/resources/local-models/golden.json。
"""
import gc
import time

from common import *
import worker

TOP = 10
GOLDEN = ROOT.parent / 'app/src/test/resources/local-models/golden.json'


class YesNo(worker.Model):
    def score(self, query, doc, instruction=DEFAULT):
        out = self.session.run(['yes_no_logits'], self.feed(self.rr_tokens(query, [doc], instruction)))[0]
        no, yes = out[0].astype(np.float64)
        return float(1 / (1 + np.exp(no - yes)))


def stats_at(out, t):
    pos = [r[0][1] if r else 0.0 for q, r in out if q['gold']]
    neg = [r[0][1] if r else 0.0 for q, r in out if not q['gold']]
    return {'threshold': t, 'answerable_kept': sum(s >= t for s in pos) / len(pos),
            'unanswerable_rejected': sum(s < t for s in neg) / len(neg)}


def main():
    ranks = json.loads((HERE / 'embedding_rankings.json').read_text())['qdrant_int8']
    probe = [(QUESTIONS[i]['q'], [DATA['memories'][m] for m, _ in ranks[i][1][:4]]) for i in (0, 7, 30)]

    original = worker.Model('reranker_q4')
    reference = [[original.rerank(q, [d], DEFAULT)[0] for d in docs] for q, docs in probe]
    start = time.perf_counter(); [original.rerank(probe[0][0], [d], DEFAULT) for d in probe[0][1]]
    original_ms = (time.perf_counter() - start) * 1000 / 4
    del original; gc.collect()

    VARIANTS['reranker_yesno'] = ('reranker', 'model_q4_yesno.onnx')
    model = YesNo('reranker_yesno')
    mine = [[model.score(q, d) for d in docs] for q, docs in probe]
    diff = max(abs(a - b) for x, y in zip(reference, mine) for a, b in zip(x, y))
    print('yesno vs original max diff', diff, flush=True)
    assert diff < 1e-4, diff

    exact = json.loads((HERE / 'reranker_q4_exact_scores.json').read_text())['qdrant_int8']['default']
    out, batch_diff, timings = [], 0.0, []
    for qi, (q, r) in enumerate(ranks):
        scored = []
        for m, _ in r[:TOP]:
            start = time.perf_counter()
            s = model.score(q['q'], DATA['memories'][m])
            timings.append((time.perf_counter() - start) * 1000)
            scored.append((m, s))
            batch_diff = max(batch_diff, abs(s - exact[str(qi)][m]))
        out.append((q, sorted(scored, key=lambda x: -x[1])))
        print('calibrate', qi + 1, '/ 65', flush=True)

    met = metrics(out)
    pos = sorted(r[0][1] for q, r in out if q['gold'])
    grid = [stats_at(out, round(t, 3)) for t in [0.001, 0.002, 0.005, 0.01, 0.02, 0.05, .1, .15, .2, .25, .3, .35, .4]]
    errors = [{'q': q['q'], 'gold': q['gold'], 'top1': r[0][0], 'score': round(r[0][1], 4), 'memory': DATA['memories'][r[0][0]]}
              for q, r in out if (q['gold'] and (r[0][0] not in q['gold'] or r[0][1] < 0.2)) or (not q['gold'] and r[0][1] >= 0.2)]
    dump(HERE / 'device_calibration.json', {
        'setup': f'qdrant_int8 recall top{TOP} → model_q4_yesno.onnx batch1, default instruction',
        'yesno_vs_original_max_diff': diff, 'batch1_vs_batch4_max_diff': batch_diff,
        'metrics': {k: float(v) for k, v in met.items()}, 'lowest_answerable_top1': pos[:5], 'grid': grid,
        'per_item_ms_median': float(np.median(timings)), 'original_per_item_ms': original_ms, 'errors': errors})
    print(json.dumps({k: round(float(v), 4) for k, v in met.items()}, ensure_ascii=False))
    for g in grid: print(g)

    # Kotlin 测试的标准答案：分词结果（两种用法）、向量（来自 qdrant_int8.npy）、逐条重排分数
    vectors = np.load(HERE / 'qdrant_int8.npy')
    query_texts = [f'Instruct: {INSTRUCT}\nQuery: {q["q"]}' for q in QUESTIONS]
    emb_tok = worker.AutoTokenizer.from_pretrained(HERE / 'models/embedding_qdrant', local_files_only=True)
    samples = TEXTS[:20] + query_texts[:5] + ["Hello world! It's 3:45pm, I'm   fine.\n\n  café naïve 😀 ﬁ", '1234567 tab\there']
    pairs = [(QUESTIONS[0]['q'], DATA['memories'][m]) for m, _ in ranks[0][1][:3]] + \
            [(QUESTIONS[7]['q'], DATA['memories'][m]) for m, _ in ranks[7][1][:3]]
    golden = {
        'embedding_tokens': [{'text': t, 'ids': emb_tok(t)['input_ids']} for t in samples],
        'rerank_tokens': [{'query': q, 'document': d, 'ids': model.rr_tokens(q, [d], DEFAULT)['input_ids'][0].tolist()} for q, d in pairs],
        'embedding_vectors': [{'text': TEXTS[i], 'vector': vectors[i].tolist()} for i in (0, 1, 2)] +
                             [{'query': QUESTIONS[i]['q'], 'vector': vectors[80 + i].tolist()} for i in (0, 1)],
        'rerank_scores': [{'query': q, 'document': d, 'score': model.score(q, d)} for q, d in pairs],
    }
    GOLDEN.parent.mkdir(parents=True, exist_ok=True)
    GOLDEN.write_text(json.dumps(golden, ensure_ascii=False))
    print('golden', GOLDEN, GOLDEN.stat().st_size)


if __name__ == '__main__':
    main()
