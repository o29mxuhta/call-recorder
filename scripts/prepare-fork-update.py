#!/usr/bin/env python3
"""Prepare local release assets from a signed APK. Does not publish anything."""
import argparse
import hashlib
import json
import re
import shutil
import subprocess
from pathlib import Path

PACKAGE = "io.github.joroizin.callrecorder"
SIGNER = "53ee8243abbaa9618581e7b8ceb39bb51cfe7c3f99f43b217af257f05e29004a"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--previous-code", type=int, required=True,
                        help="Highest verified code already published (4 before the bridge)")
    parser.add_argument("--output", type=Path, required=True, help="New, empty output directory")
    args = parser.parse_args()
    size = args.apk.stat().st_size
    if not 1 <= size <= 50 * 1024 * 1024:
        parser.error("APK exceeds the update channel size limit")
    digest = hashlib.sha256()
    with args.apk.open("rb") as apk:
        for chunk in iter(lambda: apk.read(1024 * 1024), b""):
            digest.update(chunk)
    verified = subprocess.check_output([args.build_tools / "apksigner", "verify", "--verbose", "--print-certs", args.apk], text=True)
    signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$", verified, re.M)
    if [cert.lower() for cert in signers] != [SIGNER]:
        parser.error("APK is not signed by the fixed fork signer")
    badging = subprocess.check_output([args.build_tools / "aapt2", "dump", "badging", args.apk], text=True)
    identity = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    if not identity or identity[1] != PACKAGE or not re.fullmatch(r"[0-9][a-zA-Z0-9._-]{0,78}", identity[3]):
        parser.error("APK does not have the expected package or version name")
    code = int(identity[2])
    if not max(5, args.previous_code + 1) <= code <= 2_100_000_000:
        parser.error("APK versionCode must be strictly higher than the prior fork release")
    asset = f"call-recorder-fork-{code}.apk"
    args.output.mkdir(parents=True, exist_ok=False)
    shutil.copyfile(args.apk, args.output / asset)
    (args.output / "call-recorder-fork-update.json").write_text(json.dumps(dict(
        schema=1, packageName=PACKAGE, versionCode=code, versionName=identity[3], asset=asset,
        size=size, sha256=digest.hexdigest(),
    ), sort_keys=True) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
