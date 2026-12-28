"""Translate all of Islets.exe's own code into one ARM64 ELF object for linking with libyoyo.a (2022.6.1.40).

Usage: python -I build_obj32.py <Islets.exe> <analysis> <out.o> [--jobs N]
<analysis>: the folder of that name, or port32.json (make_port32.py). With port32.json nothing taken from the game is
needed besides the player's own exe, and worker processes use plain pipes, because Android has no multiprocessing.

.text  translated functions, thunks guest -> engine, native entries engine -> guest
.data  the exe's .rdata and the game's part of .data/.bss at the same distances (32-bit layout: the game's code
       reads it the way it was compiled), then the tables the engine reads, in 64-bit layout
.bss   guest stack
Guest calling convention: x28 -> first argument, 8 bytes per 32-bit word; the callee pops what "ret n" pops.
A native entry takes AAPCS64 arguments; gm_guest_sp keeps x28 while engine code runs (GML runs on one thread).
Functions that cannot be translated yet become calls of gm_missing(name).
Known gap: no unwind tables yet, so a C++ exception cannot cross translated code.
"""
import collections
import json
import multiprocessing as mp
import os
import pathlib
import re
import struct
import sys
import time

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import workers  # noqa: E402
import xlate32 as T  # noqa: E402
from exe import Exe  # noqa: E402
from x64_to_arm64 import Asm  # noqa: E402

R_ABS64, R_PAGE, R_ADD, R_CALL = 257, 275, 277, 283
STACK_BYTES = 8 << 20
IMAGE, IMAGE_END = 0x1D03000, T.ENGINE_BSS
FUNCS, NFUNCS, VARS, VFUNCS, NVARS = 0x2060B68, 9622, 0x2049658, 0x204D650, 0x204DEB0      # see InitLLVM, 0x1a2bb70
INITS, NINITS, SET_STRING, ATEXIT = 0x1D034CC, 2964, 0x1A45510, 0x1CBC7F7
ENGINE_VARS = {T.STACK_TRACE: "_ZN13SYYStackTrace8s_pStartE", T.GLOBAL: "g_pGlobal", T.OWNER: "g_CurrentArrayOwner",
               **T.ENGINE_DATA}
# Not in YoYo.lib under a name, or supplied by gm_rt.cpp: symbol, parameters, result, words popped by the callee
OWN = {T.FREE: ("gm_free_rvalue", "x", "v", 0), T.STRING_DEC: ("gm_string_dec", "t", "v", 0),
       T.OP_ERROR: ("gm_op_error", "xxx", "v", 0), 0x1CC1490: ("fmod", "dd", "d", 0),
       0x1CBCA20: ("gm_alldiv", "qq", "q", 4), 0x1CBCAD0: ("gm_allrem", "qq", "q", 4),
       ATEXIT: ("gm_atexit", "x", "w", 0), 0x1CBC93F: ("gm_static_begin", "x", "v", 0),
       0x1CBC8F5: ("gm_static_end", "x", "v", 0),
       0x1A754F0: ("_Z21YYGML_draw_set_haligni", "w", "v", 0), 0x1A75500: ("_Z21YYGML_draw_set_valigni", "w", "v", 0)}
G = {}


def init(exe, an):
    if an.endswith(".json"):
        port, x = json.load(open(an)), Exe(exe)
        x.table(FUNCS, NFUNCS)
        G["p"], G["map"] = T.Program(x, port["shapes"]), port["map"]
    else:
        G["p"] = T.Program(Exe(exe, an + "/functions.json"), json.load(open(an + "/engine_shapes.json")))
        G["map"] = json.load(open(an + "/engine_map.json"))


def job(va):
    try:
        f = T.translate(G["p"], va)
    except T.Unsupported as e:
        return va, str(e), None
    return va, None, (struct.pack("<%dI" % len(f.a.w), *f.a.w), f.calls, f.images, f.vcalls)


def adrp_add(a, rel, rd, sym, add=0):
    rel += [(len(a.w), R_PAGE, sym, add), (len(a.w) + 1, R_ADD, sym, add)]
    a.e(0x90000000 | rd)
    a.e(0x91000000 | rd << 5 | rd)


def thunk(sym, kinds, ret, pop):
    """Guest call -> AAPCS64. kinds: w x q d f, t = this in ecx (x0), ... variadic (words only)."""
    a, rel = Asm(), []
    a.e(0xA9BF7BFD)                                  # stp x29, x30, [sp, #-16]!
    a.e(0x910003FD)
    adrp_add(a, rel, 17, "gm_guest_sp")
    a.mem(False, 8, 28, 17, 0)
    word = ni = nf = 0
    for k in kinds:
        if k == "...":
            while ni < 8:
                a.mem(True, 8, ni, 28, 8 * word)
                ni, word = ni + 1, word + 1
        elif k == "t":
            ni += 1
        elif k in "wxq":
            assert ni < 8, sym
            a.mem(True, 4 if k == "w" else 8, ni, 28, 8 * word)
            ni, word = ni + 1, word + 1 + (k == "q")
        else:
            if nf < 8:
                a.mem(True, 4 if k == "f" else 8, nf, 28, 8 * word, True)
            else:                                    # the ninth float goes to the stack
                raise AssertionError(sym)
            nf, word = nf + 1, word + 1 + (k == "d")
    rel.append((len(a.w), R_CALL, sym, 0))
    a.e(0x94000000)
    if ret == "f":
        a.e(0x1E22C000)                              # fcvt d0, s0: x87 results are doubles
    elif ret not in "vd":
        a.mov(9, 0)
    a.addi(28, 28, 8 * pop)
    a.e(0xA8C17BFD)
    a.e(0xD65F03C0)
    return a, rel


def vthunk():
    """Virtual method (this in x0, one word on the guest stack, popped by the callee); x16 = target."""
    a, rel = Asm(), []
    a.e(0xA9BF7BFD)
    a.e(0x910003FD)
    adrp_add(a, rel, 17, "gm_guest_sp")
    a.mem(False, 8, 28, 17, 0)
    a.mem(True, 4, 1, 28, 0)
    a.e(0xD63F0000 | 16 << 5)
    a.mov(9, 0)
    a.addi(28, 28, 8)
    a.e(0xA8C17BFD)
    a.e(0xD65F03C0)
    return a, rel


def enter():
    """x16 = guest function; AAPCS64 arguments x0-x4."""
    a, rel = Asm(), []
    a.e(0xA9BD7BFD)                                  # stp x29, x30, [sp, #-48]!
    a.e(0x910003FD)
    a.e(0x6D0123E9 | 0)                              # stp d9, d8, [sp, #16]: xmm6, xmm7
    a.mem(False, 8, 28, 31, 32)
    adrp_add(a, rel, 17, "gm_guest_sp")
    a.mem(True, 8, 28, 17, 0)
    a.mem(False, 8, 28, 31, 40)
    a.addi(28, 28, -0x30)
    a.e(0x927CEF9C)                                  # and x28, x28, #~15
    for r in range(5):
        a.mem(False, 8, r, 28, 8 * r)
    a.e(0xD63F0000 | 16 << 5)
    a.mov(0, 9)
    a.mem(True, 8, 16, 31, 40)
    adrp_add(a, rel, 17, "gm_guest_sp")
    a.mem(False, 8, 16, 17, 0)
    a.mem(True, 8, 28, 31, 32)
    a.e(0x6D4123E9)                                  # ldp d9, d8, [sp, #16]
    a.e(0xA8C37BFD)
    a.e(0xD65F03C0)
    return a, rel


def strings(x):
    """The game's static initialisers only build string constants: [(address of the RValue, address of the text)]."""
    md, out = T.decoder(), []
    for n in range(NINITS):
        a, st = x.u32(INITS + 4 * n), []
        if not 0x401000 <= a < 0x1A2BB70:
            continue
        while True:
            i = next(md.disasm(x.d[x.off(a):x.off(a) + 16], a))
            a += i.size
            if i.mnemonic == "push":
                st.append(i.operands[0].imm)
            elif i.mnemonic == "call" and i.operands[0].imm == SET_STRING and len(st) == 2:
                out.append((st[1], st[0]))
                st = []
            elif i.mnemonic == "call" and i.operands[0].imm == ATEXIT and len(st) == 1:
                st = []
            elif i.mnemonic == "ret" or i.mnemonic == "jmp" and i.operands[0].imm == ATEXIT:
                break
            elif i.mnemonic != "nop" and not (i.mnemonic == "add" and i.op_str.startswith("esp")):
                sys.exit("initialiser %#x: %s %s" % (a, i.mnemonic, i.op_str))
    return out


def main():
    t0 = time.time()
    exe, an, dst = sys.argv[1:4]
    init(exe, an)
    prog, emap = G["p"], G["map"]
    x, port = prog.exe, an.endswith(".json")
    todo, code, bad = list(x.names), {}, {}
    seen = set(todo)
    jobs = int(sys.argv[sys.argv.index("--jobs") + 1]) if "--jobs" in sys.argv else int(os.environ.get("GM_PROCS", 0)) or max(1, (os.cpu_count() or 4) - 4)
    total, done, said = sum(x.end(v) - v for v in todo), 0, 0
    with workers.Pool(jobs, __file__, (exe, an)) if port else mp.Pool(jobs, init, (exe, an)) as pool:
        while todo:
            todo.sort(key=lambda v: x.end(v) - v, reverse=True)
            work, todo = todo, []
            for va, why, r in pool.map_unordered(work, 2) if port else pool.imap_unordered(job, work, 2):
                done += x.end(va) - va
                if port and time.time() - said > 0.5:            # the launcher shows it
                    said = time.time()
                    print("progress %d %d" % (min(done, total), total), flush=True)
                if r is None:
                    bad[va] = why
                    continue
                code[va] = r
                for _, t in r[1]:
                    if not prog.stub(t) and t not in seen:
                        seen.add(t)
                        todo.append(t)
    print("translated %d (game functions %d of %d) in %.0f s" % (len(code), len(set(code) & set(x.names)),
          len(x.names), time.time() - t0), collections.Counter(re.sub("0x\\w+", "", w) for w in bad.values()).most_common(8))
    for va in bad:
        if va not in x.names:
            print("  helper not translated", hex(va), bad[va])

    tx, rela, syms, size = bytearray(), [], {}, {}

    def put(name, a, rel=()):
        at = len(tx)
        syms[name], size[name] = at, 4 * len(a.w)
        tx.extend(struct.pack("<%dI" % len(a.w), *a.w))
        rela.extend((at + 4 * i, k, s, add) for i, k, s, add in rel)
        return at

    # data image ------------------------------------------------------------------------------
    img = bytearray(IMAGE_END - IMAGE)
    for n, va, _, raw, rs in x.secs:
        if n in (".rdata", ".data"):
            part = x.d[raw:raw + rs][:max(0, IMAGE_END - va)]
            img[va - IMAGE:va - IMAGE + len(part)] = part
    ptr = []                                         # (offset in .data, section symbol, addend)
    here = lambda va: va - IMAGE

    def room(n, align=16):
        img.extend(bytes(-len(img) % align + n))
        return len(img) - n

    names = {va: n for va, n in x.names.items()}
    vars_, var64 = {}, {}
    for key, table in (("vars", VARS), ("vfuncs", VFUNCS)):
        n, l = 0, []
        while x.u32(table + 4 * n):
            l.append(x.u32(table + 4 * n))
            n += 1
        vars_[key] = l
    gml = [struct.unpack_from("<III", x.d, x.off(FUNCS + 12 * i)) for i in range(NFUNCS)]
    every = list(dict.fromkeys(vars_["vars"] + vars_["vfuncs"] + [g[2] for g in gml if g[2]]))
    at = room(16 * len(every))
    for n, v in enumerate(every):                    # YYVAR {const char *name; int val;}
        var64[v] = at + 16 * n
        ptr.append((at + 16 * n, ".data", here(x.u32(v))))
        struct.pack_into("<I", img, at + 16 * n + 8, x.u32(v + 4))
    epoch = room(16)
    struct.pack_into("<I", img, epoch, 0x80000001)

    def datum(va):
        """Offset in .data of what the 32-bit code finds at va."""
        if va == T.EPOCH:
            return epoch
        if va - 4 in var64:
            return var64[va - 4] + 8
        if va in var64 or VARS <= va < VARS + 0x5000 and va < 0x204DEAC or FUNCS <= va < FUNCS + 12 * NFUNCS:
            sys.exit("the code refers to a table at %#x" % va)
        assert IMAGE <= va < IMAGE_END, hex(va)
        return here(va)

    # code ------------------------------------------------------------------------------------
    guest, thunks, entry, count = {}, {}, {}, collections.Counter()
    for va in sorted(code):
        tx.extend(b"\x1f\x20\x03\xd5" * (-len(tx) % 16 // 4))
        guest[va] = len(tx)
        tx.extend(code[va][0])
    miss = {}
    for va, why in sorted(bad.items()):              # says which function is missing and stops
        a, rel = Asm(), []
        s = (names.get(va, "helper_%x" % va)).encode() + b"\0"
        miss[va] = room(len(s), 1)
        img[miss[va]:miss[va] + len(s)] = s
        adrp_add(a, rel, 0, ".data", miss[va])
        rel.append((len(a.w), R_CALL, "gm_missing", 0))
        a.e(0x94000000)
        guest[va] = put("miss_%x" % va, a, rel)
    com, vth = put("gm_enter", *enter()), put("gm_vcall", *vthunk())

    def branch(pc, target, link=True):
        d = (target - pc) >> 2
        assert -2**25 <= d < 2**25
        return (0x94000000 if link else 0x14000000) | d & 0x3FFFFFF

    def native(va):
        if va not in entry:
            a, at = Asm(), len(tx)
            a.w = [0x90000010, 0x91000210, branch(at + 8, com, False)]
            entry[va] = put("gn_%x" % va, a, [(0, R_PAGE, ".text", guest[va]), (1, R_ADD, ".text", guest[va])])
        return entry[va]

    def callee(va):
        if va in guest:
            return guest[va]
        if va not in thunks:
            e = OWN.get(va) or ((lambda q: (q[0], q[1], q[2], 0))(emap["0x%x" % va]) if "0x%x" % va in emap else None)
            if e is None:
                sys.exit("no thunk for %#x" % va)
            thunks[va] = put("gt_" + e[0], *thunk(*e)), e[0]
        return thunks[va][0]

    for va in sorted(code):
        blob, calls, images, vcalls = code[va]
        base = guest[va]
        for i, t in calls:
            pc = base + 4 * i
            struct.pack_into("<I", tx, pc, branch(pc, callee(t), struct.unpack_from("<I", tx, pc)[0] >> 31))
            count["call to game" if t in guest else "call to engine"] += 1
        for i in vcalls:
            struct.pack_into("<I", tx, base + 4 * i, branch(base + 4 * i, vth))
            count["virtual call"] += 1
        for i, v in images:
            pc = base + 4 * i
            w0, w1 = struct.unpack_from("<II", tx, pc)
            rd = w0 & 31
            assert w0 >> 21 == 0x694 and w1 >> 21 == 0x795 and w1 & 31 == rd, (hex(va), hex(w0), hex(w1))
            if v in ENGINE_VARS:
                s, add = ENGINE_VARS[v], 0
                count["engine variable"] += 1
            elif 0x401000 <= v < T.ENGINE:
                if v not in guest:                   # exception handlers in the SEH frame, atexit destructors
                    struct.pack_into("<II", tx, pc, 0xD2800000 | rd, 0xD503201F)
                    count["handler address dropped"] += 1
                    continue
                s, add = ".text", native(v)
                count["function address"] += 1
            else:
                s, add = ".data", datum(v)
                count["data address"] += 1
            struct.pack_into("<II", tx, pc, 0x90000000 | rd, 0x91000000 | rd << 5 | rd)
            rela.append((pc, R_PAGE, s, add))
            rela.append((pc + 4, R_ADD, s, add))

    # tables of the engine ----------------------------------------------------------------------
    at_f = room(24 * NFUNCS)                         # YYGMLFuncs {name; function; YYVAR *}
    for n, (nm, fn, v) in enumerate(gml):
        ptr.append((at_f + 24 * n, ".data", here(nm)))
        ptr.append((at_f + 24 * n + 8, ".text", native(fn)))
        if v:
            ptr.append((at_f + 24 * n + 16, ".data", var64[v]))
    lists = {}
    for key, l in vars_.items():
        lists[key] = room(8 * (len(l) + 1))
        ptr.extend((lists[key] + 8 * n, ".data", var64[v]) for n, v in enumerate(l))
    st = strings(x)
    at_s = room(16 * len(st))
    for n, (rv, s) in enumerate(st):
        ptr += [(at_s + 16 * n, ".data", datum(rv)), (at_s + 16 * n + 8, ".data", datum(s))]
    info = room(64)                                  # struct gm_game of gm_rt.cpp
    struct.pack_into("<IIII", img, info, x.u32(NVARS), x.u32(NVARS + 4), NFUNCS, len(st))
    ptr += [(info + 16, ".data", lists["vars"]), (info + 24, ".data", lists["vfuncs"]), (info + 32, ".data", at_f),
            (info + 40, ".data", at_s)]
    sp_at = room(16)
    ptr.append((sp_at, ".bss", STACK_BYTES - 64))

    # ELF -----------------------------------------------------------------------------------------
    strtab, symtab, index = bytearray(b"\0"), bytearray(24), {}

    def sym(name, info_, shndx, value, sz=0, other=0):
        symtab.extend(struct.pack("<IBBHQQ", len(strtab), info_, other, shndx, value, sz))
        strtab.extend(name.encode() + b"\0")
        index[name] = len(symtab) // 24 - 1
    for n, s in ((1, ".text"), (2, ".data"), (3, ".bss")):
        symtab.extend(struct.pack("<IBBHQQ", 0, 3, 0, n, 0, 0))
        index[s] = n
    sym("$x", 0, 1, 0)
    for va in sorted(guest):
        sym("gg_%s_%x" % (re.sub(r"\W", "_", names.get(va, "helper"))[:90], va), 2, 1, guest[va],
            len(code[va][0]) if va in code else 16)
    for n, v in syms.items():
        if n != "gm_enter":
            sym(n, 2, 1, v, size[n])
    first = len(symtab) // 24
    for n, k, s, v, sz in (("gm_guest_sp", 1, 2, sp_at, 8), ("gm_game", 1, 2, info, 64), ("gm_enter", 2, 1, com, 0)):
        sym(n, 0x10 | k, s, v, sz, 2)
    for n in sorted({r[2] for r in rela} - index.keys()):
        sym(n, 0x10, 0, 0)
    rt = b"".join(struct.pack("<QQq", at, index[s] << 32 | k, add) for at, k, s, add in rela)
    rd = b"".join(struct.pack("<QQq", at, index[s] << 32 | R_ABS64, add) for at, s, add in ptr)
    shstr = b"\0.text\0.data\0.bss\0.rela.text\0.rela.data\0.symtab\0.strtab\0.shstrtab\0.note.GNU-stack\0"
    secs = [(".text", 1, 6, tx, 0, 0, 4096, 0), (".data", 1, 3, img, 0, 0, 4096, 0),
            (".bss", 8, 3, STACK_BYTES, 0, 0, 16, 0), (".rela.text", 4, 0x40, rt, 6, 1, 8, 24),
            (".rela.data", 4, 0x40, rd, 6, 2, 8, 24), (".symtab", 2, 0, symtab, 7, first, 8, 24),
            (".strtab", 3, 0, strtab, 0, 0, 1, 0), (".shstrtab", 3, 0, shstr, 0, 0, 1, 0),
            (".note.GNU-stack", 1, 0, b"", 0, 0, 1, 0)]
    with open(dst, "wb") as f:
        f.write(bytes(64))
        head = [bytes(64)]
        for name, typ, flags, body, link, inf, align, ent in secs:
            f.write(bytes(-f.tell() % align))
            head.append(struct.pack("<IIQQQQIIQQ", shstr.index(name.encode() + b"\0"), typ, flags, 0, f.tell(),
                                    body if typ == 8 else len(body), link, inf, align, ent))
            if typ != 8:
                f.write(body)
        f.write(bytes(-f.tell() % 8))
        sh = f.tell()
        f.write(b"".join(head))
        f.seek(0)
        f.write(struct.pack("<16sHHIQQQIHHHHHH", b"\x7fELF\x02\x01\x01", 1, 183, 1, 0, 0, sh, 0, 64, 0, 0, 64, len(head), 8))
    if not port:
        json.dump({"guest": {hex(k): v for k, v in guest.items()}, "native": {hex(k): v for k, v in entry.items()},
                   "image": IMAGE, "bad": {hex(k): [names.get(k), w] for k, w in bad.items()}}, open(an + "/object_map.json", "w"))
    print("text %.1f MB, data %.1f MB, relocations %d, strings %d, %.0f s" % (len(tx) / 2**20, len(img) / 2**20,
          len(rela) + len(ptr), len(st), time.time() - t0))
    print(dict(count), "thunks", len(thunks), "missing", len(bad))
    print("undefined:", len({r[2] for r in rela} - {"gm_guest_sp", ".text", ".data"}))


if __name__ == "__main__":
    if sys.argv[1] == "--worker":                    # started by workers.Pool
        init(*sys.argv[2:4])
        workers.serve(job)
    else:
        main()
