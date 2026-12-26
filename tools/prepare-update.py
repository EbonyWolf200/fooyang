#!/usr/bin/env python3
"""Prepare an update manifest and tested artifact for manual publication only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

PACKAGE = "org.fooyin.mobile.unofficial"
TAG = re.compile(r"[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9][A-Za-z0-9.-]{0,31})?")
VERSION = re.compile(r"package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'")
SIGNER = re.compile(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$", re.M)

def run(tool, *args):
    return subprocess.run([str(tool), *map(str, args)], check=True, text=True, capture_output=True).stdout

def identity(tools, apk):
    badging = VERSION.search(run(tools / "aapt2", "dump", "badging", apk))
    if not badging or badging[1] != PACKAGE or not TAG.fullmatch(badging[3]):
        raise ValueError("Unexpected package ID or invalid APK version name")
    signer = SIGNER.findall(run(tools / "apksigner", "verify", "--print-certs", apk))
    if len(signer) != 1:
        raise ValueError("Expected exactly one verified APK signing certificate")
    return int(badging[2]), badging[3], signer[0].lower()

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--previous", type=Path, required=True, help="APK from the last trusted release")
    p.add_argument("--candidate", type=Path, required=True, help="Signed and device-tested update")
    p.add_argument("--android-build-tools", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True, help="New local directory for the two release assets")
    p.add_argument("--reviewed", action="store_true",
                   help="Confirm you reviewed the code and smoke-tested this signed APK")
    args = p.parse_args()
    if not args.reviewed:
        p.error("review and device smoke-test the signed candidate first; then pass --reviewed")
    if args.output.exists() or args.output.is_symlink():
        p.error("the output directory must not exist")
    try:
        previous = args.previous.resolve(strict=True)
        candidate = args.candidate.resolve(strict=True)
        tools = args.android_build_tools.resolve(strict=True)
        parent = args.output.parent.resolve(strict=True)
        with tempfile.TemporaryDirectory(prefix=".fooyin-release-", dir=parent) as work:
            stage = Path(work) / "assets"
            stage.mkdir()
            copied = stage / "candidate.apk"
            shutil.copyfile(candidate, copied)
            old_code, _, old_signer = identity(tools, previous)
            new_code, new_version, new_signer = identity(tools, copied)
            if new_code <= old_code or new_code > 2100000000:
                raise ValueError("Candidate versionCode must be valid and greater than the previous build")
            if new_signer != old_signer:
                raise ValueError("Candidate certificate differs from the previous APK")
            browser_name = f"fooyin-mobile-v{new_version}.apk"
            apk = stage / browser_name
            copied.rename(apk)
            with apk.open("rb") as f:
                digest = hashlib.file_digest(f, "sha256").hexdigest()
            manifest = {"packageName": PACKAGE, "versionCode": new_code, "versionName": new_version,
                        "apk": browser_name, "sha256": digest, "sizeBytes": apk.stat().st_size}
            (stage / "fooyin-mobile-update.json").write_text(json.dumps(manifest, indent=2) + "\n",
                                                            encoding="utf-8")
            if args.output.exists() or args.output.is_symlink():
                raise ValueError("Output appeared while constructing release")
            os.rename(stage, args.output)
    except (OSError, ValueError, subprocess.CalledProcessError) as e:
        p.exit(2, f"Release preparation failed: {e}\n")
    print(f"Prepared {new_version} in {args.output}. Nothing was published.")

if __name__ == "__main__":
    main()
