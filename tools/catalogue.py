#!/usr/bin/env python3
"""Writes catalogue.json from the extensions' own files and the built jars.

    python3 -I tools/catalogue.py SERIAL

SERIAL is the catalogue's serial number; it must be higher than the last one published.
Every extension listed needs its jar in dist/. The catalogue is signed afterwards, by the
project, with its release key.
"""
import hashlib, json, pathlib, sys

REPO = "https://github.com/osert-org/osert-extensions"
root = pathlib.Path(__file__).resolve().parent.parent
serial = int(sys.argv[1])
entries = []
for folder in sorted((root / "extensions").iterdir()):
    meta = json.loads((folder / "extension.json").read_text(encoding="utf-8"))
    if meta["id"] != folder.name:
        sys.exit(f"{folder.name}: the id in extension.json is {meta['id']}")
    name = f"{meta['id']}-{meta['version']}"
    jar = root / "dist" / f"{name}.jar"
    if not jar.is_file():
        sys.exit(f"{jar} is not built")
    data = jar.read_bytes()
    entries.append({
        "id": meta["id"], "name": meta["name"], "authors": meta["authors"], "description": meta["description"],
        "version": meta["version"], "licence": meta["licence"], "updated": meta["updated"],
        "url": f"{REPO}/releases/download/{name}/{name}.jar",
        "sha256": hashlib.sha256(data).hexdigest(), "size": len(data),
        "source": f"{REPO}/tree/main/extensions/{meta['id']}",
    })
out = {"store": "osert-extensions", "serial": serial, "extensions": entries}
(root / "catalogue.json").write_text(json.dumps(out, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
print(f"catalogue.json: serial {serial}, {len(entries)} extension(s)")
