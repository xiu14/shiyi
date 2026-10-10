"""Check coverage, vector norms, scores, original metrics, and report artifacts."""
from common import *
def main():
    result=json.loads((HERE/'results.json').read_text())
    assert result['scoring_mode']=='actual_recall20_batch4'
    assert len(result['rows'])==17,len(result['rows'])
    ranking=json.loads((HERE/'embedding_rankings.json').read_text())
    for v in ['qdrant_int8','community_int8','community_q4']:
        x=np.load(HERE/(v+'.npy'))
        assert x.shape==(145,1024) and np.all(np.isfinite(x))
        assert np.max(np.abs(np.linalg.norm(x,axis=1)-1))<1e-5
    count=0
    for rv in ['reranker_int8','reranker_q4']:
        scores=json.loads((HERE/(rv+'_exact_scores.json')).read_text())
        for ev in ['qdrant_int8','community_int8','community_q4']:
            for ins in ['default','personal']:
                assert len(scores[ev][ins])==65
                for qi,(_,rank) in enumerate(ranking[ev]):
                    actual=scores[ev][ins][str(qi)]
                    assert set(actual)=={m for m,s in rank[:20]}
                    assert all(np.isfinite(s) and 0<=s<=1 for s in actual.values())
                    count+=len(actual)
    for row in result['rows']:
        for field in ['Hit@1','Recall@5','All@5','MRR','拒答AUC','平衡准确率']:
            assert 0<=row[field]<=1,(row['configuration'],field,row[field])
    report=(HERE/'REPORT.md').read_text()
    assert report.startswith('**结论：') and len(report)>5000
    assert (HERE/'ERRORS.md').exists()
    print('PASS: 17 metric rows; 435 normalized vectors; 15600 actual recall20 scores; report and error appendix.')
    dump(HERE/'verification.json',{'status':'passed','metric_rows':17,'vectors':435,'pipeline_pair_scores':count})
if __name__=='__main__':main()
