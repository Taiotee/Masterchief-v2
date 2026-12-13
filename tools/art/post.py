import sys, numpy as np, cairosvg, io
from PIL import Image, ImageFilter, ImageDraw
svg, out, ring = sys.argv[1], sys.argv[2], sys.argv[3]
S=1024
img=Image.open(io.BytesIO(cairosvg.svg2png(url=svg, output_width=S, output_height=S))).convert('RGBA')
a=np.asarray(img).astype(np.float32)
rng=np.random.default_rng(7)
# metal grain + fine scratches
grain=rng.normal(0,7,(S,S))
scr=np.zeros((S,S),np.float32)
d=Image.new('L',(S,S),0); dr=ImageDraw.Draw(d)
for _ in range(140):
    x,y=rng.integers(150,870,2); L=rng.integers(8,40); ang=rng.uniform(-0.6,0.6)
    dr.line([(x,y),(x+L*np.cos(ang),y+L*np.sin(ang))],fill=int(rng.integers(40,110)),width=1)
scr=np.asarray(d).astype(np.float32)
lum=a[...,:3].mean(-1,keepdims=True)
mask=(lum>25)  # only on lit surfaces
a[...,:3]+= (grain[...,None]+scr[...,None]*0.35)*mask
# bloom
b=Image.fromarray(np.clip(a,0,255).astype(np.uint8))
hi=b.point(lambda v: 255 if v>235 else 0).convert('L')
bloom=b.filter(ImageFilter.GaussianBlur(14))
arr=np.asarray(b).astype(np.float32); bl=np.asarray(bloom).astype(np.float32)
bright=(bl[...,:3].max(-1,keepdims=True)/255.0)**3
arr[...,:3]=arr[...,:3]+bl[...,:3]*bright*0.5
# circular crop + vignette + ring
yy,xx=np.mgrid[0:S,0:S]; r=np.hypot(xx-S/2,yy-S/2)/(S/2)
arr[...,:3]*= (1-0.35*np.clip(r-0.6,0,1)/0.4)[...,None]
arr[...,3]=np.clip((1-r)*S/3,0,1)*255
o=Image.fromarray(np.clip(arr,0,255).astype(np.uint8))
dr=ImageDraw.Draw(o); rc=tuple(int(ring[i:i+2],16) for i in (0,2,4))
dr.ellipse([6,6,S-6,S-6],outline=rc+(200,),width=6)
dr.ellipse([18,18,S-18,S-18],outline=rc+(70,),width=2)
o=o.resize((384,384),Image.LANCZOS); o.save(out)
