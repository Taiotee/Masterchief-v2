from emb import *
import time
from sklearn.linear_model import LogisticRegression
X=[];Y=[];c=None
for l in open(D+"examples.txt"):
    l=l.strip()
    if l.startswith("["): c=l[1:-1]
    elif l: X.append(l);Y.append(c)
E_=np.array([emb(x) for x in X])
APPS="whatsapp youtube chrome tiktok calculator camera facebook gallery photos instagram maps gmail settings spotify telegram calendar".split()
def strip(q):
    for a in sorted(APPS,key=len,reverse=True): q=re.sub(r"\b(my |the )?(google )?"+a+r"\b( browser| app)?","the app",q)
    return q
GUARD=re.compile(r"\b(don'?t (?!want|let|block|disturb)|do not (?!disturb|want|let)|never|and (?!can|i can)|then|send|tell (?!me)|let (?!me|my|people|it|calls|anyone|the)\w+ know|call my|delete|get rid|transfer|buy|pay|book|order|wi-?fi|bluetooth)\b")
C=[l.rstrip("\n").split("\t") for l in open("cases.tsv")]
def run(name,pred,C):
    r=w=g=b=0;m=[]
    for q,t in C:
        s=strip(q); p,conf=pred(s)
        if GUARD.search(q): p="none"
        app=s!=q
        if p=="open" and not app: p="none"
        t2="open" if t.startswith("open ") else t
        if t2=="none":
            if p!="none": b+=1; m.append(f"!{q}=>{p} {conf:.2f}")
        elif p==t2: r+=1
        elif p=="none": g+=1; m.append(f"{q}=>-")
        else: w+=1; m.append(f"{q}=>{p} {conf:.2f}")
    n=sum(t!="none" for _,t in C); print(f"{name:18} right {r}/{n} wrong {w} gave up {g} | acted wrongly {b}/{len(C)-n}"); print("    ","; ".join(m)[:900])
def knn(s):
    d=E_@emb(s); o=np.argsort(-d)[:3]; sc={}
    for j in o: sc[Y[j]]=sc.get(Y[j],0)+d[j]
    p=max(sc,key=sc.get); return (p if d[o[0]]>.45 else "none"),d[o[0]]
lr=LogisticRegression(C=20,max_iter=2000,class_weight="balanced").fit(E_,Y)
def lg(th):
    def f(s):
        q=lr.predict_proba([emb(s)])[0]; i=q.argmax(); return (lr.classes_[i] if q[i]>=th else "none"),q[i]
    return f
if __name__=="__main__":


    for f in ("cases.tsv","held.tsv"):
        C=[l.rstrip("\n").split("\t") for l in open(f)]; print("==",f)
        for th in(.35,.5,.7): run(f"trained {th}",lg(th),C)
