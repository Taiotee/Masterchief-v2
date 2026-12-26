# Packs the sentence model (all-MiniLM-L6-v2, Apache 2.0) with whole-number weights and the command chooser into one file.
import warnings; warnings.filterwarnings("ignore")
import t1, struct, hashlib
from emb import *
out=bytearray(b"SPB1")
def text(s): b=s.encode(); out.extend(struct.pack("<i",len(b))+b)
def floats(a): a=np.asarray(a,"<f4").ravel(); out.extend(struct.pack("<i",a.size)+a.tobytes())
def quant(a):   # one scale per row
    s=np.abs(a).max(1)/127; s[s==0]=1; q=np.round(a/s[:,None]).astype(np.int8); out.extend(struct.pack("<ii",*a.shape)+s.astype("<f4").tobytes()+q.tobytes()); return q*s[:,None]
words=[w.rstrip("\n") for w in open(D+"vocab.txt",encoding="utf8")]; text("\n".join(words))
def Q(n): W[n]=quant(W[n]).astype(np.float32)
Q("embeddings.word_embeddings.weight"); W["embeddings.position_embeddings.weight"]=W["embeddings.position_embeddings.weight"][:64]+W["embeddings.token_type_embeddings.weight"][0]; floats(W["embeddings.position_embeddings.weight"])
W["embeddings.token_type_embeddings.weight"]=np.zeros((2,384),np.float32)
for s in(".weight",".bias"): floats(W["embeddings.LayerNorm"+s])
for l in range(6):
    p=f"encoder.layer.{l}."
    for n in("attention.self.query","attention.self.key","attention.self.value","attention.output.dense","intermediate.dense","output.dense"): Q(p+n+".weight"); floats(W[p+n+".bias"])
    for n in("attention.output.LayerNorm","output.LayerNorm"):
        for s in(".weight",".bias"): floats(W[p+n+s])
E2=np.array([emb(x) for x in t1.X]); from sklearn.linear_model import LogisticRegression
lr=LogisticRegression(C=20,max_iter=3000,class_weight="balanced").fit(E2,t1.Y); t1.lr=lr
text("\n".join(lr.classes_)); floats(lr.coef_); floats(lr.intercept_)
open("brain-1.bin","wb").write(out); print(len(out)/1e6,"MB",hashlib.sha256(out).hexdigest())
for f in("cases.tsv","held.tsv"): t1.run(f,t1.lg(.5),[l.rstrip("\n").split("\t") for l in open(f)])
open("ref.txt","w").write("\n".join(f"{x}\t{lr.classes_[q.argmax()]}\t{q.max():.4f}" for x in ["how much juice have i got left","café naïve résumé!","i'm turning in for the night","what's the capital of france"] for q in [lr.predict_proba([emb(x)])[0]]))
print(open("ref.txt").read())
