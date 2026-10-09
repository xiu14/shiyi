"""对比硅基流动 Qwen3 向量 / 重排模型在个人记忆检索上的效果。

用法: .venv/bin/python run_eval.py
Key 从 /root/.config/siliconflow/api-key 读取，结果写到 results/。
"""
import hashlib
import json
import statistics
import time
from pathlib import Path

import numpy as np
import requests

BASE = "https://api.siliconflow.cn/v1"
KEY = Path("/root/.config/siliconflow/api-key").read_text().strip()
HEADERS = {"Authorization": f"Bearer {KEY}"}
HERE = Path(__file__).parent
CACHE = HERE / "cache"
RESULTS = HERE / "results"
CACHE.mkdir(exist_ok=True)
RESULTS.mkdir(exist_ok=True)

EMB_MODELS = ["Qwen/Qwen3-Embedding-0.6B", "Qwen/Qwen3-Embedding-4B", "Qwen/Qwen3-Embedding-8B"]
RERANKERS = ["Qwen/Qwen3-Reranker-0.6B", "Qwen/Qwen3-Reranker-4B"]
INSTRUCT = "Given a user's question, retrieve the user's personal memories that answer the question"
RECALL_K = 20
TOP_K = 5

data = json.loads((HERE / "dataset.json").read_text())
mem_ids = list(data["memories"])
mem_texts = [data["memories"][i] for i in mem_ids]
questions = data["questions"]
pos = [q for q in questions if q["gold"]]
neg = [q for q in questions if not q["gold"]]
latency = {}


def post(path, payload):
    for attempt in range(4):
        t = time.time()
        r = requests.post(BASE + path, headers=HEADERS, json=payload, timeout=60)
        if r.status_code == 429 or r.status_code >= 500:
            time.sleep(2 ** attempt)
            continue
        r.raise_for_status()
        return r.json(), (time.time() - t) * 1000
    r.raise_for_status()


def cached(kind, payload, fn):
    key = hashlib.sha1(json.dumps([kind, payload], ensure_ascii=False, sort_keys=True).encode()).hexdigest()
    f = CACHE / f"{key}.json"
    if f.exists():
        return json.loads(f.read_text())
    out = fn()
    f.write_text(json.dumps(out))
    return out


def embed(model, texts, dimensions=None):
    vecs = []
    for i in range(0, len(texts), 16):
        payload = {"model": model, "input": texts[i:i + 16], "encoding_format": "float"}
        if dimensions:
            payload["dimensions"] = dimensions

        def call():
            js, ms = post("/embeddings", payload)
            latency.setdefault(f"embed {model} batch", []).append(ms)
            return [d["embedding"] for d in sorted(js["data"], key=lambda d: d["index"])]

        vecs += cached("emb", payload, call)
    return np.array(vecs, dtype=np.float32)


def normalize(m):
    return m / np.linalg.norm(m, axis=1, keepdims=True)


def rerank(model, query, docs, instruction=None):
    payload = {"model": model, "query": query, "documents": docs, "return_documents": False}
    if instruction:
        payload["instruction"] = instruction

    def call():
        js, ms = post("/rerank", payload)
        latency.setdefault(f"rerank {model} ({len(docs)} docs)", []).append(ms)
        return [(r["index"], r["relevance_score"]) for r in js["results"]]

    return cached("rerank", payload, call)


def query_text(q, instruct):
    return f"Instruct: {INSTRUCT}\nQuery: {q}" if instruct else q


def metrics(ranked_by_q):
    """ranked_by_q: list of (question, [(mem_id, score), ...]) sorted desc."""
    hit1, rec5, all5, mrr = [], [], [], []
    pos_top, neg_top = [], []
    for q, ranked in ranked_by_q:
        ids = [m for m, _ in ranked]
        top = ranked[0][1]
        if q["gold"]:
            g = set(q["gold"])
            hit1.append(ids[0] in g)
            got = len(g & set(ids[:TOP_K]))
            rec5.append(got / len(g))
            all5.append(got == len(g))
            first = next((i for i, m in enumerate(ids) if m in g), None)
            mrr.append(0 if first is None else 1 / (first + 1))
            pos_top.append(top)
        else:
            neg_top.append(top)
    # 用 top1 分数判断"有无记录"：找使平衡准确率最高的阈值
    best = (0, None)
    for t in sorted(set(pos_top + neg_top)):
        tpr = np.mean([s >= t for s in pos_top])
        tnr = np.mean([s < t for s in neg_top])
        bal = (tpr + tnr) / 2
        if bal > best[0]:
            best = (bal, t, tpr, tnr)
    auc = np.mean([p > n for p in pos_top for n in neg_top])
    return {
        "Hit@1": np.mean(hit1), "Recall@5": np.mean(rec5), "All@5": np.mean(all5), "MRR": np.mean(mrr),
        "拒答AUC": auc, "最佳阈值": best[1], "平衡准确率": best[0],
        "阈值下召回": best[2], "阈值下拒答": best[3],
        "正例top1分(中位)": statistics.median(pos_top), "负例top1分(中位)": statistics.median(neg_top),
    }


def main():
    rows, details = [], {}
    emb_rank = {}
    for model in EMB_MODELS:
        M = normalize(embed(model, mem_texts))
        for instruct in (False, True):
            Q = normalize(embed(model, [query_text(q["q"], instruct) for q in questions]))
            S = Q @ M.T
            ranked = [(q, sorted(zip(mem_ids, S[i].tolist()), key=lambda x: -x[1])) for i, q in enumerate(questions)]
            name = f"{model.split('/')[1]}{' +instruct' if instruct else ''}"
            emb_rank[name] = ranked
            rows.append({"配置": name, "dim": M.shape[1], **metrics(ranked)})

    # 8B: 接口 dimensions=1024 vs 本地截断 4096→1024
    full = embed("Qwen/Qwen3-Embedding-8B", mem_texts)
    api1024 = embed("Qwen/Qwen3-Embedding-8B", mem_texts, dimensions=1024)
    trunc = normalize(full[:, :1024])
    dim_check = {
        "dimensions=1024 返回维度": int(api1024.shape[1]),
        "接口降维 vs 本地截断 余弦(均值)": float(np.mean(np.sum(normalize(api1024) * trunc, axis=1))),
    }
    Q = normalize(embed("Qwen/Qwen3-Embedding-8B", [query_text(q["q"], True) for q in questions])[:, :1024])
    S = Q @ trunc.T
    ranked = [(q, sorted(zip(mem_ids, S[i].tolist()), key=lambda x: -x[1])) for i, q in enumerate(questions)]
    rows.append({"配置": "Qwen3-Embedding-8B +instruct 截断1024", "dim": 1024, **metrics(ranked)})

    # 两阶段：向量召回 20 → 重排取前 5
    for emb_name in ["Qwen3-Embedding-0.6B +instruct", "Qwen3-Embedding-4B +instruct", "Qwen3-Embedding-8B +instruct"]:
        for rr in RERANKERS:
            out = []
            for q, ranked in emb_rank[emb_name]:
                cand = ranked[:RECALL_K]
                res = rerank(rr, q["q"], [data["memories"][m] for m, _ in cand])
                out.append((q, sorted([(cand[i][0], s) for i, s in res], key=lambda x: -x[1])))
            name = f"{emb_name} → {rr.split('/')[1]}"
            details[name] = [{"q": q["q"], "gold": q["gold"], "top": r[:3]} for q, r in out]
            rows.append({"配置": name, "dim": "-", **metrics(out)})

    # instruction 参数是否生效（重排）
    q0 = "我对花生过敏吗？"
    docs = [data["memories"][m] for m in ["m05", "m06", "m65", "m51", "m08"]]
    a = rerank("Qwen/Qwen3-Reranker-4B", q0, docs)
    b = rerank("Qwen/Qwen3-Reranker-4B", q0, docs,
               instruction="Judge whether the document directly answers the question; unrelated facts on the same topic should score low")
    instr_check = {"无instruction": a, "有instruction": b}

    # 单次查询延迟（不走缓存）
    lat = {}
    for model in EMB_MODELS:
        ms = [post("/embeddings", {"model": model, "input": [f"延迟测试{i}"], "encoding_format": "float"})[1] for i in range(5)]
        lat[f"embed 单句 {model.split('/')[1]}"] = statistics.median(ms)
    for rr in RERANKERS:
        ms = [post("/rerank", {"model": rr, "query": f"延迟测试{i}", "documents": mem_texts[:20]})[1] for i in range(5)]
        lat[f"rerank 20条 {rr.split('/')[1]}"] = statistics.median(ms)

    out = {"rows": rows, "dim_check": dim_check, "instruction_check": instr_check, "latency_ms": lat,
           "details": details}
    (RESULTS / "results.json").write_text(json.dumps(out, ensure_ascii=False, indent=1, default=float))

    cols = ["配置", "dim", "Hit@1", "Recall@5", "All@5", "MRR", "拒答AUC", "最佳阈值", "平衡准确率", "阈值下召回", "阈值下拒答",
            "正例top1分(中位)", "负例top1分(中位)"]
    lines = ["| " + " | ".join(cols) + " |", "|" + "---|" * len(cols)]
    for r in rows:
        lines.append("| " + " | ".join(f"{r[c]:.3f}" if isinstance(r[c], float) else str(r[c]) for c in cols) + " |")
    report = "\n".join(lines)
    report += "\n\n维度参数: " + json.dumps(dim_check, ensure_ascii=False)
    report += "\n\ninstruction 参数: " + json.dumps(instr_check, ensure_ascii=False)
    report += "\n\n延迟(ms，服务器→硅基流动，经代理): " + json.dumps(lat, ensure_ascii=False)
    (RESULTS / "report.md").write_text(report + "\n")
    print(report)


if __name__ == "__main__":
    main()
