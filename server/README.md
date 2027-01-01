# Installing mods from a list

`server.py` starts the server, installs the mods in [`mods.txt`](mods.txt) from Modrinth, and restarts the server when that list changes. For Linux. Needs Python 3, which Ubuntu already has.

## Setup
1. Back up the world.
2. In the server folder: `curl -O https://raw.githubusercontent.com/Isaraiscool/isocommands/main/server/server.py`
3. Stop the server, then put `python3 server.py` in front of the normal start command, for example:
   `python3 server.py java -Xmx4G -jar fabric-server-launch.jar nogui`
   or `python3 server.py ./start.sh`. If `start.sh` restarts the server in a loop, take the loop out first.

To go back, use the old start command again. Mods it installed stay in `mods`.

## What it does
- **Whoever can edit `mods.txt` decides which mods run on this server.** Only mods on Modrinth can be added, and every download is checked against Modrinth's checksum.
- It looks at the list every 5 minutes. When it changes, it says so in chat, waits 30 seconds and restarts. Set `MODS_WARN_SECONDS=0` for no chat message.
- Every start also gets the newest version of each listed mod for the server's Minecraft version.
- If the server doesn't start with the new mods, the old ones go back and it starts again.
- It never touches mods it didn't install. If you already have a mod that is on the list, yours stays.
- Mods that every player would need are skipped, since nobody could join.
- It starts the server again after a crash, up to 3 times in a row. `/stop` stops it for good.

**Taking a mod off the list can delete things from the world** if that mod added blocks or items. Undoing a failed start doesn't restore the world, so keep normal backups.
