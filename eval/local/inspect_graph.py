"""Read ONNX protobuf structure without loading large weight payloads."""
import collections
import json
import struct
import sys
from pathlib import Path
import onnx

def varint(f):
    value=0; shift=0
    while True:
        b=f.read(1)
        if not b: raise EOFError
        byte=b[0];value|=(byte&127)<<shift
        if byte<128:return value
        shift+=7

def fields(f,end):
    while f.tell()<end:
        key=varint(f); tag=key>>3;wire=key&7
        if wire==0:yield tag,wire,varint(f),None
        elif wire==2:
            size=varint(f);start=f.tell();yield tag,wire,size,start
            f.seek(start+size)
        elif wire in (1,5):
            size=8 if wire==1 else 4;start=f.tell();yield tag,wire,size,start;f.seek(start+size)
        else: raise ValueError(wire)

def main(path):
    nodes=[];initializers=[];inputs=[];outputs=[]
    with path.open('rb') as f:
        for tag,wire,size,start in fields(f,path.stat().st_size):
            if tag!=7:continue
            for gt,gw,gs,gstart in fields(f,start+size):
                if gt==1:
                    node=onnx.NodeProto();node.ParseFromString(f.read(gs));nodes.append(node)
                elif gt==5:
                    summary={'dims':[]}
                    for it,iw,isz,istart in fields(f,gstart+gs):
                        if it==8:summary['name']=f.read(isz).decode()
                        elif it==2:summary['dtype']=isz
                        elif it==1 and iw==0:summary['dims'].append(isz)
                        elif it==1 and iw==2:
                            for _ in range(100):
                                if f.tell()>=istart+isz:break
                                summary['dims'].append(varint(f))
                    initializers.append(summary)
                elif gt in (11,12):
                    x=onnx.ValueInfoProto();x.ParseFromString(f.read(gs));(inputs if gt==11 else outputs).append(str(x))
    summary={'path':str(path),'operators':dict(collections.Counter(n.domain+':'+n.op_type for n in nodes)),
             'inputs':inputs,'outputs':outputs,'initializers':initializers,
             'last_nodes':[{'name':n.name,'op':n.domain+':'+n.op_type,'inputs':list(n.input),'outputs':list(n.output),'attributes':[str(a) for a in n.attribute]} for n in nodes[-30:]]}
    out=path.parent.parent/(path.stem+'_graph.json');out.write_text(json.dumps(summary,indent=2))
    print(json.dumps({k:v for k,v in summary.items() if k!='initializers'},indent=2))

if __name__=='__main__':main(Path(sys.argv[1]))
