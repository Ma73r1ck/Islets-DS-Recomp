"""Build Islets Recomp: the launcher and translator, without the GameMaker engine, its template or any file of the game.

Usage: python -I make_launcher32.py [--test] [--public] [--online] [--repo=owner/name] [--toolchain= --kit= --host= --objects= --work= --key=]
--test: a second app, com.Ma73r1ck.isletsrecomp.test, next to the real one. --public: no debugging access.
--repo: where the app looks for its updates on GitHub; without it, it does not look.
Needs gm_rt.o, gm_input32.o, gm_bottom32.o and gm_aspect32.o in --objects, and a kit with Python, LLD and the system stubs for the device (pack_kit32.py).
build.py gives all the folders; without them the ones of the project this was made in are used. Gradle works offline unless --online.
"""
import hashlib
import os
import pathlib
import re
import shutil
import subprocess
import sys
import zipfile

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
opt = lambda name, other: pathlib.Path(next((a.split("=", 1)[1] for a in sys.argv if a.startswith("--%s=" % name)), other)).resolve()
TC, OUT = opt("toolchain", ROOT / "toolchain"), opt("work", HERE / "out")
OBJ, KEY, HOST = opt("objects", OUT), opt("key", OUT / "test.keystore"), opt("host", TC / "android-host")
# here first, then the folders of the repository
find = lambda n: next(p for p in (d / n for d in (HERE, ROOT / "translator", ROOT / "runtime", ROOT / "port", ROOT / "tools", ROOT)) if p.exists())
SRC = find("launcher")
TEST, PUBLIC = "--test" in sys.argv, "--public" in sys.argv
PKG, NAME = ("com.Ma73r1ck.isletsrecomp.test", "Islets Recomp test") if TEST else ("com.Ma73r1ck.isletsrecomp", "Islets Recomp")
APK = OUT / ("recomp_test.apk" if TEST else "recomp_public.apk" if PUBLIC else "recomp.apk")
KIT = opt("kit", ROOT / "build/app_parts")
REPO = next((a[7:] for a in sys.argv if a.startswith("--repo=")), "")
if REPO and not re.fullmatch(r"[A-Za-z0-9-]+/[A-Za-z0-9._-]+", REPO):
    sys.exit("--repo=owner/name of a GitHub repository")
NDK = TC / "ndk/27.3.13750724/toolchains/llvm/prebuilt/windows-x86_64"
TEXT = {"OrientLandscape": 1, "OrientPortrait": 0, "OrientLandscapeFlipped": 1, "OrientPortraitFlipped": 0, "SplashscreenTime": 0,
        "SplashscreenFill": 0, "YYLaunchScreenBackgroundColour": 0, "YYUse24Bit": 1, "YYNumExtensionClasses": 0, "SleepMargin": 4,
        "YYiCadeSupport": "false", "UseShaders": "true"}
DATE = (2026, 1, 1, 0, 0, 0)
q = lambda p: str(p).replace("\\", "/")


def icon(res):
    """An island in the evening sky. Drawn here, no picture from any game."""
    vec = lambda body: ('<?xml version="1.0" encoding="utf-8"?>\n<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" '
                        'android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n%s</vector>\n' % body)
    path = lambda c, d: '<path android:fillColor="%s" android:pathData="%s"/>\n' % (c, d)
    disc = lambda x, y, r: "M%g,%g a%g,%g 0 1 0 %g,0 a%g,%g 0 1 0 -%g,0 Z" % (x - r, y, r, r, 2 * r, r, r, 2 * r)
    (res / "drawable").mkdir(parents=True)
    (res / "mipmap-anydpi").mkdir()
    (res / "drawable/icon_back.xml").write_text(vec(
        path("#1C3350", "M0,0h108v108h-108z") + path("#5A4658", "M0,66h108v42h-108z") + path("#33FFE3B5", disc(54, 42, 25))
        + path("#40F3C9A0", disc(24, 84, 15) + disc(46, 90, 17) + disc(70, 88, 16) + disc(90, 82, 14))), encoding="utf-8")
    (res / "drawable/icon_front.xml").write_text(vec(
        path("#5C4650", "M30,54 L35,62 L41,64 L46,74 L54,81 L60,72 L66,66 L73,61 L78,54 Z")
        + path("#443442", "M54,81 L60,72 L66,66 L73,61 L78,54 L56,54 L52,66 Z")
        + path("#8FB060", "M28,55 Q40,43 54,47 Q68,41 80,55 L74,59 L68,56 L61,61 L54,57 L46,61 L40,56 L34,59 Z")), encoding="utf-8")
    (res / "mipmap-anydpi/icon.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '  <background android:drawable="@drawable/icon_back"/>\n  <foreground android:drawable="@drawable/icon_front"/>\n</adaptive-icon>\n', encoding="utf-8")


def tools(to):
    """What the device needs to translate and link the game. The engine is not in it: the user adds that."""
    stub = OUT / "libiconv.so"                   # LGPL and never used: an empty one of our own
    subprocess.run([str(NDK / "bin/clang.exe"), "--target=aarch64-linux-android26", "-O2", "-shared", "-fPIC", "-s", "-Wl,-soname,libiconv.so",
                    "-Wl,-z,max-page-size=16384", str(find("no_iconv.c")), "-o", str(stub)], check=True)
    libs = NDK / "sysroot/usr/lib/aarch64-linux-android/26"
    own = {"tools/%s.py" % n: find(n + ".py") for n in ("build_obj32", "workers", "xlate32", "exe", "x64_to_arm64")}
    own |= {"an/port32.json": find("port32.json"), "lld/lib/libiconv.so": stub}
    own |= {"sys/" + n: OBJ / n for n in ("gm_rt.o", "gm_input32.o", "gm_bottom32.o", "gm_aspect32.o")}
    own |= {"sys/lib%s.so" % n: libs / ("lib%s.so" % n) for n in ("GLESv2", "GLESv1_CM", "OpenSLES")}
    with zipfile.ZipFile(KIT / "tools.zip") as old, zipfile.ZipFile(to, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        put = lambda n, b: z.writestr(zipfile.ZipInfo(n, DATE), b, zipfile.ZIP_DEFLATED)
        for i in old.infolist():
            n = i.filename
            if n in own or n == "libyoyo.a" or n.startswith(("tools/", "an/", "sys/gm_")):
                continue                         # not for this game
            # source paths of the computer it was compiled on, kept in messages: same length, so nothing moves
            put(n, re.sub(rb"[A-Z]:\\Users\\(?!MyUser)[^\\\0]+", lambda m: b"-" * len(m[0]), old.read(i)))
        for n, p in sorted(own.items()):
            put(n, p.read_bytes())


def main():
    root = OUT / ("launcher_test" if TEST else "launcher")
    app = root / "app/src/main"
    if root.exists():                            # made by this script; Gradle's cache is kept
        for p in root.iterdir():
            if p.name != ".gradle":
                shutil.rmtree("\\\\?\\" + str(p)) if p.is_dir() else p.unlink()
    shutil.copytree(SRC / "java", app / "java")
    for a, b in (("build.gradle", root), ("settings.gradle", root), ("AndroidManifest.xml", app)):
        shutil.copyfile(SRC / a, b / a)
    shutil.copyfile(SRC / "app.gradle", root / "app/build.gradle")
    icon(app / "res")
    shutil.copytree(KIT / "lib", app / "jniLibs/arm64-v8a")
    (app / "assets").mkdir()
    subprocess.run([sys.executable, "-I", str(find("licences.py")), str(TC), str(app / "assets/licences.txt"), str(HOST)], check=True)
    tools(app / "assets/tools.zip")
    (app / "java/gmport/steam/Options.java").write_text(
        'package gmport.steam;\n\nfinal class Options {\n    static final String TOOLS = "%s";\n    static final String TEXT = "[Android]\\n%s";\n    static final String REPO = "%s";\n}\n'
        % (hashlib.sha256((app / "assets/tools.zip").read_bytes()).hexdigest(), "".join("%s=%s\\n" % kv for kv in TEXT.items()), REPO), encoding="utf-8")
    (root / "local.properties").write_text("sdk.dir=%s\n" % q(TC / "sdk"))
    (root / "gradle.properties").write_text("org.gradle.jvmargs=-Xmx3g\nandroid.useAndroidX=true\nappId=%s\nappName=%s\ndebugAccess=%s\nkeyFile=%s\n" % (
        PKG, NAME, str(not PUBLIC).lower(), q(KEY)))
    if not KEY.exists():
        subprocess.run([str(TC / "jdk/bin/keytool.exe"), "-genkeypair", "-keystore", str(KEY), "-alias", "test", "-storepass", "android", "-keypass", "android",
                        "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000", "-dname", "CN=Islets Recomp"], check=True)
    env = dict(os.environ, JAVA_HOME=str(TC / "jdk"), ANDROID_HOME=str(TC / "sdk"), GRADLE_USER_HOME=str(TC / "gradle_home"))
    r = subprocess.run([str(TC / "gradle/bin/gradle.bat"), "-p", str(root), "assembleRelease", "--console=plain", "--no-daemon"] + ([] if "--online" in sys.argv else ["--offline"]), env=env)
    if r.returncode:
        sys.exit(r.returncode)
    shutil.copyfile(next((root / "app/build/outputs/apk/release").glob("*.apk")), APK)
    print("APK %s %.1f MB" % (APK.name, APK.stat().st_size / 2**20))


if __name__ == "__main__":
    main()
