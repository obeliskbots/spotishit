# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.
"""Writes a dex metadata file (.dm) next to an APK and can install both together.

The .dm holds the APK's compiled baseline profile (assets/dexopt/baseline.prof and .profm) as
primary.prof and primary.profm. Installing the APK together with it places the profile as the
system's reference profile, so the system compiles the startup and playback code ahead of time at
its next background optimisation. This matters on ROMs that do not let apps write their own profile
(the profile installer reports RESULT_NOT_WRITABLE there and the app otherwise always runs in the
interpreter).

Usage:
    python scripts/dex_metadata.py <apk>                      writes <apk without .apk>.dm
    python scripts/dex_metadata.py <apk> --install <serial>   also runs adb install-multiple and the
                                                              background optimisation job
"""

import argparse
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

PACKAGE = "com.music.spotishit"


def write_dm(apk: Path, methods_only: bool = False) -> Path:
    target = apk.with_suffix(".dm")
    with zipfile.ZipFile(apk) as source:
        names = set(source.namelist())
        if "assets/dexopt/baseline.prof" not in names:
            raise SystemExit(f"{apk} has no assets/dexopt/baseline.prof")
        profile = source.read("assets/dexopt/baseline.prof")
        metadata = source.read("assets/dexopt/baseline.profm") if "assets/dexopt/baseline.profm" in names else None
    if methods_only:
        profile, metadata = without_preloaded_classes(apk, profile)
    with zipfile.ZipFile(target, "w", zipfile.ZIP_STORED) as out:
        out.writestr("primary.prof", profile)
        if metadata is not None:
            out.writestr("primary.profm", metadata)
    return target


def without_preloaded_classes(apk: Path, profile: bytes) -> tuple[bytes, bytes]:
    tools = Path(__file__).resolve().parents[1] / "tools"
    java = tools / "temurin-jdk21/jdk-21.0.12+8/bin/java.exe"
    jar = tools / "android-profgen-23/lib/profgen-classpath.jar"
    profgen = [str(java), "-cp", str(jar), "com.android.tools.profgen.cli.MainKt"]
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        original = folder / "original.prof"
        rules = folder / "rules.txt"
        methods = folder / "methods.txt"
        compact = folder / "primary.prof"
        metadata = folder / "primary.profm"
        original.write_bytes(profile)
        subprocess.run(profgen + ["dumpProfile", "--profile", str(original), "--apk", str(apk),
                                  "--output", str(rules)], check=True)
        method_rules = [line for line in rules.read_text(encoding="utf-8").splitlines() if "->" in line]
        if not method_rules:
            raise SystemExit(f"{apk} has no ART method rules")
        methods.write_text("\n".join(method_rules) + "\n", encoding="utf-8")
        subprocess.run(profgen + ["bin", str(methods), "--apk", str(apk), "--output", str(compact),
                                  "--output-meta", str(metadata), "--profile-format", "v0_1_0_p"], check=True)
        return compact.read_bytes(), metadata.read_bytes()


def install(apk: Path, dm: Path, serial: str) -> None:
    adb = ["adb", "-s", serial]
    subprocess.run(adb + ["install-multiple", "-r", str(apk), str(dm)], check=True)
    # Compiles with the installed profile now instead of waiting for the next idle maintenance.
    subprocess.run(adb + ["shell", "cmd", "package", "bg-dexopt-job", PACKAGE], check=True)
    state = subprocess.run(adb + ["shell", "dumpsys", "package", "dexopt"], capture_output=True, text=True).stdout
    lines = state.splitlines()
    for index, line in enumerate(lines):
        if f"[{PACKAGE}]" in line:
            print("\n".join(lines[index:index + 3]))
            break


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--methods-only", action="store_true",
                        help="retain method compilation and omit class preloads on low-RAM test phones")
    parser.add_argument("--install", metavar="SERIAL", help="install the APK and .dm on this device")
    args = parser.parse_args()
    dm = write_dm(args.apk, methods_only=args.methods_only)
    print(f"wrote {dm} ({dm.stat().st_size} bytes)")
    if args.install:
        install(args.apk, dm, args.install)
    return 0


if __name__ == "__main__":
    sys.exit(main())
