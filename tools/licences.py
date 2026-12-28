"""Collect the licences of everything of others' inside the APK, from the packages themselves.

Usage: python -I licences.py <toolchain dir> <output.txt> [android-host dir]
"""
import io
import pathlib
import sys
import tarfile
import zipfile

tc, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
host, jars = pathlib.Path(sys.argv[3]) if len(sys.argv) > 3 else tc / "android-host", tc / "gradle_home/caches/modules-2/files-2.1"


def deb(name, inner):
    b, o = next((host / "dl").glob(name + "_*.deb")).read_bytes(), 8
    while o < len(b):
        size = int(b[o + 48:o + 58])
        if b[o:o + 8] == b"data.tar":
            t = tarfile.open(fileobj=io.BytesIO(b[o + 60:o + 60 + size]))
            m = next(m for m in t if m.name.endswith(inner) and m.isreg())
            return t.extractfile(m).read().decode("utf-8", "replace")
        o += 60 + size + size % 2
    raise SystemExit("no licence in " + name)


def jar(pattern, inner):
    z = zipfile.ZipFile(next(jars.rglob(pattern)))
    return z.read(inner).decode("utf-8", "replace")


MIT = """Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."""


def bsd(owner, third):
    return ("""Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.
""" + ("\n3. " + third + "\n" if third else "") + """
THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT """ + owner + """ OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.""")


NAMES = "Neither the name of %s nor the names of its contributors may be used to endorse or promote products derived from this software without specific prior written permission."
apache = jar("annotation-jvm-1.9.1.jar", "META-INF/androidx/annotation/annotation/LICENSE.txt")
parts = [
    ("JavaSteam 1.8.0, https://github.com/Longi94/JavaSteam", "Copyright (c) 2018 Long Tran\n\n" + MIT),
    ("Protocol Buffers 4.31.1, https://protobuf.dev", "Copyright 2008 Google Inc.  All rights reserved.\n\n" + bsd("OWNER", NAMES % "Google Inc.")),
    ("Bouncy Castle 1.78.1, https://www.bouncycastle.org", "Copyright (c) 2000 - 2026 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org)\n\n" + MIT),
    ("zstd-jni 1.5.7-3, https://github.com/luben/zstd-jni", "Copyright (c) 2015-present, Luben Karavelov/ All rights reserved.\n\n" + bsd("HOLDER", "")),
    ("Zstandard, https://github.com/facebook/zstd, used under its BSD licence", "Copyright (c) Meta Platforms, Inc. and affiliates. All rights reserved.\n\n" + bsd("HOLDER", (NAMES % "Facebook, nor Meta,").replace("name of", "name"))),
    ("SLF4J 2.0.17, https://www.slf4j.org", jar("slf4j-api-2.0.17.jar", "META-INF/LICENSE.txt")),
    ("XZ for Java 1.9, https://tukaani.org/xz/java.html", "Public domain."),
    ("Public Suffix List, https://publicsuffix.org, inside OkHttp", "Mozilla Public License 2.0, https://mozilla.org/MPL/2.0/. Its source form is the list itself: https://publicsuffix.org/list/public_suffix_list.dat"),
    ("Apache Commons Lang and Commons IO", jar("commons-lang3-3.20.0.jar", "META-INF/NOTICE.txt") + "\n" + jar("commons-io-2.13.0.jar", "META-INF/NOTICE.txt") + "\nApache License 2.0, below."),
    ("Kotlin and kotlinx libraries, Ktor (JetBrains); OkHttp, Okio (Square); ZXing 3.5.3; AndroidX (Google)", "Apache License 2.0:\n\n" + apache),
    ("Capstone 5.0.7, https://www.capstone-engine.org", (host / "capstone-src/capstone-5.0.7/LICENSE.TXT").read_text("utf-8", "replace")),
    ("LLVM and LLD 21.1.8, libc++, https://llvm.org", deb("libllvm", "libllvm/LICENSE.TXT")),
    ("libxml2", deb("libxml2", "libxml2/copyright")), ("libffi", deb("libffi", "libffi/copyright")), ("zlib", deb("zlib", "zlib/copyright")),
    ("Python 3.14.11, https://www.python.org, with OpenSSL, SQLite and others", tarfile.open(host / "host.tar").extractfile("py/lib/python3.14/LICENSE.txt").read().decode("utf-8", "replace")),
    ("Android NDK r27, its system libraries", (next((tc / "ndk").glob("*/NOTICE"))).read_text("utf-8", "replace")),
]
text = "\n\n".join("=" * 8 + " " + n + "\n\n" + t.replace("\r\n", "\n").strip() for n, t in parts) + "\n"
out.write_text(text, encoding="utf-8", newline="\n")
print("licences: %d parts, %.0f KB" % (len(parts), len(text) / 1024))
