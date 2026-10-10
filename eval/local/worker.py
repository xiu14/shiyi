"""One ORT session per process, CPU only, 4 intra-op threads."""
import argparse
import resource
import time
import psutil
import threading
from common import *
import onnxruntime as ort
from transformers import AutoTokenizer

def rss():
    return psutil.Process().memory_info().rss

class Model:
    def __init__(self, variant):
        label, name = VARIANTS[variant]
        root = HERE / 'models' / label
        self.tokenizer = AutoTokenizer.from_pretrained(root, padding_side='left', local_files_only=True)
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = 4
        opts.inter_op_num_threads = 1
        opts.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
        opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
        self.before_rss = rss()
        start = time.perf_counter()
        self.session = ort.InferenceSession(str(root / 'onnx' / name), sess_options=opts, providers=['CPUExecutionProvider'])
        self.load_ms = (time.perf_counter() - start) * 1000
        self.loaded_rss = rss()
        self.after_load_peak = self.loaded_rss
        self.monitor_stop = threading.Event()
        def monitor():
            while not self.monitor_stop.wait(.02):
                self.after_load_peak = max(self.after_load_peak, rss())
        threading.Thread(target=monitor, daemon=True).start()
        self.inputs = self.session.get_inputs()
        self.outputs = self.session.get_outputs()
        self.config = json.loads((root / 'config.json').read_text())
        self.prefix_ids = self.tokenizer.encode(PREFIX, add_special_tokens=False)
        self.suffix_ids = self.tokenizer.encode(SUFFIX, add_special_tokens=False)
        self.yes = self.tokenizer.convert_tokens_to_ids('yes')
        self.no = self.tokenizer.convert_tokens_to_ids('no')
        print('session', variant, 'input_count',len(self.inputs), [(x.name, x.shape, x.type) for x in self.inputs[:3]], 'output_count',len(self.outputs), [(x.name,x.shape) for x in self.outputs[:1]], 'load_ms', self.load_ms, 'rss',self.loaded_rss, flush=True)

    def feed(self, toks):
        ids = np.asarray(toks['input_ids'], dtype=np.int64)
        mask = np.asarray(toks['attention_mask'], dtype=np.int64)
        values = {'input_ids': ids, 'attention_mask': mask,
                  'position_ids': np.maximum(np.cumsum(mask, axis=1) - 1, 0).astype(np.int64)}
        for inp in self.inputs:
            if inp.name in values:
                continue
            if inp.name.startswith('past_key_values.'):
                heads = self.config['num_key_value_heads']
                dim = self.config.get('head_dim', self.config['hidden_size']//self.config['num_attention_heads'])
                dtype = np.float16 if inp.type == 'tensor(float16)' else np.float32
                values[inp.name] = np.zeros((ids.shape[0],heads,0,dim),dtype=dtype)
            elif inp.name == 'use_cache_branch':
                values[inp.name] = np.asarray([False])
            else:
                raise ValueError(('Unexpected input', inp.name, inp.shape, inp.type))
        return {x.name: values[x.name] for x in self.inputs}

    def embed(self, texts):
        toks = self.tokenizer(texts, padding=True, truncation=True, max_length=8192, return_tensors='np')
        feed = self.feed(toks)
        # Request only the embedding output, never KV-cache tensors.
        name = next((x.name for x in self.outputs if x.name in ['last_hidden_state','sentence_embedding','embeddings']), self.outputs[0].name)
        out = self.session.run([name], feed)[0]
        if out.ndim == 3:
            # Left padding: last column always contains a real token.
            assert np.all(toks['attention_mask'][:, -1] == 1)
            out = out[:, -1, :]
        assert out.ndim == 2 and out.shape[1] == 1024, out.shape
        return normalize(out.astype(np.float32))

    def rr_tokens(self, query, docs, instruction):
        pairs = [f'<Instruct>: {instruction}\n<Query>: {query}\n<Document>: {doc}' for doc in docs]
        enc = self.tokenizer(pairs, padding=False, truncation='longest_first', return_attention_mask=False,
                             max_length=8192-len(self.prefix_ids)-len(self.suffix_ids))
        enc['input_ids'] = [self.prefix_ids + x + self.suffix_ids for x in enc['input_ids']]
        return self.tokenizer.pad(enc, padding=True, return_tensors='np')

    def rerank(self, query, docs, instruction):
        toks = self.rr_tokens(query, docs, instruction)
        out = self.session.run([self.outputs[0].name], self.feed(toks))[0]
        if out.ndim == 3 and out.shape[-1] > max(self.yes,self.no):
            logits = out[:, -1, [self.no, self.yes]].astype(np.float64)
            logits -= logits.max(axis=1, keepdims=True)
            exp = np.exp(logits)
            return (exp[:,1]/exp.sum(axis=1)).tolist()
        raise ValueError(('Unknown score output',out.shape))

    def stats(self):
        return {'load_ms': self.load_ms, 'rss_before_load_bytes': self.before_rss,
                'rss_loaded_bytes': self.loaded_rss, 'rss_current_bytes': rss(),
                'rss_peak_bytes': resource.getrusage(resource.RUSAGE_SELF).ru_maxrss*1024,
                'rss_peak_after_load_sampled_bytes':self.after_load_peak,
                'inputs': [{'name':x.name,'shape':x.shape,'type':x.type} for x in self.inputs],
                'outputs': [{'name':x.name,'shape':x.shape,'type':x.type} for x in self.outputs],
                'yes_token':self.yes,'no_token':self.no,'ort_version':ort.__version__}

def timed(fn, count=5):
    values=[]
    for _ in range(count):
        start=time.perf_counter(); fn(); values.append((time.perf_counter()-start)*1000)
    return {'median_ms':float(np.median(values)), 'min_ms': min(values), 'samples_ms':values}

def embeddings(variant):
    model = Model(variant)
    queries=[f'Instruct: {INSTRUCT}\nQuery: {q["q"]}' for q in QUESTIONS]
    vectors=[]
    for i, text in enumerate(TEXTS+queries):
        vectors.append(model.embed([text])[0])
        if i%10 == 0: print('embedding', variant, i, '/',145, flush=True)
    np.save(HERE/(variant+'.npy'),np.asarray(vectors))
    bench = timed(lambda:model.embed([queries[0]]))
    # Verify left-padded batching against single-text embeddings.
    batched = model.embed([TEXTS[0],queries[0]])
    cos=(batched*np.asarray([vectors[0],vectors[80]])).sum(axis=1).tolist()
    lengths=[len(model.tokenizer.encode(x)) for x in TEXTS+queries]
    dump(HERE/(variant+'_perf.json'),{**model.stats(),'single_query':bench,'token_lengths':lengths,'batch_vs_single_cosines':cos,
                                    'tokenizer_eos':model.tokenizer.eos_token,'automatic_eos':model.tokenizer(queries[0])['input_ids'][-1] == model.tokenizer.eos_token_id,
                                    'final_token_id':model.tokenizer(queries[0])['input_ids'][-1],
                                    'final_token':model.tokenizer.convert_ids_to_tokens(model.tokenizer(queries[0])['input_ids'][-1])})

def reranking(variant):
    model = Model(variant)
    candidate_sets=json.loads((HERE/'candidates.json').read_text())
    result_path=HERE/(variant+'_scores.json')
    scores=json.loads(result_path.read_text()) if result_path.exists() else {}
    for instruction_name,instruction in [('default',DEFAULT),('personal',PERSONAL)]:
        scores.setdefault(instruction_name,{})
        for qi,q in enumerate(QUESTIONS):
            if str(qi) in scores[instruction_name]: continue
            cand=candidate_sets[str(qi)]
            values=[]
            for start in range(0,len(cand),4):
                values += model.rerank(q['q'],[DATA['memories'][x] for x in cand[start:start+4]],instruction)
            scores[instruction_name][str(qi)]=dict(zip(cand,values))
            dump(result_path,scores)
            print('rerank',variant,instruction_name,qi+1,'/',len(QUESTIONS),'candidates',len(cand),'rss',rss(),flush=True)
    docs=[DATA['memories'][x] for x in candidate_sets['0'][:20]]
    q=QUESTIONS[0]['q']
    perf={}
    single=lambda:[model.rerank(q,[doc],DEFAULT)[0] for doc in docs]
    batch4=lambda:sum([model.rerank(q,docs[i:i+4],DEFAULT) for i in range(0,20,4)],[])
    # Warm each path before timing; retain scores to check padding/batch effects.
    a=single(); b=batch4()
    perf['loop20']=timed(single,3)
    perf['batch4x5']=timed(batch4,3)
    # Personal instruction is longer; measure its batched latency separately.
    personal_batch4=lambda:sum([model.rerank(q,docs[i:i+4],PERSONAL) for i in range(0,20,4)],[])
    personal_batch4()
    perf['personal_batch4x5']=timed(personal_batch4,3)
    perf['loop_vs_batch4_max_abs_diff']=max(abs(x-y) for x,y in zip(a,b))
    # Full batch may require too much memory for a full-vocabulary output.
    # This guard is reported explicitly instead of risking other services.
    seq_len=model.rr_tokens(q,docs,DEFAULT)['input_ids'].shape[1]
    vocab=model.config.get('vocab_size',151936)
    estimated_logits_bytes=20*seq_len*vocab*4
    perf['batch20_estimated_full_logits_bytes']=estimated_logits_bytes
    if len(model.outputs[0].shape)==2 or estimated_logits_bytes < 700_000_000:
        c=model.rerank(q,docs,DEFAULT)
        perf['batch20']=timed(lambda:model.rerank(q,docs,DEFAULT),3)
        perf['loop_vs_batch20_max_abs_diff']=max(abs(x-y) for x,y in zip(a,c))
    else:
        perf['batch20_skipped_reason']='Full-vocabulary logits alone exceed 700 MB; batch4x5 measured instead.'
    perf['benchmark_query']=q
    perf['benchmark_instruction']=DEFAULT
    perf['benchmark_memories']=candidate_sets['0'][:20]
    perf['benchmark_sequence_length']=seq_len
    perf['english_example']=model.rerank('What is the capital of China?', ['The capital of China is Beijing.','Gravity is a force that attracts two bodies towards each other.'], DEFAULT)
    dump(HERE/(variant+'_perf.json'),{**model.stats(),**perf})

if __name__=='__main__':
    parser=argparse.ArgumentParser(); parser.add_argument('variant',choices=VARIANTS); parser.add_argument('--inspect',action='store_true');args=parser.parse_args()
    if args.inspect:
        m=Model(args.variant);dump(HERE/(args.variant+'_inspect.json'),m.stats())
    elif args.variant.startswith('reranker'):
        reranking(args.variant)
    else:
        embeddings(args.variant)
