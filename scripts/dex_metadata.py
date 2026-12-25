# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.
"""Writes a dex metadata file (.dm) next to an APK and can install both together.

The .dm holds the APK's compiled baseline profile as primary.prof: for Android 9 to 11 that is
assets/dexopt/baseline.prof, with the names of the classes in primary.profm, and for Android 12 to 14
assets/art-profile/baseline.prof. Android 15 and later read the latter from the APK by themselves. Installing the APK together with it places the profile as the
system's reference profile, so the system compiles the startup and playback code ahead of time at
its next background optimisation. This matters on ROMs that do not let apps write their own profile
(the profile installer reports RESULT_NOT_WRITABLE there and the app otherwise always runs in the
interpreter).

Usage:
    python scripts/dex_metadata.py <apk>                      writes <apk without .apk>.dm for Android 9 to 11
    python scripts/dex_metadata.py <apk> --install <serial>   installs the APK with the .dm that its Android version
                                                              takes, and runs the background optimisation job
"""

import argparse
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

PACKAGE = "com.music.spotishit"
ANDROID_9, ANDROID_12, ANDROID_15 = 28, 31, 35


def write_dm(apk: Path, methods_only: bool = False, sdk: int = ANDROID_9) -> Path:
    target = apk.with_suffix(".dm")
    older = methods_only or sdk < ANDROID_12
    entry = "assets/dexopt/baseline.prof" if older else "assets/art-profile/baseline.prof"
    with zipfile.ZipFile(apk) as source:
        names = set(source.namelist())
        if entry not in names:
            raise SystemExit(f"{apk} has no {entry}")
        profile = source.read(entry)
        metadata = source.read("assets/dexopt/baseline.profm") if older and "assets/dexopt/baseline.profm" in names else None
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


def sdk_of(serial: str) -> int:
    answer = subprocess.run(["adb", "-s", serial, "shell", "getprop", "ro.build.version.sdk"], capture_output=True, text=True)
    if not answer.stdout.strip().isdigit():
        raise SystemExit(f"{serial} does not answer: {answer.stderr.strip()}")
    return int(answer.stdout)


def install(apk: Path, dm: Path | None, serial: str) -> None:
    adb = ["adb", "-s", serial]
    files = [str(apk)] if dm is None else [str(apk), str(dm)]
    subprocess.run(adb + ["install-multiple", "-r", *files], check=True)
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
    sdk = sdk_of(args.install) if args.install else ANDROID_9
    dm = write_dm(args.apk, args.methods_only, sdk) if ANDROID_9 <= sdk < ANDROID_15 else None
    if dm is not None:
        print(f"wrote {dm} ({dm.stat().st_size} bytes)")
    if args.install:
        install(args.apk, dm, args.install)
    return 0


if __name__ == "__main__":
    sys.exit(main())
