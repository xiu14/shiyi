"""Evaluate each actual recall20 pipeline; reuse identical batch4 sets only."""
import argparse
from worker import Model
from common import *

def main(variant):
    model=Model(variant)
    ranks=json.loads((HERE/'embedding_rankings.json').read_text())
    candidates=json.loads((HERE/'candidates.json').read_text())
    union=json.loads((HERE/(variant+'_scores.json')).read_text())
    probe=candidates['0'][:4]
    normal=model.rerank(QUESTIONS[0]['q'],[DATA['memories'][m] for m in probe],DEFAULT)
    reversed_scores=model.rerank(QUESTIONS[0]['q'],[DATA['memories'][m] for m in reversed(probe)],DEFAULT)
    cache_diff=max(abs(a-union['default']['0'][m]) for a,m in zip(normal,probe))
    order_diff=max(abs(a-b) for a,b in zip(normal,reversed(reversed_scores)))
    assert cache_diff<1e-5 and order_diff<1e-5,(cache_diff,order_diff)
    path=HERE/(variant+'_exact_scores.json')
    out=json.loads(path.read_text()) if path.exists() else {}
    cache={}
    for ins,instruction in [('default',DEFAULT),('personal',PERSONAL)]:
        for qi,cand in candidates.items():
            for start in range(0,len(cand),4):
                batch=cand[start:start+4]
                cache[(ins,qi,tuple(sorted(batch)))]= {m:union[ins][qi][m] for m in batch}
    reused=0;computed=0
    for ev in ['qdrant_int8','community_int8','community_q4']:
        out.setdefault(ev,{})
        for ins,instruction in [('default',DEFAULT),('personal',PERSONAL)]:
            out[ev].setdefault(ins,{})
            for qi,(q,r) in enumerate(ranks[ev]):
                if str(qi) in out[ev][ins]: continue
                ids=[m for m,_ in r[:20]]
                scores={}
                for start in range(0,20,4):
                    batch=ids[start:start+4]
                    key=(ins,str(qi),tuple(sorted(batch)))
                    if key in cache:
                        result=cache[key];reused+=1
                    else:
                        values=model.rerank(q['q'],[DATA['memories'][m] for m in batch],instruction)
                        result=dict(zip(batch,values));cache[key]=result;computed+=1
                    scores.update(result)
                out[ev][ins][str(qi)]=scores
                dump(path,out)
                print('exact',variant,ev,ins,qi+1,'/',65,'reused',reused,'computed',computed,flush=True)
    dump(HERE/(variant+'_exact_stats.json'),{**model.stats(),'reused_batches':reused,'computed_batches':computed,
                                          'same_batch_cache_max_abs_diff':cache_diff,'batch_permutation_max_abs_diff':order_diff})

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('variant',choices=['reranker_int8','reranker_q4']);a=p.parse_args();main(a.variant)
