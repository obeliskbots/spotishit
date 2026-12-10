# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

"""Inject classes-direct.dex into a Gradle-built APK, zipalign (-P 16), and sign."""

from __future__ import annotations

import argparse
import re
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib
from pathlib import Path

DEX_RE = re.compile(r"^classes([0-9]*)\.dex$")
SIG_ENTRY_RE = re.compile(r"^META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))$")
UPDATE_SIGNER = "afd8e5082cd64cd42e6d32b7d3ab639c2cd81111cccd5d70c35a21311050476f"


def run_checked(cmd: list[str]) -> str:
    result = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if result.returncode != 0:
        display = ["<redacted>" if i > 0 and cmd[i - 1] == "--ks-pass" else arg for i, arg in enumerate(cmd)]
        raise SystemExit(
            f"Command failed ({result.returncode}): {' '.join(display)}\n"
            f"{result.stdout}{result.stderr}"
        )
    return result.stdout


def next_dex_name(entries: list[str]) -> str:
    indices: list[int] = []
    for name in entries:
        m = DEX_RE.match(name)
        if m:
            indices.append(1 if m.group(1) == "" else int(m.group(1)))
    if not indices:
        return "classes.dex"
    nxt = max(indices) + 1
    return "classes.dex" if nxt == 1 else f"classes{nxt}.dex"


def repack_apk_raw(
    input_apk: Path, repacked: Path, target_dex: str | None, dex_bytes: bytes | None
) -> bool:
    """Copy ZIP32 entries without decompressing and recompressing, optionally appending a stored DEX."""
    with zipfile.ZipFile(input_apk, "r") as old_zip:
        infos = [info for info in old_zip.infolist() if not SIG_ENTRY_RE.match(info.filename)]
    if len(infos) + 1 >= 0xFFFF:
        return False
    if dex_bytes is not None and len(dex_bytes) >= 0xFFFFFFFF:
        return False
    for info in infos:
        if info.compress_size >= 0xFFFFFFFF or info.file_size >= 0xFFFFFFFF or info.header_offset >= 0xFFFFFFFF:
            return False

    cd_records: list[bytes] = []
    with input_apk.open("rb") as src, repacked.open("wb") as dst:
        for info in infos:
            src.seek(info.header_offset)
            lh = src.read(30)
            if len(lh) != 30 or lh[:4] != b"PK\x03\x04":
                return False
            fname_len, extra_len = struct.unpack_from("<HH", lh, 26)
            fname_bytes = src.read(fname_len)
            src.seek(extra_len, 1)

            local_offset = dst.tell()
            if local_offset >= 0xFFFFFFFF:
                return False
            # Clear bit 3 (data descriptor) because exact CRC and sizes are written in the header.
            flags = info.flag_bits & ~0x0008
            dos_time = (info.date_time[3] << 11) | (info.date_time[4] << 5) | (info.date_time[5] // 2)
            dos_date = ((max(info.date_time[0], 1980) - 1980) << 9) | (info.date_time[1] << 5) | info.date_time[2]
            dst.write(
                struct.pack(
                    "<4sHHHHHIIIHH",
                    b"PK\x03\x04",
                    max(info.extract_version, 20),
                    flags,
                    info.compress_type,
                    dos_time,
                    dos_date,
                    info.CRC,
                    info.compress_size,
                    info.file_size,
                    len(fname_bytes),
                    0,
                )
            )
            dst.write(fname_bytes)
            remaining = info.compress_size
            while remaining > 0:
                chunk = src.read(min(remaining, 1024 * 1024))
                if not chunk:
                    return False
                dst.write(chunk)
                remaining -= len(chunk)

            cd_records.append(
                struct.pack(
                    "<4sHHHHHHIIIHHHHHII",
                    b"PK\x01\x02",
                    max(info.create_version, 20),
                    max(info.extract_version, 20),
                    flags,
                    info.compress_type,
                    dos_time,
                    dos_date,
                    info.CRC,
                    info.compress_size,
                    info.file_size,
                    len(fname_bytes),
                    0,
                    0,
                    0,
                    info.internal_attr,
                    info.external_attr,
                    local_offset,
                )
                + fname_bytes
            )

        if dex_bytes is not None and target_dex is not None:
            dex_offset = dst.tell()
            if dex_offset >= 0xFFFFFFFF:
                return False
            dex_name = target_dex.encode("utf-8")
            dex_crc = zlib.crc32(dex_bytes) & 0xFFFFFFFF
            dex_size = len(dex_bytes)
            dst.write(
                struct.pack(
                    "<4sHHHHHIIIHH",
                    b"PK\x03\x04",
                    20,
                    0,
                    zipfile.ZIP_STORED,
                    0,
                    0x21,
                    dex_crc,
                    dex_size,
                    dex_size,
                    len(dex_name),
                    0,
                )
            )
            dst.write(dex_name)
            dst.write(dex_bytes)
            cd_records.append(
                struct.pack(
                    "<4sHHHHHHIIIHHHHHII",
                    b"PK\x01\x02",
                    20,
                    20,
                    0,
                    zipfile.ZIP_STORED,
                    0,
                    0x21,
                    dex_crc,
                    dex_size,
                    dex_size,
                    len(dex_name),
                    0,
                    0,
                    0,
                    0,
                    0,
                    dex_offset,
                )
                + dex_name
            )

        cd_offset = dst.tell()
        if cd_offset >= 0xFFFFFFFF:
            return False
        cd_blob = b"".join(cd_records)
        dst.write(cd_blob)
        count = len(cd_records)
        dst.write(
            struct.pack(
                "<4sHHHHIIH",
                b"PK\x05\x06",
                0,
                0,
                count,
                count,
                len(cd_blob),
                cd_offset,
                0,
            )
        )
    return True


def main() -> int:
    script_dir = Path(__file__).resolve().parent
    android_dir = script_dir.parents[1]
    repo_root = android_dir.parent

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path, help="Input APK produced by Gradle")
    parser.add_argument(
        "--dex",
        type=Path,
        default=None,
        help="Optional classes-direct.dex to append; omit when every class already compiles from source",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=None,
        help="Output APK path (default: <input>-direct.apk next to input)",
    )
    parser.add_argument(
        "--release",
        action="store_true",
        help="Sign with tools/signing/spotishit-update.keystore instead of the debug keystore",
    )
    parser.add_argument("--keystore", type=Path, default=None, help="Explicit keystore path")
    parser.add_argument("--ks-alias", default="androiddebugkey")
    parser.add_argument("--ks-pass", default="pass:android")
    args = parser.parse_args()

    input_apk = args.apk.resolve()
    direct_dex = args.dex.resolve() if args.dex is not None else None
    if not input_apk.is_file():
        raise SystemExit(f"Input APK not found: {input_apk}")
    if direct_dex is not None and not direct_dex.is_file():
        raise SystemExit(f"Direct DEX not found: {direct_dex}")

    output_apk = (
        args.output.resolve()
        if args.output
        else input_apk.with_name(f"{input_apk.stem}-direct{input_apk.suffix}")
    )

    if args.keystore is not None:
        keystore = args.keystore.resolve()
    elif args.release:
        keystore = (repo_root / "tools/signing/spotishit-update.keystore").resolve()
    else:
        keystore = (Path.home() / ".android/debug.keystore").resolve()

    if not keystore.is_file():
        raise SystemExit(f"Keystore not found: {keystore}")

    java = repo_root / "tools/temurin-jdk21/jdk-21.0.12+8/bin/java.exe"
    bt = repo_root / "tools/android-build-tools-36.0.0/android-16"
    zipalign = bt / "zipalign.exe"
    apksigner = bt / "lib/apksigner.jar"

    output_apk.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="spotishit-inject-", dir=output_apk.parent) as tmp_dir:
        tmp = Path(tmp_dir)
        repacked = tmp / "repacked.apk"
        aligned = tmp / "aligned.apk"
        signed = tmp / "signed.apk"

        dex_bytes = direct_dex.read_bytes() if direct_dex is not None else None
        with zipfile.ZipFile(input_apk, "r") as old_zip:
            target_dex = next_dex_name(old_zip.namelist()) if dex_bytes is not None else None
        if not repack_apk_raw(input_apk, repacked, target_dex, dex_bytes):
            with zipfile.ZipFile(input_apk, "r") as old_zip:
                with zipfile.ZipFile(repacked, "w") as new_zip:
                    for info in old_zip.infolist():
                        if SIG_ENTRY_RE.match(info.filename):
                            continue
                        data = old_zip.read(info.filename)
                        # Preserve original compression type for every existing entry.
                        out_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                        out_info.compress_type = info.compress_type
                        out_info.external_attr = info.external_attr
                        new_zip.writestr(out_info, data)

                    if dex_bytes is not None and target_dex is not None:
                        dex_info = zipfile.ZipInfo(target_dex)
                        dex_info.compress_type = zipfile.ZIP_STORED
                        new_zip.writestr(dex_info, dex_bytes)

        run_checked([str(zipalign), "-f", "-P", "16", "4", str(repacked), str(aligned)])

        run_checked(
            [
                str(java),
                "-jar",
                str(apksigner),
                "sign",
                "--ks",
                str(keystore),
                "--ks-key-alias",
                args.ks_alias,
                "--ks-pass",
                args.ks_pass,
                "--out",
                str(signed),
                str(aligned),
            ]
        )
        if args.release:
            run_checked([str(zipalign), "-c", "-P", "16", "4", str(signed)])
            certs = run_checked([str(java), "-jar", str(apksigner), "verify", "--print-certs", str(signed)])
            signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)$", certs, re.MULTILINE)
            if signers != [UPDATE_SIGNER]:
                raise SystemExit("APK signing certificate does not match the Spotishit update key")
        signed.replace(output_apk)
        output_apk.with_suffix(".apk.idsig").unlink(missing_ok=True)

    if direct_dex is not None:
        print(f"Injected {direct_dex.name} as {target_dex} -> {output_apk}")
    else:
        print(f"Aligned and signed -> {output_apk}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
