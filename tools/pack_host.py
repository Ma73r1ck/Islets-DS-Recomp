"""Pack Python, Capstone and LLD into one tar for the device.

Usage: python -I pack_host.py <host dir> <clang bin dir> <out.tar>
Reads the downloaded archives without unpacking them, except Capstone's C sources, which it compiles.
"""
import concurrent.futures as cf
import io
import pathlib
import subprocess
import sys
import tarfile

host, clang, out = map(pathlib.Path, sys.argv[1:4])
CC = [str(clang / "clang.exe"), "--target=aarch64-linux-android26", "-O2", "-fPIC", "-ffile-prefix-map=%s=." % host]
PAGE = "-Wl,-z,max-page-size=16384"
src = host / "capstone-src"
if not src.exists():
    with tarfile.open(host / "dl/capstone-5.0.7.tar.gz") as t:
        t.extractall(src, filter="data")
cs = src / "capstone-5.0.7"
obj = host / "obj"
obj.mkdir(exist_ok=True)
files = sorted((cs / "src").glob("*.c")) + sorted((cs / "src/arch/X86").glob("*.c"))


def compile_(f):
    o = obj / (f.stem + ".o")
    subprocess.run([*CC, "-w", "-DCAPSTONE_HAS_X86", "-DCAPSTONE_USE_SYS_DYN_MEM", "-I", str(cs / "src/include"),
                    "-c", str(f), "-o", str(o)], check=True)
    return str(o)


with cf.ThreadPoolExecutor(6) as ex:
    objs = list(ex.map(compile_, files))
lib = host / "libcapstone.so"
subprocess.run([*CC, "-shared", PAGE, "-o", str(lib), *objs], check=True)

dst = tarfile.open(out, "w", format=tarfile.GNU_FORMAT)


def add(name, data, mode=0o644):
    i = tarfile.TarInfo(name)
    i.size, i.mode = len(data), mode
    dst.addfile(i, io.BytesIO(data))


def copy(t, m, name):
    m.name, m.uid, m.gid, m.uname, m.gname = name, 0, 0, "", ""
    dst.addfile(m, t.extractfile(m) if m.isreg() else None)


SKIP = ("/test/", "/idlelib/", "/tkinter/", "/ensurepip/", "/turtledemo/", "/__pycache__/")
with tarfile.open(host / "dl/python-3.14.11-aarch64-linux-android.tar.gz") as t:
    inc = host / "py-dev"
    for m in t:
        n = m.name.removeprefix("./")
        if n.startswith("prefix/include/") or n in ("prefix/lib/libpython3.14.so",):
            t.extract(m, inc, filter="data")
        if n.startswith("prefix/lib/") and not any(s in n + "/" for s in SKIP):
            copy(t, m, "py/" + n.removeprefix("prefix/"))
main = host / "main.c"
main.write_text("#include <Python.h>\nint main(int c, char **v) { return Py_BytesMain(c, v); }\n")
p = inc / "prefix"
subprocess.run([*CC, "-fPIE", "-pie", PAGE, "-I", str(p / "include/python3.14"), str(main), "-L", str(p / "lib"),
                "-lpython3.14", "-Wl,-rpath,$ORIGIN/../lib", "-o", str(host / "python3.14")], check=True)
add("py/bin/python3.14", (host / "python3.14").read_bytes(), 0o755)
for f in sorted((cs / "capstone").glob("*.py")):
    add("py/lib/python3.14/site-packages/capstone/" + f.name, f.read_bytes())
add("py/lib/python3.14/site-packages/capstone/lib/libcapstone.so", lib.read_bytes(), 0o755)

for deb in sorted((host / "dl").glob("*.deb")):
    b, o = deb.read_bytes(), 8
    while o + 60 <= len(b):
        name, size = b[o:o + 16].decode().strip().rstrip("/"), int(b[o + 48:o + 58])
        if name.startswith("data.tar"):
            with tarfile.open(fileobj=io.BytesIO(b[o + 60:o + 60 + size])) as t:
                for m in t:
                    n = m.name.partition("files/usr/")[2]
                    if (n.startswith("lib/") and ".so" in n and n.count("/") == 1) or n in ("bin/lld", "bin/ld.lld"):
                        copy(t, m, "lld/" + n)
        o += 60 + size + (size & 1)
dst.close()
print("%.1f MB, capstone from %d files" % (out.stat().st_size / 2**20, len(files)))