"""Prototype translator: 32-bit x86 GML code (YYC, clang/MSVC ABI) -> ARM64 for the 64-bit engine.

The idea
  RValue is 16 bytes on both sides. Everything else GML code touches directly (stack slots,
  RValue*[] argument arrays, SYYStackTrace, SWithIterator, vtables) consists of 4-byte words
  that are 8-byte words in the 64-bit engine. So the guest stack is doubled: the word at
  frame offset X lives at 2X and is 8 bytes wide, while an RValue (or a double accessed in
  halves) that starts at X starts at 2X and keeps its inner offsets.
Pass 1 follows frame addresses and argument arrays through the control flow and finds where
the RValues are. Pass 2 emits code. Whatever is ambiguous raises Unsupported.
Conventions: x64_to_arm64.py register map, x28 = guest stack, callee reserves the return slot,
x87 values live in d16.., a double result is returned in d0.
Known gaps of the prototype: exception funclets are not translated, fistp overflow.
"""
import pathlib
import struct
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "tools"))
import capstone  # noqa: E402
from capstone import x86 as X  # noqa: E402

import x64_to_arm64 as B  # noqa: E402
from x64_to_arm64 import Unsupported  # noqa: E402

FULL = {}
for _r in ("eax", "ebx", "ecx", "edx"):
    for _n in (_r, _r[1:], _r[1] + "l", _r[1] + "h"):
        FULL[_n] = _r
for _r in ("esi", "edi", "ebp", "esp"):
    FULL[_r] = FULL[_r[1:]] = _r
HIGH = {"ah": 9, "bh": 19, "ch": 0, "dh": 1}
REGS = ("eax", "ebx", "ecx", "edx", "esi", "edi", "ebp", "esp")
VT = {0: 8, 4: 16, 8: 24}                  # MSVC vtable offset -> Itanium (two destructor slots)
STACK_TRACE, GLOBAL, OWNER = 0x2123C98, 0x21293C8, 0x2123CA8
POINTERS = {STACK_TRACE, GLOBAL, OWNER}    # 4-byte globals of the engine that hold pointers
ENGINE = 0x1A2BE00                         # the game's own code ends below this address
FREE, STRING_DEC = 0x401530, 0x401710      # to be supplied by the 64-bit runtime
BUILDER, OP_ERROR = 0x4028D0, 0x402720     # likewise: string builder and "unable to do a+b" message
DIVIDE = (0x1CBCA20, 0x1CBCAD0)            # __alldiv, __allrem: 64-bit division helpers of the CRT
NATIVE = (FREE, STRING_DEC, BUILDER, OP_ERROR)
MEM, REG, IMM = X.X86_OP_MEM, X.X86_OP_REG, X.X86_OP_IMM

# Signatures: R RValue*, A RValue*[], W struct of words, d 8 bytes by value, g any word.
# Result: g word, b bool, d double, q int64, P RValue*, O object, =k argument k.  "out": filled RValue.
SIGS = {
    0x1A75420: ("d", "g", None), 0x1A75410: ("d", "g", None), 0x1A75400: ("d", "g", None), 0x1A62E70: ("dd", "d", None),  # __int64
    0x1A807D0: ("ggg", "v", None), 0x1A7AA60: ("gggg", "v", None), 0x1A4DA10: ("", "v", None),
    0x1A44990: ("ggRggA", "=2", 2), 0x1A66050: ("gggRgg", "b", 3), 0x1A5C1B0: ("RRdg", "g", None),
    0x1A423A0: ("g", "v", None), 0x1A2F070: ("R", "d", None), 0x1A42300: ("g", "v", None),
    0x1A66D20: ("gggR", "b", None), 0x1A3F680: ("", "O", None), 0x1A47C40: ("g", "v", None),
    0x1A446A0: ("g", "v", None), 0x1A47C20: ("g", "g", None), 0x1A44D20: ("gggR", "b", 3),
    0x1A2DB10: ("R", "b", None), 0x1A65EB0: ("gggR", "b", 3), 0x1A67820: ("gggR", "b", None),
    0x1A47C30: ("g", "v", None), 0x1A47C00: ("g", "v", None), 0x1A4BC80: ("gg", "v", None),
    0x1A677B0: ("RggR", "b", None), 0x1A2EB80: ("R", "g", None), 0x1A47C10: ("gg", "P", None),
    0x1A806E0: ("gggA", "b", None), 0x1A67200: ("gggRgg", "b", 3), 0x1A66A50: ("RggR", "b", None),
    0x1A2ECD0: ("R", "q", None), 0x1A302A0: ("g", "v", None), 0x1A45510: ("Rg", "v", None),
    0x1A44580: ("Rg", "v", None), 0x1A300F0: ("RR", "v", None), 0x1A63110: ("RgA", "=0", 0),
    0x1A62FF0: ("RgA", "=0", 0), 0x1A62CF0: ("RgA", "=0", 0), FREE: ("R", "v", None),
    0x1A44740: ("gg", "O", None), 0x1CBC7F7: ("g", "g", None), 0x1A45400: ("Rgg", "v", 0),
    0x1A44E40: ("WWWR", "g", None), 0x1A44CF0: ("WWW", "b", None), 0x1A45310: ("WWW", "v", None),
    0x1A2F8D0: ("WWWR", "v", None), 0x1A44840: ("ggRggA", "=2", 2), 0x1A6C9E0: ("gA", "v", None),
    0x1A670D0: ("RggRgg", "b", 3), 0x1A44A60: ("ggRgRA", "=2", 2), 0x1A7AA70: ("R", "v", None),
    0x1A66AC0: ("gggR", "b", None), 0x1A2D7C0: ("Rg", "P", None), 0x1A62C80: ("RgR", "v", None),
    0x1A66EB0: ("RggR", "b", 3), 0x1A7ADD0: ("ggRRR", "v", None), 0x1A88850: ("Rggg", "=0", 0), 0x1A62C10: ("RRgg", "=0", 0), 0x1A66A20: ("gggR", "b", None),
    # taken from the prototypes in YoYo.lib 2022.6.1.40 (sigcheck.py)
    0x1A88C20: ("gRR", "g", None), 0x1A919E0: ("ggR", "g", None), 0x1A88980: ("gggR", "v", None),
    0x1A6CB50: ("gA", "v", None), 0x1A44DC0: ("g", "O", None), 0x1A44E30: ("g", "O", None),
    0x1A66F30: ("g", "O", None),
    OP_ERROR: ("gRR", "v", None), 0x1CC1490: ("dd", "d", None), 0x1A50A10: ("", "g", None),
}


def decoder():
    md = capstone.Cs(capstone.CS_ARCH_X86, capstone.CS_MODE_32)
    md.detail = True
    return md


class Program:
    """The executable plus everything learned about its functions."""

    def __init__(self, exe, shapes):
        self.exe, self.md, self.shapes, self.memo = exe, decoder(), shapes, {}
        self.gcell = {a: a for a in POINTERS}

    def script(self, va):
        return self.exe.names.get(va, "").startswith("gml_Script_")

    def stub(self, va):
        return va >= ENGINE or va in SIGS or va in NATIVE or va in self.exe.names

    def sig(self, va):
        """(stack args, result, bytes popped by the callee, this kind, edx kind)"""
        if va in SIGS:
            return SIGS[va][0], SIGS[va][1], 0, "", ""
        if va == STRING_DEC:
            return "", "v", 0, "g", ""
        if va in DIVIDE:
            return "dd", "q", 16, "", ""
        if va == BUILDER:
            return "R", "g", 4, "g", ""
        if va in self.exe.names:
            return ("ggRgA", "=2", 0, "", "") if self.script(va) else ("gg", "v", 0, "", "")
        if va >= ENGINE:
            s = self.shapes.get("0x%x" % va)
            if s is None or s["pop"] not in ([0], []):
                raise Unsupported("engine function %#x of unknown shape" % va)
            n = max([k + 2 for k in s["wide"]] + [a + 1 for a in s["args"]] + [1 if not s["pop"] else 0])
            t, k = "", 0
            while k < n:
                w = k in s["wide"]
                t, k = t + "gd"[w], k + 1 + w
            return t, "d" if s["x87ret"] else "g", 0, "", ""
        if va not in self.memo:
            self.memo[va] = "recursive helper"
            try:
                self.memo[va] = Scan(self, va).signature()
            except Unsupported as e:
                self.memo[va] = "helper %#x: %s" % (va, e)
        if type(self.memo[va]) is str:
            raise Unsupported(self.memo[va])
        return self.memo[va]


def words(sig):
    """Stack word index and type of every parameter."""
    k = 0
    for t in sig:
        yield k, t
        k += 1 + (t == "d")


def merge(p, q):
    """Join of two values. Frame addresses that differ become ("W", base, r): a pointer walking through
    the frame, r = its common offset modulo 16 or None; ("X",) = perhaps a frame address, never stepped;
    ("Y",) = perhaps the list of a with iterator."""
    if p == q:
        return p
    it = [type(v) is tuple and v[0] in "IY" for v in (p, q)]
    if all(it) and p[0] == q[0] == "I" and p[2] == q[2]:
        return "I", p[1] | q[1], p[2]
    if any(it):
        return ("Y",)
    f = [type(v) is tuple and v[0] in "FWX" for v in (p, q)]
    if all(f) and "X" not in (p[0], q[0]) and p[1] == q[1]:
        a, b = (v[2] if v[2] is None else v[2] % 16 for v in (p, q))
        return "W", p[1], a if a == b else None
    return ("X",) if any(f) else None


class Scan:
    """Pass 1: decode by control flow, then abstract interpretation to a fixed point."""

    def __init__(self, prog, va):
        self.p, self.x, self.start = prog, prog.exe, va
        self.end = prog.exe.end(va)
        self.tables = {}
        self.decode()
        self.flow()

    def decode(self):
        self.code, self.labels, todo = {}, set(), [self.start]
        d, off = self.x.d, self.x.off
        while todo:
            a = todo.pop()
            while a not in self.code:
                run = list(self.p.md.disasm(d[off(a):off(a) + 15 * 24], a, 24))
                if not run:
                    raise Unsupported("undecoded bytes")
                for i in run:
                    a = i.address + i.size
                    if i.address in self.code:
                        a = i.address
                        break
                    self.code[i.address] = i
                    m = i.mnemonic
                    if m == "jmp":
                        o = i.operands[0]
                        if o.type == IMM and self.start <= o.imm < self.end:
                            self.labels.add(o.imm)
                            todo.append(o.imm)
                        elif o.type == MEM:
                            t = []
                            while len(t) < 512:
                                v = self.x.u32(o.mem.disp + 4 * len(t))
                                if not self.start <= v < self.end or o.mem.disp + 4 * len(t) in self.code:
                                    break
                                t.append(v)
                            if o.mem.base or not o.mem.index or o.mem.scale != 4 or not t:
                                raise Unsupported("indirect jump")
                            self.tables[i.address] = t
                            self.labels.update(t)
                            todo += t
                        a = None
                        break
                    if m in ("ret", "int3", "ud2"):
                        a = None
                        break
                    if i.group(X.X86_GRP_JUMP):
                        t = i.operands[0].imm
                        if not self.start <= t < self.end:
                            raise Unsupported("conditional jump out of the function")
                        self.labels.add(t)
                        todo.append(t)
                if a is None:
                    break
        self.order = sorted(self.code)
        for p, q in zip(self.order, self.order[1:]):
            if p + self.code[p].size > q:
                raise Unsupported("overlapping instructions")

    # values: ("F", base, offset) frame address, ("A", k) incoming parameter, "AV" argument
    # array, ("M", address of the load), ("I", loads, location) a word that is the list of a with
    # iterator if one lives there, "LA" and "LV" the two halves of a YYLocalArgs block on the heap,
    # None unknown. Bases: E entry esp, F after alignment.
    def flow(self):
        """Repeated until the places of all with iterators are known from the start."""
        self.known, self.final = set(), False
        for _ in range(6):
            self.once()
            now = {k for k in self.withs if k[0] == "F"}
            if now == self.known:
                if self.final or not now:
                    break
                self.final = True
            else:
                self.known, self.final = now, False
        else:
            raise Unsupported("no fixed point for iterators")
        self.zones()

    def once(self):
        first = dict.fromkeys(REGS)
        first.update(esp=("F", "E", 0), ecx=("A", "c"), edx=("A", "d"))
        self.at, self.fp, self.lv = {}, {}, {}
        self.pinned = any(i.mnemonic == "mov" and i.op_str == "esi, esp" for i in self.code.values())
        self.rv, self.arr, self.eight, self.half, self.kept, self.withs = (set() for _ in range(6))
        self.big, self.vtload, self.params, self.combine = set(), set(), {}, {}
        self.wide_args, self.ret, self.pop, self.iterload = set(), None, None, {}
        self.live_in, self.maxarg, self.gptr = set(), -1, set()
        entry = {self.start: (first, {}, 0)}
        todo = [self.start]
        rounds = 0
        while todo:
            rounds += 1
            if rounds > 40 * (len(self.labels) + 5):
                raise Unsupported("no fixed point")
            a = todo.pop()
            regs, slots, fp = entry[a]
            regs, slots = dict(regs), dict(slots)
            while True:
                i = self.code[a]
                self.at[a], self.fp[a] = dict(regs), fp
                m = i.mnemonic
                fp = self.step(i, regs, slots, fp)
                nxt = []
                if m == "jmp":
                    o = i.operands[0]
                    if a in self.tables:
                        nxt = self.tables[a]
                    elif self.start <= o.imm < self.end:
                        nxt = [o.imm]
                    else:
                        self.tail(i, regs, slots)
                elif i.group(X.X86_GRP_JUMP):
                    nxt = [i.operands[0].imm]
                for t in nxt:
                    self.join(entry, todo, t, regs, slots, fp)
                a += i.size
                if m in ("jmp", "ret", "int3", "ud2") or a not in self.code:
                    break
                if a in self.labels:
                    self.join(entry, todo, a, regs, slots, fp)
                    break

    def zones(self):
        # a frame address kept in the frame: an element of an argument array, or a spilled array
        self.rv |= self.kept - self.arr - self.withs
        # The compiler reuses the slot of a with iterator (4 pointers) for an RValue at another time.
        # Both start at 2X and fit; the game itself reads only the third pointer, to delete it (iterload, withs.py).
        if self.withs & self.arr:
            raise Unsupported("object is both an iterator and an array")
        for k in self.rv & self.arr:
            raise Unsupported("object is both an RValue and an array")
        # RValues, then 8-byte values accessed in halves
        self.zone = {}
        for size, roots in ((16, self.rv | self.big), (8, {k for k in self.eight if (k[0], k[1] + 4) in self.half})):
            for b, o in sorted(roots):
                have = {self.zone.get((b, o + d)) for d in range(0, size, 4)}
                if have == {None}:
                    for d in range(0, size, 4):
                        self.zone[b, o + d] = o
                elif len(have) != 1 or None in have:
                    raise Unsupported("overlapping objects in the frame at %s-%d (%d)" % (b, -o, size))
        if any(self.zone.get(k, k[1]) != k[1] for k in self.withs):
            raise Unsupported("iterator or instance pointer inside another object")

    def join(self, entry, todo, t, regs, slots, fp):
        if t not in entry:
            entry[t] = dict(regs), dict(slots), fp
            todo.append(t)
            return
        r, s, f = entry[t]
        if f != fp:
            raise Unsupported("x87 depth differs at a label")
        if r["esp"] != regs["esp"]:
            raise Unsupported("stack depth differs at a label")
        nr = {k: merge(v, regs[k]) for k, v in r.items()}
        ns = {k: merge(v, slots[k]) for k, v in s.items() if k in slots}
        ns = {k: v for k, v in ns.items() if v is not None or s[k] is None}
        if nr != r or ns != s:
            entry[t] = nr, ns, fp
            if t not in todo:
                todo.append(t)

    def name(self, r):
        return self.cur.reg_name(r)

    def frame(self, op, regs):
        """Frame location of a memory operand, or None."""
        m = op.mem
        v = regs.get(self.name(m.base)) if m.base else None
        if type(v) is tuple and v[0] == "F":
            if m.index:
                raise Unsupported("indexed frame access")
            return v[1], v[2] + m.disp
        return None

    def touch(self, op, regs, slots):
        """Bookkeeping common to all memory operands."""
        m = op.mem
        if m.segment == X.X86_REG_FS:
            return
        for r in (m.base, m.index):
            if r and type(regs[self.name(r)]) is tuple and regs[self.name(r)][0] == "A" and self.name(r) in ("ecx", "edx"):
                self.live_in.add(regs[self.name(r)][1])
        loc = self.frame(op, regs)
        if loc:
            if op.size == 8:
                if not (self.name(m.base) == "esp" and self.pinned):     # else a parameter being passed
                    self.eight.add(loc)
            elif op.size == 16:
                self.big.add(loc)
            elif op.size == 4:
                self.half.add(loc)
            if loc[0] == "E" and loc[1] >= 4:
                k = (loc[1] - 4) // 4
                self.maxarg = max(self.maxarg, k + (op.size == 8))
                if op.size == 8:
                    self.wide_args.add(k)
        elif m.base:
            v = regs[self.name(m.base)]
            if type(v) is tuple and v[0] == "A" and (m.disp in (8, 12) or op.size == 8) and not m.index:
                self.params[v[1]] = "R"
            if type(v) is tuple and v[0] == "M":             # pointer read from an RValue of the image
                q = next(p for p in self.code[v[1]].operands if p.type == MEM)
                if not q.mem.base and not q.mem.index and q.mem.disp & 0xFFFFFFFF not in POINTERS:
                    self.gptr.add(v[1])

    def use(self, v, kind):
        """A value is passed as a parameter of the given type."""
        if type(v) is not tuple:
            return
        if v[0] == "A":
            if v[1] in ("c", "d"):
                self.live_in.add(v[1])
            if kind in "RA":
                self.params[v[1]] = kind
        elif v[0] == "F":
            if kind == "R":
                self.rv.add(v[1:])
            elif kind in "AW":
                (self.arr if kind == "A" else self.withs).add(v[1:])
            else:
                raise Unsupported("frame object passed to %s as an unknown type" % self.target)

    def call(self, target, regs, slots, sp):
        """sp: frame location of the first argument."""
        self.target = "%#x" % target if target else "a method"
        sig, ret, pop, this, dx = self.p.sig(target) if target else ("g", "P", 4, "g", "")
        if target == DELETE:                                 # inlined end of a with statement
            v = slots.get(sp)
            if type(v) is tuple and v[0] == "I":
                for a in v[1]:
                    self.iterload[a] = v[2][0], v[2][1] - 8
            elif self.final and v != "LA" and (type(v) is not tuple or v[0] != "M"):
                raise Unsupported("operator delete of an unknown object")
        for k, t in words(sig):
            at = sp[0], sp[1] + 4 * k
            v = slots.get(at)
            if t == "d":
                if v != "D8":
                    self.combine.setdefault(self.cur.address, set()).add(k)
            else:
                self.use(v, t)
            if at[0] == "E" and at[1] >= 4 and at not in slots:
                self.use(("A", (at[1] - 4) // 4), t)
                self.maxarg = max(self.maxarg, (at[1] - 4) // 4)
        if this:
            self.use(regs["ecx"], this)
        if dx:
            self.use(regs["edx"], dx)
        return ret, pop

    def local_args(self, at):
        """YYLocalArgs allocates n * 20 bytes: RValue *[n], then RValue[n]. Requires that computation."""
        code = [self.code[a] for a in sorted(a for a in self.code if at - 24 < a < at)]
        text = [(j.mnemonic, j.op_str) for j in code]
        if ("lea", "eax, [eax*4]") not in text or ("lea", "eax, [eax + eax*4]") not in text or text[-1] != ("push", "eax"):
            raise Unsupported("allocation of an unknown object")

    def tail(self, i, regs, slots):
        if regs["esp"] != ("F", "E", 0):
            raise Unsupported("jump out of the function")
        self.ret, self.pop = self.call(i.operands[0].imm, regs, slots, ("E", 4))

    def value(self, op, regs, slots):
        if op.type == REG:
            return regs.get(self.name(op.reg))
        if op.type != MEM or op.size != 4:
            return None
        if op.mem.segment:
            return ("T", 1) if op.mem.segment == X.X86_REG_FS and op.mem.disp == 0x2C else None
        if not op.mem.base and not op.mem.index and op.mem.disp & 0xFFFFFFFF == TLS_INDEX:
            return "T", 0
        if op.mem.index and op.mem.base and op.mem.scale == 4 and not op.mem.disp and \
                {regs[self.name(op.mem.base)], regs[self.name(op.mem.index)]} == {("T", 0), ("T", 1)}:
            return "T", 2
        loc = self.frame(op, regs)
        if loc:
            if (loc[0], loc[1] - 8) in self.known:
                return "I", frozenset([self.cur.address]), loc
            if loc in slots:
                return slots[loc] if slots[loc] != "D8" else None
            if loc[0] == "E" and loc[1] >= 4:
                k = (loc[1] - 4) // 4
                return "AV" if k == 4 and self.p.script(self.start) else ("A", k)
            return None
        return ("M", self.cur.address)

    def step(self, i, regs, slots, fp):
        self.cur, m, o = i, i.mnemonic, i.operands
        if m == "nop":
            return fp
        for p in o:
            if p.type == MEM and m != "lea":
                self.touch(p, regs, slots)
        if m in ("add", "sub", "inc", "dec", "and", "or", "xor") and o[0].type == MEM and not o[0].mem.segment:
            self.lv[i.address] = slots.get(self.frame(o[0], regs)) == "LV"
        sp = regs["esp"]
        if m == "push":
            if o[0].type == REG:
                v = regs[self.name(o[0].reg)]
                if type(v) is tuple and v[0] == "A" and v[1] in ("c", "d") and self.name(o[0].reg) in ("ecx", "edx"):
                    pass
            else:
                v = self.value(o[0], regs, slots)
            regs["esp"] = sp = "F", sp[1], sp[2] - 4
            slots[sp[1:]] = v
        elif m == "pop":
            regs[self.name(o[0].reg)] = slots.get(sp[1:])
            regs["esp"] = "F", sp[1], sp[2] + 4
        elif m == "call":
            if fp:
                raise Unsupported("x87 value live across a call")
            if o[0].type == IMM and o[0].imm == CHKSTK:          # reserves eax bytes of stack
                q = self.code.get(i.address - 5)
                if q is None or q.mnemonic != "mov" or self.name(q.operands[0].reg) != "eax" or q.operands[1].type != IMM:
                    raise Unsupported("stack probe of unknown size")
                regs["esp"] = "F", sp[1], sp[2] - q.operands[1].imm
                return fp
            t = None
            if o[0].type == IMM:
                t = o[0].imm
            elif o[0].type == REG:
                v = regs[self.name(o[0].reg)]
                if type(v) is not tuple or v[0] != "M" or self.code[v[1]].operands[1].mem.disp not in VT:
                    raise Unsupported("call through a register")
                self.vtload.add(v[1])
            elif not o[0].mem.base or o[0].mem.index or o[0].mem.disp not in VT:
                raise Unsupported("indirect call")
            ret, pop = self.call(t, regs, slots, sp[1:])
            regs.update(eax=None, ecx=None, edx=None)
            if t == ALLOC:
                self.local_args(i.address)
                regs["eax"] = "LA"
            regs["esp"] = "F", sp[1], sp[2] + pop
            for k in [k for k, v in slots.items() if v is None or v == "D8" or k[0] == sp[1] and k[1] < sp[2]]:
                del slots[k]
            fp = int(ret == "d")
        elif m == "ret":
            if sp != ("F", "E", 0):
                raise Unsupported("return with a moved stack pointer")
            pop, ret = o[0].imm if o else 0, "d" if fp else "g"
            if self.pop not in (None, pop) or self.ret not in (None, ret):
                raise Unsupported("two kinds of return")
            self.pop, self.ret = pop, ret
        elif m == "mov":
            v = self.value(o[1], regs, slots)
            if o[0].type == REG:
                regs[FULL[self.name(o[0].reg)]] = v if o[0].size == 4 else None
            elif not o[0].mem.segment:
                loc = self.frame(o[0], regs)
                if loc:
                    slots[loc] = v if o[0].size == 4 else None
                    if type(v) is tuple and v[0] == "F" and self.name(o[1].reg) not in ("esp", "ebp") and \
                            not (self.pinned and self.name(o[0].mem.base) == "esp"):
                        self.kept.add(v[1:])
        elif m == "lea":
            loc = self.frame(o[1], regs)
            v = ("F", *loc) if loc else None
            q = o[1].mem
            if q.base and regs[self.name(q.base)] == "LA":
                if not q.index or q.scale != 4 or q.disp:
                    raise Unsupported("address inside local arguments")
                v = "LV"
            regs[self.name(o[0].reg)] = v
        elif m == "and" and o[0].type == REG and self.name(o[0].reg) == "esp":
            regs["esp"] = "F", "F", 0
        elif m in ("add", "sub") and o[0].type == REG and o[1].type == IMM and \
                type(regs[FULL[self.name(o[0].reg)]]) is tuple and regs[FULL[self.name(o[0].reg)]][0] == "F":
            r = self.name(o[0].reg)
            v = regs[r]
            regs[r] = "F", v[1], v[2] + (o[1].imm if m == "add" else -o[1].imm)
        elif m in ("add", "sub") and o[0].type == REG and o[1].type == IMM and \
                type(regs[FULL[self.name(o[0].reg)]]) is tuple and regs[FULL[self.name(o[0].reg)]][0] == "W":
            v = regs[self.name(o[0].reg)]
            regs[self.name(o[0].reg)] = v if o[1].imm % 16 == 0 else ("W", v[1], None)
        elif m[0] == "f":
            if m in ("fld", "fild", "fldz", "fld1"):
                fp += 1
            elif m in ("fstp", "fistp"):
                fp -= 1
            elif m not in ("fnstcw", "fldcw"):
                raise Unsupported("instruction " + m)
        else:
            if o and o[0].type == MEM and not o[0].mem.segment:
                loc = self.frame(o[0], regs)
                if loc and m[:3] not in ("cmp", "tes", "uco", "com"):
                    keep = m == "add" and slots.get(loc) == "LV" and o[1].type == REG
                    slots[loc] = "LV" if keep else "D8" if o[0].size == 8 else None
            for r in i.regs_access()[1]:
                r = FULL.get(self.name(r))
                if r == "esp":
                    raise Unsupported("stack pointer changed by " + m)
                if r:
                    regs[r] = None
        return fp

    def signature(self):
        t, k = "", 0
        while k <= self.maxarg:
            w = k in self.wide_args
            t += "d" if w else self.params.get(k, "g")
            k += 1 + w
        reg = lambda c: self.params.get(c, "g") if c in self.live_in or c in self.params else ""
        return t, self.ret or "g", self.pop or 0, reg("c"), reg("d")


class Fn(B._Fn):
    """Pass 2. Reuses the x64 translator for everything that works on 32-bit values."""

    def __init__(self, prog, va, scan=None, entry=None):
        self.p, self.s = prog, scan or Scan(prog, va)
        self.entry, self.out, self.unsure, self.conflict = entry or {}, {}, set(), False
        self.x, self.start, self.end = prog.exe, va, self.s.end
        self.ins = [self.s.code[a] for a in self.s.order]
        self.labels, self.a, self.fl = self.s.labels, B.Asm(), None
        self.pos, self.fix, self.calls, self.images, self.tab = {}, [], [], [], []
        self.vcalls = []
        self.fresh = set()
        self.frame = True

    # ---- registers --------------------------------------------------------
    def load(self, op, tmp):
        if op.type == REG and self.cur.reg_name(op.reg) in HIGH:
            self.a.bfm("u", tmp, HIGH[self.cur.reg_name(op.reg)], 8, 15, 0)
            return tmp
        return super().load(op, tmp)

    def store(self, op, r):
        if op.type == REG and self.cur.reg_name(op.reg) in HIGH:
            return self.a.bfm("b", HIGH[self.cur.reg_name(op.reg)], r, 56, 7, 1)
        super().store(op, r)

    # ---- memory -------------------------------------------------------------
    def m(self, loc):
        z = self.s.zone.get((loc[0], loc[1] & ~3))
        return 2 * loc[1] if z is None else z + loc[1]

    def val(self, r):
        return self.regs.get(self.cur.reg_name(r)) if r else None

    def image(self, rd, va):
        """An address inside the copied data sections; ADRP/ADD in a real object."""
        self.fixed(rd, va, va)

    def fixed(self, rd, va, value):
        """Always two words (movz, movk), which build_obj32.py replaces by adrp, add."""
        self.images.append((len(self.a.w), va))
        self.a.e(0xD2800000 | (value & 0xFFFF) << 5 | rd)
        self.a.e(0xF2A00000 | (value >> 16 & 0xFFFF) << 5 | rd)

    def place(self, op, rd=12):
        """(register, offset, wide): where a guest memory operand lives and whether it is an 8-byte word."""
        mem, a = op.mem, self.a
        g = lambda r: B.GPR[self.cur.reg_name(r)][0]
        v = self.val(mem.base)
        if self.cur.address in self.s.iterload:
            return g(mem.base), self.m(self.s.iterload[self.cur.address]) + 16 - self.m(v[1:]), True
        if v == ("T", 2):
            # A guard is ready when it is not above the epoch. One thread runs the game, so the epoch is a
            # constant and the runtime's _Init_thread_footer stores 0x80000001 into the guard.
            if mem.disp != 4 or mem.index or op.size != 4:
                raise Unsupported("thread-local data")
            self.fixed(rd, EPOCH, self.p.gcell.get(EPOCH, EPOCH))
            return rd, 0, False
        if type(v) is tuple and v[0] == "F":
            loc = v[1], v[2] + mem.disp
            z = self.s.zone.get((loc[0], loc[1] & ~3))
            return g(mem.base), self.m(loc) - self.m(v[1:]), z is None or loc[1] == z
        if not mem.base:
            va = mem.disp & 0xFFFFFFFF
            if mem.index:
                if not self.table(va) or op.size != 4 or not self.cur.mnemonic.startswith(("mov", "cmp")) or \
                        self.cur.mnemonic != "cmp" and \
                        self.cur.operands[0].type == MEM:
                    raise Unsupported("indexed global")
                self.image(16, va)
                a.e(0x8B204000 | g(mem.index) << 16 | B_LOG[mem.scale] << 10 | 16 << 5 | rd)
                return rd, 0, False
            if va in POINTERS:
                self.fixed(rd, va, self.p.gcell[va])
                return rd, 0, True
            if va == OWNER + 4 or va >= ENGINE_BSS and va not in ENGINE_DATA:
                raise Unsupported("engine global %#x" % va)
            self.image(rd, va)
            if self.cur.address in self.s.gptr:                    # the kind of the same RValue must be tested too
                if op.size != 4 or not any(p.type == MEM and not p.mem.base and p.mem.disp & 0xFFFFFFFF == va + 12
                                           for j in self.s.code.values() for p in j.operands):
                    raise Unsupported("pointer read from 32-bit global data")
                return rd, 0, True
            return rd, 0, False
        if v in ("AV", "LA"):
            if op.size != 4 or mem.disp % 4:
                raise Unsupported("argument array")
            if mem.index:
                a.e(0x8B20C000 | g(mem.index) << 16 | (B_LOG[mem.scale] + 1) << 10 | g(mem.base) << 5 | rd)
                return rd, 2 * mem.disp, True
            return g(mem.base), 2 * mem.disp, True
        if mem.index:
            if v == "LV" and mem.scale == 1 and mem.disp in (0, 4, 8, 12) and mem.disp + op.size <= 16:
                a.e(0x8B204000 | g(mem.index) << 16 | g(mem.base) << 5 | rd)      # add rd, base, w, uxtw
                return rd, mem.disp, mem.disp == 0
            raise Unsupported("indexed access")
        if type(v) is tuple and v[0] == "M":
            q = next(p for p in self.s.code[v[1]].operands if p.type == MEM)
            if not q.mem.base and q.mem.disp & 0xFFFFFFFF not in POINTERS and v[1] not in self.s.gptr:
                raise Unsupported("pointer read from 32-bit global data")
        if type(v) is tuple and v[0] == "W" and v[2] is not None and mem.disp == -4 and op.size == 4:
            return g(mem.base), 12 - 32, False                     # kind of the element before
        if type(v) is tuple and v[0] == "W" and v[2] is None and mem.disp:
            raise Unsupported("field of a pointer walking through the frame")
        if self.cur.address in self.s.vtload:
            return g(mem.base), VT[mem.disp], True
        if self.cur.mnemonic in ("inc", "dec") and mem.disp == 4:     # reference count of a string
            return g(mem.base), 8, False
        if mem.disp not in (0, 4, 8, 12) or mem.disp + op.size > 16:
            raise Unsupported("field at offset %d" % mem.disp)
        return g(mem.base), mem.disp, mem.disp == 0

    def table(self, va):
        """Uninitialised data of the game: filled by its own 4-byte stores, never with addresses (see move)."""
        return self.x.sec(va) == ".data" and self.x.off(va) is None and va < ENGINE_BSS

    def ea(self, op, rd=12):
        if op.mem.segment:
            raise Unsupported("segment override")
        return self.place(op, rd)[:2]

    def key(self, op, d=0):
        v = self.val(op.mem.base)
        if type(v) is tuple and v[0] == "F":
            return v[1], v[2] + op.mem.disp + d
        return self.cur.reg_name(op.mem.base) if op.mem.base else "", op.mem.disp + d

    def number(self, i, op, rd):
        """Immediate, or the address of something in the image."""
        for at in range(i.address + 1, i.address + i.size - 3):
            if at in self.x.rel and self.x.u32(at) == op.imm & 0xFFFFFFFF:
                return self.image(rd, op.imm & 0xFFFFFFFF)
        self.a.imm(rd, op.imm & 0xFFFFFFFF)

    def fetch(self, i, op, rd):
        """32-bit operand widened into rd."""
        if op.type == IMM:
            self.number(i, op, rd)
        elif op.type == REG:
            if self.cur.reg_name(op.reg) == "esp":
                self.a.addi(rd, 28, 0)
            else:
                self.a.mov(rd, self.reg(op)[0])
        elif op.mem.segment:
            self.a.imm(rd, 0)                 # fs:[0], the exception list: not used on Android
        elif op.mem.disp & 0xFFFFFFFF == TLS_INDEX and not op.mem.base and not op.mem.index or \
                op.mem.index and {self.val(op.mem.base), self.val(op.mem.index)} == {("T", 0), ("T", 1)}:
            self.a.imm(rd, 0)                 # replaced by the constant epoch
        else:
            r, off, wide = self.place(op)
            self.a.mem(True, 8 if wide else 4, rd, r, off)

    # ---- instructions -----------------------------------------------------------
    def run(self):
        a = self.a
        a.e(0xA9BF7BFD)
        a.addi(28, 28, -8)
        prev = None
        for k, i in enumerate(self.ins):
            self.cur, self.regs = i, self.s.at.get(i.address)
            if self.regs is None:             # never reached
                a.e(0xD4200000)
                continue
            if i.address in self.labels:
                if prev is not None and prev.mnemonic not in ("jmp", "ret", "int3", "ud2"):
                    self.out.setdefault(i.address, []).append(self.fresh)
                self.fl = None
                self.fresh, self.unsure = map(set, self.entry.get(i.address, ((), ())))
            if prev is not None and prev.address + prev.size != i.address and \
                    prev.mnemonic not in ("jmp", "ret", "int3", "ud2"):
                raise Unsupported("gap in the code")
            self.pos[i.address] = len(a.w)
            seen = len(self.images)
            self.one(k, i)
            self.check(i, len(self.images) - seen)
            for r in i.regs_access()[1]:
                n = FULL.get(i.reg_name(r))
                self.fresh = {f for f in self.fresh if f[0] != n}
                self.unsure = {f for f in self.unsure if f[0] != n}
            if i.group(X.X86_GRP_JUMP):
                for t in self.s.tables.get(i.address) or [i.operands[0].imm]:
                    self.out.setdefault(t, []).append(self.fresh)
            prev = i
        if prev.mnemonic not in ("ret", "jmp", "int3", "ud2"):
            a.e(0xD4200000)
        for at, t in self.tab:                # jump tables, relative to themselves
            here = len(a.w)
            a.w[at] = 0x10000010 | (here - at) << 5
            for x in t:
                a.e((self.pos[x] - here) * 4)
        for at, target, c in self.fix:
            d = self.pos[target] - at
            if c is None:
                a.w[at] = 0x14000000 | d & 0x3FFFFFF
            elif -2**18 <= d < 2**18:
                a.w[at] = 0x54000000 | (d & 0x7FFFF) << 5 | c
            else:
                raise Unsupported("branch range")
        return self

    def check(self, i, n):
        """Every address inside the instruction must have become a relocation."""
        want = 0
        for at in range(i.address, i.address + i.size - 3):
            if at in self.x.rel:
                v = self.x.u32(at)
                want += not (i.address in self.s.tables or v == TLS_INDEX or
                             v == OWNER + 4 and i.mnemonic == "mov" and i.operands[0].type == MEM)
        if n < want:
            raise Unsupported("address left as a number")

    def one(self, k, i):
        a, m, o = self.a, i.mnemonic, i.operands
        if m == "nop":
            return
        if m == "push":
            if o[0].type == REG and self.cur.reg_name(o[0].reg) != "esp":
                r = self.reg(o[0])[0]
            else:
                r = 17
                self.fetch(i, o[0], 17)
            return a.e(0xF8000C00 | (-8 & 0x1FF) << 12 | 28 << 5 | r)
        if m == "pop":
            return a.e(0xF8400400 | 8 << 12 | 28 << 5 | self.reg(o[0])[0])
        if m == "call":
            return self.do_call(i, o[0])
        if m == "ret":
            if self.s.fp[i.address]:
                a.e(0x1E604000 | 16 << 5)     # fmov d0, d16
            self.leave()
            a.addi(28, 28, 8 + 2 * self.s.pop)
            return a.e(0xD65F03C0)
        if m == "jmp":
            if i.address in self.s.tables:
                self.tab.append((len(a.w), self.s.tables[i.address]))
                a.e(0)                                             # adr x16, table
                idx = B.GPR[i.reg_name(o[0].mem.index)][0]
                a.e(0xB8A05800 | idx << 16 | 16 << 5 | 17)         # ldrsw x17, [x16, w, uxtw #2]
                a.rrr(0x0B000000, 16, 16, 17)
                return a.e(0xD61F0000 | 16 << 5)
            if self.start <= o[0].imm < self.end:
                return self.branch(o[0].imm)
            self.leave()
            a.addi(28, 28, 8)
            self.calls.append((len(a.w), o[0].imm))
            return a.e(0x14000000)
        if m == "mov" and o[0].size == 4:
            return self.move(i, o)
        if m == "lea":
            return self.lea(i, o)
        if m == "and" and o[0].type == REG and i.reg_name(o[0].reg) == "esp":
            size = 2 * (-o[1].imm & 0xFFFFFFFF)
            n = size.bit_length() - 1
            if 1 << n != size:
                raise Unsupported("stack alignment")
            return a.e(0x92400000 | 64 - n << 16 | 63 - n << 10 | 28 << 5 | 28)
        if m in ("add", "sub") and o[0].type == REG and o[0].size == 4 and not self.needs_flags(k):
            r = self.reg(o[0])[0]
            v = self.regs[i.reg_name(o[0].reg)]
            self.fl = None
            if o[1].type == IMM:
                d = o[1].imm if m == "add" else -o[1].imm
                if type(v) is tuple and v[0] == "F":
                    d = self.m((v[1], v[2] + d)) - self.m(v[1:]) if r != 28 else 2 * d
                elif v in ("AV", "LA"):
                    d *= 2
                elif type(v) is tuple and v[0] == "W":       # elements keep their order, twice as far apart
                    if d % 16 and (d % 4 or v[2] is not None or abs(d) != 4):
                        raise Unsupported("walk through the frame")
                    d *= 2
                elif v == ("X",):
                    raise Unsupported("step of a pointer that may be in the frame")
                elif any(at in self.x.rel for at in range(i.address + 1, i.address + i.size - 3)):
                    raise Unsupported("address arithmetic")
                return a.addi(r, r, d)
            if type(v) is tuple and v[0] == "F" or v in ("AV", "LA", "LV"):
                raise Unsupported("variable frame address")
            y = self.load(o[1], 17)
            return a.rrr(0x0B000000 if m == "add" else 0x4B000000, r, r, y)
        if self.s.lv.get(i.address):                               # step of a pointer kept in the frame
            r, off, wide = self.place(o[0])
            if not wide or m != "add" or o[1].type != REG or o[1].size != 4 or self.needs_flags(k):
                raise Unsupported("change of a pointer in the frame")
            a.mem(True, 8, 17, r, off)
            a.e(0x8B204000 | self.reg(o[1])[0] << 16 | 17 << 5 | 17)
            self.fl = None
            return a.mem(False, 8, 17, r, off)
        if m in ("adc", "sbb"):
            if self.fl not in ("add", "sub"):
                raise Unsupported(m + " without a carry")
            x, y = self.load(o[0], 15), self.load(o[1], 17)
            flags = self.needs_flags(k)                            # high half of a 64-bit comparison
            if flags and o[0].size != 4:
                raise Unsupported(m + " with flags")
            a.rrr((0x1A000000 if m == "adc" else 0x5A000000) | flags << 29, 17, x, y, 0)
            self.fl = ("add" if m == "adc" else "sub") if flags else None
            return self.store(o[0], 17)
        if m in ("and", "or", "xor") and o[0].size < 4 and self.needs_flags(k):
            x, y = self.load(o[0], 15), self.load(o[1], 17)
            a.rrr(B.ALU[m][0], 15, x, y, 0)
            self.store(o[0], 15)
            a.lsl(17, 15, 32 - 8 * o[0].size, 0)
            a.rrr(0x6A000000, 31, 17, 17, 0)
            self.fl = "logic"
            return
        if m in ("movlps", "movlpd"):
            if o[0].type == MEM:
                r, off = self.ea(o[0])
                return a.mem(False, 8, self.xmm(o[1]), r, off, True)
            r, off = self.ea(o[1])
            a.mem(True, 8, 31, r, off, True)
            return self.insert(self.xmm(o[0]), 31, 8)
        if m == "cmpltsd":
            x, y = self.xmm(o[0]), self.vload(o[1], 8, 31)
            a.e(0x7EE0E400 | x << 16 | y << 5 | 31)                # fcmgt d31, y, x
            return self.insert(x, 31, 8)
        if m in ("andnpd", "andnps"):
            x, y = self.xmm(o[0]), self.vload(o[1], 16, 31)
            return a.e(0x4E601C00 | x << 16 | y << 5 | x)          # bic x, y, x
        if m == "punpckldq":
            x, y = self.xmm(o[0]), self.vload(o[1], 16, 31)
            return a.e(0x4E803800 | y << 16 | x << 5 | x)          # zip1 x.4s, x.4s, y.4s
        if m in ("shrd", "shld") and o[0].type == REG and o[2].type == IMM and 0 < o[2].imm < 32 and \
                not self.needs_flags(k):
            x, y, n = self.reg(o[0])[0], self.reg(o[1])[0], o[2].imm
            self.fl = None
            if m == "shrd":
                return a.e(0x13800000 | x << 16 | n << 10 | y << 5 | x)       # extr x, y, x, n
            return a.e(0x13800000 | y << 16 | 32 - n << 10 | x << 5 | x)
        if m == "shld" and o[0].type == REG and o[2].type == REG and not self.needs_flags(k):
            x, y = self.reg(o[0])[0], self.reg(o[1])[0]
            a.bfm("u", 16, B.GPR["ecx"][0], 0, 4, 0)               # count & 31
            a.mov(17, y, 0)
            a.rrr(0x2A000000, 17, 17, x, 1, 32)                    # x:y
            a.e(0x9AC02000 | 16 << 16 | 17 << 5 | 17)
            a.bfm("u", x, 17, 32, 63, 1)
            self.fl = None
            return
        if m == "mul" and o[0].size == 4:
            y = self.load(o[0], 17)
            a.e(0x9BA07C00 | y << 16 | 9 << 5 | 9)                 # umull x9, w9, w
            a.bfm("u", 1, 9, 32, 63, 1)
            self.fl = None
            return
        if m[0] == "f":
            return self.x87(i, m, o)
        if m in ("cmp", "test", "xor", "or", "and", "add", "sub") and any(p.type == IMM for p in o) and \
                any(at in self.x.rel for at in range(i.address + 1, i.address + i.size - 3)) and \
                not any(p.type == MEM and not p.mem.base for p in o):
            raise Unsupported("address used as a number")
        return super().one(k, i)

    def conditional(self, m, c, o):
        """cmov may choose between two pointers, so the whole 8-byte register moves."""
        if not m.startswith("cmov") or o[0].size != 4:
            return super().conditional(m, c, o)
        cc = self.cond(c)
        if isinstance(cc, str) or cc == B.AL:
            raise Unsupported("cmov variant")
        rd = self.reg(o[0])[0]
        self.fetch(self.cur, o[1], 17)
        self.a.rrr(0x1A800000 | cc << 12, rd, 17, rd, 1)

    def move(self, i, o):
        a = self.a
        if o[0].type == REG:
            if i.reg_name(o[0].reg) == "esp":
                return a.addi(28, self.reg(o[1])[0], 0)
            rd = self.reg(o[0])[0]
            if o[1].type == MEM and not o[1].mem.base and not o[1].mem.segment and \
                    o[1].mem.disp == OWNER + 4:
                raise Unsupported("array owner read")
            return self.fetch(i, o[1], rd)
        if o[0].mem.segment:
            return
        if not o[0].mem.base and o[0].mem.disp == OWNER + 4:       # high half of a pointer kept as int64
            return
        r, off, wide = self.place(o[0])
        if o[1].type == REG:
            src = self.reg(o[1])[0]
            if src == 28:
                a.addi(17, 28, 0)
                src = 17
        elif o[1].imm == 0:
            src = 31
        else:
            src = 17
            self.number(i, o[1], 17)
            if not wide and not o[0].mem.base and any(at in self.x.rel and self.x.u32(at) == o[1].imm & 0xFFFFFFFF
                                                      for at in range(i.address + 6, i.address + i.size - 3)):
                raise Unsupported("address stored in 32-bit global data")
        half = not wide
        if wide and self.key(o[0]) in self.fresh:                  # the upper half is already in place
            wide = False
        elif wide and self.key(o[0]) in self.unsure:
            self.conflict = True
        self.fresh.discard(self.key(o[0]))
        self.unsure.discard(self.key(o[0]))
        if half:
            self.fresh.add(self.key(o[0], -4))
        a.mem(False, 8 if wide else 4, src, r, off)
        v = self.val(o[0].mem.base)
        if src == 31 and type(v) is tuple and v[0] == "F":
            loc = v[1], v[2] + o[0].mem.disp - 8
            if loc in self.s.withs and self.m((loc[0], loc[1] + 8)) != self.m(loc) + 16:
                # the list pointer of an iterator sharing its place with an RValue; bytes 16-23 are free then
                a.mem(False, 8, 31, r, off - 8 + 16)

    def lea(self, i, o):
        a, mem, rd = self.a, o[1].mem, self.reg(o[0])[0]
        v = self.val(mem.base)
        g = lambda r: B.GPR[i.reg_name(r)][0]
        if type(v) is tuple and v[0] == "F":
            loc = v[1], v[2] + mem.disp
            return a.addi(rd, g(mem.base), self.m(loc) - self.m(v[1:]))
        if type(v) is tuple and v[0] in "WX" and (mem.index or mem.disp):
            raise Unsupported("address relative to a pointer walking through the frame")
        k = 2 if v in ("AV", "LA") else 1
        if any(at in self.x.rel for at in range(i.address + 1, i.address + i.size - 3)):
            # table of a switch over values: {RValue, case number}, 20 bytes on both sides
            if not mem.index or mem.base or not self.table(mem.disp & 0xFFFFFFFF):
                raise Unsupported("address of a table entry")
            self.image(16, mem.disp & 0xFFFFFFFF)
            return a.e(0x8B204000 | g(mem.index) << 16 | B_LOG[mem.scale] << 10 | 16 << 5 | rd)  # add x, x16, w, uxtw #n
        if type(v) is tuple and v[0] == "A" and not mem.index and mem.disp:
            raise Unsupported("address of a field")
        if not mem.base and not mem.index:
            return a.imm(rd, mem.disp & 0xFFFFFFFF)
        if not mem.index:
            return a.addi(rd, g(mem.base), k * mem.disp)
        base = g(mem.base) if mem.base else 31
        if k == 2:
            a.e(0x8B20C000 | g(mem.index) << 16 | (B_LOG[mem.scale] + 1) << 10 | base << 5 | rd)
        else:
            a.rrr(0x0B000000, rd, base, g(mem.index), 1, B_LOG[mem.scale])
        a.addi(rd, rd, k * mem.disp)

    def do_call(self, i, op):
        a = self.a
        if op.type == IMM and op.imm == ALLOC:                     # 24 bytes per argument instead of 20
            a.mem(True, 4, 17, 28, 0)
            a.lsl(17, 17, 1, 0)
            a.mem(False, 4, 17, 28, 0)
        if op.type == IMM and op.imm == CHKSTK:
            return a.addi(28, 28, 2 * (self.s.at[i.address + i.size]["esp"][2] - self.regs["esp"][2]))
        for k in sorted(self.s.combine.get(i.address, ())):        # a double pushed as two words
            a.mem(True, 4, 17, 28, 8 * k)
            a.mem(True, 4, 16, 28, 8 * k + 8)
            a.rrr(0x2A000000, 17, 17, 16, 1, 32)
            a.mem(False, 8, 17, 28, 8 * k)
        self.fl, self.fresh, self.unsure = None, set(), set()
        if op.type == IMM:
            self.calls.append((len(a.w), op.imm))
            a.e(0x94000000)
            ret = self.p.sig(op.imm)[1]
        else:
            if op.type == MEM:
                a.mem(True, 8, 16, B.GPR[i.reg_name(op.mem.base)][0], VT[op.mem.disp])
            else:
                a.mov(16, self.reg(op)[0])
            self.vcalls.append(len(a.w))
            a.e(0xD63F0000 | 16 << 5)
            ret = "P"
        if ret == "d":
            a.e(0x1E604000 | 16)                                   # fmov d16, d0
        elif ret == "q":
            a.bfm("u", 1, 9, 32, 63, 1)

    def x87(self, i, m, o):
        a, d = self.a, 16 + self.s.fp[i.address]                   # d: the next free register
        if m in ("fnstcw", "fldcw"):                               # only used around fistp, to truncate
            return
        if m in ("fld1", "fldz"):
            return a.e((0x1E6E1000 if m == "fld1" else 0x9E6703E0) | d)
        if o[0].type != MEM:
            raise Unsupported("x87 register operand")
        r, off = self.ea(o[0])
        size = o[0].size
        if m == "fld" and size in (4, 8):
            a.mem(True, size, d, r, off, True)
            if size == 4:
                a.e(0x1E22C000 | d << 5 | d)
        elif m == "fild" and size in (4, 8):
            a.mem(True, size, 17, r, off, signed=1 if size == 4 else 0)
            a.e(0x9E620000 | 17 << 5 | d)
        elif m == "fstp" and size in (4, 8):
            if size == 4:
                a.e(0x1E624000 | d - 1 << 5 | d - 1)
            a.mem(False, size, d - 1, r, off, True)
        elif m == "fistp" and size == 8:
            a.e(0x9E780000 | d - 1 << 5 | 17)
            a.mem(False, 8, 17, r, off)
        else:
            raise Unsupported("instruction " + m)


ALLOC = 0x1A300D0                           # YYAlloc, used by GML code only for YYLocalArgs
CHKSTK = 0x1CBCB90                          # __chkstk
TLS_INDEX = 0x236EAC8                       # _tls_index of the MSVC runtime, read before a thread-safe static
EPOCH = 0x236EAC8                           # its place in the image holds _Init_thread_epoch = 0x80000001 (see place)
ENGINE_DATA = {0x2123D0F: "g_fSuppressErrors"}  # plain engine flags the game touches, same type on ARM64
B_LOG = {1: 0, 2: 1, 4: 2, 8: 3}
DELETE = 0x1A302A0                           # operator delete, only used on the list of a with iterator
ENGINE_BSS = 0x2123C98                       # below: tables and static locals of the game itself


def translate(prog, va):
    """Repeats pass 2 until it knows, at every label, which upper halves are already written: the
    compiler merges tails, so the two halves of a number may be stored on both sides of a label."""
    f = Fn(prog, va).run()
    for _ in range(6):
        entry = {}
        for t, sets in f.out.items():
            all_, some = set.intersection(*map(set, sets)), set.union(*map(set, sets))
            if some:
                entry[t] = all_, some - all_
        if entry == f.entry:
            if f.conflict:
                raise Unsupported("half of a number written on one path only")
            return f
        f = Fn(prog, va, f.s, entry).run()
    raise Unsupported("no fixed point for halves")
