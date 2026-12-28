"""Prototype static translator: one x64 (Win64 ABI) function -> ARM64 machine code.

Anything not known to be translated exactly raises Unsupported; nothing is guessed.

Guest state lives in fixed ARM64 registers:
  rcx rdx r8 r9 -> x0-x3 (so arguments already sit where AAPCS64 wants them)
  rax -> x9, r10 -> x10, r11 -> x11
  rbx rbp rsi rdi r12-r15 -> x19-x26 (callee-saved in both ABIs)
  rsp -> x28, a separate guest stack; the ARM sp only holds saved x29/x30
  xmm0-5 -> v0-v5, xmm6-13 -> v8-v15 (an engine thunk must keep their upper halves)
  scratch: x12-x17, v30, v31. x18 is never used (reserved on Android).
Calls: the target is in x16, the guest return slot is reserved on the guest stack
and the callee releases it. Known gap: NaN sign/payload can differ from x86.
"""
import struct

import capstone
from capstone import x86 as X


class Unsupported(Exception):
    pass


_G = {"rcx": 0, "rdx": 1, "r8": 2, "r9": 3, "rax": 9, "r10": 10, "r11": 11, "rbx": 19,
      "rbp": 20, "rsi": 21, "rdi": 22, "r12": 23, "r13": 24, "r14": 25, "r15": 26, "rsp": 28}
GPR = {}  # name -> (arm register, size in bytes)
for _n, _r in _G.items():
    GPR[_n] = (_r, 8)
    if _n[1:].isdigit():
        for _s, _z in (("d", 4), ("w", 2), ("b", 1)):
            GPR[_n + _s] = (_r, _z)
    else:
        GPR["e" + _n[1:]] = (_r, 4)
        GPR[_n[1:]] = (_r, 2)
        GPR[_n[1:] + "l" if _n[1:] in ("sp", "bp", "si", "di") else _n[1] + "l"] = (_r, 1)
XMM = {"xmm%d" % i: i if i < 6 else i + 2 for i in range(16)}   # xmm14/15 -> v16/v17

EQ, NE, CS, CC, MI, PL, VS, VC, HI, LS, GE, LT, GT, LE, AL = range(15)
SIGNED = {"e": EQ, "ne": NE, "s": MI, "ns": PL, "l": LT, "ge": GE, "g": GT, "le": LE}
FLAGS = {  # x86 condition -> ARM condition, by what produced the flags
    "sub": dict(SIGNED, b=CC, ae=CS, a=HI, be=LS, o=VS, no=VC),
    "add": dict(SIGNED, b=CS, ae=CC, o=VS, no=VC),
    "inc": SIGNED,
    "logic": dict(SIGNED, a=NE, be=EQ, ae=AL),
    "bt": {"b": NE, "ae": EQ},
    "shift": {"e": EQ, "ne": NE, "s": MI, "ns": PL},
    "fcmp": {"a": GT, "ae": GE, "b": LT, "be": LE, "p": VS, "np": VC, "e": "eq", "ne": "ne"},
}
READERS = ("j", "set", "cmov")
MASK = (1 << 64) - 1


def cond_of(m):
    for p in ("cmov", "set", "j"):
        if m.startswith(p) and m not in ("jmp", "jrcxz", "jecxz"):
            return m[len(p):]
    return None


class Asm:
    def __init__(self):
        self.w = []

    def e(self, v):
        self.w.append(v & 0xFFFFFFFF)

    def imm(self, rd, v, sf=1):
        v &= MASK if sf else 0xFFFFFFFF
        parts = [(v >> 16 * i) & 0xFFFF for i in range(4 if sf else 2)]
        if parts.count(0xFFFF) > parts.count(0):
            parts2 = [(i, p) for i, p in enumerate(parts) if p != 0xFFFF] or [(0, 0xFFFF)]
            i, p = parts2[0]
            self.e(sf << 31 | 0x12800000 | i << 21 | (p ^ 0xFFFF) << 5 | rd)
        else:
            parts2 = [(i, p) for i, p in enumerate(parts) if p] or [(0, 0)]
            i, p = parts2[0]
            self.e(sf << 31 | 0x52800000 | i << 21 | p << 5 | rd)
        for i, p in parts2[1:]:
            self.e(sf << 31 | 0x72800000 | i << 21 | p << 5 | rd)

    def rrr(self, op, rd, rn, rm, sf=1, shift=0):
        self.e(op | sf << 31 | rm << 16 | shift << 10 | rn << 5 | rd)

    def mov(self, rd, rn, sf=1):
        self.rrr(0x2A000000, rd, 31, rn, sf)

    def addi(self, rd, rn, v, tmp=13):
        """rd = rn + v (64-bit, no flags); register 31 is not allowed here."""
        if v == 0:
            if rd != rn:
                self.mov(rd, rn)
        elif abs(v) < 4096:
            self.e((0x91000000 if v > 0 else 0xD1000000) | abs(v) << 10 | rn << 5 | rd)
        else:
            self.imm(tmp, v)
            self.rrr(0x0B000000, rd, rn, tmp)

    def bfm(self, kind, rd, rn, immr, imms, sf):
        op = {"s": 0x13000000, "b": 0x33000000, "u": 0x53000000}[kind]
        self.e(op | sf << 31 | sf << 22 | immr << 16 | imms << 10 | rn << 5 | rd)

    def lsl(self, rd, rn, n, sf):
        w = 64 if sf else 32
        self.bfm("u", rd, rn, -n % w, w - 1 - n, sf)

    def mem(self, load, size, rt, rn, off, vec=False, signed=0):
        """signed: 0 none, 1 extend to 64 bits, 2 extend to 32 bits."""
        if vec and size == 16:
            sz, opc = 0, 3 if load else 2
        else:
            sz, opc = {1: 0, 2: 1, 4: 2, 8: 3}[size], (2 if signed == 1 else 3 if signed else 1) if load else 0
        head = sz << 30 | vec << 26 | opc << 22
        if off >= 0 and off % size == 0 and off // size < 4096:
            self.e(head | 0x39000000 | (off // size) << 10 | rn << 5 | rt)
        elif -256 <= off < 256:
            self.e(head | 0x38000000 | (off & 0x1FF) << 12 | rn << 5 | rt)
        else:
            self.addi(14, rn, off)
            self.e(head | 0x39000000 | 14 << 5 | rt)


ALU = {"add": (0x0B000000, 0x2B000000, "add"), "sub": (0x4B000000, 0x6B000000, "sub"),
       "and": (0x0A000000, 0x6A000000, "logic"), "or": (0x2A000000, None, "logic"),
       "xor": (0x4A000000, None, "logic")}
FP = {"add": 0x1E202800, "sub": 0x1E203800, "mul": 0x1E200800, "div": 0x1E201800}
VLOGIC = {"xorps": 0x6E201C00, "xorpd": 0x6E201C00, "pxor": 0x6E201C00, "andps": 0x4E201C00,
          "andpd": 0x4E201C00, "pand": 0x4E201C00, "orps": 0x4EA01C00, "orpd": 0x4EA01C00,
          "por": 0x4EA01C00}
VMOV = ("movups", "movaps", "movdqa", "movdqu", "movupd", "movapd")


class Translation:
    def __init__(self):
        self.code = b""
        self.calls = set()   # byte offsets of blr
        self.tails = set()   # byte offsets of br
        self.guest_count = 0
        self.pos = {}        # guest address -> index of the first ARM64 instruction


def decoder():
    md = capstone.Cs(capstone.CS_ARCH_X86, capstone.CS_MODE_64)
    md.detail = True
    return md


def translate(code, start, md):
    ins = list(md.disasm(code, start))
    if not ins or ins[-1].address + ins[-1].size != start + len(code):
        raise Unsupported("undecoded bytes")
    return _Fn(ins, start, start + len(code)).run()


class _Fn:
    def __init__(self, ins, start, end):
        self.ins, self.start, self.end = ins, start, end
        self.a, self.t = Asm(), Translation()
        self.pos, self.fix = {}, []
        self.fl = None
        addrs = {i.address for i in ins}
        self.labels = set()
        for i in ins:
            if i.group(X.X86_GRP_JUMP) and i.operands[0].type == X.X86_OP_IMM:
                t = i.operands[0].imm
                if start <= t < end:
                    if t not in addrs:
                        raise Unsupported("jump into the middle of an instruction")
                    self.labels.add(t)
        self.frame = any(i.mnemonic == "push" or i.mnemonic == "sub" and
                         i.op_str.startswith("rsp,") for i in ins)

    # operand helpers -----------------------------------------------------
    def reg(self, op):
        n = self.cur.reg_name(op.reg)
        if n not in GPR:
            raise Unsupported("register " + n)
        return GPR[n]

    def xmm(self, op):
        n = self.cur.reg_name(op.reg)
        if n not in XMM:
            raise Unsupported("register " + n)
        return XMM[n]

    def is_xmm(self, op):
        return op.type == X.X86_OP_REG and self.cur.reg_name(op.reg).startswith("xmm")

    def ea(self, op, rd=12):
        """Address as (register, offset); may use rd and x13."""
        m, a = op.mem, self.a
        if m.segment:
            raise Unsupported("segment override")
        if m.base == X.X86_REG_RIP:
            a.imm(rd, self.cur.address + self.cur.size + m.disp)
            return rd, 0
        name = lambda r: GPR[self.cur.reg_name(r)]
        if m.base and name(m.base)[1] != 8 or m.index and name(m.index)[1] != 8:
            raise Unsupported("32-bit address")
        if not m.index:
            if m.base:
                return name(m.base)[0], m.disp
            a.imm(rd, m.disp)
            return rd, 0
        base = name(m.base)[0] if m.base else 31
        a.rrr(0x0B000000, rd, base, name(m.index)[0], 1, {1: 0, 2: 1, 4: 2, 8: 3}[m.scale])
        return rd, m.disp

    def load(self, op, tmp):
        """Operand value in a register (upper bits undefined for 8/16-bit registers)."""
        if op.type == X.X86_OP_REG:
            return self.reg(op)[0]
        if op.type == X.X86_OP_IMM:
            self.a.imm(tmp, op.imm, int(op.size == 8))
            return tmp
        rn, off = self.ea(op)
        self.a.mem(True, op.size, tmp, rn, off)
        return tmp

    def store(self, op, r):
        if op.type == X.X86_OP_REG:
            rd, size = self.reg(op)
            if size >= 4:
                if rd != r or size == 4:
                    self.a.mov(rd, r, int(size == 8))
            else:
                self.a.bfm("b", rd, r, 0, size * 8 - 1, 1)
        else:
            rn, off = self.ea(op)
            self.a.mem(False, op.size, r, rn, off)

    def vload(self, op, size, tmp):
        if op.type == X.X86_OP_REG:
            return self.xmm(op)
        rn, off = self.ea(op)
        self.a.mem(True, size, tmp, rn, off, True)
        return tmp

    # flags -----------------------------------------------------------------
    def needs_flags(self, k):
        for i in self.ins[k + 1:]:
            if i.address in self.labels:
                return False
            if cond_of(i.mnemonic) or i.mnemonic in ("adc", "sbb"):
                return True
            if i.mnemonic in ("jmp", "ret", "call") or i.eflags and i.mnemonic != "movsd" and \
                    not i.mnemonic.startswith("j"):     # capstone takes movsd for the string move
                return False
        return False

    def cond(self, c):
        table = FLAGS.get(self.fl)
        if not table or c not in table:
            raise Unsupported("condition %s after %s" % (c, self.fl))
        return table[c]

    # control flow ------------------------------------------------------------
    def branch(self, target, cond=None):
        self.fix.append((len(self.a.w), target, cond))
        self.a.e(0)

    def leave(self):
        self.a.e(0xA8C17BFD)  # ldp x29, x30, [sp], #16

    def target_to_x16(self, op):
        if op.type == X.X86_OP_IMM:
            self.a.imm(16, op.imm)
        else:
            self.a.mov(16, self.load(op, 16))

    # main --------------------------------------------------------------------
    def run(self):
        a = self.a
        a.e(0xA9BF7BFD)  # stp x29, x30, [sp, #-16]!
        for k, i in enumerate(self.ins):
            self.cur = i
            if i.address in self.labels:
                self.fl = None
            self.pos[i.address] = len(a.w)
            self.one(k, i)
        if self.ins[-1].mnemonic not in ("ret", "jmp", "int3", "nop"):
            a.e(0xD4200000)  # after a noreturn call
        for at, target, c in self.fix:
            d = self.pos[target] - at
            a.w[at] = 0x14000000 | d & 0x3FFFFFF if c is None else \
                0x54000000 | (d & 0x7FFFF) << 5 | c
            if c is not None and not -2**18 <= d < 2**18:
                raise Unsupported("branch range")
        self.t.code = struct.pack("<%dI" % len(a.w), *a.w)
        self.t.guest_count = len(self.ins)
        self.t.pos = self.pos
        return self.t

    def one(self, k, i):
        a, m, o = self.a, i.mnemonic, i.operands
        if m == "nop":
            return
        if m == "int3":
            return a.e(0xD4200000)
        c = cond_of(m)
        if c is not None:
            return self.conditional(m, c, o)
        if m in ("mov", "movabs"):
            if o[0].type == X.X86_OP_REG and o[0].size >= 4:
                rd, size = self.reg(o[0])
                if o[1].type == X.X86_OP_IMM:
                    return a.imm(rd, o[1].imm, int(size == 8))
                if o[1].type == X.X86_OP_MEM:
                    rn, off = self.ea(o[1])
                    return a.mem(True, size, rd, rn, off)
            if o[1].type == X.X86_OP_IMM and o[1].imm == 0 and o[0].type == X.X86_OP_MEM:
                return self.store(o[0], 31)
            return self.store(o[0], self.load(o[1], 17))
        if m == "lea":
            rd, size = self.reg(o[0])
            if size < 4:
                raise Unsupported("16-bit lea")
            rn, off = self.ea(o[1])
            a.addi(rd, rn, off)
            if size == 4:
                a.mov(rd, rd, 0)
            return
        if m in ("movzx", "movsx", "movsxd"):
            rd, size = self.reg(o[0])
            if size < 4:
                raise Unsupported(m + " to 16-bit")
            sf = int(size == 8)
            if o[1].type == X.X86_OP_MEM:
                rn, off = self.ea(o[1])
                s = 0 if m == "movzx" else 1 if sf else 2
                if s == 2 and o[1].size == 4:
                    s = 0
                return a.mem(True, o[1].size, rd, rn, off, signed=s)
            return a.bfm("u" if m == "movzx" else "s", rd, self.reg(o[1])[0], 0,
                         o[1].size * 8 - 1, 0 if m == "movzx" else sf)
        if m in ALU:
            return self.alu(k, m, o)
        if m in ("cmp", "test"):
            size, op = o[0].size, 0x6B000000 if m == "cmp" else 0x6A000000
            x, y = self.load(o[0], 15), self.load(o[1], 17)
            if size < 4:
                a.lsl(15, x, 32 - size * 8, 0)
                a.rrr(op, 31, 15, y, 0, 32 - size * 8)
            else:
                a.rrr(op, 31, x, y, int(size == 8))
            self.fl = "sub" if m == "cmp" else "logic"
            return
        if m in ("inc", "dec", "neg", "not"):
            sf, x = int(o[0].size == 8), self.load(o[0], 15)
            flags = self.needs_flags(k)
            if o[0].size < 4 and flags:
                raise Unsupported("flags of a narrow " + m)
            if m == "not":
                a.rrr(0x2A200000, 17, 31, x, sf)
            elif m == "neg":
                a.rrr(0x6B000000 if flags else 0x4B000000, 17, 31, x, sf)
                self.fl = "sub" if flags else None
            else:
                a.e((0x11000000 if m == "inc" else 0x51000000) | flags << 29 | sf << 31
                    | 1 << 10 | x << 5 | 17)
                self.fl = "inc" if flags else None
            return self.store(o[0], 17)
        if m in ("shl", "sal", "shr", "sar"):
            return self.shift(k, m, o)
        if m == "imul" and len(o) >= 2:
            if o[0].size < 4:
                raise Unsupported("16-bit imul")
            x, y = self.load(o[-2], 15), self.load(o[-1], 17)
            a.rrr(0x1B000000, self.reg(o[0])[0], x, y, int(o[0].size == 8), 31)
            self.fl = None
            return
        if m in ("bts", "btr") and o[1].type == X.X86_OP_IMM and o[0].size >= 4:
            sf = int(o[0].size == 8)
            bit = 1 << (o[1].imm % (o[0].size * 8))
            x = self.load(o[0], 15)
            a.imm(17, bit if m == "bts" else ~bit, sf)
            a.rrr(0x2A000000 if m == "bts" else 0x0A000000, 17, x, 17, sf)
            self.fl = None
            return self.store(o[0], 17)
        if m in ("bt", "bts", "btr") and o[0].type == X.X86_OP_REG and o[0].size >= 4:
            sf, x = int(o[0].size == 8), self.reg(o[0])[0]
            y = self.load(o[1], 16)                                   # shifts take it modulo the width
            if m == "bt":
                a.rrr(0x1AC02400, 17, x, y, sf)                       # lsrv
                a.e(0x7200001F | 17 << 5)                             # tst w17, #1
                self.fl = "bt"
                return
            a.imm(17, 1, sf)
            a.rrr(0x1AC02000, 17, 17, y, sf)                          # lslv
            a.rrr(0x2A000000 if m == "bts" else 0x0A200000, x, x, 17, sf)
            self.fl = None
            return
        if m in ("cqo", "cdq"):
            sf = int(m == "cqo")
            return a.bfm("s", 1, 9, 63 if sf else 31, 63 if sf else 31, sf)
        if m == "idiv" and o[0].size >= 4:
            if not k or self.ins[k - 1].mnemonic != ("cqo" if o[0].size == 8 else "cdq"):
                raise Unsupported("idiv of a wide value")
            sf, y = int(o[0].size == 8), self.load(o[0], 17)
            a.e(0x35000000 | sf << 31 | 2 << 5 | y)                    # cbnz y, over the trap
            a.e(0xD4200000)                                           # x86 faults on division by 0
            a.rrr(0x1AC00C00, 16, 9, y, sf)                           # sdiv
            a.rrr(0x1B008000, 1, 16, y, sf, 0)
            a.w[-1] |= 9 << 10                                        # msub rdx = rax - q * y
            a.mov(9, 16, sf)
            self.fl = None
            return
        if m in ("imul", "mul") and len(o) == 1 and o[0].size == 8:
            y = self.load(o[0], 17)
            a.rrr(0x1B407C00 if m == "imul" else 0x1BC07C00, 16, 9, y)  # smulh / umulh
            a.rrr(0x1B000000, 9, 9, y, 1, 31)
            a.mov(1, 16)
            self.fl = None
            return
        if m == "cdqe":
            return a.bfm("s", 9, 9, 0, 31, 1)
        if m == "push" and o[0].size == 8:
            r = self.load(o[0], 17)
            if r == 28:
                a.mov(17, 28)
                r = 17
            a.e(0xF8000C00 | (-8 & 0x1FF) << 12 | 28 << 5 | r)  # str r, [x28, #-8]!
            return
        if m == "pop" and o[0].type == X.X86_OP_REG and o[0].size == 8 and self.reg(o[0])[0] != 28:
            a.e(0xF8400400 | 8 << 12 | 28 << 5 | self.reg(o[0])[0])  # ldr r, [x28], #8
            return
        if m == "call":
            self.target_to_x16(o[0])
            a.addi(28, 28, -8)
            self.t.calls.add(len(a.w) * 4)
            a.e(0xD63F0000 | 16 << 5)
            self.fl = None
            return
        if m == "ret" and not o:
            self.leave()
            a.addi(28, 28, 8)
            return a.e(0xD65F03C0)
        if m == "jmp":
            if o[0].type == X.X86_OP_IMM and self.start <= o[0].imm < self.end:
                return self.branch(o[0].imm)
            prev = self.ins[k - 1] if k else None
            clean = not self.frame or prev and (
                prev.mnemonic == "pop" or prev.mnemonic == "add" and prev.op_str.startswith("rsp,"))
            if not clean or o[0].type == X.X86_OP_REG:
                raise Unsupported("indirect or non-tail jmp")
            self.target_to_x16(o[0])
            self.leave()
            self.t.tails.add(len(a.w) * 4)
            return a.e(0xD61F0000 | 16 << 5)
        return self.sse(m, o)

    def conditional(self, m, c, o):
        a, cc = self.a, self.cond(c)
        if m.startswith("j"):
            if not self.start <= o[0].imm < self.end:
                raise Unsupported("conditional jump out of the function")
            if cc == "eq":     # equal or unordered
                self.branch(o[0].imm, EQ)
                return self.branch(o[0].imm, VS)
            if cc == "ne":     # not equal and ordered
                a.e(0x54000000 | 2 << 5 | VS)
                return self.branch(o[0].imm, NE)
            return self.branch(o[0].imm, None if cc == AL else cc)
        if m.startswith("set"):
            plain = {"eq": EQ, "ne": NE}.get(cc, cc)
            if plain == AL:
                a.imm(17, 1, 0)
            else:
                a.e(0x1A9F07E0 | (plain ^ 1) << 12 | 17)          # cset w17, plain
            if cc == "eq":
                a.e(0x1A9F0400 | VC << 12 | 17 << 5 | 17)          # csinc w17, w17, wzr, vc
            elif cc == "ne":
                a.e(0x1A9F0000 | VC << 12 | 17 << 5 | 17)          # csel w17, w17, wzr, vc
            return self.store(o[0], 17)
        if isinstance(cc, str) or cc == AL or o[0].size < 4:
            raise Unsupported("cmov variant")
        rd, sf = self.reg(o[0])[0], int(o[0].size == 8)
        a.rrr(0x1A800000 | cc << 12, rd, self.load(o[1], 17), rd, sf)

    def alu(self, k, m, o):
        a = self.a
        plain, setting, kind = ALU[m]
        size, flags = o[0].size, self.needs_flags(k)
        sf = int(size == 8)
        if size < 4 and flags:
            raise Unsupported("flags of a narrow " + m)
        dst_reg = o[0].type == X.X86_OP_REG and size >= 4
        rd = self.reg(o[0])[0] if dst_reg else 15
        x = self.load(o[0], 15)
        if m in ("add", "sub") and o[1].type == X.X86_OP_IMM and not flags and size == 8:
            a.addi(rd, x, o[1].imm if m == "add" else -o[1].imm)
        else:
            y = self.load(o[1], 17)
            a.rrr(setting if flags and setting else plain, rd, x, y, sf)
            if flags and not setting:
                a.rrr(0x6A000000, 31, rd, rd, sf)
        self.fl = kind if flags else None
        if not dst_reg:
            self.store(o[0], 15)

    def shift(self, k, m, o):
        a, size = self.a, o[0].size
        flags = self.needs_flags(k)
        if size < 4:
            raise Unsupported("narrow shift")
        sf, x = int(size == 8), self.load(o[0], 15)
        w = size * 8
        if len(o) == 1 or o[1].type == X.X86_OP_IMM:
            n = (o[1].imm if len(o) > 1 else 1) & (w - 1)
            if n == 0:
                raise Unsupported("shift by 0")
            if m in ("shl", "sal"):
                a.lsl(17, x, n, sf)
            else:
                a.bfm("u" if m == "shr" else "s", 17, x, n, w - 1, sf)
        else:
            if flags:
                raise Unsupported("flags of a variable shift")
            a.rrr({"shl": 0x1AC02000, "sal": 0x1AC02000, "shr": 0x1AC02400, "sar": 0x1AC02800}[m],
                  17, x, self.reg(o[1])[0], sf)
        if flags:
            a.rrr(0x6A000000, 31, 17, 17, sf)
        self.fl = "shift" if flags else None
        self.store(o[0], 17)

    def sse(self, m, o):
        a = self.a
        if m in VMOV:
            if self.is_xmm(o[0]):
                if o[1].type == X.X86_OP_MEM:
                    rn, off = self.ea(o[1])
                    return a.mem(True, 16, self.xmm(o[0]), rn, off, True)
                r = self.xmm(o[1])
                return a.e(0x4EA01C00 | r << 16 | r << 5 | self.xmm(o[0]))
            rn, off = self.ea(o[0])
            return a.mem(False, 16, self.xmm(o[1]), rn, off, True)
        if m in ("movsd", "movss", "movq", "movd") and len(o) == 2 and \
                (self.is_xmm(o[0]) or self.is_xmm(o[1])):
            size = 8 if m in ("movsd", "movq") else 4
            if o[0].type == X.X86_OP_MEM:
                rn, off = self.ea(o[0])
                return a.mem(False, size, self.xmm(o[1]), rn, off, True)
            if o[1].type == X.X86_OP_MEM:
                rn, off = self.ea(o[1])
                return a.mem(True, size, self.xmm(o[0]), rn, off, True)
            if not self.is_xmm(o[0]):
                rd, size = self.reg(o[0])
                return a.e((0x9E660000 if size == 8 else 0x1E260000) | self.xmm(o[1]) << 5 | rd)
            if not self.is_xmm(o[1]):
                rn, size = self.reg(o[1])
                return a.e((0x9E670000 if size == 8 else 0x1E270000) | rn << 5 | self.xmm(o[0]))
            if m in ("movsd", "movss"):
                return self.insert(self.xmm(o[0]), self.xmm(o[1]), size)
            return a.e(0x1E604000 | self.xmm(o[1]) << 5 | self.xmm(o[0]))  # fmov d, d
        if m in VLOGIC:
            x = self.xmm(o[0])
            return a.e(VLOGIC[m] | self.vload(o[1], 16, 31) << 16 | x << 5 | x)
        dbl = m.endswith("sd")
        size, ty = (8, 1 << 22) if dbl else (4, 0)
        if m[:-2] in FP and m[-2:] in ("sd", "ss"):
            x, y = self.xmm(o[0]), self.vload(o[1], size, 31)
            a.e(FP[m[:-2]] | ty | y << 16 | x << 5 | 31)
            return self.insert(x, 31, size)
        if m in ("sqrtsd", "sqrtss"):
            a.e(0x1E21C000 | ty | self.vload(o[1], size, 31) << 5 | 31)
            return self.insert(self.xmm(o[0]), 31, size)
        if m in ("ucomisd", "comisd", "ucomiss", "comiss"):
            size, ty = (8, 1 << 22) if dbl else (4, 0)
            x, y = self.xmm(o[0]), self.vload(o[1], size, 31)
            a.e(0x1E202000 | ty | y << 16 | x << 5)
            self.fl = "fcmp"
            return
        if m == "cvtsd2ss":
            a.e(0x1E624000 | self.vload(o[1], 8, 31) << 5 | 31)
            return self.insert(self.xmm(o[0]), 31, 4)
        if m == "cvtss2sd":
            a.e(0x1E22C000 | self.vload(o[1], 4, 31) << 5 | 31)
            return self.insert(self.xmm(o[0]), 31, 8)
        if m in ("cvtsi2sd", "cvtsi2ss"):
            r = self.load(o[1], 17)
            a.e(0x1E220000 | ty | (o[1].size == 8) << 31 | r << 5 | 31)
            return self.insert(self.xmm(o[0]), 31, size)
        if m in ("cvttsd2si", "cvttss2si"):
            # x86 returns the minimum integer for NaN and overflow; ARM saturates.
            src = 0 if m == "cvttss2si" else 1
            v = self.vload(o[1], 8 if src else 4, 31)
            rd, size = self.reg(o[0])
            sf, bits = int(size == 8), size * 8
            limit = float(1 << bits - 1)
            a.imm(17, struct.unpack("<Q", struct.pack("<d", limit))[0] if src else
                  struct.unpack("<I", struct.pack("<f", limit))[0], src)
            a.e((0x9E670000 if src else 0x1E270000) | 17 << 5 | 30)        # fmov v30, 17
            a.e(0x1E380000 | src << 22 | sf << 31 | v << 5 | 17)           # fcvtzs 17, v
            a.e(0x1E202000 | src << 22 | 30 << 16 | v << 5)                # fcmp v, v30
            a.imm(16, 1 << bits - 1, sf)
            a.rrr(0x1A800000 | MI << 12, rd, 17, 16, sf)                   # csel, if v < limit
            self.fl = None
            return
        if m in ("cvtdq2pd", "cvtps2pd", "cvtdq2ps"):
            v = self.vload(o[1], 16 if m == "cvtdq2ps" else 8, 31)
            rd = self.xmm(o[0])
            if m == "cvtdq2pd":
                a.e(0x0F20A400 | v << 5 | 31)                              # sxtl v31.2d, v.2s
                return a.e(0x4E61D800 | 31 << 5 | rd)                      # scvtf rd.2d
            return a.e((0x0E617800 if m == "cvtps2pd" else 0x4E21D800) | v << 5 | rd)
        if m == "cvtpd2ps":
            return a.e(0x0E616800 | self.vload(o[1], 16, 31) << 5 | self.xmm(o[0]))   # fcvtn, clears the top
        raise Unsupported("instruction " + m)

    def insert(self, rd, rn, size):
        """Replace the low element of rd, keep the rest, as scalar SSE does."""
        self.a.e((0x6E080400 if size == 8 else 0x6E040400) | rn << 5 | rd)
