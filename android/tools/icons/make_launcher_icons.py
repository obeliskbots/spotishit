# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Generates the launcher icon bitmaps from the disco-ball artwork in tools/icons/balls.

Adaptive icons are drawn on a 108 dp canvas of which launchers show roughly the central
72 dp, and only the central 66 dp circle is guaranteed to be visible. The ball artwork is
76 dp wide, so this script scales each ball down to sit inside the safe zone with dark
space around it, and writes:

  mipmap-<density>/ic_launcher_fg_<variant>.webp  adaptive foreground per icon choice
  mipmap-<density>/ic_launcher_monochrome.webp    themed-icon layer (alpha mask)
  drawable-<density>/ic_stat_spotishit.webp       the same mark for the notification of the player
  drawable-nodpi/iconpack_spotishit_*.webp,        an ADW-format icon pack of every style, so
  xml/drawable.xml, xml/appfilter.xml             icon theme apps can offer them

The backgrounds are vector drawables in res/drawable (ic_launcher_bg_<variant>.xml), so
the icon pack pictures and the preview here reproduce them with the same colours. Every
Android version that the app supports uses the adaptive icons (mipmap-anydpi-v26), so there
are no finished icons for each density.

Run from android/:  python tools/icons/make_launcher_icons.py [--preview out.png]
"""

import math
import os
import sys

from PIL import Image, ImageChops, ImageDraw, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "..", "app", "src", "main", "res")
# The icon pack is part of the phone build only, so its pictures and lists live in the mobile
# source set.
PACK_RES = os.path.join(HERE, "..", "..", "app", "src", "mobile", "res")
BALLS = os.path.join(HERE, "balls")

# Screens of a lower density draw the pictures for xhdpi smaller.
DENSITIES = {"xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}

# The master artwork is 432 px for 108 dp; its ball disc is 304 px wide, centred.
MASTER = 432
BALL_DP = 76.0
# Ball diameter in the finished icon, in dp of the 108 dp canvas.
TARGET_DP = 52.0

# Background colours per icon choice: (centre glow, edge). Must match the vector
# backgrounds in res/drawable/ic_launcher_bg_<variant>.xml.
BACKGROUNDS = {
    "disco": ("#3A0E12", "#0B0B0D"),
    "midnight": ("#000000", "#000000"),
    "light": ("#F4F1EC", "#F4F1EC"),
    "violet": ("#2A1240", "#0B0B0F"),
    "ocean": ("#0E2742", "#0A0C10"),
    "gold": ("#3A2A0A", "#0D0C0A"),
    "mono": ("#26272B", "#0A0A0B"),
}
# Which ball artwork each icon choice uses.
BALL_OF = {
    "disco": "disco", "midnight": "disco", "light": "disco",
    "violet": "violet", "ocean": "ocean", "gold": "gold", "mono": "mono",
}


def hex_rgb(value):
    value = value.lstrip("#")
    return tuple(int(value[i:i + 2], 16) for i in (0, 2, 4))


def scaled_ball(name, size):
    """Returns the ball artwork centred on a transparent size x size canvas at TARGET_DP."""
    src = Image.open(os.path.join(BALLS, name + ".png")).convert("RGBA")
    factor = TARGET_DP / BALL_DP
    big = MASTER * 4
    work = src.resize((big, big), Image.LANCZOS)
    inner = round(big * factor)
    work = work.resize((inner, inner), Image.LANCZOS)
    canvas = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    off = (big - inner) // 2
    canvas.paste(work, (off, off), work)
    return canvas.resize((size, size), Image.LANCZOS)


def foreground(name, size):
    """Ball plus a soft contact shadow so it lifts off light and dark backgrounds."""
    ball = scaled_ball(name, size)
    alpha = ball.split()[3]
    shadow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    shade = alpha.point(lambda a: int(a * 0.45))
    shadow.putalpha(shade)
    shadow = ImageChops.offset(shadow, 0, max(1, round(size * 0.012)))
    shadow = shadow.filter(ImageFilter.GaussianBlur(size * 0.018))
    return Image.alpha_composite(shadow, ball)


def background(variant, size):
    """Radial glow from the centre colour to the edge colour, as the vector draws it."""
    centre, edge = (hex_rgb(c) for c in BACKGROUNDS[variant])
    img = Image.new("RGBA", (size, size))
    px = img.load()
    radius = size * 0.5
    for y in range(size):
        for x in range(size):
            t = min(1.0, math.hypot(x + 0.5 - radius, y + 0.5 - radius) / radius)
            px[x, y] = tuple(round(centre[i] + (edge[i] - centre[i]) * t) for i in range(3)) + (255,)
    return img


def monochrome(size, style="tiles"):
    """Single-colour glyph: a ball with three bars and a sparkle, as an alpha mask.

    style "tiles" (the themed-icon layer) adds mirror-tile seams at partial alpha, so
    they read as texture when a launcher tints the mask; "solid" leaves the ball plain;
    "outline" draws the ball as a ring with the bars inside it.
    """
    ss = 8
    n = size * ss
    unit = n / 108.0
    img = Image.new("L", (n, n), 0)
    d = ImageDraw.Draw(img)
    cx = cy = 54 * unit
    r = 25 * unit
    d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=255)
    if style == "outline":
        ring = 2.8 * unit
        d.ellipse((cx - r + ring, cy - r + ring, cx + r - ring, cy + r - ring), fill=0)

    # Facet seams: rows of mirror tiles, each row offset by half a tile like a disco ball.
    seams = Image.new("L", (n, n), 0)
    sd = ImageDraw.Draw(seams)
    seam = max(1, round(0.7 * unit))
    rows = 9
    edges = [cy + r * math.sin(-math.pi / 2 + math.pi * i / rows) for i in range(rows + 1)]
    for y in edges[1:-1]:
        half = math.sqrt(max(0.0, r * r - (y - cy) ** 2))
        sd.line((cx - half, y, cx + half, y), fill=255, width=seam)
    for i in range(rows):
        y0, y1 = edges[i], edges[i + 1]
        mid = (y0 + y1) / 2
        ring = math.sqrt(max(0.0, r * r - (mid - cy) ** 2))
        shift = 0.5 if i % 2 else 0.0
        for k in range(-6, 7):
            theta = (k + shift) * math.pi / 10
            if abs(theta) >= math.pi / 2:
                continue
            x = cx + ring * math.sin(theta)
            sd.line((x, y0, x, y1), fill=255, width=seam)
    if style == "tiles":
        img = ImageChops.subtract(img, seams.point(lambda a: int(a * 0.38)))

    # Three bars, widest on top, each bowed so its ends sit lower than its middle.
    # Each is filled as a polygon between its two offset edges, with round ends.
    bars = Image.new("L", (n, n), 0)
    bd = ImageDraw.Draw(bars)
    for top, half, width, bow in ((45.4, 15.0, 5.2, 4.8), (54.0, 12.6, 4.4, 3.8), (61.8, 10.2, 3.7, 3.0)):
        centre = []
        for s in range(0, 121):
            x = -half + 2 * half * s / 120
            centre.append((54 + x + 0.6, top + bow * (x / half) ** 2))
        upper, lower = [], []
        for s, (x, y) in enumerate(centre):
            xa, ya = centre[max(0, s - 1)]
            xb, yb = centre[min(len(centre) - 1, s + 1)]
            tx, ty = xb - xa, yb - ya
            ln = math.hypot(tx, ty)
            nx, ny = -ty / ln, tx / ln
            upper.append(((x + nx * width / 2) * unit, (y + ny * width / 2) * unit))
            lower.append(((x - nx * width / 2) * unit, (y - ny * width / 2) * unit))
        bd.polygon(upper + lower[::-1], fill=255)
        w = width * unit
        for x, y in (centre[0], centre[-1]):
            bd.ellipse((x * unit - w / 2, y * unit - w / 2, x * unit + w / 2, y * unit + w / 2), fill=255)
    img = ImageChops.add(img, bars) if style == "outline" else ImageChops.subtract(img, bars)

    # Four-point sparkle off the upper right of the ball.
    sx, sy, arm, waist = 74.5 * unit, 34.0 * unit, 5.6 * unit, 1.0 * unit
    d = ImageDraw.Draw(img)
    d.polygon([(sx, sy - arm), (sx + waist, sy - waist), (sx + arm, sy), (sx + waist, sy + waist),
               (sx, sy + arm), (sx - waist, sy + waist), (sx - arm, sy), (sx - waist, sy - waist)], fill=255)

    img = img.resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (255, 255, 255, 0))
    out.putalpha(img)
    return out


def notification(size):
    """The single-colour mark cropped to the ball and its sparkle, for a 24 dp notification icon."""
    unit = size * 8 / 108.0
    side = 57.4 * unit
    left, top = 54.55 * unit - side / 2, 53.7 * unit - side / 2
    mark = monochrome(size * 8).split()[3].resize((size, size), Image.LANCZOS, (left, top, left + side, top + side))
    out = Image.new("RGBA", (size, size), (255, 255, 255, 0))
    out.putalpha(mark)
    return out


def masked(layer, shape):
    """Applies a launcher mask (circle or rounded square) to a 108 dp layer."""
    size = layer.size[0]
    ss = 4
    m = Image.new("L", (size * ss, size * ss), 0)
    d = ImageDraw.Draw(m)
    inset = size * ss * 18 / 108
    box = (inset, inset, size * ss - inset, size * ss - inset)
    if shape == "circle":
        d.ellipse(box, fill=255)
    else:
        d.rounded_rectangle(box, radius=(box[2] - box[0]) * 0.28, fill=255)
    m = m.resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(layer, (0, 0), m)
    crop = round(size * 18 / 108)
    return out.crop((crop, crop, size - crop, size - crop))


def finished(variant, size108, shape):
    """The icon as a launcher with this mask shows it."""
    layer = Image.alpha_composite(background(variant, size108), foreground(BALL_OF[variant], size108))
    return masked(layer, shape)


# Icon pack pictures (res/drawable-nodpi/iconpack_spotishit_*.webp). Icon themes such as
# Theme Park keep their own copy of each app's icon, so the launcher icon choice does not
# reach them; these pictures let the user pick a Spotishit style inside the theme app.
PACK_COLOUR = ("disco", "midnight", "light", "violet", "ocean", "gold", "mono")
PACK_GLYPHS = ("tiles", "solid", "outline")
PACK_TONES = {"dark": ("#000000", "#DADADA"), "light": ("#F2F2F2", "#141414")}
PACK_SIZE = 256
ALIAS_OF = {"disco": "Default", "midnight": "Midnight", "light": "Light", "violet": "Violet",
            "ocean": "Ocean", "gold": "Gold", "mono": "Mono"}
HEADER_XML = """<?xml version="1.0" encoding="utf-8"?>
<!--
  Spotishit - an open music player framework.
  Copyright (C) 2026 Spotishit contributors. Portions are derived from the
  upstream projects listed in NOTICE.md, whose authors retain their copyright.

  This file is part of Spotishit and is distributed under the terms of the
  GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
  the project root. Spotishit is not affiliated with, endorsed by, or
  sponsored by any music streaming service.
-->
"""


def visible(layer):
    """Crops a 108 dp layer to the 72 dp area that launchers show."""
    size = layer.size[0]
    crop = round(size * 18 / 108)
    return layer.crop((crop, crop, size - crop, size - crop)).resize((PACK_SIZE, PACK_SIZE), Image.LANCZOS)


def pack_colour(variant):
    size = round(PACK_SIZE * 108 / 72)
    return visible(Image.alpha_composite(background(variant, size), foreground(BALL_OF[variant], size)))


def pack_glyph(style, tone):
    size = round(PACK_SIZE * 108 / 72)
    back, ink = PACK_TONES[tone]
    base = Image.new("RGBA", (size, size), hex_rgb(back) + (255,))
    tint = Image.new("RGBA", (size, size), hex_rgb(ink) + (255,))
    tint.putalpha(monochrome(size, style).split()[3])
    return visible(Image.alpha_composite(base, tint))


def save_webp(image, path_without_extension, lossy=False):
    """Writes a WebP resource and removes a PNG of the same name from older runs.

    Single-colour masks (themed icon layers and icon pack glyphs) are stored lossless, so their
    edges stay exact. Colour pictures are stored lossy at quality 95 with a lossless alpha
    channel: side by side at twice the launcher size they cannot be told apart from the lossless
    files, and they take about 60 % less space in the APK.
    """
    if lossy:
        image.save(path_without_extension + ".webp", "WEBP", quality=95, method=6,
                   alpha_quality=100)
    else:
        image.save(path_without_extension + ".webp", "WEBP", lossless=True, quality=100, method=6)
    old = path_without_extension + ".png"
    if os.path.exists(old):
        os.remove(old)


def write_pack():
    folder = os.path.join(PACK_RES, "drawable-nodpi")
    names = []
    for v in PACK_COLOUR:
        name = "iconpack_spotishit_" + v
        save_webp(pack_colour(v).convert("RGB"), os.path.join(folder, name), lossy=True)
        names.append(("Colour", name))
    for g in PACK_GLYPHS:
        for tone in PACK_TONES:
            name = "iconpack_spotishit_%s_%s" % (g, tone)
            save_webp(pack_glyph(g, tone).convert("RGB"), os.path.join(folder, name))
            names.append(("Single colour", name))

    xml = os.path.join(PACK_RES, "xml")
    out = [HEADER_XML,
           "<!-- Icon pack picture list (ADW format), read by icon theme apps.\n",
           "     Generated by tools/icons/make_launcher_icons.py. -->\n",
           "<resources>\n",
           "    <version>1</version>\n"]
    current = None
    for category, name in names:
        if category != current:
            out.append('    <category title="%s" />\n' % category)
            current = category
        out.append('    <item drawable="%s" />\n' % name)
    out.append("</resources>\n")
    with open(os.path.join(xml, "drawable.xml"), "w", newline="\n") as f:
        f.write("".join(out))

    out = [HEADER_XML,
           "<!-- Icon pack component map (ADW format). Each launcher icon choice maps to its own\n",
           "     picture. There is deliberately no iconback, iconmask or scale entry, so a launcher\n",
           "     that applies this pack leaves every other app's icon unchanged.\n",
           "     Generated by tools/icons/make_launcher_icons.py. -->\n",
           "<resources>\n",
           '    <item component="ComponentInfo{com.music.spotishit/com.music.spotui.MainActivity}"'
           ' drawable="iconpack_spotishit_disco" />\n']
    for v in PACK_COLOUR:
        out.append('    <item component="ComponentInfo{com.music.spotishit/com.music.spotui.icon.%s}"'
                   ' drawable="iconpack_spotishit_%s" />\n' % (ALIAS_OF[v], v))
    out.append("</resources>\n")
    with open(os.path.join(xml, "appfilter.xml"), "w", newline="\n") as f:
        f.write("".join(out))


def main():
    write_pack()
    for dens, scale in DENSITIES.items():
        folder = os.path.join(RES, "mipmap-" + dens)
        size = round(108 * scale)
        for ball in ("disco", "violet", "ocean", "gold", "mono"):
            save_webp(foreground(ball, size), os.path.join(folder, "ic_launcher_fg_%s" % ball),
                      lossy=True)
        save_webp(monochrome(size), os.path.join(folder, "ic_launcher_monochrome"))
        save_webp(notification(round(24 * scale)), os.path.join(RES, "drawable-" + dens, "ic_stat_spotishit"))

    if len(sys.argv) > 2 and sys.argv[1] == "--preview":
        preview(sys.argv[2])


def preview(path):
    """Contact sheet: each icon choice under circle and squircle masks, plus themed icons."""
    size = 324
    cell = 240
    rows = []
    for shape in ("circle", "square"):
        row = [finished(v, size, shape) for v in BACKGROUNDS]
        rows.append(row)
    themed = []
    for bg, fg in (("#1F1F1F", "#D6D6D6"), ("#DDE3F0", "#2B3A55"), ("#3B2A1F", "#F1D9C4")):
        base = Image.new("RGBA", (size, size), hex_rgb(bg) + (255,))
        mono = monochrome(size)
        tint = Image.new("RGBA", (size, size), hex_rgb(fg) + (255,))
        tint.putalpha(mono.split()[3])
        themed.append(masked(Image.alpha_composite(base, tint), "square"))
    rows.append(themed)
    rows.append([pack_glyph(g, t) for g in PACK_GLYPHS for t in PACK_TONES])
    width = max(len(r) for r in rows) * cell
    sheet = Image.new("RGBA", (width, len(rows) * cell), (92, 88, 96, 255))
    for ri, row in enumerate(rows):
        for ci, icon in enumerate(row):
            im = icon.resize((cell - 40, cell - 40), Image.LANCZOS)
            sheet.paste(im, (ci * cell + 20, ri * cell + 20), im)
    sheet.save(path)


if __name__ == "__main__":
    main()
