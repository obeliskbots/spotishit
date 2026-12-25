# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Collect the headphone corrections of the AutoEq project into one small file for the app.

AutoEq (https://github.com/jaakkopasanen/AutoEq, MIT) publishes several kinds of settings for each
headphone. The app's equalizer has the ten bands and the filter width (Q 1.41) of its fixed-band
results, so those values are used as they are, rounded to the equalizer's half decibels. Of
headphones that were measured several times, the one on AutoEq's list of recommended results is taken.

The file, read by HeadphoneProfiles.kt, is XZ data: the number of headphones (two bytes, high byte
first); then, for each of the ten bands, one byte per headphone (gain in half decibels plus 24); then
one byte per headphone for the overall level (half decibels below 0); then the names in UTF-8, one
per line, in the same order.

Only these files of a clone are needed: results/README.md and results/**/*FixedBandEQ.txt.

Usage:
    python tools/autoeq/pack_headphones.py <clone of AutoEq> app/src/main/assets/headphones.xz
"""

from __future__ import annotations

import lzma
import math
import re
import sys
from pathlib import Path
from urllib.parse import unquote

FREQUENCIES = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]


def long_path(path: Path) -> Path:
    """Some result files have paths longer than Windows opens without this prefix."""
    return Path("\\\\?\\" + str(path.resolve())) if sys.platform == "win32" else path


def read(clone: Path) -> list[tuple[str, float, list[float]]]:
    """The recommended results as name, overall level and gains, in the order of their names."""
    found = []
    for line in (clone / "results" / "README.md").read_text(encoding="utf-8").splitlines():
        entry = re.match(r"- \[(.*)\]\(\./(.*)\)\s*$", line)
        if not entry:
            continue
        name, folder = entry[1], unquote(entry[2])
        path = clone / "results" / folder / f"{folder.rsplit('/', 1)[-1]} FixedBandEQ.txt"
        text = long_path(path).read_text(encoding="utf-8")
        filters = re.findall(r"^Filter \d+: ON PK Fc (\d+) Hz Gain (-?[\d.]+) dB Q ([\d.]+)$", text, re.M)
        if [int(f[0]) for f in filters] != FREQUENCIES or any(f[2] != "1.41" for f in filters):
            raise SystemExit(f"{path} does not have the bands of the equalizer")
        level = float(re.search(r"^Preamp: (-?[\d.]+) dB$", text, re.M)[1])
        found.append((name, level, [float(f[1]) for f in filters]))
    if not found or len({name for name, _, _ in found}) != len(found):
        raise SystemExit("The list of recommended results was not understood")
    return sorted(found, key=lambda entry: (entry[0].lower(), entry[0]))


def pack(entries: list[tuple[str, float, list[float]]]) -> bytes:
    gains = bytes(max(0, min(48, round(gains[band] * 2) + 24)) for band in range(len(FREQUENCIES)) for _, _, gains in entries)
    # The level is rounded down, so that rounding never lets a song become louder than full scale.
    levels = bytes(max(0, min(24, math.ceil(-level * 2))) for _, level, _ in entries)
    names = "\n".join(name for name, _, _ in entries).encode()
    data = len(entries).to_bytes(2, "big") + gains + levels + names
    return min((lzma.compress(data, check=lzma.CHECK_CRC32, filters=[{
        "id": lzma.FILTER_LZMA2, "preset": 9 | lzma.PRESET_EXTREME, "lc": context, "lp": 0, "pb": 0,
        "nice_len": 273, "depth": 512, "dict_size": 1 << 18,
    }]) for context in range(5)), key=len)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    headphones = read(Path(sys.argv[1]))
    packed = pack(headphones)
    Path(sys.argv[2]).write_bytes(packed)
    print(f"{len(headphones)} headphones, {len(packed)} bytes")
