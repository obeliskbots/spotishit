# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Report member lookups by name that the release shrinker has broken, and calls that lead nowhere.

Some app code calls app classes and library classes by member name (PlaybackReflect and plain
getMethod/getField). R8 renames, inlines and removes members that only those lookups use, and the
lookups then fail at run time. The build generates keep rules for the
names it finds in the compiled classes (LookupRulesPlugin in build-logic). This script checks the
result independently: it reads the names from the source text and compares the compiled app classes
before shrinking with the members present in a release APK's dex files. The mapping file translates
the renamed classes back; member names are compared as the dex files declare them, so a renamed
member counts as gone.

Usage (from android/, after :app:phoneTest or another mobile release build):
    python tools/r8/reflection_audit.py ../out-share/spotishit-phone-test-arm64.apk [mapping]
The mapping file defaults to the one stored next to the APK (<name of the APK>-mapping.txt.gz).

Sections:
    A  a class named in a string that the APK no longer has under that name
    B  an explicit ("class", "member") lookup whose member is gone from that class
    D  a name used in a lookup that no class in the APK declares any more
    E  a name gone from every app class (it may still exist on a library class)
    F  a method that looks up a name the rule generator could not follow to a constant
    G  an annotation whose elements repeat or are out of order; Android 17 refuses to load a dex
       file with one, so the app would crash when it starts
    H  a call to a method that its class in the APK does not have, such as one that the build
       inserts into a library (LibraryHooksClassVisitor) after the app's method was changed
An empty A, B, D, E, G and H is the goal, and F lists only reviewed methods. Name collisions are
possible, so check each hit at its call site before adding a keep rule to app/proguard-rules.pro.
Library members called on runtime objects (for example obj.getClass().getMethod("toArray")) are
covered by the generated rules only; check logcat for NoSuchMethodException and
NoSuchFieldException after exercising a change on a device.
"""

from __future__ import annotations

import collections
import gzip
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
RULES = os.path.join(APP, "build", "generated", "lookup-rules", "mobileRelease.pro")
APP_PACKAGES = ("com.music.spotui", "com.metrolist")
HELPERS = r"(?:call|field|stat|statik|staticField|setStaticField|find|method|invoke|quiet|getMethod|getDeclaredMethod|getDeclaredField|getField)"
IDENT = r"[a-zA-Z_$][a-zA-Z0-9_$]*"
IGNORED = {"<init>", "<clinit>", "INSTANCE", "Companion"}
OBJECT_METHODS = {"<init>", "clone", "equals", "finalize", "getClass", "hashCode", "notify", "notifyAll", "toString", "wait"}
# Hits reviewed at their call site: the name does not belong to the app class R8 trimmed. Keep each
# entry with its reason.
REVIEWED = {
    "credentials": "a command of the PlaybackAccounts content provider, not a member",
    "failed": "a command of the PlaybackAccounts content provider, not a member",
    "setup": "a command of the PlaybackAccounts content provider, not a member",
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


def renamed_classes(mapping: str) -> dict[str, str]:
    """Original name of each class, keyed by its name in the APK, from R8's mapping file."""
    with (gzip.open if mapping.endswith(".gz") else open)(mapping, "rt", encoding="utf-8") as lines:
        pairs = (line.rstrip(":\n").split(" -> ") for line in lines if line[0] not in " #")
        return {new: old for old, new in pairs}


def missing_methods(apk: str) -> list[str]:
    """The methods that code in the APK names on a class of the APK that neither has nor inherits them."""
    parents: dict[str, list[str]] = {}
    declared: dict[str, set[str]] = {}
    named: set[tuple[str, str]] = set()
    with zipfile.ZipFile(apk) as z:
        for file in z.namelist():
            if not (file.startswith("classes") and file.endswith(".dex")):
                continue
            b = z.read(file)
            u = lambda o: struct.unpack_from("<I", b, o)[0]
            strings, types, protos, method_count, methods = u(0x3C), u(0x44), u(0x4C), u(0x58), u(0x5C)

            def string(i: int) -> str:
                _, o = uleb(b, u(strings + 4 * i))
                return b[o:b.index(0, o)].decode("utf-8", "replace")

            def type_name(i: int) -> str:
                return string(u(types + 4 * i))

            def type_list(o: int) -> list[str]:
                return [type_name(i) for i in struct.unpack_from(f"<{u(o)}H", b, o + 4)] if o else []

            table = []
            for k in range(method_count):
                owner, proto, name = struct.unpack_from("<HHI", b, methods + 8 * k)
                _, result, parameters = struct.unpack_from("<III", b, protos + 12 * proto)
                signature = f"{string(name)}({''.join(type_list(parameters))}){type_name(result)}"
                table.append((type_name(owner), signature))
            named.update(table)
            for k in range(u(0x60)):
                cls, _, parent, interfaces, _, _, data, _ = struct.unpack_from("<8I", b, u(0x64) + 32 * k)
                name = type_name(cls)
                parents[name] = ([type_name(parent)] if parent != 0xFFFFFFFF else []) + type_list(interfaces)
                own = declared.setdefault(name, set())
                if not data:
                    continue
                counts = []
                for _ in range(4):
                    count, data = uleb(b, data)
                    counts.append(count)
                for _ in range(2 * (counts[0] + counts[1])):
                    _, data = uleb(b, data)
                for count in counts[2:]:
                    index = 0
                    for _ in range(count):
                        step, data = uleb(b, data)
                        _, data = uleb(b, data)
                        _, data = uleb(b, data)
                        index += step
                        own.add(table[index][1])

    def has(cls: str, signature: str) -> bool:
        if cls == "Ljava/lang/Object;":
            return signature.split("(")[0] in OBJECT_METHODS
        # What a class of the system or an array has is not known here, so it counts as found.
        return (cls not in declared or signature in declared[cls]
                or any(has(parent, signature) for parent in parents[cls]))

    return [f"{cls[1:-1].replace('/', '.')}.{signature}" for cls, signature in sorted(named) if not has(cls, signature)]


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


def broken_annotations(apk: str) -> list[str]:
    """The annotations whose element names are not strictly increasing, as the dex format demands."""
    broken: list[str] = []
    with zipfile.ZipFile(apk) as z:
        for name in z.namelist():
            if not (name.startswith("classes") and name.endswith(".dex")):
                continue
            b = z.read(name)
            u = lambda o: struct.unpack_from("<I", b, o)[0]
            soff, toff = u(0x3C), u(0x44)

            def string(i: int) -> str:
                _, o = uleb(b, u(soff + 4 * i))
                return b[o:b.index(0, o)].decode("utf-8", "replace")

            def annotation(i: int) -> int:
                kind, i = uleb(b, i)
                count, i = uleb(b, i)
                names = []
                for _ in range(count):
                    element, i = uleb(b, i)
                    names.append(element)
                    i = value(i)
                if any(a >= c for a, c in zip(names, names[1:])):
                    broken.append(f"{name}: @{string(u(toff + 4 * kind))}({', '.join(map(string, names))})")
                return i

            def value(i: int) -> int:
                tag, size = b[i] & 0x1F, b[i] >> 5
                i += 1
                if tag == 0x1C:
                    count, i = uleb(b, i)
                    for _ in range(count):
                        i = value(i)
                    return i
                if tag == 0x1D:
                    return annotation(i)
                return i if tag in (0x1E, 0x1F) else i + size + 1

            sections = u(0x34)
            for k in range(u(sections)):
                kind, _, count, i = struct.unpack_from("<HHII", b, sections + 4 + 12 * k)
                if kind != 0x2004:
                    continue
                for _ in range(count):
                    i = annotation(i + 1)
    return broken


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
    if len(sys.argv) not in (2, 3):
        print(__doc__)
        return 2
    apk = sys.argv[1]
    mapping = sys.argv[2] if len(sys.argv) == 3 else os.path.splitext(apk)[0] + "-mapping.txt.gz"
    original = renamed_classes(mapping)
    in_apk = dex_members(apk)
    post = {original.get(cls, cls): members for cls, members in in_apk.items()}

    pair_re = re.compile(HELPERS + r"\(\s*\"([a-zA-Z_][\w.$]*)\"\s*,\s*\"(" + IDENT + r")\"")
    any_re = re.compile(r"\b" + HELPERS + r"\([^\"()]*?(?:\([^()]*\))?[^\"()]*?,\s*\"(" + IDENT + r")\"")
    class_re = re.compile(r"\"([a-z][\w]*(?:\.[\w$]+)+)\"")
    direct_re = re.compile(r"\b(?:getMethod|getDeclaredMethod|getDeclaredField|getField)\(\s*\"(" + IDENT + r")\"")
    names: dict[str, set[str]] = collections.defaultdict(set)
    pairs: dict[tuple[str, str], set[str]] = collections.defaultdict(set)
    classes: dict[str, set[str]] = collections.defaultdict(set)
    for d, _, files in os.walk(SRC):
        for f in files:
            if not f.endswith((".java", ".kt")):
                continue
            text = open(os.path.join(d, f), encoding="utf-8", errors="ignore").read()
            for m in pair_re.finditer(text):
                if "." in m.group(1):
                    pairs[(m.group(1), m.group(2))].add(f)
            for m in class_re.finditer(text):
                classes[m.group(1)].add(f)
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
        if not cls.startswith(APP_PACKAGES) or cls not in post:
            continue
        for name in (members & set(names)) - IGNORED - set(REVIEWED):
            if name not in post[cls]:
                lost[name].append(cls)

    found = False
    print("== A. Classes named in a string that the APK no longer has under that name ==")
    known = set(pre) | set(original.values())
    for cls, files in sorted(classes.items()):
        if cls in known and cls not in in_apk:
            found = True
            print(f"{cls}  <- {', '.join(sorted(files)[:3])}")
    print("\n== B. Explicit class+member lookups that no longer resolve ==")
    for (cls, name), files in sorted(pairs.items()):
        if cls in post and name not in post[cls] and name not in IGNORED:
            # Static members of Kotlin multifile facades are declared on the facade's part classes.
            if any(c.startswith(cls + "__") and name in m for c, m in post.items()):
                continue
            found = True
            print(f"{cls}.{name}  <- {', '.join(sorted(files)[:3])}")
    every = set().union(*post.values())
    app = set().union(*(m for c, m in post.items() if c.startswith(APP_PACKAGES)))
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
    print("\n== F. Methods whose names the rule generator could not follow ==")
    with open(RULES, encoding="utf-8") as rules:
        print("".join(line for line in rules if line.startswith("#   ")), end="")
    print("\n== G. Annotations that Android refuses to load ==")
    for hit in sorted(set(broken_annotations(apk))):
        found = True
        print(hit)
    print("\n== H. Calls to methods that do not exist ==")
    for hit in missing_methods(apk):
        found = True
        print(hit)
    print("\nclean" if not found else "\nreview the hits above")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
