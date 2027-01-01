#!/usr/bin/env python3
"""Starts a Fabric server and keeps the mods from an online list installed.

Put it in the server folder, and put it in front of the normal start command:
    python3 server.py java -Xmx4G -jar fabric-server-launch.jar nogui

When the list changes it downloads the mods from Modrinth, restarts the server, and puts the old
mods back if the server doesn't start. It only touches files it installed itself.
"""
import hashlib
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

LIST_URL = os.environ.get("MODS_URL", "https://raw.githubusercontent.com/Isaraiscool/isocommands/main/server/mods.txt")
GAME = os.environ.get("MODS_GAME", "26.3")
CHECK_SECONDS = int(os.environ.get("MODS_CHECK_SECONDS", "300"))
WARN_SECONDS = int(os.environ.get("MODS_WARN_SECONDS", "30"))  # 0 = restart without a chat warning
START_SECONDS = int(os.environ.get("MODS_START_SECONDS", "600"))
MAX_BYTES = 200 << 20

MODS = Path("mods")
DATA = Path(".server-mods")
STAGING = DATA / "new"
BACKUP = DATA / "old"
STATE = DATA / "state.json"


def log(text):
    print(f"[server.py] {text}", flush=True)


def fetch(url, limit=10 << 20):
    request = urllib.request.Request(url, headers={"User-Agent": "fabric-server-mod-updater"})
    with urllib.request.urlopen(request, timeout=60) as response:
        data = response.read(limit + 1)
    if len(data) > limit:
        raise OSError("file too big")
    return data


def modrinth(path, **query):
    url = "https://api.modrinth.com/v2/" + path
    if query:
        url += "?" + urllib.parse.urlencode({key: json.dumps(value) for key, value in query.items()})
    return json.loads(fetch(url))


def read_list():
    names = []
    for line in fetch(LIST_URL, 100_000).decode("utf-8").splitlines():
        line = line.split("#")[0].strip()
        if not line:
            continue
        if not re.fullmatch(r"[\w!@$()`.+,\"'-]{2,64}", line):
            raise ValueError(f"not a mod name: {line[:40]!r}")
        names.append(line)
    return sorted(set(names))


def load_state():
    try:
        return json.loads(STATE.read_text())
    except FileNotFoundError:
        return {"list": [], "files": {}, "failed": []}


def save_state(state):
    DATA.mkdir(exist_ok=True)
    temporary = STATE.with_suffix(".tmp")
    temporary.write_text(json.dumps(state, indent=1))
    temporary.replace(STATE)


def mod_id(jar):
    try:
        with zipfile.ZipFile(jar) as archive:
            return json.loads(archive.read("fabric.mod.json"), strict=False)["id"]
    except (OSError, KeyError, ValueError, zipfile.BadZipFile):
        return None


def resolve(names):
    """Returns {project id: file} for the mods and everything they require."""
    found, queue = {}, [(name, name) for name in names]
    while queue:
        name, reason = queue.pop(0)
        try:
            project = modrinth("project/" + urllib.parse.quote(name, safe=""))
        except urllib.error.HTTPError as error:
            if error.code != 404:
                raise
            log(f"Skipping {reason}: there is no mod called {name} on Modrinth")
            continue
        if project["id"] in found:
            continue
        if project.get("server_side") == "unsupported":
            log(f"Skipping {reason}: {project['slug']} doesn't run on servers")
            continue
        if project.get("client_side") == "required":
            log(f"Skipping {reason}: every player would have to install {project['slug']} to join")
            continue
        versions = modrinth(f"project/{project['id']}/version", loaders=["fabric"], game_versions=[GAME])
        if not versions:
            log(f"Skipping {reason}: {project['slug']} has no Fabric {GAME} version")
            continue
        versions.sort(key=lambda v: (v["version_type"] == "release", v["date_published"]), reverse=True)
        files = versions[0]["files"]
        chosen = next((f for f in files if f["primary"]), files[0])
        found[project["id"]] = chosen
        for needed in versions[0]["dependencies"]:
            if needed["dependency_type"] == "required" and needed.get("project_id"):
                queue.append((needed["project_id"], reason))
    return found


def download(names, state):
    """Puts the wanted jars in STAGING and returns {file name: sha512}."""
    shutil.rmtree(STAGING, ignore_errors=True)
    STAGING.mkdir(parents=True)
    own = {mod_id(jar): jar.name for jar in MODS.glob("*.jar") if jar.name not in state["files"]}
    wanted = {}
    for file in resolve(names).values():
        name, sha = file["filename"], file["hashes"]["sha512"]
        if not re.fullmatch(r"[^/\\\x00]+\.jar", name) or name.startswith("."):
            raise ValueError(f"bad file name {name!r}")
        host = urllib.parse.urlparse(file["url"])
        if host.scheme != "https" or host.hostname != "cdn.modrinth.com":
            raise ValueError(f"unexpected download address for {name}")
        target = STAGING / name
        if state["files"].get(name) == sha and (MODS / name).exists():
            shutil.copy2(MODS / name, target)
        else:
            target.write_bytes(fetch(file["url"], MAX_BYTES))
        if hashlib.sha512(target.read_bytes()).hexdigest() != sha:
            raise ValueError(f"{name} doesn't match Modrinth's checksum")
        already = own.get(mod_id(target))
        if already or (name not in state["files"] and (MODS / name).exists()):
            target.unlink()  # the owner's own copy wins
            continue
        wanted[name] = sha
    return wanted


def install(names, wanted, state):
    """Swaps the jars. Only while the server is stopped."""
    shutil.rmtree(BACKUP, ignore_errors=True)
    BACKUP.mkdir(parents=True)
    # Written first, so a power cut halfway can be undone at the next start.
    state["undo"] = {"files": state["files"], "list": state["list"], "new": wanted, "wanted_list": names}
    save_state(state)
    for name in state["files"]:
        if (MODS / name).exists():
            shutil.copy2(MODS / name, BACKUP / name)
    for name in wanted:
        shutil.copy2(STAGING / name, MODS / name)
    for name in state["files"]:
        if name not in wanted:
            (MODS / name).unlink(missing_ok=True)
    state["files"] = wanted
    save_state(state)


def roll_back(state):
    undo = state.pop("undo")
    for name in undo["new"]:
        if name not in undo["files"]:
            (MODS / name).unlink(missing_ok=True)
    for name in undo["files"]:
        if (BACKUP / name).exists():
            shutil.copy2(BACKUP / name, MODS / name)
    state["failed"], state["failed_list"] = sorted(undo["new"].values()), undo["wanted_list"]
    state["files"], state["list"] = undo["files"], undo["list"]
    save_state(state)


class Server:
    def __init__(self, command):
        self.ready = threading.Event()
        self.process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace",
                                        bufsize=1, start_new_session=True)
        self.reader = threading.Thread(target=self._read, daemon=True)
        self.reader.start()

    def _read(self):
        for line in self.process.stdout:
            sys.stdout.write(line)
            sys.stdout.flush()
            if re.search(r"Done \([\d.,]+s\)!", line):
                self.ready.set()

    def send(self, text):
        try:
            self.process.stdin.write(text + "\n")
            self.process.stdin.flush()
        except (OSError, ValueError):
            pass  # it has already stopped

    def running(self):
        return self.process.poll() is None

    def wait_ready(self):
        deadline = time.monotonic() + START_SECONDS
        while time.monotonic() < deadline and self.running() and not stopping.is_set():
            if self.ready.wait(0.5):
                # Some mods crash right after the start.
                end = time.monotonic() + 10
                while time.monotonic() < end and self.running():
                    time.sleep(0.5)
                return self.running()
        return False

    def stop(self):
        self.send("stop")
        for ask, seconds in ((None, 300), (signal.SIGTERM, 60), (signal.SIGKILL, None)):
            if ask and self.running():
                log("The server is not stopping, forcing it")
                os.killpg(self.process.pid, ask)
            try:
                return self.process.wait(seconds)
            except subprocess.TimeoutExpired:
                continue


stopping = threading.Event()
current = None
last_error = None


def forward_keyboard():
    for line in sys.stdin:
        if current:
            current.send(line.rstrip("\n"))


def prepare(state):
    """Downloads the newest mods. Returns what to install, or None if nothing changes."""
    global last_error
    try:
        names = read_list()
        wanted = download(names, state)
    except Exception as error:  # no internet must never stop the server from starting
        if str(error) != last_error:
            log(f"Couldn't check the mod list: {error}")
        last_error = str(error)
        return None
    if wanted == state["files"]:
        if names != state["list"]:
            state["list"] = names
            save_state(state)
        return None
    if sorted(wanted.values()) == state["failed"]:
        return None
    return names, wanted


def main(command):
    global current
    MODS.mkdir(exist_ok=True)
    state = load_state()
    if "undo" in state:
        log("The last mod change didn't finish, undoing it")
        roll_back(state)
    for sign in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sign, lambda *_: stopping.set())
    threading.Thread(target=forward_keyboard, daemon=True).start()

    crashes = 0
    change = prepare(state)
    while not stopping.is_set():
        if change:
            names, wanted = change
            log("Installing mods: " + (", ".join(sorted(wanted)) or "none"))
            install(names, wanted, state)
        current = Server(command)
        started = time.monotonic()
        if change:
            good = current.wait_ready()
            if stopping.is_set():
                current.stop()
                return 0
            if not good:
                log("The server didn't start with these mods, putting the old ones back")
                if current.running():
                    current.stop()
                roll_back(state)
                change = None
                continue
            state.pop("undo")
            state["list"], state["failed"], state["failed_list"] = names, [], None
            save_state(state)
            log("The new mods work")
        change = None

        next_check = time.monotonic() + CHECK_SECONDS
        while current.running() and not stopping.is_set():
            time.sleep(0.5)
            if time.monotonic() < next_check:
                continue
            next_check = time.monotonic() + CHECK_SECONDS
            try:
                if read_list() in (state["list"], state.get("failed_list")):
                    continue
            except Exception:
                continue  # try again next time
            change = prepare(state)
            if change:
                log("The mod list changed, restarting")
                if WARN_SECONDS:
                    current.send(f"say Restarting in {WARN_SECONDS} seconds to update mods")
                    stopping.wait(WARN_SECONDS)
                break

        if stopping.is_set():
            current.stop()
            return 0
        if change:
            current.stop()
            continue
        code = current.process.wait()
        if code == 0:
            return 0  # someone used /stop
        crashes = crashes + 1 if time.monotonic() - started < 600 else 1
        if crashes > 3:
            log("The server keeps crashing, giving up")
            return code
        log("The server crashed, starting it again")
        stopping.wait(10)
    return 0


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1:]))
