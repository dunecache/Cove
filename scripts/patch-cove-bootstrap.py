#!/usr/bin/env python3
"""Patch a stock Termux bootstrap zip for the Cove (com.cove) prefix.

Rewrites every baked-in filesystem occurrence of
/data/data/com.termux (covers files/, cache/, and the bare prefix
embedded in termux-exec) to /data/data/com.cove:
  - text entries: plain replacement (length may shrink)
  - binary entries: length-preserving replacement padded with NULs
    so ELF string offsets stay valid

Usage:
  patch-cove-bootstrap.py <stock-zip> <out-zip> [--sha256 HEX]

Exits non-zero (and deletes the output) if the input hash mismatches
or any entry still references the old prefix after patching.
On success, prints the output zip's SHA-256.
"""
import argparse
import hashlib
import sys
import zipfile
from pathlib import Path

OLD_BYTES = b"/data/data/com.termux"
NEW_BYTES = b"/data/data/com.cove"


def sha256_of(path):
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def patch_entry(data):
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        # Length-preserving: "/./" keeps following path suffixes attached
        # to the same C string (NUL padding would truncate them).
        data = data.replace(b"/data/data/com.termux/", b"/data/data/com.cove/./")
        return data.replace(b"/data/data/com.termux\x00", b"/data/data/com.cove/.\x00")
    if OLD_BYTES.decode() in text:
        return text.replace(OLD_BYTES.decode(), NEW_BYTES.decode()).encode()
    return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stock_zip")
    parser.add_argument("out_zip")
    parser.add_argument("--sha256", help="expected SHA-256 of the stock zip")
    args = parser.parse_args()

    src = Path(args.stock_zip)
    dst = Path(args.out_zip)
    if not src.is_file():
        print(f"error: stock zip not found: {src}", file=sys.stderr)
        return 1

    if args.sha256 and sha256_of(src) != args.sha256.lower():
        print("error: input SHA-256 mismatch, refusing to patch", file=sys.stderr)
        return 1

    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w") as zout:
        for info in zin.infolist():
            new_info = zipfile.ZipInfo(info.filename, info.date_time)
            new_info.compress_type = info.compress_type
            new_info.external_attr = info.external_attr
            new_info.create_system = info.create_system
            zout.writestr(new_info, patch_entry(zin.read(info.filename)))

    # Residual scan: nothing may still reference the old prefix.
    leftovers = []
    with zipfile.ZipFile(dst) as zout:
        for name in zout.namelist():
            if OLD_BYTES in zout.read(name):
                leftovers.append(name)
    if leftovers:
        dst.unlink()
        print("error: old prefix remains in entries: " + ", ".join(leftovers),
              file=sys.stderr)
        return 1

    print(sha256_of(dst))
    return 0


if __name__ == "__main__":
    sys.exit(main())
