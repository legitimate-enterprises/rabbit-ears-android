"""The pure parts of screenshots.py: its env check, UI tree reading, seek and layout checks."""

import struct
import tempfile
import unittest
import zlib
from pathlib import Path
from types import MappingProxyType
from unittest import mock

import screenshots as s


def node(text="", desc="", bounds=(0, 0, 10, 10), clickable=False):
    return s.Node(text, desc, "", clickable, bounds)


class EnvTest(unittest.TestCase):
    def test_names_each_missing_or_blank_variable(self):
        env = {name: "x" for name in s.REQUIRED}
        self.assertEqual(s.missing_env(env), [])
        env["SCREENSHOTS_PASSWORD"] = " "
        del env["SCREENSHOTS_GUEST_EMAIL"]
        self.assertEqual(s.missing_env(env), ["SCREENSHOTS_PASSWORD", "SCREENSHOTS_GUEST_EMAIL"])

    def test_main_refuses_to_run_without_them(self):
        self.assertEqual(s.main(["screenshots.py", "phone", "app.apk"], {}), 1)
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


if __name__ == "__main__":
    unittest.main()
