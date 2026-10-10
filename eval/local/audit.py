"""Offline tokenizer/metric/source-integrity checks; no model session."""
from common import *
from transformers import AutoTokenizer
import platform

def main():
    query_texts=[f'Instruct: {INSTRUCT}\nQuery: {q["q"]}' for q in QUESTIONS]
    texts=TEXTS+query_texts
    root=HERE/'models'
    et=AutoTokenizer.from_pretrained(root/'official_embedding',local_files_only=True,padding_side='left')
    rt=AutoTokenizer.from_pretrained(root/'official_reranker',local_files_only=True,padding_side='left')
    summary={'python':platform.python_version(),'platform':platform.platform(),'embedding':{},'reranker':{}}
    for label in ['embedding_qdrant','embedding_community']:
        tok=AutoTokenizer.from_pretrained(root/label,local_files_only=True,padding_side='left')
        matches=[et.encode(x)==tok.encode(x) for x in texts]
        assert all(matches)
        summary['embedding'][label]={'official_matching_items':sum(matches),'total':len(matches),
                                     'end_token_id':tok.encode(texts[0])[-1],
                                     'end_token':tok.convert_ids_to_tokens(tok.encode(texts[0])[-1]),
                                     'no_special_tokens_last_id':tok.encode(texts[0],add_special_tokens=False)[-1]}
    tok=AutoTokenizer.from_pretrained(root/'reranker',local_files_only=True,padding_side='left')
    pairs=[f'<Instruct>: {instruction}\n<Query>: {q["q"]}\n<Document>: {TEXTS[i%80]}'
           for instruction in [DEFAULT,PERSONAL] for i,q in enumerate(QUESTIONS)]
    matches=[tok.encode(x)==rt.encode(x) for x in pairs+[PREFIX,SUFFIX]]
    assert all(matches)
    summary['reranker']={'official_matching_items':sum(matches),'total':len(matches),
                         'yes_id':tok.convert_tokens_to_ids('yes'),'no_id':tok.convert_tokens_to_ids('no'),
                         'prefix_tokens':tok.encode(PREFIX,add_special_tokens=False),
                         'suffix_tokens':tok.encode(SUFFIX,add_special_tokens=False),
                         'instruction_default':DEFAULT,'instruction_personal':PERSONAL}
    # Small, explicit fixtures for comparing the Android tokenizer byte for byte.
    fixtures={'embedding':[
        {'text':x,'input_ids':et.encode(x)}
        for x in [TEXTS[0],query_texts[0],max(texts,key=lambda x:len(et.encode(x)))]]}
    fixtures['reranker']=[
        {'instruction':instruction,'body':body,
         'input_ids':rt.encode(PREFIX,add_special_tokens=False)+rt.encode(body)+rt.encode(SUFFIX,add_special_tokens=False)}
        for instruction in [DEFAULT,PERSONAL]
        for body in [f'<Instruct>: {instruction}\n<Query>: {QUESTIONS[0]["q"]}\n<Document>: {TEXTS[0]}']]
    fixtures['prefix']=PREFIX
    fixtures['suffix']=SUFFIX
    dump(HERE/'tokenizer_fixtures.json',fixtures)
    source=json.loads((HERE/'original_hashes.json').read_text())
    changed=[x for x,sha in source.items() if hashlib.sha256(Path(x).read_bytes()).hexdigest()!=sha]
    assert not changed,changed
    summary['existing_eval_files_unchanged']=len(source)
    summary['source_changed']=changed
    manifest=json.loads((HERE/'model_manifest.json').read_text())
    checks=[]
    for label,info in manifest.items():
        metadata=json.loads((root/label/'repo_metadata.json').read_text())
        for sibling in metadata['siblings']:
            name=sibling['rfilename']
            if name not in info['files'] or not name.endswith('.onnx'):continue
            expected=sibling.get('lfs',{}).get('sha256')
            if expected:
                actual=info['files'][name]['sha256']
                assert actual==expected,(name,actual,expected)
                checks.append({'repo':info['repo'],'file':name,'sha256':actual})
    summary['model_sha256_matches_hf_lfs']=checks
    dump(HERE/'audit.json',summary)
    print(json.dumps(summary,ensure_ascii=False,indent=2))

if __name__=='__main__':main()
