# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Store a font without the data that the app never uses.

The result covers the same characters and weights, and lays out text the same way. It leaves out
the glyph names and the glyphs that only an optional OpenType feature reaches (small capitals,
stylistic alternates, old-style figures). The app requests one optional feature, tabular figures
("tnum"); add a feature to EXTRA_FEATURES before using it in the app. Kerning is stored by classes
of glyphs with the same values, similar classes next to each other, which compresses best.

Usage (needs the Python packages fonttools and, for --check, uharfbuzz):
    python tools/fonts/compact_font.py original.ttf app/src/main/packed/fonts/montserrat.ttf
    python tools/fonts/compact_font.py --check original.ttf compact.ttf

--check compares the outline and the advance of every character, and the layout of every pair of
characters, at the lightest, the default and the heaviest weight and at 400 and 700. The font's
licence must allow modified versions under the same name (no Reserved Font Name).
"""

from __future__ import annotations

import io
import sys
from pathlib import Path

from fontTools import subset
from fontTools.ttLib import TTFont
from fontTools.ttLib.tables import otTables
from fontTools.ttLib.tables.otBase import ValueRecord

EXTRA_FEATURES = ["tnum"]

# The kinds of kerning value that are stored by class: the distance between two glyphs, with or without
# its changes along the weight axis.
ADVANCE = 0x0004
ADVANCE_WITH_VARIATION = 0x0044


def compact_font(source: Path, target: Path) -> None:
    font = TTFont(source, recalcTimestamp=False, recalcBBoxes=False)
    options = subset.Options()
    options.layout_features = [*options.layout_features, *EXTRA_FEATURES]
    options.name_IDs = options.name_languages = ["*"]
    options.name_legacy = options.legacy_cmap = options.symbol_cmap = True
    options.notdef_outline = True
    options.prune_unicode_ranges = options.prune_codepage_ranges = False
    subsetter = subset.Subsetter(options)
    subsetter.populate(unicodes=font.getBestCmap())
    subsetter.subset(font)

    # The kerning is read from the tables as they are written to a file.
    data = io.BytesIO()
    font.save(data)
    font = TTFont(data, recalcTimestamp=False, recalcBBoxes=False)
    if "GPOS" in font and font["GPOS"].table.LookupList:
        for lookup in font["GPOS"].table.LookupList.Lookup:
            store_by_class(lookup, font)
    font.save(target)


def store_by_class(lookup: otTables.Lookup, font: TTFont) -> None:
    """Replaces the subtables of a kerning lookup by one table with a row and a column per class."""
    subtables = [getattr(table, "ExtSubTable", table) for table in lookup.SubTable]
    if not all(isinstance(table, otTables.PairPos) and table.ValueFormat1 in (ADVANCE, ADVANCE_WITH_VARIATION)
               and table.ValueFormat2 == 0 for table in subtables):
        return
    glyphs = font.getGlyphOrder()
    values = kerning(subtables, glyphs)

    # Glyphs with equal rows form a class of first glyphs, and those with equal columns a class of second ones.
    firsts: dict[tuple, list[str]] = {}
    for glyph in (glyph for glyph in glyphs if glyph in values):
        firsts.setdefault(tuple(values[glyph].get(second) for second in glyphs), []).append(glyph)
    seconds: dict[tuple, list[str]] = {}
    for glyph, column in zip(glyphs, zip(*firsts)):
        if any(column):
            seconds.setdefault(column, []).append(glyph)
    if not seconds:
        return
    rows = by_similarity(list(zip(*seconds)))
    columns = by_similarity([tuple(column[row] for row in rows) for column in seconds])
    first_classes = [list(firsts.values())[row] for row in rows]
    second_classes = [list(seconds.values())[column] for column in columns]

    table = otTables.PairPos()
    table.Format = 2
    table.ValueFormat1 = max(subtable.ValueFormat1 for subtable in subtables)
    table.ValueFormat2 = 0
    table.Coverage = otTables.Coverage()
    table.Coverage.glyphs = [glyph for glyph in glyphs if glyph in values]
    table.ClassDef1 = otTables.ClassDef()
    table.ClassDef1.classDefs = {glyph: i for i, members in enumerate(first_classes) if i for glyph in members}
    table.ClassDef2 = otTables.ClassDef()
    # Class 0 holds the glyphs without kerning.
    table.ClassDef2.classDefs = {glyph: i for i, members in enumerate(second_classes, 1) for glyph in members}
    table.Class1Record = []
    for members in first_classes:
        record = otTables.Class1Record()
        record.Class2Record = []
        for value in [None] + [values[members[0]].get(second[0]) for second in second_classes]:
            cell = otTables.Class2Record()
            cell.Value1 = ValueRecord()
            cell.Value1.XAdvance = value.advance if value else 0
            if table.ValueFormat1 == ADVANCE_WITH_VARIATION:
                cell.Value1.XAdvDevice = value.variation if value else None
            cell.Value2 = None
            record.Class2Record.append(cell)
        table.Class1Record.append(record)
    table.Class1Count = len(first_classes)
    table.Class2Count = len(second_classes) + 1
    lookup.LookupType = 2
    lookup.SubTable = [table]
    lookup.SubTableCount = 1


class Kerning:
    """The distance between two glyphs, and the table entry with its changes along the weight axis."""

    def __init__(self, record: ValueRecord) -> None:
        self.advance = getattr(record, "XAdvance", 0) or 0
        self.variation = getattr(record, "XAdvDevice", None)
        self.key = (self.advance, self.variation and (self.variation.StartSize, self.variation.EndSize))

    def __bool__(self) -> bool:
        return self.key != (0, None)

    def __eq__(self, other: object) -> bool:
        return isinstance(other, Kerning) and self.key == other.key

    def __hash__(self) -> int:
        return hash(self.key)


def kerning(subtables: list[otTables.PairPos], glyphs: list[str]) -> dict[str, dict[str, Kerning]]:
    """The kerning of each first glyph by second glyph. The first subtable with an entry for a pair counts."""
    values: dict[str, dict[str, Kerning]] = {}
    complete: set[str] = set()
    for table in subtables:
        members: dict[int, list[str]] = {}
        if table.Format == 2:
            for glyph in glyphs:
                members.setdefault(table.ClassDef2.classDefs.get(glyph, 0), []).append(glyph)
        for number, first in enumerate(table.Coverage.glyphs):
            if first in complete:
                continue
            row = values.setdefault(first, {})
            if table.Format == 1:
                for pair in table.PairSet[number].PairValueRecord:
                    row.setdefault(pair.SecondGlyph, Kerning(pair.Value1))
            else:
                record = table.Class1Record[table.ClassDef1.classDefs.get(first, 0)]
                for second_class, cell in enumerate(record.Class2Record):
                    for second in members.get(second_class, ()):
                        row.setdefault(second, Kerning(cell.Value1))
                # A table of classes has an entry for every second glyph.
                complete.add(first)
    present = {first: {second: value for second, value in row.items() if value} for first, row in values.items()}
    return {first: row for first, row in present.items() if row}


def by_similarity(rows: list[tuple]) -> list[int]:
    """An order of the rows in which each follows the one it has the most values in common with."""
    left = list(range(1, len(rows)))
    order = [0]
    while left:
        last = rows[order[-1]]
        following = max(left, key=lambda row: sum(a == b for a, b in zip(rows[row], last)))
        left.remove(following)
        order.append(following)
    return order


def check(original: Path, changed: Path) -> bool:
    import uharfbuzz as hb

    def load(path: Path):
        face = hb.Face(hb.Blob.from_file_path(str(path)))
        return face, hb.Font(face)

    (old_face, old), (new_face, new) = load(original), load(changed)
    characters = sorted(old_face.unicodes)
    if characters != sorted(new_face.unicodes):
        print("The fonts cover different characters.")
        return False
    axes = old_face.axis_infos
    weights = sorted({axes[0].min_value, axes[0].default_value, axes[0].max_value, 400.0, 700.0}) if axes else [None]

    def outlines(face, font) -> list[tuple]:
        """The drawing commands and the advance of each glyph."""
        commands: list[tuple] = []
        pen = hb.DrawFuncs()
        pen.set_move_to_func(lambda *point: commands.append(("move", *point[:-1])))
        pen.set_line_to_func(lambda *point: commands.append(("line", *point[:-1])))
        pen.set_quadratic_to_func(lambda *points: commands.append(("curve", *points[:-1])))
        pen.set_cubic_to_func(lambda *points: commands.append(("cubic", *points[:-1])))
        pen.set_close_path_func(lambda _: commands.append(("close",)))
        result = []
        for glyph in range(face.glyph_count):
            commands.clear()
            font.draw_glyph(glyph, pen, None)
            result.append((hash(tuple(commands)), font.get_glyph_h_advance(glyph)))
        return result

    def layout(font, shapes: list[tuple], text: str, features: dict) -> list[tuple]:
        buffer = hb.Buffer()
        buffer.add_str(text)
        buffer.guess_segment_properties()
        hb.shape(font, buffer, features)
        return [(shapes[i.codepoint], i.cluster, p.x_advance, p.y_advance, p.x_offset, p.y_offset)
                for i, p in zip(buffer.glyph_infos, buffer.glyph_positions)]

    for weight in weights:
        if weight is not None:
            old.set_variations({axes[0].tag: weight})
            new.set_variations({axes[0].tag: weight})
        old_shapes, new_shapes = outlines(old_face, old), outlines(new_face, new)
        for features in ({}, {name: True for name in EXTRA_FEATURES}):
            for first in characters:
                # Every other character follows and precedes the first one in this text.
                text = "".join(chr(first) + chr(second) for second in characters)
                if layout(old, old_shapes, text, features) != layout(new, new_shapes, text, features):
                    print(f"Text with U+{first:04X} is laid out differently at weight {weight}.")
                    return False
    print(f"Equal: {len(characters)} characters and all their pairs at weights {weights}.")
    return True


def main() -> int:
    arguments = sys.argv[1:]
    checking = arguments[:1] == ["--check"]
    paths = [Path(a) for a in arguments[checking:]]
    if len(paths) != 2:
        print(__doc__)
        return 2
    if checking:
        return 0 if check(*paths) else 1
    before = paths[0].stat().st_size
    compact_font(*paths)
    print(f"{before:,} -> {paths[1].stat().st_size:,} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())
