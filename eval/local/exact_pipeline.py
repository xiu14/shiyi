"""Wait for the original sequential run, then correct batch-dependent scores."""
import subprocess
import sys
import time
from pathlib import Path
HERE=Path(__file__).resolve().parent
while not (HERE/'reranker_q4_perf.json').exists():time.sleep(2)
for variant in ['reranker_int8','reranker_q4']:
    print('start',variant,flush=True)
    with (HERE/(variant+'_exact.log')).open('w') as f:
        subprocess.run([sys.executable,str(HERE/'exact_rerank.py'),variant],stdout=f,stderr=subprocess.STDOUT,check=True)
    print('done',variant,flush=True)
for script,args in [('analyze.py',['final']),('audit.py',[]),('generate_report.py',[]),('verify.py',[])]:
    print('start',script,flush=True)
    with (HERE/(script+'.log')).open('w') as f:
        subprocess.run([sys.executable,str(HERE/script),*args],stdout=f,stderr=subprocess.STDOUT,check=True)
print('complete',flush=True)
