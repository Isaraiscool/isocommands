"""Makes a copy of the built jar that also has /i orbital nuke. Usage: python tools/nuke_copy.py IN.jar OUT.jar

The code is the same in both. This only sets the switch in fabric.mod.json that Orbital looks for, so the copy
keeps the nuke when it updates itself.
"""
import json
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as old, zipfile.ZipFile(sys.argv[2], "w", zipfile.ZIP_DEFLATED) as new:
    for entry in old.infolist():
        data = old.read(entry)
        if entry.filename == "fabric.mod.json":
            mod = json.loads(data)
            mod["name"] += " + Nuke"
            mod["custom"] = {"isocommands:nuke": True}
            data = json.dumps(mod, indent="\t").encode()
        new.writestr(entry, data)
