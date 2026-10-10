import ast
import hashlib
import json
import os
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
os.environ['HF_HOME'] = str(HERE / 'models')
os.environ['HF_HUB_OFFLINE'] = '1'
os.environ['TOKENIZERS_PARALLELISM'] = 'false'
os.environ['OMP_NUM_THREADS'] = '4'
os.environ['OPENBLAS_NUM_THREADS'] = '1'
import numpy as np

DATA = json.loads((ROOT / 'dataset.json').read_text())
IDS = list(DATA['memories'])
TEXTS = list(DATA['memories'].values())
QUESTIONS = DATA['questions']
INSTRUCT = "Given a user's question, retrieve the user's personal memories that answer the question"
DEFAULT = 'Given a web search query, retrieve relevant passages that answer the query'
PERSONAL = "Given a user's question, retrieve personal memories that directly answer it. The person, relationship, object, and requested fact must match; related topics alone are not relevant."
PREFIX = '<|im_start|>system\nJudge whether the Document meets the requirements based on the Query and the Instruct provided. Note that the answer can only be "yes" or "no".<|im_end|>\n<|im_start|>user\n'
SUFFIX = '<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n'
VARIANTS = {
    'qdrant_int8': ('embedding_qdrant', 'model_quantized.onnx'),
    'community_int8': ('embedding_community', 'model_int8.onnx'),
    'community_q4': ('embedding_community', 'model_q4.onnx'),
    'reranker_int8': ('reranker', 'model_quantized.onnx'),
    'reranker_q4': ('reranker', 'model_q4.onnx'),
}

def normalize(x):
    return x / np.linalg.norm(x, axis=1, keepdims=True)

# Extract only the baseline's pure metric function: no import of run_eval.py,
# no credential read, and no networking path.
tree = ast.parse((ROOT / 'run_eval.py').read_text())
fn = next(n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == 'metrics')
import statistics
scope = {'np': np, 'statistics': statistics, 'TOP_K': 5}
exec(compile(ast.Module(body=[fn], type_ignores=[]), '<baseline_metrics>', 'exec'), scope)
metrics = scope['metrics']

def cached_embedding(texts):
    out = []
    keys = []
    for i in range(0, len(texts), 16):
        payload = {'model': 'Qwen/Qwen3-Embedding-0.6B', 'input': texts[i:i+16], 'encoding_format': 'float'}
        key = hashlib.sha1(json.dumps(['emb', payload], ensure_ascii=False, sort_keys=True).encode()).hexdigest()
        path = ROOT / 'cache' / (key + '.json')
        if not path.exists():
            raise FileNotFoundError(f'Cache miss, network forbidden: {path}')
        out.extend(json.loads(path.read_text()))
        keys.append(key)
    return normalize(np.asarray(out, dtype=np.float32)), keys

def ranked(sim):
    return [(q, sorted(zip(IDS, sim[i].tolist()), key=lambda x: -x[1])) for i, q in enumerate(QUESTIONS)]

def dump(path, obj):
    Path(path).write_text(json.dumps(obj, ensure_ascii=False, indent=2, default=lambda x: x.item()))

def threshold_stats(ranks, t):
    pos = [r[0][1] for q, r in ranks if q['gold']]
    neg = [r[0][1] for q, r in ranks if not q['gold']]
    return {'threshold': t, 'positive_pass': sum(s >= t for s in pos), 'positive_total': len(pos),
            'negative_reject': sum(s < t for s in neg), 'negative_total': len(neg),
            'recall': sum(s >= t for s in pos)/len(pos), 'rejection': sum(s < t for s in neg)/len(neg)}
