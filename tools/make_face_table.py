# Turns OpenCV's table for finding faces into a shorter one, read by FaceFinder.kt.
# Usage, from the repository: python3 tools/make_face_table.py path/to/haarcascade_frontalface_alt2.xml (from the package opencv-python-headless 4)
import xml.etree.ElementTree as E,struct,sys
f=sys.argv[1]
r=E.parse(f).getroot().find('cascade')
feats=[[tuple(float(v) for v in q.text.split()) for q in x.find('rects')] for x in r.find('features')]
assert all(x.find('tilted') is None or x.find('tilted').text.strip()=='0' for x in r.find('features'))
o=bytearray(b'XF1\0');st=r.find('stages');o+=struct.pack('>H',len(st));N=0
for s in st:
    w=s.find('weakClassifiers');o+=struct.pack('>Hf',len(w),float(s.find('stageThreshold').text))
    for t in w:
        n=t.find('internalNodes').text.split();l=[float(v) for v in t.find('leafValues').text.split()]
        assert len(n)==8 and len(l)==3,(n,l);N+=1
        for k in(0,4):
            a,b,i,th=int(n[k]),int(n[k+1]),int(n[k+2]),float(n[k+3]);R=feats[i];assert len(R) in(2,3)
            o+=struct.pack('>bbfB',a,b,th,len(R))
            for x,y,ww,hh,c in R:assert c==int(c);o+=struct.pack('>BBBBb',int(x),int(y),int(ww),int(hh),int(c))
        o+=struct.pack('>3f',*l)
D='core/src/main/resources/com/xlab/core/face/'
open(D+'frontal.table','wb').write(o)
h=open(f).read();h=h[h.index('<!--')+4:h.index('-->')]
open(D+'LICENSE.txt','w').write('frontal.table holds the numbers of haarcascade_frontalface_alt2.xml from OpenCV in a shorter form.\n'+h)
print(N,len(o))
