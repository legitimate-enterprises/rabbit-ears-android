"""The pure parts of screenshots.py: its env check, UI tree reading, seek and layout checks."""

import contextlib
import inspect
import io
import os
import re
import struct
import tempfile
import unittest
import zlib
from pathlib import Path
from types import MappingProxyType
from unittest import mock

import screenshots as s


def node(text="", desc="", bounds=(0, 0, 10, 10), clickable=False, focused=False):
    return s.Node(text, desc, "", clickable, bounds, focused)


class EnvTest(unittest.TestCase):
    def test_names_each_missing_or_blank_variable(self):
        env = {name: "x" for name in s.REQUIRED}
        self.assertEqual(s.missing_env(env), [])
        env["SCREENSHOTS_PASSWORD"] = " "
        del env["SCREENSHOTS_GUEST_EMAIL"]
        self.assertEqual(s.missing_env(env), ["SCREENSHOTS_PASSWORD", "SCREENSHOTS_GUEST_EMAIL"])

    def test_main_refuses_to_run_without_them(self):
        self.assertEqual(s.main(["screenshots.py", "phone", "app.apk"], {}), 1)
        self.assertEqual(s.main(["screenshots.py", "tv", "app.apk"], {}), 1)
        self.assertEqual(s.main(["screenshots.py", "watch", "app.apk"], {}), 64)


class ApiTest(unittest.TestCase):
    """A run signs in once per account and keeps that one device for the runs after it."""

    def api(self, kept, answers):
        calls = []

        def call(api, method, path, body=None, token="", query=None):
            calls.append((method, path, token if token is None else token or api.token))
            answer = answers[(method, path)]
            if isinstance(answer, Exception):
                raise answer
            return answer

        with mock.patch.object(s.Api, "call", call):
            return s.Api("https://demo.example/", "maya@example.com", "pw", kept), calls

    SIGNED = MappingProxyType({"token": "new", "me": {"activeProfileId": "p1"}})

    def test_signs_in_once_and_keeps_the_token_private(self):
        with tempfile.TemporaryDirectory() as d:
            kept = Path(d) / "tokens.json"
            api, calls = self.api(kept, {("POST", "/auth/sign-in"): self.SIGNED})
            self.assertEqual((api.token, api.profile), ("new", "p1"))
            self.assertEqual([c[:2] for c in calls], [("POST", "/auth/sign-in")])
            self.assertEqual(kept.stat().st_mode & 0o777, 0o600)
            api, calls = self.api(kept, {("GET", "/me"): {"activeProfileId": "p1"}})
            self.assertEqual(calls, [("GET", "/me", "new")], "the kept token, no new device")
            self.assertEqual(api.profile, "p1")

    def test_signs_in_again_when_the_kept_token_is_refused(self):
        with tempfile.TemporaryDirectory() as d:
            kept = Path(d) / "tokens.json"
            kept.write_text('{"https://demo.example/api/v2 maya@example.com": "old"}')
            answers = {
                ("GET", "/me"): s.Failed("GET /me answered 401"),
                ("POST", "/auth/sign-in"): self.SIGNED,
            }
            _, calls = self.api(kept, answers)
            self.assertEqual([c[:2] for c in calls], [("GET", "/me"), ("POST", "/auth/sign-in")])
            self.assertIn('"new"', kept.read_text())


class PngTest(unittest.TestCase):
    def test_reads_width_then_height(self):
        ihdr = struct.pack(">IIBBBBB", 1080, 1920, 8, 6, 0, 0, 0)
        chunk = (
            struct.pack(">I", len(ihdr))
            + b"IHDR"
            + ihdr
            + struct.pack(">I", zlib.crc32(b"IHDR" + ihdr))
        )
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "a.png"
            path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk)
            self.assertEqual(s.png_size(path), (1080, 1920))
            path.write_bytes(b"not a png at all, no")
            with self.assertRaises(s.Failed):
                s.png_size(path)


class PictureTest(unittest.TestCase):
    @staticmethod
    def raw(width, height, lit_rows, header=16):
        head = struct.pack("<III", width, height, 1) + b"\0" * (header - 12)
        rows = [
            (b"\xc0\x80\x40\xff" if y in lit_rows else b"\x00\x00\x00\xff") * width
            for y in range(height)
        ]
        return head + b"".join(rows)

    def test_reads_the_share_of_lit_pixels(self):
        self.assertEqual(s.lit_share(self.raw(64, 40, range(40))), 1.0)
        self.assertEqual(s.lit_share(self.raw(64, 40, [])), 0.0)
        self.assertAlmostEqual(s.lit_share(self.raw(64, 40, range(20), header=12)), 0.5, 1)


class UiTest(unittest.TestCase):
    XML = """<?xml version='1.0' encoding='UTF-8'?><hierarchy rotation="0">
    <node text="" content-desc="" class="android.view.View" clickable="true" bounds="[0,0][1080,1920]">
      <node text="Sprite Fright" content-desc="" class="android.widget.TextView" clickable="false" bounds="[95,473][463,546]" />
      <node text="" content-desc="Pause" class="android.view.View" clickable="false" bounds="[493,2006][588,2101]" />
    </node></hierarchy>"""

    def test_parses_text_descriptions_and_bounds(self):
        nodes = s.parse_ui(self.XML)
        self.assertEqual(len(nodes), 3)
        self.assertTrue(nodes[0].clickable)
        self.assertEqual(s.find(nodes, "Sprite Fright")[0].bounds, (95, 473, 463, 546))
        self.assertEqual(s.find(nodes, "Pause")[0].center, (540, 2053))
        self.assertEqual(s.find(nodes, "Sprite"), [], "a pattern matches the whole label")

    def test_finds_controls_off_screen(self):
        nodes = s.parse_ui(self.XML)
        off = s.off_screen(s.find(nodes, "Pause|Sprite Fright"), (0, 0, 1080, 1920))
        self.assertEqual([n.desc for n in off], ["Pause"])


class PlayerTest(unittest.TestCase):
    def test_reads_clock_readouts(self):
        self.assertEqual(s.clock_seconds("2:48"), 168)
        self.assertEqual(s.clock_seconds("-7:41"), 461)
        self.assertEqual(s.clock_seconds("1:02:03"), 3723)

    def test_reads_whether_the_app_plays_a_movie(self):
        line = (
            "  AudioPlaybackConfiguration piid:415 deviceId:2 type:android.media.AudioTrack "
            "u/pid:{uid}/13128 state:{state} attr:AudioAttributes: usage=USAGE_MEDIA "
            "content=CONTENT_TYPE_{kind} flags=0x800"
        )
        dump = "\n".join(
            [
                line.format(uid=10215, state="paused", kind="MOVIE"),
                line.format(uid=10186, state="started", kind="MOVIE"),
                line.format(uid=10215, state="started", kind="MUSIC"),
            ]
        )
        self.assertFalse(s.movie_playing(dump, "10215"))
        dump += "\n" + line.format(uid=10215, state="started", kind="MOVIE")
        self.assertTrue(s.movie_playing(dump, "10215"))
        self.assertFalse(s.movie_playing(dump, "1021"))

    def test_seeks_by_the_bar_share_of_the_duration(self):
        bar = (149, 828, 2240, 891)
        self.assertEqual(s.seek_x(bar, 202, 427, 168), 149 + round(2091 * 168 / 629))
        self.assertEqual(s.seek_x(bar, 0, 100, 0), 149)
        self.assertEqual(s.seek_x(bar, 100, 0, 100), 2240)
        with self.assertRaises(s.Failed):
            s.seek_x(bar, 0, 0, 10)


class HomeTest(unittest.TestCase):
    def test_finds_progress_tiles_without_a_title(self):
        hero = node(bounds=(42, 284, 1038, 809), clickable=True)
        titled = node(bounds=(42, 937, 483, 1327), clickable=True)
        bare = node(bounds=(515, 937, 956, 1327), clickable=True)
        nodes = [
            hero,
            node("Continue watching", bounds=(95, 405, 375, 468)),
            node(desc="28 percent watched", bounds=(42, 798, 1038, 809)),
            titled,
            node(desc="40 percent watched", bounds=(42, 1174, 483, 1185)),
            node("Charge", bounds=(42, 1201, 158, 1264)),
            node("2m left", bounds=(42, 1264, 148, 1327)),
            bare,
            node(desc="43 percent watched", bounds=(515, 1174, 956, 1185)),
        ]
        self.assertEqual(s.progress_tiles_without_titles(nodes), ([bare], 2))
        nodes += [node("Cosmos Laundromat", bounds=(515, 1201, 854, 1264))]
        self.assertEqual(s.progress_tiles_without_titles(nodes), ([bare], 2), "no time left")
        nodes += [node("7m left", bounds=(515, 1264, 621, 1327))]
        self.assertEqual(s.progress_tiles_without_titles(nodes), ([], 2))


class RemoteTest(unittest.TestCase):
    """The tv run moves focus with a remote's keys and reads it from the UI tree."""

    def test_reads_focus_from_the_smallest_focused_node(self):
        nodes = s.parse_ui(
            '<hierarchy><node text="" content-desc="" class="" clickable="false" focused="true" '
            'bounds="[0,0][1920,1080]"><node text="" content-desc="" class="" clickable="true" '
            'focused="true" bounds="[100,100][500,300]"><node text="Resume" content-desc="" '
            'class="" clickable="false" bounds="[150,150][300,200]" /></node>'
            '<node text="Other" content-desc="" class="" clickable="true" bounds="[600,100][900,300]" />'
            "</node></hierarchy>"
        )
        self.assertEqual(s.focused_node(nodes).bounds, (100, 100, 500, 300))
        self.assertEqual(s.focus_label(nodes), "Resume")
        self.assertTrue(s.is_focused(nodes, "Resume"))
        self.assertFalse(s.is_focused(nodes, "Other"))
        self.assertIsNone(s.focused_node([node("Resume")]))
        self.assertFalse(s.is_focused([node("Resume")], "Resume"))

    def test_presses_the_key_toward_the_target(self):
        here = node(bounds=(0, 0, 100, 100))
        self.assertEqual(s.dpad_toward(here, node(bounds=(0, 500, 100, 600))), "DPAD_DOWN")
        self.assertEqual(s.dpad_toward(here, node(bounds=(0, -500, 100, -400))), "DPAD_UP")
        self.assertEqual(s.dpad_toward(here, node(bounds=(700, 20, 800, 120))), "DPAD_RIGHT")
        self.assertEqual(s.dpad_toward(node(bounds=(700, 0, 800, 100)), here), "DPAD_LEFT")
        self.assertEqual(s.dpad_toward(None, here), "DPAD_DOWN")

    def test_swaps_the_axis_for_each_press_that_left_focus_in_place(self):
        here, target = node(bounds=(0, 0, 100, 100)), node(bounds=(700, 20, 800, 120))
        self.assertEqual(s.dpad_toward(here, target, 1), "DPAD_DOWN")
        self.assertEqual(s.dpad_toward(here, target, 2), "DPAD_RIGHT")
        self.assertEqual(s.dpad_toward(here, None, 0), "DPAD_DOWN")
        self.assertEqual(s.dpad_toward(here, None, 1), "DPAD_RIGHT")

    def test_seeks_toward_the_target_until_within_tolerance(self):
        self.assertEqual(s.seek_key(100, 168, 10), "DPAD_RIGHT")
        self.assertEqual(s.seek_key(200, 168, 10), "DPAD_LEFT")
        self.assertIsNone(s.seek_key(160, 168, 10))
        self.assertIsNone(s.seek_key(178, 168, 10))
        self.assertEqual(s.seek_key(179, 168, 10), "DPAD_LEFT")

    def test_reads_the_player_clock(self):
        nodes = [node("2:48"), node("-7:41"), node("Play")]
        self.assertEqual(s.player_clock(nodes), (168, 461))
        with self.assertRaises(s.Failed):
            s.player_clock([node("2:48")])

    def test_focus_walks_down_to_the_target_then_stops(self):
        def screen(row):
            rows = [
                node(label, bounds=(0, i * 100, 200, i * 100 + 90)) for i, label in enumerate("ABC")
            ]
            return [node(n.text, bounds=n.bounds, focused=i == row) for i, n in enumerate(rows)]

        dev = s.Device("adb", "emulator-5554")
        keys = []
        with (
            mock.patch.object(s.Device, "ui", side_effect=[screen(0), screen(1), screen(2)]),
            mock.patch.object(s.Device, "key", lambda self, name: keys.append(name)),
            mock.patch.object(s.time, "sleep"),
        ):
            dev.focus("C")
        self.assertEqual(keys, ["DPAD_DOWN", "DPAD_DOWN"])

    def test_focus_fails_in_bounded_presses_naming_where_it_is(self):
        stuck = [
            node("A", bounds=(0, 0, 200, 90), focused=True),
            node("Z", bounds=(0, 500, 200, 590)),
        ]
        dev = s.Device("adb", "emulator-5554")
        keys = []
        with (
            mock.patch.object(s.Device, "ui", return_value=stuck),
            mock.patch.object(s.Device, "key", lambda self, name: keys.append(name)),
            mock.patch.object(s.time, "sleep"),
            self.assertRaisesRegex(s.Failed, r"reach 'B' in 5 key presses.*on 'A'"),
        ):
            dev.focus("B", max_steps=5)
        self.assertEqual(len(keys), 5)


class TvRunTest(unittest.TestCase):
    """The tv run shoots the standard set every client shows in the store."""

    def test_the_tv_steps_shoot_the_standard_set(self):
        shot = re.findall(r"\"(\d\d-[a-z-]+\.png)\"", inspect.getsource(s.tv_shots))
        self.assertEqual(sorted(set(shot)), sorted(s.SHOTS))

    def test_the_tv_run_keeps_no_shot_list_of_its_own(self):
        self.assertFalse(hasattr(s, "TV_SHOTS"))

    def test_the_tv_emulator_boots_cold_so_its_clock_is_the_hosts(self):
        # A snapshot resumes the clock it was saved at, and the tv image ignores a telephony time.
        self.assertEqual(
            s.emulator_start(["android", "--no-metrics"], "google_tv", "tv"),
            ["android", "--no-metrics", "emulator", "start", "--cold", "google_tv"],
        )
        self.assertEqual(
            s.emulator_start(["android"], "medium_phone", "phone"),
            ["android", "emulator", "start", "medium_phone"],
        )

    def test_the_tv_renders_natively_at_1080p_and_320_dpi(self):
        self.assertEqual((s.TV_SIZE, s.TV_DENSITY), ((1920, 1080), 320))
        s.require_native_tv("Physical size: 1920x1080\n", "Physical density: 320\n")
        for size, density in (
            ("Physical size: 1920x1080\nOverride size: 1280x720\n", "Physical density: 320\n"),
            ("Physical size: 1920x1080\n", "Physical density: 213\n"),
            ("Physical size: 1920x1080\n", "Physical density: 320\nOverride density: 213\n"),
            ("Physical size: 1280x720\n", "Physical density: 320\n"),
        ):
            with self.subTest(size=size, density=density), self.assertRaises(s.Failed):
                s.require_native_tv(size, density)

    def test_sets_the_avd_density_in_its_config(self):
        self.assertEqual(
            s.with_lcd_density("a=1\nhw.lcd.density=213\nhw.lcd.width=1920\n", 320),
            "a=1\nhw.lcd.density=320\nhw.lcd.width=1920\n",
        )
        self.assertEqual(s.with_lcd_density("a=1\n", 320), "a=1\nhw.lcd.density=320\n")
        with tempfile.TemporaryDirectory() as d:
            home = Path(d)
            (home / "tv.avd").mkdir()
            (home / "tv.ini").write_text(f"avd.ini.encoding=UTF-8\npath={home / 'tv.avd'}\n")
            (home / "tv.avd" / "config.ini").write_text("hw.lcd.density=213\n")
            s.set_avd_density("tv", 320, {"ANDROID_AVD_HOME": d})
            self.assertEqual((home / "tv.avd" / "config.ini").read_text(), "hw.lcd.density=320\n")

    def test_every_shot_is_captured_by_the_device_not_upscaled_from_a_panel(self):
        self.assertFalse(hasattr(s.Device("adb", "emulator-5554"), "panel"))
        with tempfile.TemporaryDirectory() as d, mock.patch.object(s.time, "sleep"):
            dev = s.Device("adb", "emulator-5554")
            for got, ok in (((1280, 720), False), ((1920, 1080), True)):
                with (
                    mock.patch.object(s, "assert_clean"),
                    mock.patch.object(s.Device, "capture"),
                    mock.patch.object(s, "png_size", return_value=got),
                ):
                    if ok:
                        s.shoot(dev, Path(d), "01-home.png", s.TV_SIZE, [node("Home")])
                    else:
                        with self.assertRaisesRegex(s.Failed, "1280x720, not 1920x1080"):
                            s.shoot(dev, Path(d), "01-home.png", s.TV_SIZE, [node("Home")])

    def test_every_tv_text_entry_is_used(self):
        source = inspect.getsource(s)
        unused = [key for key in s.TV_TEXT if len(re.findall(rf'"{key}"(?!:)', source)) == 0]
        self.assertEqual(unused, [])


class AutoRunTest(unittest.TestCase):
    """The head unit has no UI tree: its taps scale from the size of what it captures."""

    @staticmethod
    def png(width, height):
        ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
        crc = struct.pack(">I", zlib.crc32(b"IHDR" + ihdr))
        return b"\x89PNG\r\n\x1a\n" + struct.pack(">I", 13) + b"IHDR" + ihdr + crc

    def test_a_tap_is_placed_by_each_axis_of_the_head_units_size(self):
        self.assertEqual(s.head_tap(40, 330, (800, 480)), (40, 330))
        self.assertEqual(s.head_tap(40, 330, (1280, 720)), (64, 495))
        self.assertEqual(s.head_tap(400, 120, (1920, 720)), (960, 180))

    def run_auto(self, size):
        sent = []

        class Head:
            def __init__(self, *_args, **_kwargs):
                self.stdin = self

            def write(self, text):
                sent.append(text.strip())
                command, _, path = text.strip().partition(" ")
                if command == "screenshot":
                    Path(path).write_bytes(AutoRunTest.png(*size))

            def flush(self):
                pass

            def terminate(self):
                pass

            def wait(self, _timeout):
                pass

        dev = mock.Mock()
        with (
            tempfile.TemporaryDirectory() as d,
            mock.patch.object(s, "physical_serial", return_value="phone"),
            mock.patch.object(s.os, "access", return_value=True),
            mock.patch.object(s, "Device", return_value=dev),
            mock.patch.object(s, "launch"),
            mock.patch.object(s.subprocess, "Popen", Head),
            mock.patch.object(s.time, "sleep"),
            contextlib.redirect_stdout(io.StringIO()),
        ):
            cwd = os.getcwd()
            os.chdir(d)
            try:
                s.run_auto("app.apk", {"ADB": "adb", "DHU": "dhu"})
            finally:
                os.chdir(cwd)
        return [c for c in sent if c.startswith("tap ")]

    def test_the_run_taps_at_the_places_of_the_size_the_head_unit_captures(self):
        self.assertEqual(
            self.run_auto((800, 480)),
            ["tap 40 330", "tap 40 80", "tap 400 200", "tap 400 120"],
        )
        self.assertEqual(
            self.run_auto((1280, 720)),
            ["tap 64 495", "tap 64 120", "tap 640 300", "tap 640 180"],
        )


if __name__ == "__main__":
    unittest.main()
