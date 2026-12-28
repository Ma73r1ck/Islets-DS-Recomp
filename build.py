"""Build the APK from this folder. Windows, Python 3.12 or newer.

Usage: python build.py [--toolchain=dir] [--work=dir] [--key=keystore] [any option of tools/make_launcher32.py]
See BUILDING.md for what the toolchain folder must hold. Nothing of the game or of GameMaker is needed or used.
"""
import concurrent.futures as cf
import hashlib
import pathlib
import shutil
import subprocess
import sys

here = pathlib.Path(__file__).resolve().parent
opt = lambda name, other: pathlib.Path(next((a.split("=", 1)[1] for a in sys.argv if a.startswith("--%s=" % name)), other)).resolve()
tc, work = opt("toolchain", here / "toolchain"), opt("work", here / "build")
key = opt("key", work / "release.keystore")
llvm = next((tc / "ndk").glob("*/toolchains/llvm/prebuilt/windows-x86_64"))
clang, sysroot = llvm / "bin", llvm / "sysroot/usr/lib/aarch64-linux-android"
host = work / "host"


def run(*a):
    subprocess.run([str(x) for x in a], check=True)


# 1. Programs for the device, checked against the list
(host / "dl").mkdir(parents=True, exist_ok=True)
for line in (here / "tools/host_files.txt").read_text().splitlines():
    want, name = line.split()
    src = tc / "android-host/dl" / name
    if not src.exists():
        sys.exit("missing %s, see BUILDING.md" % src)
    if hashlib.sha256(src.read_bytes()).hexdigest() != want:
        sys.exit("wrong checksum: %s" % src)
    if not (host / "dl" / name).exists():
        shutil.copyfile(src, host / "dl" / name)

# 2. What the linker needs on the device, from the NDK
(host / "sys").mkdir(exist_ok=True)
for n in ("crtbegin_so.o", "crtend_so.o", "libEGL.so", "libGLESv1_CM.so", "libGLESv2.so", "libOpenSLES.so", "libandroid.so", "libc++.a", "libc.so", "libdl.so", "liblog.so", "libm.so", "libz.so"):
    shutil.copyfile(sysroot / "26" / n, host / "sys" / n)
for n in ("libc++_static.a", "libc++abi.a"):
    shutil.copyfile(sysroot / n, host / "sys" / n)
rt = next((llvm / "lib/clang").glob("*/lib/linux"))
shutil.copyfile(rt / "libclang_rt.builtins-aarch64-android.a", host / "sys/builtins.a")
shutil.copyfile(rt / "aarch64/libunwind.a", host / "sys/libunwind.a")

# 3. Our own code that is linked into the game
with cf.ThreadPoolExecutor(4) as ex:
    list(ex.map(lambda n: run(clang / "clang++.exe", "--target=aarch64-linux-android26", "-O2", "-fPIC", "-std=c++17", "-c",
                              here / "runtime" / (n + ".cpp"), "-o", work / (n + ".o")), ("gm_rt", "gm_input32", "gm_bottom32", "gm_aspect32")))

# 4. Pack, then the APK
py = [sys.executable, "-I"]
if not (host / "host.tar").exists():
    run(*py, here / "tools/pack_host.py", host, clang, host / "host.tar")
if not (work / "kit/done").exists():
    run(*py, here / "tools/pack_kit32.py", host, clang, work / "kit")
    (work / "kit/done").touch()
(work / "apk").mkdir(exist_ok=True)
own = ("--toolchain=", "--work=", "--key=")
run(*py, here / "tools/make_launcher32.py", "--toolchain=%s" % tc, "--kit=%s" % (work / "kit"), "--host=%s" % host, "--objects=%s" % work,
    "--work=%s" % (work / "apk"), "--key=%s" % key, *[a for a in sys.argv[1:] if not a.startswith(own)])
