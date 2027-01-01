"""Runs the built jar in a real Fabric server on Linux and changes the mod list under it.

python3 tools/test_linux.py JAVA FOLDER PART     PART is modrinth, github or killgear, FOLDER holds launcher.jar, killgear.jar (only for that part), fabric-api.jar, gametest.jar, keepopen.jar, isocommands.jar
Uses Minecraft's own test mode, which opens a temporary world.
"""
import functools
import http.server
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

java, parts, part = sys.argv[1], Path(sys.argv[2]), sys.argv[3]


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


class Run:
    def __init__(self, folder):
        self.text = self.all = ""
        self.process = subprocess.Popen(["sh", "./start.sh"], cwd=folder, text=True, start_new_session=True,
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        threading.Thread(target=self.read, daemon=True).start()

    def read(self):
        for line in self.process.stdout:
            self.text += line
            self.all += line

    def wait(self, what, seconds=90):
        end = time.time() + seconds
        while what not in self.text:
            if time.time() > end:
                print(self.all[-6000:])
                os.killpg(self.process.pid, signal.SIGKILL)
                sys.exit(f"FAILED {part} waiting for {what!r}")
            time.sleep(0.1)
        before, self.text = self.text.split(what, 1)
        return before


def ok(condition, what):
    if not condition:
        print(run.all[-6000:])
        os.killpg(run.process.pid, signal.SIGKILL)
        sys.exit(f"FAILED {part}: " + what)
    print(f"OK {part} ({time.time() - begin:.0f}s): {what}", flush=True)


begin = time.time()
with tempfile.TemporaryDirectory() as root:
    web, game = Path(root, "web"), Path(root, "game")
    web.mkdir(), (game / "mods").mkdir(parents=True)
    for name in ("fabric-api", "gametest", "keepopen", "isocommands"):
        shutil.copy(parts / f"{name}.jar", game / "mods")
    if part == "killgear":
        shutil.copy(parts / "killgear.jar", game / "mods")
    shutil.copy(parts / "launcher.jar", game)
    site = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(Quiet, directory=web))
    threading.Thread(target=site.serve_forever, daemon=True).start()
    (game / "start.sh").write_text(f"""{java} -Xms1G -Xmx2G -XX:+AlwaysPreTouch -Dfabric-api.gametest=true \\
  -Disocommands.modList=http://127.0.0.1:{site.server_port}/mods.txt -Disocommands.modCheckSeconds=2 "-Dwith.space=a b" -jar launcher.jar nogui
echo "SCRIPT SAW EXIT $?"
""")
    mods = lambda: sorted(p.name.lower() for p in (game / "mods").iterdir())
    has = lambda name: any(name in m for m in mods())
    change = lambda text: (web / "mods.txt").write_text(text)
    change("")

    def processes():
        found = {}
        for p in Path("/proc").iterdir():
            try:
                if p.name.isdigit() and os.getsid(int(p.name)) == run.process.pid and "java" in (p / "cmdline").read_text():
                    rss = int((p / "status").read_text().split("VmRSS:")[1].split()[0]) // 1024
                    found["supervisor" if "dev.isocommands.Supervisor" in (p / "cmdline").read_text() else "server"] = (int(p.name), rss)
            except (OSError, IndexError):
                pass
        return found

    run = Run(game)
    run.wait("SERVER OPEN", 110)
    if part == "modrinth":
        ok(set(processes()) == {"supervisor", "server"} and "can't be installed here" not in run.all, "the jar starts its helper by itself from a normal start script")
        memory = processes()["supervisor"][1]
        ok(memory < 120, f"the helper uses {memory} MB although the server preloads 1 GB")
        config = (game / "config/isocommands.json").read_text()
        ok('"username": "Isaraiscool"' in config, "the username is filled in")
        change("# comment\nchunky\n")
        run.wait("Restarting with these mods"), run.wait("SERVER OPEN")
        ok(has("chunky") and "chunky" in run.all.split("LOADED")[-1] and len([m for m in mods() if "fabric-api" in m]) == 1, "Chunky installs, restarts and really loads, and the own Fabric API stays")
        (game / "crash-with").write_text("lithium")
        change("chunky\nlithium\nsodium\nfarmers-delight-refabricated\nno-such-mod-xyz123\n")
        text = run.wait("putting the old ones back")
        ok(all(p in text for p in ("doesn't run on servers", "every player would have to", "no mod called")), "typos and mods players would need are skipped")
        run.wait("SERVER OPEN")
        ok(has("chunky") and not has("lithium"), "a mod that crashes the server is taken out and the server comes back")
        (game / "saved").unlink(missing_ok=True)
        os.kill(processes()["supervisor"][0], signal.SIGTERM)
        run.wait("SCRIPT SAW EXIT")
        ok(not processes() and (game / "saved").exists(), "stopping it from outside waits until the server has saved")
        (game / "config/isocommands.json").write_text(config.replace('"installMods": true', '"installMods": false'))
        run = Run(game)
        run.wait("SERVER OPEN")
        ok(set(processes()) == {"server"}, "installMods false turns it off")
    elif part == "killgear":
        commands = run.all.split("COMMANDS [")[-1].split("]")[0].split(", ")
        ok("i" in commands and "v" in commands and set(processes()) == {"supervisor", "server"}, "both mods load together and keep their own commands")
        (game / "killgear-restart").touch()
        run.wait("LOADED"), run.wait("SERVER OPEN")
        ok(set(processes()) == {"supervisor", "server"} and "SCRIPT SAW EXIT" not in run.all, "Kill Gear can restart the server under the helper")
        change("chunky\n")
        run.wait("Restarting with these mods"), run.wait("SERVER OPEN")
        ok(has("chunky") and has("killgear"), "the mod list still works after that, and Kill Gear is left alone")
        os.kill(processes()["supervisor"][0], signal.SIGTERM)
        run.wait("SCRIPT SAW EXIT")
        (game / "mods/isocommands.jar").rename(game / "isocommands.jar")
        run = Run(game)
        run.wait("SCRIPT SAW EXIT")
        ok("SERVER OPEN" not in run.all and "isocommands" in run.all, "Kill Gear refuses to start without this mod")
    else:
        good = "github:CaffeineMC/lithium@mc26.3-0.26.6\n"
        change(good + "github:CaffeineMC/lithium@no-such-release\n")
        text = run.wait("Restarting with these mods")
        ok("no such public release" in text, "a wrong GitHub release is skipped")
        run.wait("SERVER OPEN")
        ok([m for m in mods() if "lithium" in m] == ["lithium-fabric-0.26.6+mc26.3.jar"] and "lithium" in run.all.split("LOADED")[-1], "a GitHub release installs, with the Fabric jar picked out of several")
        time.sleep(16)
        ok("Restarting" not in run.text and not (game / "config/isocommands/mods/undo.txt").exists(), "then it stays up")
        change(good + "github:gnembon/fabric-carpet@v26.4.1\n")
        run.wait("putting the old ones back"), run.wait("SERVER OPEN")
        ok(has("lithium") and not has("carpet"), "a real mod for another Minecraft version is taken out and the server comes back")
        time.sleep(18)
        ok("Restarting" not in run.text, "the broken list isn't tried again")
        change("chunky\n")
        run.wait("Restarting with these mods"), run.wait("SERVER OPEN")
        ok(has("chunky") and not has("lithium"), "changing the list swaps the mods")
    os.killpg(run.process.pid, signal.SIGKILL)
print("ALL OK", part)
