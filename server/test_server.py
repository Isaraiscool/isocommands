"""Runs server.py against a pretend Minecraft server and the real Modrinth. Linux only: python3 server/test_server.py"""
import functools
import http.server
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
import zipfile
from pathlib import Path

SCRIPT = Path(__file__).with_name("server.py").resolve()
FAKE = '''
import pathlib, sys
names = sorted(p.name.lower() for p in pathlib.Path("mods").glob("*.jar"))
print("STARTING WITH", names, flush=True)
if any(pathlib.Path("break-on").read_text().strip() in n for n in names if pathlib.Path("break-on").read_text().strip()):
    print("Incompatible mods found!", flush=True); sys.exit(1)
print('[Server thread/INFO]: Done (1.234s)! For help, type "help"', flush=True)
for line in sys.stdin:
    print("GOT", line.strip(), flush=True)
    if line.strip() == "stop": sys.exit(0)
    if line.strip() == "crash": sys.exit(7)
'''


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


class Run:
    def __init__(self, folder, url):
        env = dict(os.environ, MODS_URL=url, MODS_CHECK_SECONDS="2", MODS_WARN_SECONDS="1")
        self.text = ""
        self.process = subprocess.Popen([sys.executable, SCRIPT, sys.executable, "-u", "fake.py"], cwd=folder, env=env, text=True,
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        threading.Thread(target=self.read, daemon=True).start()

    def read(self):
        for line in self.process.stdout:
            self.text += line

    def wait(self, what, seconds=40):
        end = time.time() + seconds
        while what not in self.text:
            if time.time() > end:
                sys.exit(f"FAILED waiting for {what!r}:\n{self.text}")
            time.sleep(0.1)
        before, self.text = self.text.split(what, 1)
        return before

    def type(self, text):
        self.process.stdin.write(text + "\n")
        self.process.stdin.flush()


def ok(condition, what):
    if not condition:
        sys.exit("FAILED: " + what)
    print("OK:", what, flush=True)


with tempfile.TemporaryDirectory() as root:
    web, game = Path(root, "web"), Path(root, "game")
    web.mkdir(), (game / "mods").mkdir(parents=True)
    (game / "fake.py").write_text(FAKE)
    (game / "break-on").write_text("")
    with zipfile.ZipFile(game / "mods/my-own-fabric-api.jar", "w") as own:
        own.writestr("fabric.mod.json", json.dumps({"id": "fabric-api"}))
    site = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(Quiet, directory=web))
    threading.Thread(target=site.serve_forever, daemon=True).start()
    url = f"http://127.0.0.1:{site.server_port}/mods.txt"
    mods = lambda: sorted(p.name.lower() for p in (game / "mods").iterdir())
    has = lambda name: any(name in m for m in mods())
    change = lambda text: (web / "mods.txt").write_text(text)

    run = Run(game, url)
    run.wait("Done (")
    ok(mods() == ["my-own-fabric-api.jar"], "starts normally when the list can't be reached")
    change("# comment\nchunky\n")
    run.wait("GOT say Restarting"), run.wait("GOT stop"), run.wait("The new mods work")
    ok(has("chunky") and len(mods()) == 2, "adding Chunky restarts and installs it, and keeps the owner's own Fabric API")
    time.sleep(5)
    ok("STARTING" not in run.text, "no more restarts while the list stays the same")

    (game / "break-on").write_text("ferrite")
    change("chunky\nferrite-core\n")
    run.wait("putting the old ones back"), run.wait("Done (")
    ok(has("chunky") and not has("ferrite"), "a mod that stops the server from starting is taken out again")
    time.sleep(5)
    ok("STARTING" not in run.text, "the broken mod isn't tried over and over")
    (game / "break-on").write_text("")

    change("chunky\nfarmers-delight-refabricated\nsodium\nlithium\nno-such-mod-xyz123\n")
    text = run.wait("The new mods work")
    ok(has("lithium") and not has("farmers") and not has("sodium") and "every player would have to" in text and "no mod called" in text,
       "typos, mods players would need, and mods only for players are skipped")
    run.type("list")
    run.wait("GOT list")
    ok(True, "typing in the console still works")
    run.type("crash")
    run.wait("The server crashed"), run.wait("Done (")
    ok(True, "a crash starts the server again")
    change("lithium\n")
    run.wait("The new mods work")
    ok(not has("chunky") and has("lithium") and has("my-own"), "removing a name removes only that mod")
    run.type("stop")
    ok(run.process.wait(20) == 0, "/stop really stops it")

    state = json.loads((game / ".server-mods/state.json").read_text())
    (game / "mods/half.jar").write_text("x")
    state["undo"] = {"files": state["files"], "list": state["list"], "new": {"half.jar": "0"}, "wanted_list": []}
    (game / ".server-mods/state.json").write_text(json.dumps(state))
    run = Run(game, url)
    run.wait("Done (")
    ok(not has("half") and has("lithium"), "a change cut off by a power cut is undone")
    run.process.terminate()
    run.wait("GOT stop")
    ok(run.process.wait(20) == 0, "shutting the computer down stops the server properly")
print("ALL OK")
