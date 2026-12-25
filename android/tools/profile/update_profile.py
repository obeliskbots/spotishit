# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.
"""Updates the app's baseline profile from a recording made on a device.

A baseline profile names the code that Android compiles when the app is installed, and the classes
it prepares in memory for the start. Recorded methods are added to the rules. The classes are
replaced by the recorded ones, which are those loaded during the start: a prepared class takes
memory in every session, and one that a later screen needs loads quickly from compiled code.
README.md in this folder explains how a recording is made.

Usage:
    python tools/profile/update_profile.py <recording.txt> <mapping.txt or mapping.txt.gz>

<recording.txt> is the output of `profman --dump-classes-and-methods` for a release build, and the
mapping file is the one of that same build. The names in the recording are translated back to the
names in the source, so the rules stay valid when R8 chooses other names in the next build.

An atrace recording of the category `dalvik` can be given instead. It names each method that Android
compiled while the app ran; those are added and the classes stay as they are.
"""

import argparse
import gzip
import re
import sys
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path

BASELINE = Path(__file__).resolve().parents[2] / "app/src/main/baseline-prof.txt"

RENAMED = "Lspotishit/"  # The package R8 moves library classes to (-flattenpackagehierarchy in proguard-rules.pro).
PRIMITIVES = {"void": "V", "int": "I", "long": "J", "float": "F", "double": "D", "boolean": "Z",
              "byte": "B", "char": "C", "short": "S"}
CLASS_LINE = re.compile(r"^(\S+) -> (\S+):$")
METHOD_LINE = re.compile(r"^ {4}(?:(\d+:\d+):)?(\S+) ([^\s(]+)\(([^)]*)\)(?::(\d+))?(?::\d+)? -> (\S+)$")
SYNTHESIZED = '# {"id":"com.android.tools.r8.synthesized"}'  # Follows a class that R8 made, such as one of a lambda.
COMPILED = re.compile(r"\|JIT compiling (?:(\S+) )?(\S+)\.([^\s.(]+)\(([^)]*)\) \(baseline=\d, osr=\d\)$")
SIGNATURE = re.compile(r'"id":"com\.android\.tools\.r8\.residualsignature","signature":"([^"]+)"')
RULE = re.compile(r"^([HSP]*)(L[^;]+;)(?:->(.+))?$")


def descriptor(name: str) -> str:
    """The descriptor of a type written as in Java source, for example `[Ljava/lang/String;`."""
    dimensions = 0
    while name.endswith("[]"):
        name, dimensions = name[:-2], dimensions + 1
    return "[" * dimensions + (PRIMITIVES.get(name) or "L" + name.replace(".", "/") + ";")


@dataclass
class Method:
    """A range of lines of one method in the APK and the source methods it was made from."""

    holder: str
    name: str
    span: str | None
    frames: list[tuple[str, str, str]] = field(default_factory=list)
    signature: str | None = None


class Mapping:
    """The names of a release build and the source names they stand for."""

    def __init__(self, path: Path):
        self.classes: dict[str, str] = {}
        self.synthesized: set[str] = set()
        self._residual: dict[str, str] = {}
        self._methods: dict[tuple[str, str], set[str]] = defaultdict(set)
        self._recorded: list[Method] = []
        with (gzip.open if path.suffix == ".gz" else open)(path, "rt", encoding="utf-8") as lines:
            self._read(lines)
        for method in self._recorded:
            if not method.frames:
                continue
            holder, member, parameters = method.frames[-1]
            signature = method.signature or self._renamed(parameters)
            for name in (method.name, method.name + signature):
                self._methods[method.holder, name].add(f"{holder}->{member}{parameters}")

    def _read(self, lines) -> None:
        holder = residual = ""
        method = None
        for line in lines:
            if line.startswith(SYNTHESIZED):
                self.synthesized.add(residual)
            if line.lstrip().startswith("#"):
                signature = SIGNATURE.search(line)
                if signature and method:
                    method.signature = signature.group(1)
                continue
            header = CLASS_LINE.match(line)
            entry = None if header else METHOD_LINE.match(line)
            if header:
                holder, residual = descriptor(header.group(1)), descriptor(header.group(2))
                self.classes[residual] = holder
                self._residual[holder] = residual
            if not entry:
                method = None
                continue
            span, returned, name, arguments, source_line, residual_name = entry.groups()
            # Lines with the same range are the methods inlined there, innermost first.
            if method is None or span is None or (span, residual_name) != (method.span, method.name):
                method = Method(residual, residual_name, span)
                self._recorded.append(method)
            parameters = "(" + "".join(descriptor(a) for a in arguments.split(",") if a) + ")" + descriptor(returned)
            owner, _, simple = name.rpartition(".")
            source = descriptor(owner) if owner else holder
            # R8 adds a frame of its own, with line 0, when it moved the method or its class. No
            # source method has the name in it.
            if source_line != "0":
                method.frames.append((source, simple, parameters))

    def _renamed(self, signature: str) -> str:
        return re.sub(r"L[^;]+;", lambda name: self._residual.get(name.group(), name.group()), signature)

    def methods(self, holder: str, member: str) -> set[str]:
        """The source methods behind a recorded method. An unlisted one kept its name, and the
        methods of a class that R8 made have none."""
        if holder in self.synthesized:
            return set()
        found = self._methods.get((holder, member)) or self._methods.get((holder, member[:member.index("(")]))
        return found or {self.classes.get(holder, holder) + "->" + member}


def recorded(line: str) -> str:
    """The rule in a line of a recording. A method compiled while the app ran is a hot one."""
    compiled = COMPILED.search(line)
    if not compiled:
        return line.strip()
    returned, holder, member, arguments = compiled.groups()
    parameters = "".join(descriptor(a.strip()) for a in arguments.split(",") if a)
    return f"HP{descriptor(holder)}->{member}({parameters}){descriptor(returned or 'void')}"


def translated(recording: Path, mapping: Mapping) -> dict[str, set[str]]:
    """The recorded rules with source names: flags for each method, no flags for a class."""
    rules: dict[str, set[str]] = defaultdict(set)
    for line in recording.read_text(encoding="utf-8").splitlines():
        rule = RULE.match(recorded(line))
        if not rule:
            continue
        flags, holder, member = rule.groups()
        if holder not in mapping.classes:
            continue  # A class of the system.
        if member is None:
            rules[mapping.classes[holder]]
            continue
        for method in mapping.methods(holder, member):
            # R8 changed the signature of a few methods in a way the mapping does not undo.
            if RENAMED not in method:
                rules[method].update(flags)
    return rules


def read_rules(path: Path) -> dict[str, set[str]]:
    rules: dict[str, set[str]] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        rule = RULE.match(line.strip())
        if rule:
            flags, holder, member = rule.groups()
            rules.setdefault(holder + ("->" + member if member else ""), set()).update(flags)
    return rules


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("recording", type=Path)
    parser.add_argument("mapping", type=Path)
    args = parser.parse_args()

    added = translated(args.recording, Mapping(args.mapping))
    replace_classes = any("->" not in name for name in added)
    rules = {name: flags for name, flags in read_rules(BASELINE).items() if "->" in name or not replace_classes}
    for name, flags in added.items():
        rules.setdefault(name, set()).update(flags)
    lines = ("".join(flag for flag in "HSP" if flag in rules[name]) + name for name in sorted(rules))
    BASELINE.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print(f"{BASELINE.name}: {len(rules)} rules, {sum('->' not in name for name in rules)} of them classes")
    return 0


if __name__ == "__main__":
    sys.exit(main())
