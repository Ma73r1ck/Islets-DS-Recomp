"""The programs that translate and link the game on the device.

Usage: python -I pack_kit32.py <host dir> <clang bin dir> <out dir>
Writes lib/libgmpy.so and lib/libgmlld.so (programs: Android runs them only from the native library folder)
and tools.zip (Python's library, LLD's libraries, the system's link inputs). make_launcher32.py adds the translator.
"""
import pathlib
import re
import shutil
import subprocess
import sys
import tarfile
import zipfile

host, clang, out = map(pathlib.Path, sys.argv[1:4])
(out / "lib").mkdir(parents=True, exist_ok=True)
main = host / "main_app.c"
main.write_text("""#include <Python.h>
#include <stdlib.h>
int main(int c, char **v) {
    PyConfig k;
    PyConfig_InitPythonConfig(&k);
    k.isolated = 1; k.use_environment = 0; k.user_site_directory = 0; k.write_bytecode = 0;
    PyConfig_SetBytesString(&k, &k.home, getenv("GM_PYHOME"));
    PyConfig_SetBytesString(&k, &k.executable, v[0]);
    PyConfig_SetBytesArgv(&k, c, v);
    PyStatus s = Py_InitializeFromConfig(&k);
    PyConfig_Clear(&k);
    if (PyStatus_Exception(s)) Py_ExitStatusException(s);
    return Py_RunMain();
}
""")
p = host / "py-dev/prefix"
subprocess.run([str(clang / "clang.exe"), "--target=aarch64-linux-android26", "-O2", "-ffile-prefix-map=%s=." % host, "-fPIE", "-pie", "-Wl,-z,max-page-size=16384",
                "-I", str(p / "include/python3.14"), str(main), "-L", str(p / "lib"), "-lpython3.14",
                "-o", str(out / "lib/libgmpy.so")], check=True)
z = zipfile.ZipFile(out / "tools.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=6)
DATE = (2026, 1, 1, 0, 0, 0)


def add(name, data):
    z.writestr(zipfile.ZipInfo(name, DATE), data, zipfile.ZIP_DEFLATED)


t = tarfile.open(host / "host.tar")
members = {m.name: m for m in t}


def real(name):
    while members[name].issym():
        name = name.rsplit("/", 1)[0] + "/" + members[name].linkname
    return name


def needed(path):
    o = subprocess.run([str(clang / "llvm-readelf.exe"), "-d", str(path)], capture_output=True, text=True, check=True).stdout
    return re.findall(r"NEEDED.*\[(.+)\]", o)


todo, done, tmp = ["bin/lld"], set(), out / "x.tmp"
while todo:
    n = todo.pop()
    if n in done:
        continue
    done.add(n)
    data = t.extractfile(real("lld/" + n)).read()
    tmp.write_bytes(data)
    if n == "bin/lld":
        shutil.copyfile(tmp, out / "lib/libgmlld.so")
    else:
        add("lld/" + n, data)
    todo += ["lib/" + x for x in needed(tmp) if "lld/lib/" + x in members]
tmp.unlink()
SKIP = re.compile(r"/(_test|_xx|xx|config-)|/pydoc_data/|/lib2to3/|/unittest/")
for n, m in members.items():
    if n.startswith("py/lib/") and not SKIP.search(n) and (m.isreg() or m.issym()):
        add(n, t.extractfile(real(n)).read())
for f in sorted((host / "sys").iterdir()):
    add("sys/" + f.name, f.read_bytes())
z.close()
print("kit %.1f MB, lld needs %s" % ((out / "tools.zip").stat().st_size / 2**20, sorted(done)))
