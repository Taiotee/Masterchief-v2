import re,unicodedata,numpy as np
from math import sqrt
from scipy.special import erf
from safetensors.numpy import load_file
import os; D=os.path.dirname(os.path.abspath(__file__))+"/"
W={k.replace("bert.",""):v.astype(np.float32) for k,v in load_file(D+"model.safetensors").items() if v.dtype!=np.int64}
V={w.rstrip("\n"):i for i,w in enumerate(open(D+"vocab.txt",encoding="utf8"))}
def ids(t):
    t="".join(ch for ch in unicodedata.normalize("NFD",t.lower()) if unicodedata.category(ch)!="Mn"); o=[V["[CLS]"]]
    for w in re.findall(r"[^\W_]+|[^\w\s]|_",t):
        i=0; r=[]
        while i<len(w):
            for j in range(len(w),i,-1):
                p=("##" if i else "")+w[i:j]
                if p in V: r.append(V[p]); i=j; break
            else: r=[V["[UNK]"]]; break
        o+=r
    return o[:63]+[V["[SEP]"]]
def ln(x,n): m=x.mean(-1,keepdims=True); s=((x-m)**2).mean(-1,keepdims=True); return (x-m)/np.sqrt(s+1e-12)*W[n+".weight"]+W[n+".bias"]
def gelu(x): return x*0.5*(1+erf(x/sqrt(2)))
def lin(x,n): return x@W[n+".weight"].T+W[n+".bias"]
def emb(t):
    i=ids(t); x=W["embeddings.word_embeddings.weight"][i]+W["embeddings.position_embeddings.weight"][:len(i)]+W["embeddings.token_type_embeddings.weight"][0]
    x=ln(x,"embeddings.LayerNorm")
    for l in range(6):
        p=f"encoder.layer.{l}."; h=lambda n:lin(x,p+"attention.self."+n).reshape(len(i),12,32).transpose(1,0,2)
        a=h("query")@h("key").transpose(0,2,1)/sqrt(32); a=np.exp(a-a.max(-1,keepdims=True)); a/=a.sum(-1,keepdims=True)
        o=(a@h("value")).transpose(1,0,2).reshape(len(i),384); x=ln(x+lin(o,p+"attention.output.dense"),p+"attention.output.LayerNorm")
        x=ln(x+lin(gelu(lin(x,p+"intermediate.dense")),p+"output.dense"),p+"output.LayerNorm")
    e=x.mean(0); return e/np.linalg.norm(e)
