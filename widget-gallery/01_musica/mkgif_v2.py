# video -> circular 360 GIF, 6 fps: matte skin + palette that protects teeth, lips and skin
import sys,subprocess,glob,os,shutil
import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage as nd
from skinfix import mask_for
src,out=sys.argv[1],sys.argv[2]
CLOSED='closed' in sys.argv[3:]   # lips never open: no teeth to protect
d='/tmp/v2_'+os.path.basename(out); shutil.rmtree(d,ignore_errors=True); os.makedirs(d)
subprocess.run(['ffmpeg','-loglevel','error','-y','-i',src,'-vf','fps=6,crop=min(iw\\,ih):min(iw\\,ih),scale=720:720:flags=lanczos',d+'/%03d.png'],check=True)
def matte(a):
    m=mask_for(a).astype(float)
    R,G,B=a[...,0],a[...,1],a[...,2]
    red=(R/np.maximum(G,1)> (1.9 if CLOSED else 2.05))&(R>90)&(m>0)
    red[:int(.38*720)]=False; red[int(.62*720):]=False
    lab,n=nd.label(nd.binary_closing(red,iterations=5)); lips=np.zeros(R.shape)
    if n:                                                            # mouth = biggest strong-red blob, filled
        ar=nd.sum(red,lab,range(1,n+1)); k0=1+int(np.argmax(ar))
        if CLOSED:                                                   # lowest central blob
            cm=nd.center_of_mass(red,lab,range(1,n+1)); c=[(cm[i][0],i) for i in range(n) if ar[i]>150 and 270<cm[i][1]<450]
            if c: k0=1+max(c)[1]
        lips=nd.binary_dilation(nd.binary_fill_holes(nd.binary_closing(lab==k0,iterations=14)),iterations=2).astype(float)
    teeth=nd.binary_dilation((a.min(2)>120)&(a.max(2)-a.min(2)<48)&(m>=0),iterations=3)
    if CLOSED: teeth[:]=False
    teeth[:int(.36*720)]=False; teeth[int(.64*720):]=False
    lips=nd.gaussian_filter(np.maximum(lips,teeth),2)
    w=nd.gaussian_filter(nd.binary_erosion(m>0,iterations=2).astype(float),3)*np.clip(1-1.5*lips,0,1)
    L=a.mean(2); s=28
    den=nd.gaussian_filter(m,s)+1e-3
    base=nd.gaussian_filter(L*m,s)/den
    ex=np.clip(L-base-6,0,None)                                      # highlights over local tone
    k=(L-.7*ex)/np.maximum(L,1)
    o=a*k[...,None]
    # red blotches: pull the R/G ratio toward the face median
    sk=m>0
    if sk.sum()>500:
        lr=np.log(np.maximum(o[...,0],1)/np.maximum(o[...,1],1)); med=np.median(lr[sk])
        e=np.clip(lr-med,0,None)*.75; e=nd.gaussian_filter(e*m*(1-np.clip(lips,0,1)),4)
        o=np.stack([o[...,0]*np.exp(-e*.35),o[...,1]*np.exp(e*.65),o[...,2]*np.exp(e*.45)],2)
    return np.clip(a*(1-w[...,None])+o*w[...,None],0,255)
M=Image.new('L',(1440,1440),0); ImageDraw.Draw(M).ellipse((0,0,1439,1439),fill=255); M=M.resize((360,360),Image.LANCZOS)
fr=[]
for f in sorted(glob.glob(d+'/*.png')):
    a=np.asarray(Image.open(f).convert('RGB'),np.float32)
    s=Image.fromarray(matte(a).astype('uint8')).resize((360,360),Image.LANCZOS)
    bg=Image.new('RGB',(360,360)); bg.paste(s,(0,0),M); fr.append(bg)
# one shared palette (steady background), trained with extra weight on face and mouth
tiles=[]
for q in fr[::2]:
    tiles.append(np.asarray(q.resize((180,180),Image.LANCZOS)).reshape(-1,3))
    tiles.append(np.asarray(q.crop((110,80,250,220))).reshape(-1,3))
    p=np.asarray(q.crop((130,130,230,205))).reshape(-1,3).astype(int)
    t=p[(p.min(1)>135)&(p.max(1)-p.min(1)<45)]
    if len(t): tiles.append(np.repeat(t,12,0).astype('uint8'))
P=np.concatenate(tiles)
from scipy.cluster.vq import kmeans2
rng=np.random.default_rng(1); S=P[rng.choice(len(P),60000)].astype(float)
C,_=kmeans2(S,255,minit='++',seed=1,iter=25)
C=np.vstack([[0,0,0],C]).clip(0,255).round().astype('uint8')
pal=Image.new('P',(1,1)); pal.putpalette(C.flatten().tolist())
G=[q.quantize(palette=pal,dither=Image.Dither.FLOYDSTEINBERG) for q in fr]
G[0].save(out,save_all=True,append_images=G[1:],duration=167,loop=0,optimize=False)
print(out,len(G),os.path.getsize(out))
