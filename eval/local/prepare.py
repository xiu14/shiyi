"""Public model files only; never calls an inference API."""
import hashlib
import json
import os
import time
from pathlib import Path
import urllib.request

HERE = Path(__file__).resolve().parent
os.environ['HF_HOME'] = str(HERE / 'models')
REPOS = {
    'embedding_qdrant': ('Qdrant/Qwen3-Embedding-0.6B-onnx', ['onnx/model_quantized.onnx']),
    'embedding_community': ('onnx-community/Qwen3-Embedding-0.6B-ONNX', ['onnx/model_q4.onnx', 'onnx/model_int8.onnx']),
    'reranker': ('onnx-community/Qwen3-Reranker-0.6B-ONNX', ['onnx/model_quantized.onnx', 'onnx/model_q4.onnx']),
    'official_embedding': ('Qwen/Qwen3-Embedding-0.6B', []),
    'official_reranker': ('Qwen/Qwen3-Reranker-0.6B', []),
}

def main():
    manifest = {}
    for label, (repo, weights) in REPOS.items():
        endpoint = os.environ.get('HF_ENDPOINT', 'https://huggingface.co')
        root = HERE / 'models' / label
        root.mkdir(parents=True, exist_ok=True)
        metadata = root / 'repo_metadata.json'
        info = json.loads(metadata.read_text()) if metadata.exists() else json.load(urllib.request.urlopen(endpoint + '/api/models/' + repo + '?blobs=true', timeout=60))
        (root / 'repo_metadata.json').write_text(json.dumps(info, ensure_ascii=False, indent=2))
        files = {s['rfilename']: s.get('size') for s in info['siblings']}
        wanted = weights + [x for x in files if '/' not in x and x.endswith(('.json', '.txt', '.md', '.jinja')) and x != 'repo_metadata.json']
        if label.startswith('official'):
            wanted = [x for x in wanted if not x.startswith('model')]
        manifest[label] = {'repo': repo, 'revision': info['sha'], 'files': {}}
        for name in wanted:
            dest = root / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            if not dest.exists() or dest.stat().st_size != files[name]:
                tmp = dest.with_suffix(dest.suffix + '.partial')
                for attempt in range(4):
                    try:
                        # A fresh resolve URL avoids an expired CDN signature.
                        url = f'{endpoint}/{repo}/resolve/{info["sha"]}/{name}?download=true&local_eval={time.time_ns()}'
                        print('download', label, name, files[name], flush=True)
                        with urllib.request.urlopen(url, timeout=120) as r, tmp.open('wb') as f:
                            total = 0
                            tick = time.monotonic()
                            while chunk := r.read(1024 * 1024):
                                f.write(chunk)
                                total += len(chunk)
                                if time.monotonic() - tick > 20:
                                    print(label, name, total, flush=True)
                                    tick = time.monotonic()
                        assert tmp.stat().st_size == files[name], (name, tmp.stat().st_size, files[name])
                        tmp.rename(dest)
                        break
                    except Exception as e:
                        print('download_error', repr(e), flush=True)
                        if attempt == 3:
                            raise
            sha = hashlib.sha256()
            with dest.open('rb') as f:
                while chunk := f.read(1024 * 1024):
                    sha.update(chunk)
            sibling = next(x for x in info['siblings'] if x['rfilename'] == name)
            expected = sibling.get('lfs', {}).get('sha256')
            if expected:
                assert sha.hexdigest() == expected, ('LFS SHA256 mismatch', name)
            manifest[label]['files'][name] = {'bytes': dest.stat().st_size, 'sha256': sha.hexdigest()}
            (HERE / 'model_manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
    print('complete', flush=True)

if __name__ == '__main__':
    main()
