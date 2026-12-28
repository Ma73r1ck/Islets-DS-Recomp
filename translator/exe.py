"""Shared access to Islets.exe: sections, relocations, function names, disassembly dump.
Usage: python -I exe.py <Islets.exe> <functions.json> <name or 0xVA> [max instructions]"""
import json,struct,sys,bisect,capstone
class Exe:
  def __init__(s,p,fj=None):
    s.d=d=open(p,'rb').read(); pe=struct.unpack_from('<I',d,0x3c)[0]; opt=pe+24
    s.base=struct.unpack_from('<I',d,opt+28)[0]; sh=opt+struct.unpack_from('<H',d,pe+20)[0]; s.secs=[]
    for i in range(struct.unpack_from('<H',d,pe+6)[0]):
      k=sh+40*i; vs,rva,rs,raw=struct.unpack_from('<IIII',d,k+8); s.secs.append((d[k:k+8].rstrip(b'\0').decode(),s.base+rva,vs,raw,rs))
    s.names={}
    if fj:
      for f in json.load(open(fj)): s.names[int(f['va'],16)]=f['names'][0]
    s.starts=sorted(s.names)
    s.rel=set(); rva,size=struct.unpack_from('<II',d,opt+96+40); o=s.off(s.base+rva); e=o+size
    while o<e:
      page,b=struct.unpack_from('<II',d,o)
      if b<8: break
      s.rel.update(s.base+page+(x&0xfff) for x in struct.unpack_from('<%dH'%((b-8)//2),d,o+8) if x>>12==3); o+=b
  def table(s,at,n):
    """Function names from the game's own table {name, function, variable}, instead of functions.json."""
    for i in range(n):
      nm,fn=struct.unpack_from('<II',s.d,s.off(at+12*i)); o=s.off(nm); s.names[fn]=s.d[o:s.d.index(b'\0',o)].decode()
    s.starts=sorted(s.names)
  def off(s,va):
    for _,a,_,raw,rs in s.secs:
      if a<=va<a+rs: return raw+va-a
  def sec(s,va): return next((n for n,a,vs,_,rs in s.secs if a<=va<a+max(vs,rs)),None)
  def u32(s,va):
    o=s.off(va); return None if o is None else struct.unpack_from('<I',s.d,o)[0]
  def f64(s,va): return struct.unpack_from('<d',s.d,s.off(va))[0]
  def cstr(s,va):
    o=s.off(va)
    if o is None: return None
    b=s.d[o:s.d.index(b'\0',o)][:80]
    return b.decode('latin1') if b and all(32<=c<127 for c in b) else None
  def end(s,va):
    k=bisect.bisect_right(s.starts,va); return s.starts[k] if k<len(s.starts) else va+4096
if __name__=='__main__':
  x=Exe(sys.argv[1],sys.argv[2]); md=capstone.Cs(capstone.CS_ARCH_X86,capstone.CS_MODE_32); md.detail=True
  for q in sys.argv[3].split(','):
    va=int(q,16) if q.startswith('0x') else next(v for v,n in x.names.items() if n==q)
    o=x.off(va); end=x.end(va) if va in x.names else va+400
    print('==',x.names.get(va),hex(va),end-va)
    for n,i in enumerate(md.disasm(x.d[o:o+min(end-va,1<<16)],va)):
      if n>=int(sys.argv[4]) : break
      c=''
      for a in range(i.address,i.address+i.size-3):
        if a in x.rel:
          v=x.u32(a); c+=' ; %s %r'%(x.sec(v),x.cstr(v) if x.sec(v)=='.rdata' else (hex(x.u32(v)) if x.off(v) else 'bss'))
      print('%x  %-6s %s%s'%(i.address,i.mnemonic,i.op_str,c))
      if i.mnemonic=='int3': break
