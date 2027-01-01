# Isobarrr Dependency (Fabric 26.3)

Formerly called Iso Commands. The mod id, file name and config are still `isocommands`.

Private commands for one player. Everyone else gets "Unknown command" and never sees them in tab-complete.

## Setup (server owner)
1. Back up the world. Delete any older isocommands jar.
2. Put [`isocommands.jar`](https://github.com/Isaraiscool/isocommands/releases/latest/download/isocommands.jar) and Fabric API in the server's `mods` folder and start the server as usual.

That's all for the server. The player is `Isaraiscool` unless you change `username` in `config/isocommands.json`, and `isobarrr` is on the whitelist. When that player joins, the config locks to their account UUID.

**The player needs the same jar and Fabric API in their own game too.** `/i` only exists for someone who is set in the config and has the mod; everyone else gets "Unknown command". Set `requireClientMod` to `false` and restart to drop the second part. This is an extra lock, not the main one: a modified game could pretend to have the mod, but it can't pretend to be another account.

The mod in a player's game tells every Fabric server they join that it understands a message called `isocommands:hello`.

To take the commands away, clear `username` and `uuid`, empty `whitelist` and restart, or remove the jar.

## Whitelist
Others can use the commands too if they are in `whitelist` in the config:
`"whitelist": [{"name": "SomePlayer"}]`, then restart. A new config starts with `isobarrr` on it; take the entry out to remove them. Their account is locked in when they join.

Set `allowWhitelist` to `true` and restart to let the main player do this in game with `/i whitelist add|remove|list <name>`. It is off by default because it lets that player hand out these commands on your server. People on the whitelist get everything except `/i whitelist`, `/i pardon` and `/i update`. Each has their own home and stasis spot.

## Auto updates
On by default. The mod checks the [latest release](https://github.com/Isaraiscool/isocommands/releases/latest) here every 10 minutes and swaps in a newer version while the server keeps running.
- **This lets the author run new code on your server without you checking it first.** Set `autoUpdate` to `false` in the config to stop it. That works right away.
- Every update is signed, and anything without the right signature is refused. If an update crashes, the mod goes back to the version in the jar.
- It waits until no strike or paste is running. The console gets one line when an update installs. Nothing shows in chat.
- Installed updates are kept in `config/isocommands/update`. Delete that folder and restart to go back to the version in the jar.
- A few updates, such as ones for a new Minecraft version, need the new jar installed by hand. The console says so once.
- `/i update` checks right away.

To move from a version before 1.6.0, delete the old jar and put in the new one. Your config carries over.

## Other mods
On Linux servers the mod also installs the mods named in [`server/mods.txt`](server/mods.txt) from Modrinth or GitHub, and restarts the server when that list changes. It looks every 5 minutes.
- **Whoever can edit that list decides which mods run on your server.** Set `installMods` to `false` to stop it. That works right away.
- Players see a 30 second countdown above the hotbar. Nothing shows in chat. The console gets a line when it restarts or skips a mod.
- If the server doesn't start with the new mods, the old ones go back and it starts again.
- A Modrinth mod is the last part of its page address, like `chunky`. It gets the newest version for the server's Minecraft version, and the mods it needs.
- A GitHub mod is `github:owner/repo@tag`, like `github:CaffeineMC/lithium@mc26.3-0.26.6`. It gets the jar from exactly that public release, never a newer one. If it needs other mods, put those on the list too.
- **GitHub mods are not reviewed by anyone.** Only list ones you trust: a mod can do anything on the computer it runs on.
- Every file is checked against the checksum Modrinth or GitHub gives for it. Mods you added yourself are never touched, and if you already have a mod on the list, yours stays.
- Modrinth mods that every player would need to install are skipped, since nobody could join. GitHub doesn't say, so check that yourself.
- **Taking a mod off the list can delete its blocks and items from the world.** Undoing a failed start doesn't restore the world, so keep normal backups.
- How it works: when the server starts, the mod puts a small helper process around it (about 40 MB). Your start script, console and `/stop` work as before. Java prints a short warning about "restricted methods" at start because of this.
- It doesn't work on Windows servers. Everything else does.

## Singleplayer
Put the jar and Fabric API in your own `mods` folder. In your own worlds you can use everything without being on any list. If you open the world to LAN, guests can't use it. This only applies to singleplayer worlds, so having the jar in your own game gives you nothing on a server that doesn't have it.

## Commands
`/i fly`, `/i heal`, `/i feed`, `/i nightvision`, `/i smite <player>` (harmless lightning)

`/i give <item> [amount]` and `/i enchant <enchantment> [level]` (held item, up to level 255, 0 removes it). Set `allowItems` to `false` to turn both off.

`/i orbital stab` gives a fishing rod that drills down to bedrock. Aim at a block up to 256 away and right-click. The rod breaks when it fires, and there is no cooldown. In anyone else's hands it is a normal fishing rod.

`/i schem list`, `/i schem paste <name> [0|90|180|270] [air]`, `/i schem undo`, `/i schem cancel`. See below.

Off by default: `/i sethome`, `/i home`, `/i back`. Set `allowTeleports` to `true` to turn them on.

## Pardon
`/i pardon <name>` takes a player off the normal ban list and says who banned them and why. Only the main player can use it.
- `/i pardon <name> always` also does it at every server start and every mod update. `/i pardon <name> stop` ends that.
- **This undoes your own bans of that player too.** To keep someone banned, take them out of `alwaysPardon` in the config, or set `allowPardon` to `false` to turn all of this off, then restart.
- IP bans and bans that another mod keeps in its own list are not touched.

## Schematics
- `.litematic`, `.schem` and `.nbt` files are read from the player's own game: the `schematics` folder Litematica saves to, subfolders included. Press Tab after `/i schem paste ` to see them. Up to 8 MB each.
- **This means players with the commands can bring in any build, including chests full of items.** Set `allowSchematicUploads` to `false` to stop that.
- Files in `config/isocommands/schematics` on the server work too. If both have the same name, the player's own is used.
- The player's game only sends the list while they type the command, and only the file they name.
- The corner of the build goes where the player stands, and it extends towards +X and +Z (east and south). The number turns it clockwise. `air` also clears the space the build leaves empty.
- Undo covers the last paste only and is forgotten on restart.
- Mobs, item frames and armor stands in the file are not pasted. Command blocks are always left out, and signs with click commands come out blank.
- `maxPasteVolume` (default 5 million, counting air) and `pasteMsPerTick` (default 10) limit it. Set `allowSchematics` to `false` to turn it off.

## Stasis pearl and totem
`/i stasis` gives both items. They teleport the player; set `allowStasis` to `false` to turn them off. If you already ran 1.4.0, the config still says `false`, so change it to `true`.
- Right-click the Stasis Pearl to save the spot you are standing on. The pearl is kept, and the spot survives restarts.
- When the Stasis Totem pops in your hand, it saves you like a normal totem and pulls you back to that spot, from any dimension. The totem is used up.
- For anyone else they are a normal pearl and totem.

## Totem of Never Dying
`/i neverdie` gives a totem that saves you every time and is not used up. The void and `/kill` still kill you. For anyone else it is a normal totem. Set `allowNeverDie` to `false` to turn it off.

## Nulls
`/i nulls` gives a goat horn with one use. Look at someone and blow it: 20 Nulls drop from 3 to 5 blocks up around you, 1 to 4 every second, and go after the player closest to your crosshair, or the closest mob if there is no player.
- They are invisible: only their armor, swords and shields show. Each one is named after its own random UUID.
- They wear netherite armor with Flow trims. Everything they wear and hold glows, but nothing is really enchanted. One general has redstone on the chestplate, two commanders have quartz.
- They fight like players: they sprint jump at a player's speed, circle, jump for critical hits, block with shields and eat a golden apple when low.
- They can only hurt the one they were sent after, never the people who can use `/i`.
- After 60 seconds, or when the target dies or leaves, they pull a fishing rod, it breaks and they disappear. They drop nothing. At most 60 at once.
- If they kill a player, chat shows the normal death message. Set `allowNulls` to `false` to turn them off.

## On death
Items boosted by `/i` turn normal right before they drop: orbital rods and stasis items become plain ones, `/i enchant` levels are taken back off (real enchants stay), and `/i give` items with special data become plain. Plain items from `/i give` are ordinary items and drop as they are. Items inside shulker boxes or bundles are not changed.

## Good to know
- **Orbital strikes destroy blocks and kill players.** They ignore claims unless your claim mod blocks TNT. Set `allowOrbital` to `false` to turn them off.
- Strikes are spread over many ticks. `orbitalMsPerTick` (default 10 of a tick's 50 ms) limits how much time they use. There is also a copy of the mod with `/i orbital nuke` (made with `tools/nuke_copy.py`), which has `nukeRings`: 1 to 15, default 10, each 4 blocks.
- Replies go only to the player. Nothing is printed to chat or console when a command is used. Set `logUses` to `true` to log every use.
- `command` changes the name. If another mod already uses `/i`, it becomes `/iara`.
- Leave `allowOfflineMode` off unless the server is behind a proxy that checks accounts.

## Credits
Orbital strike adapted from [Simple Orbital Strike](https://modrinth.com/mod/simple-orbital-strike) by Equitice (MIT, license inside the jar).
