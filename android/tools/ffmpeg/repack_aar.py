# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Writes the audio-only FFmpegKit AAR that the app depends on into android/libs/maven.

The AAR keeps the Java classes, manifest and consumer R8 rules of
com.arthenica:ffmpeg-kit-audio:6.0-2.LTS unchanged and replaces every native library with the
libraries built by build.sh in this folder (arm64-v8a and armeabi-v7a only). The x86 and x86_64
libraries, the armeabi-v7a "_neon" duplicates and the licence texts of the external libraries
that the audio-only build no longer contains are left out. The AAR carries the licence texts
that apply to the new libraries (from licenses/ffmpeg in the project root) as raw resources, as
the original AAR did, so they are part of the APK.

Usage (from android/):
    python tools/ffmpeg/repack_aar.py --jni <build.sh output>/jni [--aar <original AAR>]

Without --aar the original AAR is taken from the Gradle cache. The output is deterministic: the
same inputs give a byte-identical AAR.
"""

import argparse
import glob
import hashlib
import os
import sys
import zipfile

GROUP = "com.music.spotui"
ARTIFACT = "ffmpeg-kit-audio-min"
VERSION = "6.0-2.LTS-min.3"
ORIGINAL_SHA256 = "774371e1131da4dba503544d0b66778d164faa680e8d0eb97db88d508fcd34b7"
ABIS = ("arm64-v8a", "armeabi-v7a")
KEPT = (
    "AndroidManifest.xml",
    "classes.jar",
    "proguard.txt",
    "META-INF/com/android/build/gradle/aar-metadata.properties",
)
ZIP_TIME = (1980, 2, 1, 0, 0, 0)
LICENCES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..", "licenses",
                        "ffmpeg")
# Raw resource name -> licence file in licenses/ffmpeg. "license", "license_lame" and
# "license_cpu_features" keep the names the original AAR used.
RAW = (
    ("license", "LGPL-3.0.txt"),
    ("license_gpl_3", "GPL-3.0.txt"),
    ("license_lgpl_2_1", "LGPL-2.1.txt"),
    ("license_lame", "LAME-COPYING.txt"),
    ("license_cpu_features", "cpu-features-NOTICE.txt"),
    ("license_libcxx", "libc++-LICENSE.txt"),
    ("source", "README.txt"),
)

POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
    xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <!-- FFmpegKit 6.0 LTS Java classes with an audio-only FFmpeg 6.0 build.
       Written by android/tools/ffmpeg/repack_aar.py. -->
  <modelVersion>4.0.0</modelVersion>
  <groupId>{group}</groupId>
  <artifactId>{artifact}</artifactId>
  <version>{version}</version>
  <packaging>aar</packaging>
  <name>{artifact}</name>
  <description>FFmpegKit 6.0 LTS (https://github.com/arthenica/ffmpeg-kit) with audio-only FFmpeg 6.0 and LAME 3.100 libraries for arm64-v8a and armeabi-v7a.</description>
  <licenses>
    <license>
      <name>GNU Lesser General Public License, Version 3 (FFmpegKit)</name>
      <url>https://www.gnu.org/licenses/lgpl-3.0.txt</url>
    </license>
    <license>
      <name>GNU Lesser General Public License, Version 2.1 or later (FFmpeg, LAME)</name>
      <url>https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt</url>
    </license>
  </licenses>
  <dependencies>
    <dependency>
      <groupId>com.arthenica</groupId>
      <artifactId>smart-exception-java</artifactId>
      <version>0.2.1</version>
      <scope>compile</scope>
    </dependency>
  </dependencies>
</project>
"""


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def find_original():
    pattern = os.path.join(os.path.expanduser("~"), ".gradle", "caches", "modules-2", "files-2.1",
                           "com.arthenica", "ffmpeg-kit-audio", "6.0-2.LTS", "*",
                           "ffmpeg-kit-audio-6.0-2.LTS.aar")
    found = glob.glob(pattern)
    if not found:
        sys.exit("original AAR not found in the Gradle cache; pass --aar")
    return found[0]


def entry(name):
    info = zipfile.ZipInfo(name, ZIP_TIME)
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o644 << 16
    return info


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--jni", required=True, help="folder with arm64-v8a/ and armeabi-v7a/")
    parser.add_argument("--aar", help="original ffmpeg-kit-audio-6.0-2.LTS.aar")
    parser.add_argument("--maven", default=os.path.join(os.path.dirname(__file__), "..", "..",
                                                        "libs", "maven"))
    args = parser.parse_args()

    original = args.aar or find_original()
    if sha256(original) != ORIGINAL_SHA256:
        sys.exit("unexpected original AAR: %s" % original)

    libraries = []
    for abi in ABIS:
        names = sorted(n for n in os.listdir(os.path.join(args.jni, abi)) if n.endswith(".so"))
        if not names:
            sys.exit("no libraries for %s" % abi)
        libraries += [(abi, n) for n in names]

    folder = os.path.join(args.maven, *GROUP.split("."), ARTIFACT, VERSION)
    os.makedirs(folder, exist_ok=True)
    aar = os.path.join(folder, "%s-%s.aar" % (ARTIFACT, VERSION))
    with zipfile.ZipFile(original) as src, zipfile.ZipFile(aar, "w") as out:
        for name in KEPT:
            out.writestr(entry(name), src.read(name))
        out.writestr(entry("R.txt"), "".join("int raw %s 0x0\n" % name
                                             for name, _ in sorted(RAW)).encode())
        for name, licence in sorted(RAW):
            with open(os.path.join(LICENCES, licence), "rb") as f:
                out.writestr(entry("res/raw/%s.txt" % name), f.read())
        for abi, name in libraries:
            with open(os.path.join(args.jni, abi, name), "rb") as f:
                out.writestr(entry("jni/%s/%s" % (abi, name)), f.read())
    pom = os.path.join(folder, "%s-%s.pom" % (ARTIFACT, VERSION))
    with open(pom, "w", newline="\n") as f:
        f.write(POM.format(group=GROUP, artifact=ARTIFACT, version=VERSION))

    for path in (aar, pom):
        print("%s  %s  %d bytes" % (sha256(path), os.path.relpath(path, args.maven),
                                    os.path.getsize(path)))


if __name__ == "__main__":
    main()
