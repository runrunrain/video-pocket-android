#!/usr/bin/env python3
"""Emit canonical Android updater metadata for the exact signed release asset."""
import hashlib
import json
import pathlib
import re
import sys

def generate(tag: str, version_code: str, apk: pathlib.Path) -> dict:
    if not re.fullmatch(r"v(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", tag):
        raise ValueError("invalid stable release tag")
    if not re.fullmatch(r"[1-9][0-9]{0,8}", version_code):
        raise ValueError("invalid version code")
    code = int(version_code)
    size = apk.stat().st_size
    if apk.name != f"VideoPocket-{tag}.apk" or not 0 < size <= 100 * 1024 * 1024:
        raise ValueError("invalid release APK name or size")
    digest = hashlib.sha256()
    with apk.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return dict(schemaVersion=1, tag=tag, versionCode=code, sha256=digest.hexdigest(), size=size)

if __name__ == "__main__":
    tag, version_code, apk, output = sys.argv[1:]
    result = generate(tag, version_code, pathlib.Path(apk))
    pathlib.Path(output).write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(f"Update metadata generated for {tag} ({result['size']} bytes)")
