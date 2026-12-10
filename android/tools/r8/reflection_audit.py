# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Report member lookups by name that the release shrinker has broken.

Much of the app calls its own classes and some library classes by member name (PlaybackReflect,
DeskKit, DjReflect, Refl and plain getMethod/getField). R8 inlines and removes members that only
those lookups use, and the lookups then fail at run time. This script compares the member names of
the compiled app classes before shrinking with the members present in a release APK's dex files.

Usage (from android/, after :app:phoneTest or another mobile release build):
    python tools/r8/reflection_audit.py ../out-share/spotishit-phone-test-arm64.apk

Sections:
    B  an explicit ("class", "member") lookup whose member is gone from that class
    D  a name used in a lookup that no class in the APK declares any more
    E  a name gone from every app class (it may still exist on a library class)
An empty B, D and E is the goal. Name collisions are possible, so check each hit at its call site
before adding a keep rule to app/proguard-rules.pro. Library members called on runtime objects
(for example obj.getClass().getMethod("toArray")) are not covered; check logcat for
NoSuchMethodException and NoSuchFieldException after exercising a change on a device.
"""

from __future__ import annotations

import collections
import os
import re
import struct
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.normpath(os.path.join(HERE, "..", "..", "app"))
SRC = os.path.join(APP, "src", "main", "java")
CLASS_DIRS = [
    os.path.join(APP, "build", "intermediates", "javac", "mobileRelease", "compileMobileReleaseJavaWithJavac", "classes"),
    os.path.join(APP, "build", "tmp", "kotlin-classes", "mobileRelease"),
]
HELPERS = r"(?:call|field|stat|statik|staticField|setStaticField|find|method|invoke|quiet|getMethod|getDeclaredMethod|getDeclaredField|getField)"
IDENT = r"[a-zA-Z_$][a-zA-Z0-9_$]*"
IGNORED = {"<init>", "<clinit>", "INSTANCE", "Companion"}
# Hits reviewed at their call site: the lookup targets a kept class that is not the app class R8
# trimmed. Keep each entry with its reason.
REVIEWED = {
    "getVolume": "DjVoice calls it on the ExoPlayer, which is kept",
}


def uleb(b: bytes, i: int) -> tuple[int, int]:
    result = shift = 0
    while True:
        x = b[i]
        i += 1
        result |= (x & 0x7F) << shift
        shift += 7
        if x < 0x80:
            return result, i


def dex_members(apk: str) -> dict[str, set[str]]:
    """Declared field and method names per class, read from every classes*.dex in the APK."""
    out: dict[str, set[str]] = {}
    with zipfile.ZipFile(apk) as z:
        for name in z.namelist():
            if not (name.startswith("classes") and name.endswith(".dex")):
                continue
            b = z.read(name)
            u = lambda o: struct.unpack_from("<I", b, o)[0]
            soff, toff, foff, moff = u(0x3C), u(0x44), u(0x54), u(0x5C)
            csz, coff = u(0x60), u(0x64)

            def string(i: int) -> str:
                o = u(soff + 4 * i)
                _, o = uleb(b, o)
                return b[o:b.index(0, o)].decode("utf-8", "replace")

            for k in range(csz):
                c = coff + 32 * k
                cls = string(u(toff + 4 * u(c)))[1:-1].replace("/", ".")
                members = out.setdefault(cls, set())
                data = u(c + 24)
                if not data:
                    continue
                sf, i = uleb(b, data)
                inf, i = uleb(b, i)
                dm, i = uleb(b, i)
                vm, i = uleb(b, i)
                for count in (sf, inf):
                    idx = 0
                    for _ in range(count):
                        d, i = uleb(b, i)
                        _, i = uleb(b, i)
                        idx += d
                        members.add(string(u(foff + 8 * idx + 4)))
                for count in (dm, vm):
                    idx = 0
                    for _ in range(count):
                        d, i = uleb(b, i)
                        _, i = uleb(b, i)
                        _, i = uleb(b, i)
                        idx += d
                        members.add(string(u(moff + 8 * idx + 4)))
    return out


def class_members(path: str) -> tuple[str, set[str]]:
    """Class name and declared member names of one .class file."""
    b = open(path, "rb").read()
    n = struct.unpack(">H", b[8:10])[0]
    pool: list = [None] * n
    i, k = 10, 1
    while k < n:
        tag = b[i]
        if tag == 1:
            length = struct.unpack(">H", b[i + 1:i + 3])[0]
            pool[k] = b[i + 3:i + 3 + length].decode("utf-8", "replace")
            i += 3 + length
        elif tag == 7:
            pool[k] = ("class", struct.unpack(">H", b[i + 1:i + 3])[0])
            i += 3
        elif tag in (8, 16, 19, 20):
            i += 3
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            i += 5
        elif tag in (5, 6):
            i += 9
            k += 1
        elif tag == 15:
            i += 4
        else:
            raise ValueError(f"constant pool tag {tag}")
        k += 1
    i += 2
    this = struct.unpack(">H", b[i:i + 2])[0]
    i += 4
    cls = pool[pool[this][1]].replace("/", ".")
    interfaces = struct.unpack(">H", b[i:i + 2])[0]
    i += 2 + 2 * interfaces
    members: set[str] = set()
    for _ in range(2):
        count = struct.unpack(">H", b[i:i + 2])[0]
        i += 2
        for _ in range(count):
            members.add(pool[struct.unpack(">H", b[i + 2:i + 4])[0]])
            attributes = struct.unpack(">H", b[i + 6:i + 8])[0]
            i += 8
            for _ in range(attributes):
                i += 6 + struct.unpack(">I", b[i + 2:i + 6])[0]
    return cls, members


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    post = dex_members(sys.argv[1])

    pair_re = re.compile(HELPERS + r"\(\s*\"([a-zA-Z_][\w.$]*)\"\s*,\s*\"(" + IDENT + r")\"")
    any_re = re.compile(r"\b" + HELPERS + r"\([^\"()]*?(?:\([^()]*\))?[^\"()]*?,\s*\"(" + IDENT + r")\"")
    direct_re = re.compile(r"\b(?:getMethod|getDeclaredMethod|getDeclaredField|getField)\(\s*\"(" + IDENT + r")\"")
    names: dict[str, set[str]] = collections.defaultdict(set)
    pairs: dict[tuple[str, str], set[str]] = collections.defaultdict(set)
    for d, _, files in os.walk(SRC):
        for f in files:
            if not f.endswith((".java", ".kt")):
                continue
            text = open(os.path.join(d, f), encoding="utf-8", errors="ignore").read()
            for m in pair_re.finditer(text):
                if "." in m.group(1):
                    pairs[(m.group(1), m.group(2))].add(f)
            for m in any_re.finditer(text):
                names[m.group(1)].add(f)
            for m in direct_re.finditer(text):
                names[m.group(1)].add(f)

    pre: dict[str, set[str]] = {}
    for root in CLASS_DIRS:
        for d, _, files in os.walk(root):
            for f in files:
                if f.endswith(".class"):
                    cls, members = class_members(os.path.join(d, f))
                    pre.setdefault(cls, set()).update(members)
    if not pre:
        print("No compiled app classes found; build :app:phoneTest first.")
        return 2

    lost: dict[str, list[str]] = collections.defaultdict(list)
    for cls, members in pre.items():
        if not cls.startswith(("com.music.spotui", "com.metrolist")) or cls not in post:
            continue
        for name in (members & set(names)) - IGNORED - set(REVIEWED):
            if name not in post[cls]:
                lost[name].append(cls)

    found = False
    print("== B. Explicit class+member lookups that no longer resolve ==")
    for (cls, name), files in sorted(pairs.items()):
        if cls in post and name not in post[cls] and name not in IGNORED:
            # Static members of Kotlin multifile facades are declared on the facade's part classes.
            if any(c.startswith(cls + "__") and name in m for c, m in post.items()):
                continue
            found = True
            print(f"{cls}.{name}  <- {', '.join(sorted(files)[:3])}")
    every = set().union(*post.values())
    app = set().union(*(m for c, m in post.items() if c.startswith(("com.music.spotui", "com.metrolist"))))
    print("\n== D. Names that no class in the APK declares any more ==")
    for name in sorted(lost):
        if name not in every:
            found = True
            print(f"{name}: was on {', '.join(sorted(lost[name])[:4])}  <- {', '.join(sorted(names[name])[:4])}")
    print("\n== E. Names gone from every app class ==")
    for name in sorted(lost):
        if name in every and name not in app:
            found = True
            print(f"{name}: was on {', '.join(sorted(lost[name])[:4])}  <- {', '.join(sorted(names[name])[:4])}")
    print("\nclean" if not found else "\nreview the hits above")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
