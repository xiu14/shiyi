"""Sequential inference subprocesses release model memory between variants."""
import json
import subprocess
import sys
import time
from pathlib import Path
HERE=Path(__file__).resolve().parent

def wait_file(path):
    while not path.exists():time.sleep(2)

def run(script,*args):
    print('start',script,*args,flush=True)
    with (HERE/('_'.join(args)+'.log')).open('w') as f:
        subprocess.run([sys.executable,str(HERE/script),*args],stdout=f,stderr=subprocess.STDOUT,check=True)
    print('done',script,*args,flush=True)

wait_file(HERE/'qdrant_int8_perf.json')
wait_file(HERE/'models/embedding_community/vocab.json')
for variant in ['community_int8','community_q4']:
    run('worker.py',variant)
run('analyze.py','candidates')
wait_file(HERE/'models/reranker/vocab.json')
for variant,name in [('reranker_int8','model_quantized.onnx'),('reranker_q4','model_q4.onnx')]:
    with (HERE/(variant+'_graph.log')).open('w') as f:
        subprocess.run([sys.executable,str(HERE/'inspect_graph.py'),str(HERE/'models/reranker/onnx'/name)],stdout=f,stderr=subprocess.STDOUT,check=True)
    run('worker.py',variant)
run('analyze.py','final')
print('complete',flush=True)
