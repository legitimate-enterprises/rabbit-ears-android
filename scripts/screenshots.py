#!/usr/bin/env python3
"""Store screenshots of the debug build, signed in to the demo server as Maya.

    screenshots.py phone|tablet <apk>   the 7 shots into screenshots/<device>/
    screenshots.py tv <apk>             the 8 shots into screenshots/tv/, driven by remote keys
    screenshots.py auto <apk>           the 2 Android Auto shots into screenshots/auto/

phone, tablet and tv run on the Android Virtual Devices PHONE_AVD, TABLET_AVD and
TV_AVD, starting a stopped one and stopping it again after. auto needs a physical phone
with Android Auto's head unit server running, and is skipped without one.

Every step finds what it taps (on tv, focuses) by its text or content description in the
UI tree, and fails when a screen lacks what the shot must show or shows an error.
Demo state is left as found: Maya's Sprite Fright position at 2:48, every
Watch Together this run opened ended, nothing playing.

    ADB, ANDROID, DHU      adb, the Android CLI's command line, the head unit
    SCREENSHOTS_*          the demo server and its accounts; see .envrc.local.sample
"""

import json
import os
import re
import shlex
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

PACKAGE = "enterprises.legitimate.rabbitears"
REQUIRED = [
    "SCREENSHOTS_SERVER",
    "SCREENSHOTS_EMAIL",
    "SCREENSHOTS_PASSWORD",
    "SCREENSHOTS_GUEST_EMAIL",
    "SCREENSHOTS_GUEST_PASSWORD",
]
SPRITE_FRIGHT_MS = 168_000
SHOTS = [
    "01-home.png",
    "02-movie-details.png",
    "03-player.png",
    "04-now-playing.png",
    "05-whos-watching.png",
    "06-stations.png",
    "07-watch-together.png",
]
# The desktop head unit's default size, which its taps are measured on.
HEAD_UNIT = (800, 480)
# Play's TV screenshots are 16:9.
TV_SIZE = (1920, 1080)
# The Google TV image caps its UI at 1280 px below xhdpi, so the AVD declares 320 dpi: 960x540 dp.
TV_DENSITY = 320
# Text no shot may show.
# Each account's API token, kept so every run reuses one device. Git-ignored with build/.
KEPT = Path("build/screenshots-tokens.json")
ERRORS = re.compile(r"Something went wrong|Not available|Try again|-0:00")


class Failed(Exception):
    pass


def missing_env(env):
    return [name for name in REQUIRED if not env.get(name, "").strip()]


def png_size(path):
    with open(path, "rb") as f:
        head = f.read(24)
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        raise Failed(f"{path} is not a PNG")
    return struct.unpack(">II", head[16:24])


def lit_share(raw):
    """The share of an RGBA `screencap` (no -p) that is not near black, sampled."""
    width, height = struct.unpack("<II", raw[:8])
    if len(raw) < width * height * 4:
        raise Failed(f"screencap gave {len(raw)} bytes for {width}x{height}: {raw[:16].hex()}")
    pixels = memoryview(raw)[len(raw) - width * height * 4 :]
    samples = range(0, width * height, 7)
    lit = sum(1 for i in samples if max(pixels[i * 4 : i * 4 + 3]) > 40)
    return lit / len(samples)


@dataclass
class Node:
    text: str
    desc: str
    cls: str
    clickable: bool
    bounds: tuple  # left, top, right, bottom
    focused: bool = False

    @property
    def center(self):
        left, top, right, bottom = self.bounds
        return (left + right) // 2, (top + bottom) // 2

    @property
    def height(self):
        return self.bounds[3] - self.bounds[1]

    def inside(self, other):
        l, t, r, b = self.bounds
        ol, ot, orr, ob = other
        return l >= ol and t >= ot and r <= orr and b <= ob

    def label(self):
        return self.text or self.desc


def parse_ui(xml):
    nodes = []
    for e in ET.fromstring(xml).iter("node"):
        nums = [int(n) for n in re.findall(r"-?\d+", e.get("bounds", ""))]
        if len(nums) != 4:
            continue
        nodes.append(
            Node(
                e.get("text", ""),
                e.get("content-desc", ""),
                e.get("class", ""),
                e.get("clickable") == "true",
                tuple(nums),
                e.get("focused") == "true",
            )
        )
    return nodes


def find(nodes, pattern):
    """The nodes whose whole text or content description matches pattern."""
    rx = re.compile(pattern)
    return [
        n for n in nodes if (n.text and rx.fullmatch(n.text)) or (n.desc and rx.fullmatch(n.desc))
    ]


def focused_node(nodes):
    """The smallest focused node, the one a remote's center key would press."""
    focused = [n for n in nodes if n.focused]
    return (
        min(focused, key=lambda n: (n.bounds[2] - n.bounds[0]) * (n.bounds[3] - n.bounds[1]))
        if focused
        else None
    )


def focus_label(nodes):
    """The first label on the focused node or inside it; empty when nothing is focused."""
    node = focused_node(nodes)
    return next((n.label() for n in nodes if node and n.label() and n.inside(node.bounds)), "")


def is_focused(nodes, pattern):
    """Whether the focused node is, or holds, a label that wholly matches pattern."""
    node = focused_node(nodes)
    return bool(node) and any(n.inside(node.bounds) for n in find(nodes, pattern))


def dpad_toward(src, dst, stuck=0):
    """The remote key that moves focus from node src toward node dst, either may be None.

    Each press that left focus where it was (stuck) swaps the axis tried, so a row that ends
    short of the target is left sideways and a column that does.
    """
    if not src:
        return "DPAD_DOWN"
    if not dst:
        return "DPAD_RIGHT" if stuck % 2 else "DPAD_DOWN"
    (sx, sy), (dx, dy) = src.center, dst.center
    vertical = abs(dy - sy) >= abs(dx - sx)
    if stuck % 2:
        vertical = not vertical
    if vertical:
        return "DPAD_DOWN" if dy >= sy else "DPAD_UP"
    return "DPAD_RIGHT" if dx >= sx else "DPAD_LEFT"


def seek_key(now, target, tolerance):
    """The remote key that seeks a player at now seconds toward target; None within tolerance."""
    if abs(target - now) <= tolerance:
        return None
    return "DPAD_RIGHT" if target > now else "DPAD_LEFT"


def player_clock(nodes):
    """The player's elapsed and remaining readouts, as seconds."""
    times = [n.text for n in nodes if re.fullmatch(r"-?\d+:\d{2}(:\d{2})?", n.text)]
    elapsed = next((t for t in times if not t.startswith("-")), None)
    remaining = next((t for t in times if t.startswith("-")), None)
    if elapsed is None or remaining is None:
        raise Failed(f"the player shows no elapsed and remaining time; it shows {times}")
    return clock_seconds(elapsed), clock_seconds(remaining)


def movie_playing(audio_dump, uid):
    """Whether `dumpsys audio` lists a movie playing for uid."""
    return any(
        f"u/pid:{uid}/" in line and "state:started" in line and "CONTENT_TYPE_MOVIE" in line
        for line in audio_dump.splitlines()
    )


def clock_seconds(text):
    """Seconds a player readout such as `2:48`, `-7:41` or `1:02:03` names."""
    parts = [int(p) for p in text.lstrip("-").split(":")]
    seconds = 0
    for p in parts:
        seconds = seconds * 60 + p
    return seconds


def seek_x(bar, elapsed, remaining, target):
    """Where on the seek bar's bounds to tap to land on target seconds."""
    left, _, right, _ = bar
    total = elapsed + remaining
    if total <= 0:
        raise Failed("the player reads no duration")
    return left + round((right - left) * target / total)


def off_screen(nodes, screen):
    """The labelled nodes not wholly inside screen, the display's bounds."""
    return [n for n in nodes if not n.inside(screen)]


def progress_tiles_without_titles(nodes):
    """Home's Also in progress tiles that show art but no title text."""
    bars = [n for n in nodes if re.fullmatch(r"\d+ percent watched", n.desc)]
    tiles = [n for n in nodes if n.clickable and any(b.inside(n.bounds) for b in bars)]
    hero = [t for t in tiles if any(x.inside(t.bounds) for x in find(nodes, "Continue watching"))]
    bare = []
    for tile in tiles:
        if tile in hero:
            continue
        texts = [n for n in nodes if n.text and n.inside(tile.bounds)]
        if not any(re.search(r" left$", n.text) for n in texts) or len(texts) < 2:
            bare.append(tile)
    return bare, len(tiles) - len(hero)


# --- the demo server ------------------------------------------------------------------------


class Api:
    """
    Signed in as one account through a device kept in [kept] across runs: a client cannot delete
    a device, and each sign-in would add one to the household for good.
    """

    def __init__(self, server, email, password, kept=KEPT):
        self.base = server.rstrip("/") + "/api/v2"
        key = f"{self.base} {email}"
        tokens = json.loads(kept.read_text()) if kept.exists() else {}
        if key in tokens:
            self.token = tokens[key]
            try:
                self.profile = self.call("GET", "/me")["activeProfileId"]
                return
            except Failed:
                pass
        signed = self.call(
            "POST",
            "/auth/sign-in",
            {
                "email": email,
                "password": password,
                "deviceName": "Screenshots",
                "platform": "android",
            },
            token=None,
        )
        self.token = signed["token"]
        self.profile = signed["me"]["activeProfileId"]
        tokens[key] = self.token
        kept.parent.mkdir(parents=True, exist_ok=True)
        kept.touch(mode=0o600)
        kept.write_text(json.dumps(tokens))

    def call(self, method, path, body=None, token="", query=None):
        url = self.base + path + ("?" + urllib.parse.urlencode(query) if query else "")
        req = urllib.request.Request(url, method=method)
        req.add_header("Accept", "application/json")
        # The demo's proxy refuses urllib's own User-Agent.
        req.add_header("User-Agent", "rabbit-ears-screenshots")
        if token is not None:
            req.add_header("Authorization", "Bearer " + (token or self.token))
        data = None
        if body is not None:
            data = json.dumps(body).encode()
            req.add_header("Content-Type", "application/json")
        try:
            with urllib.request.urlopen(req, data, timeout=30) as r:
                raw = r.read()
        except urllib.error.HTTPError as e:
            raise Failed(f"{method} {path} answered {e.code}") from None
        return json.loads(raw) if raw else None

    def search(self, query, kind, title):
        result = self.call("GET", "/search", query={"q": query})
        for hit in result[kind]:
            name = (
                hit.get("title")
                or (hit.get("metadata") or {}).get("title")
                or hit.get("parsedTitle")
            )
            if name == title:
                return hit
        raise Failed(f"the demo server has no {kind[:-1]} {title!r}")

    def set_position(self, item, ms):
        state = self.call("GET", f"/profiles/{self.profile}/watch-state/{item}")
        body = {"watched": False, "positionMs": ms, "editionId": state["editionId"]}
        self.call("PUT", f"/profiles/{self.profile}/watch-state/{item}", body)


# --- the device -----------------------------------------------------------------------------


class Device:
    def __init__(self, adb, serial, package=PACKAGE):
        self.adb = adb
        self.serial = serial
        self.package = package

    def run(self, *args, check=True, timeout=120):
        r = subprocess.run(
            [self.adb, "-s", self.serial, *args],
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )
        if check and r.returncode != 0:
            raise Failed(f"adb {' '.join(args)}: {r.stderr.strip() or r.stdout.strip()}")
        return r.stdout

    def shell(self, command, check=True):
        return self.run("shell", command, check=check)

    def ui(self):
        for _ in range(5):
            out = self.shell("uiautomator dump /sdcard/ui.xml", check=False)
            if "dumped" in out:
                return parse_ui(self.run("exec-out", "cat", "/sdcard/ui.xml"))
            time.sleep(1)
        raise Failed("uiautomator could not read the screen")

    def screen(self):
        nodes = self.ui()
        return max((n.bounds for n in nodes), key=lambda b: (b[2] - b[0]) * (b[3] - b[1]))

    def wait(self, pattern, timeout=20, gone=False):
        deadline = time.time() + timeout
        while True:
            nodes = self.ui()
            hits = find(nodes, pattern)
            if bool(hits) != gone:
                return hits or nodes
            if time.time() > deadline:
                state = "still shows" if gone else "never showed"
                labels = sorted({n.label() for n in nodes if n.label()})[:40]
                raise Failed(f"the screen {state} {pattern!r}; it shows {labels}")
            time.sleep(1)

    def tap_at(self, x, y):
        self.shell(f"input tap {x} {y}")

    def tap(self, pattern, timeout=20, last=False):
        hits = self.wait(pattern, timeout)
        node = hits[-1] if last else hits[0]
        self.tap_at(*node.center)
        return node

    def key(self, name):
        self.shell(f"input keyevent KEYCODE_{name}")

    def focus(self, pattern, max_steps=40):
        """Presses the remote's arrows until the focused node is, or holds, pattern."""
        previous, stuck = None, 0
        for step in range(max_steps + 1):
            nodes = self.ui()
            if is_focused(nodes, pattern):
                return nodes
            if step == max_steps:
                break
            src = focused_node(nodes)
            here = src.bounds if src else None
            stuck = stuck + 1 if here is not None and here == previous else 0
            previous = here
            hits = find(nodes, pattern)
            self.key(dpad_toward(src, hits[0] if hits else None, stuck))
            time.sleep(0.4)
        labels = sorted({n.label() for n in nodes if n.label()})[:40]
        raise Failed(
            f"focus did not reach {pattern!r} in {max_steps} key presses; "
            f"it is on {focus_label(nodes)!r} and the screen shows {labels}"
        )

    def select(self, pattern):
        self.focus(pattern)
        self.key("DPAD_CENTER")

    def type_into(self, pattern, value):
        """Opens the field pattern names with the remote and types value into it."""
        self.focus(pattern)
        time.sleep(1)
        # A field may open its keyboard on focus, which then takes the center key itself.
        if not self.keyboard_shown():
            # The TV emulator's adb can drop as its keyboard opens, after the key has landed.
            self.shell("input keyevent KEYCODE_DPAD_CENTER", check=False)
            self.run("wait-for-device", timeout=60)
            time.sleep(1)
        self.shell("input text " + shlex.quote(value))
        self.key("ENTER")
        time.sleep(1)

    def keyboard_shown(self):
        return "mInputShown=true" in self.shell("dumpsys input_method", check=False)

    def tab(self, name):
        """Taps the navigation bar's or rail's name, the smallest of the labels it matches."""
        node = min(self.wait(name), key=lambda n: n.height)
        self.tap_at(*node.center)

    def link(self, url):
        self.shell(
            f"am start -W -a android.intent.action.VIEW -d {shlex.quote(url)} {self.package}"
        )

    def lit(self):
        shell = [self.adb, "-s", self.serial, "exec-out", "screencap"]
        # exec-out now and then cuts a raw frame short; a second read is whole.
        for attempt in range(3):
            try:
                return lit_share(
                    subprocess.run(shell, capture_output=True, check=True, timeout=60).stdout
                )
            except Failed:
                if attempt == 2:
                    raise
                time.sleep(1)

    def capture(self, path):
        with open(path, "wb") as f:
            subprocess.run(
                [self.adb, "-s", self.serial, "exec-out", "screencap", "-p"],
                stdout=f,
                check=True,
                timeout=60,
            )


def emulator_serial(adb, avd):
    out = subprocess.run([adb, "devices"], capture_output=True, text=True, check=True).stdout
    for line in out.splitlines()[1:]:
        fields = line.split()
        if len(fields) == 2 and fields[0].startswith("emulator-") and fields[1] == "device":
            name = subprocess.run(
                [adb, "-s", fields[0], "emu", "avd", "name"],
                capture_output=True,
                text=True,
                check=False,
            ).stdout.splitlines()
            if name and name[0].strip() == avd:
                return fields[0]
    return None


def with_lcd_density(config, density):
    line = f"hw.lcd.density={density}"
    if re.search(r"^hw\.lcd\.density=", config, re.MULTILINE):
        return re.sub(r"^hw\.lcd\.density=.*$", line, config, flags=re.MULTILINE)
    return config.rstrip("\n") + "\n" + line + "\n"


def set_avd_density(avd, density, env):
    """Writes the AVD's density to its config.ini; it takes effect at the AVD's next boot."""
    home = Path(env.get("ANDROID_AVD_HOME") or Path.home() / ".android" / "avd")
    ini = (home / f"{avd}.ini").read_text()
    config = Path(re.search(r"^path=(.*)$", ini, re.MULTILINE).group(1)) / "config.ini"
    config.write_text(with_lcd_density(config.read_text(), density))


def require_native_tv(size, density):
    """Fails unless `wm size` and `wm density` show the panel's own 1920x1080 at TV_DENSITY."""
    physical = f"{TV_SIZE[0]}x{TV_SIZE[1]}"
    if f"Physical size: {physical}" not in size or "Override size" in size:
        raise Failed(f"the TV does not render at its {physical} panel: {size.strip()!r}")
    if f"Physical density: {TV_DENSITY}" not in density or "Override density" in density:
        raise Failed(f"the TV is not at {TV_DENSITY} dpi: {density.strip()!r}; restart it")


def emulator_start(android, avd, kind):
    # A snapshot resumes the clock it was saved at, and the tv image ignores a telephony time.
    return [*android, "emulator", "start", *(["--cold"] if kind == "tv" else []), avd]


def physical_serial(adb):
    out = subprocess.run([adb, "devices"], capture_output=True, text=True, check=True).stdout
    for line in out.splitlines()[1:]:
        fields = line.split()
        if len(fields) == 2 and fields[1] == "device" and not fields[0].startswith("emulator-"):
            return fields[0]
    return None


def set_clock(dev):
    """Sets the device's clock to this machine's, as a phone network would; stations show times."""
    uptime_ms = int(float(dev.shell("cat /proc/uptime").split()[0]) * 1000)
    now_ms = int(time.time() * 1000)
    dev.shell(
        "cmd time_detector suggest_telephony_time --slot_index 0 "
        f"--elapsed_realtime {uptime_ms} --unix_epoch_time {now_ms}"
    )
    drift = abs(int(dev.shell("date +%s").strip()) - time.time())
    if drift > 60:
        raise Failed(f"the device's clock is {drift:.0f} s off and could not be set")


def ensure_online(dev, host):
    """Reaches host from the device, restarting its Wi-Fi once: an emulator's network can drop."""

    def reached():
        return dev.shell(f"ping -c 1 -W 3 {host} >/dev/null 2>&1 && echo up", check=False).strip()

    if reached():
        return
    dev.shell("svc wifi disable; sleep 2; svc wifi enable", check=False)
    for _ in range(15):
        time.sleep(2)
        if reached():
            return
    raise Failed(f"the device cannot reach {host}")


def demo_mode(dev, on):
    def bcast(extra):
        dev.shell(f"am broadcast -a com.android.systemui.demo {extra}")

    if not on:
        bcast("-e command exit")
        dev.shell("settings put global sysui_demo_allowed 0")
        return
    dev.shell("settings put global sysui_demo_allowed 1")
    bcast("-e command enter")
    bcast("-e command clock -e hhmm 0941")
    bcast("-e command battery -e level 100 -e plugged false")
    bcast("-e command network -e wifi show -e level 4 -e fully true -e mobile hide")
    bcast("-e command notifications -e visible false")


# --- the app --------------------------------------------------------------------------------


def launch(dev, env):
    dev.shell(f"am start -W -n {dev.package}/{PACKAGE}.MainActivity")
    hits = dev.wait(r"Sign in to .*|Who's watching\?|Profile: .*|Which household is this .*", 40)
    state = hits[0].label()
    if state.startswith("Sign in to"):
        sign_in(dev, env)
        hits = dev.wait(r"Who's watching\?|Profile: .*|Which household is this .*", 40)
        state = hits[0].label()
    if state.startswith("Which household"):
        raise Failed("the demo account is in several households; choose The Riveras on the device")
    if state == "Who's watching?":
        dev.tap("Maya")
        state = dev.wait(r"Profile: .*", 40)[0].label()
    if state != "Profile: Maya":
        dev.tap(r"Profile: .*")
        dev.tap("Switch profile")
        dev.tap("Maya", 30)
        dev.wait("Profile: Maya", 40)


def fill(dev, label, value):
    dev.tap(label)
    time.sleep(0.5)
    dev.shell("input keyevent KEYCODE_MOVE_END")
    dev.shell("input keyevent --longpress " + " ".join(["KEYCODE_DEL"] * 40))
    dev.shell("input text " + shlex.quote(value))
    # Back hides the keyboard, which can cover the next field.
    dev.shell("input keyevent KEYCODE_BACK")


def sign_in(dev, env):
    host = urllib.parse.urlparse(env["SCREENSHOTS_SERVER"]).netloc
    fill(dev, "Server", host)
    fill(dev, "Email", env["SCREENSHOTS_EMAIL"])
    fill(dev, "Password", env["SCREENSHOTS_PASSWORD"])
    dev.tap("Sign in")


def assert_clean(dev, nodes, name):
    bad = [n.label() for n in nodes if n.label() and ERRORS.search(n.label())]
    if bad:
        raise Failed(f"{name} shows {bad}")


def upright(dev, kind):
    """Turns the phone back to portrait: its rotation lock follows the landscape player."""
    if kind == "phone":
        dev.shell("wm user-rotation lock 0")
        time.sleep(1)


def shoot(dev, out, name, size, nodes=None):
    time.sleep(2)  # art and transitions settle
    assert_clean(dev, nodes or dev.ui(), name)
    path = out / name
    dev.capture(path)
    got = png_size(path)
    if got != size:
        raise Failed(f"{name} is {got[0]}x{got[1]}, not {size[0]}x{size[1]}")
    print(f"  {path}")


def shots(dev, out, kind, api, ids, env):
    server, guest_email, guest_password = (
        env["SCREENSHOTS_SERVER"],
        env["SCREENSHOTS_GUEST_EMAIL"],
        env["SCREENSHOTS_GUEST_PASSWORD"],
    )
    portrait = (1080, 1920) if kind == "phone" else (2560, 1600)
    landscape = (1920, 1080) if kind == "phone" else (2560, 1600)
    noun = kind

    # 05 Who's watching
    upright(dev, kind)
    dev.tap("Profile: Maya")
    dev.tap("Switch profile")
    dev.wait("Who's watching\\?", 30)
    nodes = dev.ui()
    for name in ("Maya", "Theo", "Ivy", "Leo"):
        if not find(nodes, name):
            raise Failed(f"Who's watching lacks {name}")
    if not find(nodes, rf"This {noun} is in .*"):
        raise Failed(f"Who's watching does not say this {noun}")
    shoot(dev, out, "05-whos-watching.png", portrait, nodes)
    dev.tap("Maya")
    dev.wait("Profile: Maya", 40)

    # 01 Home
    api.set_position(ids["movie"], SPRITE_FRIGHT_MS)
    dev.tab("Home")
    dev.wait("Continue watching", 30)
    time.sleep(3)
    nodes = dev.ui()
    if not find(nodes, "Sprite Fright"):
        raise Failed("Continue watching does not feature Sprite Fright")
    if find(nodes, "Next|Pause"):
        raise Failed("Home shows the miniplayer: something is playing")
    bare, count = progress_tiles_without_titles(nodes)
    if bare:
        raise Failed(f"{len(bare)} of Also in progress's {count} tiles show no title")
    shoot(dev, out, "01-home.png", portrait, nodes)

    # 02 Details
    dev.link(f"rabbit-ears://item/{ids['movie']}")
    dev.wait(r"Sprite Fright \(\d{4}\)", 30)
    dev.wait("Resume", 20)
    shoot(dev, out, "02-movie-details.png", portrait)

    # 03 Player, paused at 2:48 with its controls showing
    dev.link(f"rabbit-ears://play/{ids['movie']}")
    pause_at(dev, 168)
    # The emulator's H.264 decoder can stall at a start position, leaving the picture black.
    if dev.lit() < 0.2:
        raise Failed("the player's picture is black")
    shoot(dev, out, "03-player.png", landscape)
    dev.shell("input keyevent KEYCODE_BACK")
    dev.wait(r"Sprite Fright \(\d{4}\)|Profile: Maya", 20)
    upright(dev, kind)
    api.set_position(ids["movie"], SPRITE_FRIGHT_MS)

    # 04 Now Playing
    dev.link(f"rabbit-ears://item/{ids['album']}")
    dev.tap("Monkeys Spinning Monkeys", 30)
    # The miniplayer, below the album's row.
    dev.tap("Monkeys Spinning Monkeys", 20, last=True)
    dev.wait("Playing from", 20)
    time.sleep(3)
    nodes = dev.ui()
    screen = dev.screen()
    controls = find(nodes, r"Shuffle|Previous|Pause|Play|Next|Repeat.*")
    if len(controls) < 5:
        raise Failed(f"Now Playing shows {len(controls)} of its 5 transport controls")
    if off := off_screen(controls, screen):
        raise Failed(f"Now Playing's {[n.desc for n in off]} are not wholly on screen")
    density = int(re.search(r"\d+", dev.shell("wm density").splitlines()[-1]).group())
    squashed = [n.desc for n in controls if n.height < 24 * density / 160 - 1]
    if squashed:
        raise Failed(f"Now Playing's {squashed} are under full height")
    if labelled := [n.text for n in nodes if re.fullmatch(r"Shuffle|Repeat.*|Stop", n.text)]:
        raise Failed(f"Now Playing's {labelled} buttons carry text; they are icons alone")
    if not find(nodes, "Kevin MacLeod") or not find(nodes, "Best of 2014"):
        raise Failed("Now Playing does not name Kevin MacLeod's Best of 2014")
    shoot(dev, out, "04-now-playing.png", portrait, nodes)
    dev.tap("Stop")
    dev.wait("Pause", gone=True)

    # 06 Stations
    set_clock(dev)
    dev.tab("Movies")
    dev.tap("Stations", 30)
    dev.wait(r"On now: .*", 30)
    nodes = dev.ui()
    if len(find(nodes, r"On now: .*")) < 2:
        raise Failed("Stations shows fewer than 2 stations on air")
    shoot(dev, out, "06-stations.png", portrait, nodes)
    dev.tab("Home")

    # 07 Watch Together, with Theo joined
    guest = Api(server, guest_email, guest_password)
    session = None
    try:
        dev.link(f"rabbit-ears://item/{ids['movie']}")
        dev.wait(r"Sprite Fright \(\d{4}\)", 30)
        dev.tap("More")
        dev.tap("Watch together")
        session = lobby(guest, ids["movie"])
        guest.call("POST", f"/watch-together/{session}/join")
        dev.wait(r"Watch Together · 2 here", 30)
        nodes = dev.ui()
        if not find(nodes, "Theo"):
            raise Failed("the Watch Together lobby does not show Theo")
        shoot(dev, out, "07-watch-together.png", portrait, nodes)
    finally:
        if session:
            guest.call("DELETE", f"/watch-together/{session}", query={"scope": "everyone"})
    dev.shell("input keyevent KEYCODE_BACK")


def lobby(guest, movie):
    """The lobby Maya just opened on movie, as Theo finds it."""
    for _ in range(15):
        page = guest.call("GET", "/watch-together", query={"itemId": movie})
        for t in page["items"]:
            names = [m["name"] for m in t["members"]]
            if t["status"] != "ended" and names == ["Maya"]:
                return t["id"]
        time.sleep(1)
    raise Failed("Theo finds no Watch Together lobby of Maya's on Sprite Fright")


def pause_at(dev, seconds):
    """Pauses the player and seeks it to seconds, its controls showing."""
    uid = re.search(r"uid:(\d+)", dev.shell(f"pm list packages -U {dev.package}")).group(1)
    screen = None
    deadline = time.time() + 40
    paused = 0
    # Controls hide 2 s into playing, sooner than a look at the UI tree takes, so the audio
    # system says whether it plays: a tap at the center shows the controls, and the next, within
    # 2 s, lands on Pause. Play alone may be the player still loading, so a pause counts once it
    # holds for two looks.
    while paused < 2:
        if time.time() > deadline:
            raise Failed("the player never paused")
        if movie_playing(dev.shell("dumpsys audio"), uid):
            paused = 0
            # The player turns the screen landscape, perhaps after it opens.
            if not screen or screen[2] < screen[3]:
                screen = dev.screen()
            dev.tap_at(screen[2] // 2, screen[3] // 2)
            time.sleep(0.6)
            continue
        nodes = dev.ui()
        paused = paused + 1 if find(nodes, "Play") and find(nodes, "Seek") else 0
        time.sleep(1)
    for attempt in range(6):
        dev.wait("Play", 10)
        nodes = dev.ui()
        bar = find(nodes, "Seek")[0]
        times = [n for n in nodes if re.fullmatch(r"-?\d+:\d{2}(:\d{2})?", n.text)]
        elapsed = next(n.text for n in times if not n.text.startswith("-"))
        remaining = next(n.text for n in times if n.text.startswith("-"))
        if remaining == "-0:00":
            raise Failed("the player reads -0:00")
        now = clock_seconds(elapsed)
        if now == seconds:
            return
        x = seek_x(bar.bounds, now, clock_seconds(remaining), seconds)
        # Each retry nudges further toward the target.
        x += (1 if now < seconds else -1) * attempt
        dev.tap_at(x, (bar.bounds[1] + bar.bounds[3]) // 2)
        time.sleep(2)
    raise Failed(f"the player would not stop at {seconds // 60}:{seconds % 60:02}")


# --- television: the remote drives it ------------------------------------------------------

# Every on-screen text the tv run depends on, as whole-label patterns. The tv app's screens are
# not final: adjust here, nowhere else. Sign-in mirrors tvOS (choose a server, a link code, a
# password instead).
TV_TEXT = {
    "choose_server": r"Choose your server",
    "enter_address": r"Enter an address",
    "address_field": r"Server",
    "link_code": r"Link this TV",
    "use_password": r"Sign in with a password instead",
    "password_title": r"Sign in to .*",
    "email_field": r"Email",
    "password_field": r"Password",
    "sign_in_button": r"Sign in",
    "household_choice": r"Which household is this .*",
    "whos_watching": r"Who's watching\?",
    "whos_watching_hint": r"This TV is in .*",
    "profile": r"Maya",
    "home": r"Continue watching",
    "movie_title": r"Sprite Fright \(\d{4}\)",
    "movie_resume": r"Resume",
    "tab_movies": r"Movies",
    "tab_stations": r"Stations",
    "on_now": r"On now: .*",
    "more": r"More",
    "watch_together": r"Watch together",
    "together_lobby": r"Watch Together · 2 here",
    "library_title": r"Sort:",
    "tab_music": r"Music",
    "songs": r"Songs",
    "track": r"Are You Afraid of the Dark Content\?",
    "now_playing": r"Playing from( .*)?",
    "now_playing_text": (r"Chris Zabriskie", r"Up next", r"Back Porch Blues.*"),
    "now_playing_focus": r"Shuffle",
    "player": r"Player",
    "player_paused": r"Paused",
}
# One remote step moves a player at most this far from the target.
TV_SEEK_TOLERANCE = 10


def tv_matching(*keys):
    return "|".join(f"(?:{TV_TEXT[k]})" for k in keys)


def tv_launch(dev, env):
    """Starts the app and signs in by password, through the code screen's other button."""
    dev.shell(f"am start -W -n {dev.package}/{PACKAGE}.MainActivity")
    states = (
        "choose_server",
        "link_code",
        "password_title",
        "household_choice",
        "whos_watching",
        "home",
    )
    for _ in range(8):
        label = dev.wait(tv_matching(*states), 40)[0].label()
        state = next(k for k in states if re.fullmatch(TV_TEXT[k], label))
        if state == "choose_server":
            dev.select(TV_TEXT["enter_address"])
            host = urllib.parse.urlparse(env["SCREENSHOTS_SERVER"]).netloc
            dev.type_into(TV_TEXT["address_field"], host)
        elif state == "link_code":
            dev.select(TV_TEXT["use_password"])
        elif state == "password_title":
            dev.type_into(TV_TEXT["email_field"], env["SCREENSHOTS_EMAIL"])
            dev.type_into(TV_TEXT["password_field"], env["SCREENSHOTS_PASSWORD"])
            if dev.keyboard_shown():
                dev.key("BACK")
            dev.select(TV_TEXT["sign_in_button"])
        elif state == "household_choice":
            raise Failed("the demo account is in several households; choose The Riveras on the TV")
        else:
            return
    raise Failed("signing in did not reach a profile or Home in 8 screens")


def tv_home(dev):
    """Backs out to Home, which no link opens."""
    for _ in range(8):
        if find(dev.ui(), TV_TEXT["home"]):
            return
        dev.key("BACK")
        time.sleep(1)
    raise Failed("Back did not return to Home in 8 presses")


def tv_shoot(dev, out, name, nodes=None):
    nodes = nodes or dev.ui()
    if not focused_node(nodes):
        raise Failed(f"{name} shows no focused element")
    shoot(dev, out, name, TV_SIZE, nodes)


def tv_pause_at(dev, seconds):
    """Pauses the player once it plays, then steps it to within TV_SEEK_TOLERANCE of seconds.

    Each arrow press starts a scrub that Pause commits, still paused, so every step is one.
    """
    dev.wait(TV_TEXT["player"], 30)
    uid = re.search(r"uid:(\d+)", dev.shell(f"pm list packages -U {dev.package}")).group(1)
    deadline = time.time() + 40
    while not movie_playing(dev.shell("dumpsys audio"), uid):
        if time.time() > deadline:
            raise Failed("the player never played")
        time.sleep(1)
    dev.key("MEDIA_PAUSE")
    dev.wait(TV_TEXT["player_paused"], 10)
    for _ in range(20):
        now, remaining = player_clock(dev.ui())
        if remaining == 0:
            raise Failed("the player reads -0:00")
        key = seek_key(now, seconds, TV_SEEK_TOLERANCE)
        if key is None:
            return
        dev.key(key)
        time.sleep(1)
        dev.key("MEDIA_PAUSE")
        time.sleep(1.5)
    raise Failed(f"the player would not seek to {seconds // 60}:{seconds % 60:02}")


def tv_shots(dev, out, api, ids, env):
    # 05 Who's watching: "Remember profile" is off on TV, so a fresh start asks.
    dev.shell(f"am force-stop {dev.package}")
    dev.shell(f"am start -W -n {dev.package}/{PACKAGE}.MainActivity")
    dev.wait(TV_TEXT["whos_watching"], 40)
    nodes = dev.ui()
    for name in ("Maya", "Theo", "Ivy", "Leo"):
        if not find(nodes, name):
            raise Failed(f"Who's watching lacks {name}")
    if not find(nodes, TV_TEXT["whos_watching_hint"]):
        raise Failed("Who's watching does not say this TV")
    tv_shoot(dev, out, "05-whos-watching.png", nodes)
    dev.select(TV_TEXT["profile"])
    dev.wait(TV_TEXT["home"], 40)

    # 01 Home
    api.set_position(ids["movie"], SPRITE_FRIGHT_MS)
    tv_home(dev)
    time.sleep(3)
    nodes = dev.ui()
    if not find(nodes, "Sprite Fright"):
        raise Failed("Continue watching does not feature Sprite Fright")
    tv_shoot(dev, out, "01-home.png", nodes)

    # 02 Details
    dev.link(f"rabbit-ears://item/{ids['movie']}")
    dev.wait(TV_TEXT["movie_title"], 30)
    dev.wait(TV_TEXT["movie_resume"], 20)
    tv_shoot(dev, out, "02-movie-details.png")

    # 03 Player, paused at 2:48 with its controls showing
    dev.link(f"rabbit-ears://play/{ids['movie']}")
    tv_pause_at(dev, SPRITE_FRIGHT_MS // 1000)
    if dev.lit() < 0.2:
        raise Failed("the player's picture is black")
    tv_shoot(dev, out, "03-player.png")
    dev.key("BACK")
    dev.wait(TV_TEXT["movie_title"], 20)
    api.set_position(ids["movie"], SPRITE_FRIGHT_MS)

    # 04 Now Playing, from Songs so Up next lists the rest, focus on its controls
    tv_home(dev)
    dev.focus(TV_TEXT["tab_music"])
    # Down reaches the tab's own row; an arrow toward Songs from the bar would change tabs.
    dev.key("DPAD_DOWN")
    dev.select(TV_TEXT["songs"])
    dev.wait(TV_TEXT["track"], 20)
    dev.select(TV_TEXT["track"])
    time.sleep(3)
    # The song plays on; its chip, at the start of Home's bar, opens Now playing.
    tv_home(dev)
    dev.select(TV_TEXT["track"])
    dev.wait(TV_TEXT["now_playing"], 20)
    dev.key("DPAD_DOWN")
    time.sleep(3)
    nodes = dev.ui()
    if not is_focused(nodes, TV_TEXT["now_playing_focus"]):
        raise Failed(f"Now Playing's focus is on {focus_label(nodes)!r}, not its controls")
    for text in TV_TEXT["now_playing_text"]:
        if not find(nodes, text):
            raise Failed(f"Now Playing does not show {text}")
    tv_shoot(dev, out, "04-now-playing.png", nodes)
    # Stopping may close Now playing itself, so Home's check comes before any Back.
    dev.key("MEDIA_STOP")
    time.sleep(1)

    # 06 Stations, from the Movies tab's own views
    set_clock(dev)
    tv_home(dev)
    dev.select(TV_TEXT["tab_movies"])
    dev.wait(TV_TEXT["library_title"], 30)
    dev.key("DPAD_DOWN")
    dev.select(TV_TEXT["tab_stations"])
    dev.wait(TV_TEXT["on_now"], 30)
    nodes = dev.ui()
    if len(find(nodes, TV_TEXT["on_now"])) < 2:
        raise Failed("Stations shows fewer than 2 stations on air")
    tv_shoot(dev, out, "06-stations.png", nodes)

    # 07 Watch Together, with Theo joined
    guest = Api(
        env["SCREENSHOTS_SERVER"], env["SCREENSHOTS_GUEST_EMAIL"], env["SCREENSHOTS_GUEST_PASSWORD"]
    )
    session = None
    try:
        dev.link(f"rabbit-ears://item/{ids['movie']}")
        dev.wait(TV_TEXT["movie_title"], 30)
        dev.select(TV_TEXT["more"])
        dev.select(TV_TEXT["watch_together"])
        session = lobby(guest, ids["movie"])
        guest.call("POST", f"/watch-together/{session}/join")
        dev.wait(TV_TEXT["together_lobby"], 30)
        nodes = dev.ui()
        if not find(nodes, "Theo"):
            raise Failed("the Watch Together lobby does not show Theo")
        tv_shoot(dev, out, "07-watch-together.png", nodes)
    finally:
        if session:
            guest.call("DELETE", f"/watch-together/{session}", query={"scope": "everyone"})
    dev.key("BACK")


# --- runs -----------------------------------------------------------------------------------


def run_avd(kind, apk, env):
    adb = env["ADB"]
    android = shlex.split(env["ANDROID"])
    avd = env[{"phone": "PHONE_AVD", "tablet": "TABLET_AVD", "tv": "TV_AVD"}[kind]]
    avds = subprocess.run(
        [*android, "emulator", "list"], capture_output=True, text=True, check=True
    ).stdout.split()
    if avd not in avds:
        print(f"screenshots-{kind}: skipped, no Android Virtual Device {avd}")
        return
    serial = emulator_serial(adb, avd)
    started = serial is None
    if started:
        if kind == "tv":
            set_avd_density(avd, TV_DENSITY, env)
        print(f"starting {avd}")
        subprocess.run(emulator_start(android, avd, kind), check=True, stdout=subprocess.DEVNULL)
        serial = emulator_serial(adb, avd)
        if not serial:
            raise Failed(f"{avd} started but adb does not see it")
    dev = Device(adb, serial)
    dev.run(
        "wait-for-device",
        "shell",
        'until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 1; done',
        timeout=300,
    )
    if kind == "tv":
        require_native_tv(dev.shell("wm size"), dev.shell("wm density"))
    out = Path("screenshots") / kind
    out.mkdir(parents=True, exist_ok=True)
    api = Api(env["SCREENSHOTS_SERVER"], env["SCREENSHOTS_EMAIL"], env["SCREENSHOTS_PASSWORD"])
    try:
        ids = {
            "movie": api.search("Sprite Fright", "movies", "Sprite Fright")["id"],
            "album": api.search("Best of 2014", "albums", "Best of 2014")["id"],
        }
        print(f"installing on {avd} ({serial})")
        dev.run("install", "-r", apk, timeout=300)
        dev.shell(f"pm grant {PACKAGE} android.permission.POST_NOTIFICATIONS", check=False)
        if kind == "phone":
            dev.shell("wm size 1080x1920")
            dev.shell("wm density 420")
            dev.shell("wm user-rotation lock 0")
        if kind != "tv":
            demo_mode(dev, True)
        set_clock(dev)
        ensure_online(dev, urllib.parse.urlparse(env["SCREENSHOTS_SERVER"]).hostname)
        dev.shell(f"am force-stop {PACKAGE}")
        if kind == "tv":
            tv_launch(dev, env)
            tv_shots(dev, out, api, ids, env)
        else:
            launch(dev, env)
            shots(dev, out, kind, api, ids, env)
    except Failed:
        failure = Path("build") / f"screenshots-{kind}-failure.png"
        failure.parent.mkdir(exist_ok=True)
        dev.capture(failure)
        print(f"the screen as it failed: {failure}", file=sys.stderr)
        raise
    finally:
        dev.shell(f"am force-stop {PACKAGE}", check=False)
        try:
            api.set_position(ids["movie"], SPRITE_FRIGHT_MS)
        except (Failed, NameError, KeyError) as e:
            print(f"warning: Sprite Fright's position not restored: {e}", file=sys.stderr)
        if kind != "tv":
            demo_mode(dev, False)
        if kind == "phone":
            dev.shell("wm size reset", check=False)
            dev.shell("wm density reset", check=False)
            dev.shell("wm user-rotation free", check=False)
        if started:
            print(f"stopping {avd}")
            subprocess.run([*android, "emulator", "stop", serial], check=False)
    for name in SHOTS:
        if not (out / name).exists():
            raise Failed(f"{out / name} was not written")


def head_tap(x, y, size):
    """A tap measured on the head unit's 800x480 default layout, placed on one of `size`."""
    return round(x * size[0] / HEAD_UNIT[0]), round(y * size[1] / HEAD_UNIT[1])


def head_size(path, timeout=15):
    """The head unit's size, from the PNG it was told to write at `path`."""
    deadline = time.monotonic() + timeout
    while True:
        try:
            return png_size(path)
        except (OSError, Failed):
            if time.monotonic() > deadline:
                raise Failed(f"the head unit wrote no screenshot at {path}") from None
            time.sleep(0.5)


def run_auto(apk, env):
    adb = env["ADB"]
    serial = physical_serial(adb)
    if not serial:
        print("screenshots-auto: skipped, no physical Android phone is connected")
        return
    dhu = env["DHU"]
    if not os.access(dhu, os.X_OK):
        raise Failed(f"no desktop head unit at {dhu}; install extras/google/auto")
    dev = Device(adb, serial, PACKAGE + ".screenshots")
    out = Path("screenshots") / "auto"
    out.mkdir(parents=True, exist_ok=True)
    head = None
    try:
        print(f"installing on {serial}")
        dev.run("install", "-r", apk, timeout=300)
        launch(dev, env)
        dev.run("forward", "tcp:5277", "tcp:5277")
        # The phone's Android Auto must run its head unit server (Developer settings).
        head = subprocess.Popen(
            [dhu, "--adb=5277"], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, text=True
        )

        def tell(command):
            head.stdin.write(command + "\n")
            head.stdin.flush()

        time.sleep(15)
        probe = Path("build") / "screenshots-auto-size.png"
        probe.parent.mkdir(exist_ok=True)
        probe.unlink(missing_ok=True)
        tell(f"screenshot {probe.resolve()}")
        size = head_size(probe)

        def tap(x, y):
            tell("tap {} {}".format(*head_tap(x, y, size)))

        # The head unit has no UI tree: the taps are the 800x480 layout's places (media app, its
        # browse button, Playlists), scaled to the size it captures.
        for x, y in ((40, 330), (40, 80), (400, 200)):
            tap(x, y)
            time.sleep(3)
        tell(f"screenshot {(out / '01-playlist.png').resolve()}")
        time.sleep(3)
        tap(400, 120)  # Road Trip, which plays from its first song
        time.sleep(8)
        tell(f"screenshot {(out / '02-now-playing.png').resolve()}")
        time.sleep(3)
    finally:
        if head:
            head.terminate()
            head.wait(10)
        dev.shell("input keyevent KEYCODE_MEDIA_STOP", check=False)
    for name in ("01-playlist.png", "02-now-playing.png"):
        if not (out / name).exists():
            raise Failed(f"{out / name} was not written")
        print(f"  {out / name}")


def main(argv, env):
    if len(argv) != 3 or argv[1] not in ("phone", "tablet", "tv", "auto"):
        print("usage: screenshots.py phone|tablet|tv|auto <apk>", file=sys.stderr)
        return 64
    if missing := missing_env(env):
        print(
            f"error: set {', '.join(missing)} in .envrc.local (see .envrc.local.sample)",
            file=sys.stderr,
        )
        return 1
    try:
        if argv[1] == "auto":
            run_auto(argv[2], env)
        else:
            run_avd(argv[1], argv[2], env)
    except Failed as e:
        print(f"screenshots-{argv[1]}: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv, os.environ))
