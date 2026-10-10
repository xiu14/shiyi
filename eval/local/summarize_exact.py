"""Codex 复算中断后，用已完成的正式重排分数（Qdrant int8 向量的 recall20）算指标并列出判错样例。"""
import sys, json
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from common import *
ranks = json.loads((HERE/'embedding_rankings.json').read_text())
online = json.loads((ROOT/'results/results.json').read_text())
base = next(r for r in online['rows'] if r['配置']=='Qwen3-Embedding-0.6B +instruct → Qwen3-Reranker-0.6B')
keys = ['Hit@1','Recall@5','All@5','MRR','拒答AUC','最佳阈值','平衡准确率']
print('online', {k: base.get(k) for k in keys if k in base})
print('qdrant_int8 向量单独', {k: round(float(v),3) for k,v in metrics(ranks['qdrant_int8']).items()})
def th(out, t):
    pos=[r[0][1] for q,r in out if q['gold']]; neg=[r[0][1] for q,r in out if not q['gold']]
    return sum(s>=t for s in pos)/len(pos), sum(s<t for s in neg)/len(neg)
for rv in ['reranker_int8','reranker_q4']:
    ex = json.loads((HERE/(rv+'_exact_scores.json')).read_text())['qdrant_int8']
    for ins in ['default','personal']:
        out=[(q, sorted([(m, ex[ins][str(qi)][m]) for m,_ in rr[:20]], key=lambda x:-x[1])) for qi,(q,rr) in enumerate(ranks['qdrant_int8'])]
        m = metrics(out)
        print(rv, ins, {k: round(float(v),3) for k,v in m.items()}, '0.40:召回/拒答', [round(x,3) for x in th(out,.40)], '0.02:', [round(x,3) for x in th(out,.02)])
        for qi,(q,r) in enumerate(out):
            bad = (q['gold'] and (r[0][0] not in q['gold'] or r[0][1] < .40)) or (not q['gold'] and r[0][1] >= .40)
            if bad: print('   ×', q['q'], '| gold', q['gold'], '| top1', r[0][0], round(r[0][1],3), DATA['memories'][r[0][0]][:40])
