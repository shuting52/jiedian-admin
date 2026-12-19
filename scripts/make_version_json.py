#!/usr/bin/env python3
"""Generate version.json for the in-app updater.

Usage: make_version_json.py <apk> <versionCode> <versionName> <tag> <notes-file> <out>
The apkUrl points at this release's direct asset link; the app fetches
releases/latest/download/version.json, so every release MUST upload both
jiedian-admin.apk and version.json or old versions cannot detect it.
"""
import hashlib
import json
import sys
from pathlib import Path

apk, code, name, tag, notes, out = sys.argv[1:7]
data = Path(apk).read_bytes()
manifest = {
    "versionCode": int(code),
    "versionName": name,
    "apkUrl": f"https://github.com/shuting52/jiedian-admin/releases/download/{tag}/jiedian-admin.apk",
    "size": len(data),
    "sha256": hashlib.sha256(data).hexdigest(),
    "changelog": Path(notes).read_text(encoding="utf-8").strip(),
}
Path(out).write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(json.dumps(manifest, ensure_ascii=False))
