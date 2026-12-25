# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Writes the two endless animations of the home screen widgets as lists of pictures.

The home screen draws an animated vector or a turning progress bar in every frame of the
display, for as long as it is shown: 90 pictures a second on many phones, for three small
dots. A list of pictures is drawn only when its next picture is due, which here is 30 times
a second, the rate of the app's own animations (FRAME_STEP_MS in FrameSteps.kt).

  drawable/wgt_lyric_dots.xml  the breathing dots during an intro or between two lines
  drawable/wgt_dj_halo.xml     the light that turns around the DJ button

Run from android/:  python tools/widgets/make_widget_frames.py
"""

import math
import os

RES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main", "res", "drawable")

# Time between two pictures. A view takes 10 ms off the delay a drawable asks for
# (Choreographer.subtractFrameDelay) and then waits for the next display frame, so that 40 ms
# become 33.3 ms on displays with 60, 90 and 120 frames a second.
ITEM_MS = 40
STEP_MS = 1000 / 30

HEADER = """<?xml version="1.0" encoding="utf-8"?>
<!--
  Spotishit - an open music player framework.
  Copyright (C) 2026 Spotishit contributors. Portions are derived from the
  upstream projects listed in NOTICE.md, whose authors retain their copyright.

  This file is part of Spotishit and is distributed under the terms of the
  GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
  the project root. Spotishit is not affiliated with, endorsed by, or
  sponsored by any music streaming service.
-->
<!-- {about} Written by tools/widgets/make_widget_frames.py. -->
<animation-list xmlns:android="http://schemas.android.com/apk/res/android" android:oneshot="false">
"""


def number(value):
    return f"{value:.2f}".rstrip("0").rstrip(".")


def bezier(x, x1, y1, x2, y2):
    """The value at [x] of the easing curve with these two control points."""
    low, high = 0.0, 1.0
    for _ in range(40):
        t = (low + high) / 2
        at = 3 * (1 - t) ** 2 * t * x1 + 3 * (1 - t) * t * t * x2 + t ** 3
        low, high = (t, high) if at < x else (low, t)
    return 3 * (1 - low) ** 2 * low * y1 + 3 * (1 - low) * low * low * y2 + low ** 3


def write(name, about, items):
    with open(os.path.join(RES, name), "w", encoding="utf-8", newline="\n") as out:
        out.write(HEADER.format(about=about) + "".join(items) + "</animation-list>\n")


def dots():
    """Three dots that grow and shrink one after another, 700 ms each way."""
    way, lag = 700, 230
    count = round(2 * way / STEP_MS)
    for frame in range(count):
        paths = ""
        for dot in range(3):
            at = (frame * 2 * way / count - dot * lag) % (2 * way) / way
            at = at if at <= 1 else 2 - at
            radius = number(5 * (0.7 + 0.45 * bezier(at, 0.4, 0, 0.2, 1)))
            light = number(0.3 + 0.7 * (0.5 - math.cos(at * math.pi) / 2))
            width = number(2 * float(radius))
            left = number(8 + 16 * dot - float(radius))
            circle = f"M{left},8 a{radius},{radius} 0 1,0 {width},0 a{radius},{radius} 0 1,0 -{width},0"
            paths += f'            <path android:fillAlpha="{light}" android:fillColor="#FFFFFFFF" android:pathData="{circle}" />\n'
        yield (
            f'    <item android:duration="{ITEM_MS}">\n'
            '        <vector android:width="48dp" android:height="16dp" android:viewportWidth="48" android:viewportHeight="16">\n'
            f"{paths}"
            "        </vector>\n"
            "    </item>\n"
        )


def halo():
    """One turn of the light in 2.6 s."""
    count = round(2600 / STEP_MS)
    for frame in range(count):
        angle = number(frame * 360 / count)
        yield (
            f'    <item android:duration="{ITEM_MS}">\n'
            f'        <rotate android:drawable="@drawable/wgt_dj_light" android:fromDegrees="{angle}" android:pivotX="50%" android:pivotY="50%" android:toDegrees="{angle}" />\n'
            "    </item>\n"
        )


write("wgt_lyric_dots.xml", "Three breathing dots shown in the lyrics area during an intro or a pause between lines.", dots())
write("wgt_dj_halo.xml", "The turning light around the AI DJ ring while the DJ plays.", halo())
