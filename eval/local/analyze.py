"""Combine saved local outputs with read-only online caches."""
import argparse
import math
from common import *

def prepare_candidates():
    M, km = cached_embedding(TEXTS)
    Q, kq = cached_embedding([f'Instruct: {INSTRUCT}\nQuery: {q["q"]}' for q in QUESTIONS])
    np.save(HERE/'online_vectors.npy',np.concatenate([M,Q]))
    dump(HERE/'online_cache_keys.json',{'memories':km,'queries':kq})
    ranks={'online':ranked(Q@M.T)}
    consistency={}
    for variant in ['qdrant_int8','community_int8','community_q4']:
        vectors=np.load(HERE/(variant+'.npy'))
        ranks[variant]=ranked(vectors[80:]@vectors[:80].T)
        mixed=ranked(vectors[80:]@M.T)
        cos=(vectors*np.concatenate([M,Q])).sum(axis=1)
        consistency[variant]={
            'all_mean':float(cos.mean()),'all_min':float(cos.min()),
            'memories_mean':float(cos[:80].mean()),'memories_min':float(cos[:80].min()),
            'queries_mean':float(cos[80:].mean()),'queries_min':float(cos[80:].min()),
            'per_item_cosines':cos.tolist(), 'mixed_metrics':metrics(mixed),
            'mixed_top1_agreement_with_online':float(np.mean([a[1][0][0]==b[1][0][0] for a,b in zip(mixed,ranks['online'])])),
            'mixed_recall20':float(np.mean([len(set(q['gold'])&{m for m,s in r[:20]})/len(q['gold']) for q,r in mixed if q['gold']])),
        }
    cand={str(i):list(dict.fromkeys(m for v in ranks.values() for m,s in v[i][1][:20])) for i in range(65)}
    dump(HERE/'candidates.json',cand)
    dump(HERE/'embedding_rankings.json',ranks)
    dump(HERE/'vector_consistency.json',consistency)
    dump(HERE/'embedding_metrics.json',{v:metrics(r) for v,r in ranks.items()})
    print('candidate lengths', min(map(len,cand.values())),max(map(len,cand.values())),sum(map(len,cand.values())))
    print(json.dumps({v:metrics(r) for v,r in ranks.items()},ensure_ascii=False,indent=2,default=float))

def final():
    ranks=json.loads((HERE/'embedding_rankings.json').read_text())
    rows=[]; details={}; threshold={}
    online_results=json.loads((ROOT/'results/results.json').read_text())
    online_name='Qwen3-Embedding-0.6B +instruct → Qwen3-Reranker-0.6B'
    baseline=next(r for r in online_results['rows'] if r['配置']==online_name)
    # Load the full cached baseline reranking, not only the top3 details.
    online_rr=[]
    for q,r in ranks['online']:
        cand=r[:20]
        payload={'model':'Qwen/Qwen3-Reranker-0.6B','query':q['q'],'documents':[DATA['memories'][m] for m,s in cand],'return_documents':False}
        key=hashlib.sha1(json.dumps(['rerank',payload],ensure_ascii=False,sort_keys=True).encode()).hexdigest()
        scored=json.loads((ROOT/'cache'/(key+'.json')).read_text())
        online_rr.append((q,sorted([(cand[i][0],s) for i,s in scored],key=lambda x:-x[1])))
    reproduced=metrics(online_rr)
    for key,value in reproduced.items():
        assert abs(float(value)-float(baseline[key]))<1e-10,(key,value,baseline[key])
    details['online']=online_rr
    rows.append({'configuration':'online',**metrics(online_rr)})
    rows.append({'configuration':'online_embedding',**metrics(ranks['online'])})
    for ev in ['qdrant_int8','community_int8','community_q4']:
        rows.append({'configuration':ev,**metrics(ranks[ev])})
        details[ev]=ranks[ev]
        for rv in ['reranker_int8','reranker_q4']:
            scores=json.loads((HERE/(rv+'_scores.json')).read_text())
            exact_path=HERE/(rv+'_exact_scores.json')
            exact=json.loads(exact_path.read_text()) if exact_path.exists() else None
            for ins in ['default','personal']:
                name=f'{ev} → {rv} / {ins}'
                out=[]
                for qi,(q,rr) in enumerate(ranks[ev]):
                    actual=exact[ev][ins][str(qi)] if exact is not None else scores[ins][str(qi)]
                    out.append((q,sorted([(m,actual[m]) for m,_ in rr[:20]],key=lambda x:-x[1])))
                details[name]=out
                rows.append({'configuration':name,**metrics(out)})
    for name,out in details.items():
        met=metrics(out)
        pos=[r[0][1] for q,r in out if q['gold']]
        # Choose the largest *observed positive score* with <=1 false negative.
        safe=[t for t in sorted(set(pos)) if sum(s<t for s in pos)<=1]
        grid=[threshold_stats(out,round(.1+.05*i,2)) for i in range(17)]
        deployed=max(grid,key=lambda s:((s['recall']+s['rejection'])/2,s['recall'],-s['threshold']))
        reject=min(max(safe),deployed['threshold'])
        # Round down to two significant digits so the threshold is deployable
        # and does not add a positive false rejection at an exact boundary.
        if reject>0:
            factor=10**(1-math.floor(math.log10(reject)))
            reject=math.floor(reject*factor)/factor
        threshold[name]={'current_relevance':threshold_stats(out,.4),'current_reject':threshold_stats(out,.02),
                         'optimal_observed':threshold_stats(out,float(met['最佳阈值'])),
                         'suggested_relevance':deployed,
                         'suggested_reject':threshold_stats(out,float(reject)),
                         'threshold_curve':[threshold_stats(out,float(t)) for t in sorted(set(pos+[r[0][1] for q,r in out if not q['gold']]))]}
    errors={}
    for name,out in details.items():
        errs=[]
        relevance=threshold[name]['suggested_relevance']['threshold']
        reject=threshold[name]['suggested_reject']['threshold']
        for qi,(q,r) in enumerate(out):
            issues=[]
            if q['gold']:
                if r[0][0] not in q['gold']: issues.append('top1错误')
                if not set(q['gold']).issubset({m for m,s in r[:5]}): issues.append('top5漏正确记忆')
                if r[0][1]<relevance: issues.append('相关阈值下漏答')
                if r[0][1]<reject: issues.append('直接拒答漏答')
            elif r[0][1]>=relevance: issues.append('无答案误相关')
            if issues:
                br=online_rr[qi][1]
                errs.append({'index':qi,'question':q['q'],'gold':q['gold'],'issues':issues,
                             'top1':r[0],'memory':DATA['memories'][r[0][0]],'top5':r[:5],
                             'online_top1':br[0],'online_memory':DATA['memories'][br[0][0]],
                             'online_current_relevance':br[0][1]>=.4})
        errors[name]=errs
    filtered={}
    for name,out in details.items():
        filtered[name]={}
        for rule,t in [('current_reject',.02),('current_relevance',.4),
                       ('suggested_reject',threshold[name]['suggested_reject']['threshold']),
                       ('suggested_relevance',threshold[name]['suggested_relevance']['threshold'])]:
            recall=[];all5=[]
            for q,r in out:
                if not q['gold']:continue
                ids={m for m,s in [(m,s) for m,s in r if s>=t][:5]}
                got=len(set(q['gold'])&ids)
                recall.append(got/len(q['gold']));all5.append(got==len(q['gold']))
            filtered[name][rule]={'gold_Recall@5':float(np.mean(recall)),'gold_All@5':float(np.mean(all5))}
    dump(HERE/'results.json',{'scoring_mode':'actual_recall20_batch4' if all((HERE/(v+'_exact_scores.json')).exists() for v in ['reranker_int8','reranker_q4']) else 'union_candidates_batch4', 'rows':rows,'thresholds':threshold,'app_filtered':filtered,'errors':errors,'details':details})
    for r in rows: print(r['configuration'],{k:round(float(v),4) for k,v in r.items() if k!='configuration'})

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('phase',choices=['candidates','final']);a=p.parse_args()
    prepare_candidates() if a.phase=='candidates' else final()
