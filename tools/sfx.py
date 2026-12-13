import numpy as np, wave, sys, os
SR=22050
out=sys.argv[1]
def env(n,a=0.01,r=0.3):
    t=np.arange(n)/SR; e=np.minimum(1,t/a)*np.exp(-t/max(r,1e-3)); return e
def tone(f0,f1,dur,shape='sine',a=0.01,r=0.3,vib=0):
    n=int(SR*dur); t=np.arange(n)/SR
    f=np.linspace(f0,f1,n)+vib*np.sin(2*np.pi*6*t)*f0*0.01
    ph=2*np.pi*np.cumsum(f)/SR
    if shape=='sine': w=np.sin(ph)
    elif shape=='tri': w=2/np.pi*np.arcsin(np.sin(ph))
    else: w=np.sign(np.sin(ph))*0.4
    return w*env(n,a,r)
def mix(*parts):
    n=max(len(p[1])+int(p[0]*SR) for p in parts); o=np.zeros(n)
    for off,s in parts: i=int(off*SR); o[i:i+len(s)]+=s
    return o
def shimmer(o,amt=0.35,d=0.045):
    k=int(d*SR); y=o.copy()
    for i in range(1,5): y[k*i:]+=o[:-k*i]*(amt**i)
    return y
def save(name,o):
    o=o/ (np.max(np.abs(o))+1e-9)*0.8
    with wave.open(os.path.join(out,name+'.wav'),'w') as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR); w.writeframes((o*32767).astype(np.int16).tobytes())
# boot: low sweep + rising arpeggio + shimmer
boot=mix((0,tone(55,110,1.6,'tri',0.3,0.9)*0.6),*[(0.35+i*0.12,tone(f,f,0.5,'sine',0.005,0.35)) for i,f in enumerate([392,523,659,784,1046])])
save('sfx_boot',shimmer(boot,0.4,0.06))
save('sfx_wake',shimmer(tone(600,1400,0.35,'sine',0.01,0.25)+0.5*tone(1200,2600,0.35,'sine',0.02,0.2)))
save('sfx_send',tone(1400,900,0.12,'tri',0.002,0.06))
save('sfx_reply',shimmer(mix((0,tone(880,880,0.25,'sine',0.003,0.2)),(0.09,tone(1318,1318,0.35,'sine',0.003,0.25))),0.3,0.04))
save('sfx_chief',mix((0,tone(180,140,0.25,'square',0.002,0.12)),(0.12,tone(240,240,0.2,'tri',0.002,0.1))))
save('sfx_alert',mix(*[(i*0.16,tone(988,988,0.12,'tri',0.002,0.08)) for i in range(3)]))
save('sfx_error',mix((0,tone(330,220,0.25,'square',0.002,0.15)),(0.18,tone(220,160,0.3,'square',0.002,0.2))))
save('sfx_tick',tone(2400,2000,0.03,'sine',0.001,0.015))
