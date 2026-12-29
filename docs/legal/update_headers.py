# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Bring every source header up to date with docs/legal/SOURCE-HEADER.txt.

Finds the copyright line of the previous header revision and adds the line that
points to the upstream attributions in NOTICE.md, keeping each file's comment
prefix. Safe to run repeatedly; files that already carry the new text are skipped.
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TREES = ["android", "modules", "plugins", "docs"]
SKIP_PARTS = {"build", ".gradle", ".kotlin", ".git", "repo", "direct-stubs"}
SUFFIXES = {".kt", ".kts", ".java", ".py", ".xml", ".aidl", ".pro", ".properties", ".gradle", ".js", ".css"}
OLD = re.compile(r"^(?P<prefix>[ \t]*(?:\*|#|//|<!--)?[ \t]*)Copyright \(C\) 2026 Spotishit contributors\.[ \t]*(?=\r?$)", re.M)


def update(path: Path) -> bool:
    text = path.read_bytes().decode("utf-8")
    if "Portions are derived from the" in text:
        return False
    match = OLD.search(text)
    if not match:
        return False
    prefix = match.group("prefix")
    continuation = prefix.replace("<!--", "    ")
    newline = "\r\n" if text[match.end():].startswith("\r\n") else "\n"
    replacement = (f"{prefix}Copyright (C) 2026 Spotishit contributors. Portions are derived from the{newline}"
                   f"{continuation}upstream projects listed in NOTICE.md, whose authors retain their copyright.")
    updated = text[:match.start()] + replacement + text[match.end():]
    if path.suffix == ".xml":
        from xml.etree import ElementTree
        ElementTree.fromstring(updated)
    path.write_bytes(updated.encode("utf-8"))
    return True


def main() -> int:
    changed = 0
    for tree in TREES:
        for path in (ROOT / tree).rglob("*"):
            if path.suffix not in SUFFIXES or not path.is_file() or SKIP_PARTS & set(path.parts):
                continue
            if update(path):
                changed += 1
    print(f"updated {changed} file headers")
    return 0


if __name__ == "__main__":
    sys.exit(main())
