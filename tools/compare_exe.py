# Shows where two builds of the same Windows program differ: compare_exe.py a.exe b.exe
import struct,sys
def load(p):
    b=bytearray(open(p,'rb').read());pe=struct.unpack_from('<I',b,0x3c)[0]
    n,ts,osz=struct.unpack_from('<H',b,pe+6)[0],struct.unpack_from('<I',b,pe+8)[0],struct.unpack_from('<H',b,pe+20)[0]
    o=pe+24;secs=[]
    for i in range(n):
        s=o+osz+40*i;nm=bytes(b[s:s+8]).rstrip(b'\0').decode();vs,va,rs,ro=struct.unpack_from('<IIII',b,s+8);secs.append((nm,va,vs,ro,rs))
    print(p,len(b),'ts',hex(ts),'linker',b[o+2],b[o+3],'secdir',struct.unpack_from('<II',b,o+112+32),secs);return b,secs,pe
a,sa,pe=load(sys.argv[1]);b,sb,_=load(sys.argv[2])
if len(a)==len(b):
    d=[i for i in range(len(a)) if a[i]!=b[i]]
    print('differing bytes',len(d));runs=[]
    for i in d:
        if runs and i-runs[-1][1]<=8: runs[-1][1]=i
        else: runs.append([i,i])
    for s,e in runs[:40]:
        w=[n for n,va,vs,ro,rs in sa if ro<=s<ro+rs]; print(hex(s),e-s+1,w or 'headers',bytes(a[s:e+1]).hex()[:80],bytes(b[s:e+1]).hex()[:80])
