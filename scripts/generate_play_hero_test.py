#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Tests for scripts/generate_play_hero.py and play/artwork/hero/ assets.

Runs inside `python3 -m unittest discover -s scripts -p '*_test.py' -t scripts`
without requiring rsvg-convert (an extra end-to-end render test runs when
rsvg-convert is on PATH).
"""

from __future__ import annotations

import shutil
import struct
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zlib
from pathlib import Path

import generate_play_hero as gph

REPO_ROOT = Path(__file__).resolve().parent.parent
LOCALES_CONFIG = REPO_ROOT / "app" / "src" / "main" / "res" / "xml" / "locales_config.xml"
ANDROID_METADATA = REPO_ROOT / "play" / "metadata" / "android"
UNSUPPORTED_METADATA = REPO_ROOT / "play" / "metadata" / "unsupported"

REQUIRED_COPY_KEYS = (
    "p1_kicker",
    "p1_title_1",
    "p1_title_2",
    "p1_sub_1",
    "p1_sub_2",
    "step1_title",
    "step1_sub",
    "phone_status_pill",
    "p2_kicker",
    "p2_title_1",
    "p2_title_2",
    "p2_sub_1",
    "p2_sub_2",
    "step2_title",
    "step2_sub",
    "footer_kicker_1",
    "footer_kicker_2",
    "pills",
)
REQUIRED_PILLS = ("ps5", "ps4", "xbox", "switch", "steam", "8bitdo")


def _all_metadata_locales() -> set[str]:
    locales: set[str] = set()
    for base in (ANDROID_METADATA, UNSUPPORTED_METADATA):
        if base.is_dir():
            locales.update(d.name for d in base.iterdir() if d.is_dir())
    return locales


def _in_app_language_prefixes() -> set[str]:
    root = ET.parse(LOCALES_CONFIG).getroot()
    ns = "{http://schemas.android.com/apk/res/android}name"
    return {elem.attrib[ns] for elem in root.findall("locale")}


class GeneratePlayHeroTest(unittest.TestCase):
    def test_assets_and_fonts_exist(self) -> None:
        for asset in gph.REQUIRED_ASSETS:
            with self.subTest(asset=asset):
                path = gph.ASSETS_DIR / asset
                self.assertTrue(path.is_file(), f"Missing asset {path}")
                self.assertIsNotNone(gph.png_size(path), f"{path} is not a valid PNG")
        for font in gph.REQUIRED_FONTS:
            with self.subTest(font=font):
                path = gph.FONTS_DIR / font
                self.assertTrue(path.is_file(), f"Missing font {path}")
                header = path.read_bytes()[:4]
                self.assertIn(header, (b"\x00\x01\x00\x00", b"OTTO"))

    def test_strings_cover_every_metadata_and_in_app_locale(self) -> None:
        strings = gph.load_strings()
        metadata_locales = _all_metadata_locales()
        self.assertEqual(set(strings.keys()), metadata_locales)

        # Every language in locales_config.xml must match a locale entry (exact or language prefix).
        for app_lang in _in_app_language_prefixes():
            matched = any(loc == app_lang or loc.split("-")[0] == app_lang for loc in strings)
            self.assertTrue(matched, f"In-app locale {app_lang!r} missing from strings.json")

    def test_strings_schema_and_no_forbidden_copy(self) -> None:
        strings = gph.load_strings()
        for loc, copy in strings.items():
            with self.subTest(locale=loc):
                for key in REQUIRED_COPY_KEYS:
                    self.assertIn(key, copy)
                    if key != "pills":
                        self.assertIsInstance(copy[key], str)
                        self.assertTrue(copy[key].strip(), f"{loc}.{key} is empty")
                pills = copy["pills"]
                self.assertEqual(set(pills.keys()), set(REQUIRED_PILLS))
                for pkey in REQUIRED_PILLS:
                    for field in ("title", "line1", "line2"):
                        self.assertTrue(pills[pkey][field].strip(), f"{loc}.pills.{pkey}.{field} is empty")

                serialized = gph.json.dumps(copy, ensure_ascii=False).lower()
                self.assertNotIn("2ms", serialized, f"{loc} must not claim <2ms Wi-Fi latency")
                self.assertNotIn("2 ms", serialized, f"{loc} must not claim <2 ms Wi-Fi latency")
                self.assertNotIn("xonotic", serialized, f"{loc} must not display Xonotic on store banners")

                budgets = {
                    "p1_kicker": 34,
                    "p1_title_1": 18,
                    "p1_title_2": 18,
                    "p1_sub_1": 44,
                    "p1_sub_2": 44,
                    "step1_title": 24,
                    "step1_sub": 32,
                    "phone_status_pill": 26,
                    "p2_kicker": 44,
                    "p2_title_1": 18,
                    "p2_title_2": 18,
                    "p2_sub_1": 44,
                    "p2_sub_2": 44,
                    "step2_title": 32,
                    "step2_sub": 40,
                    "footer_kicker_1": 48,
                    "footer_kicker_2": 54,
                }
                for key, cap in budgets.items():
                    self.assertLessEqual(len(copy[key]), cap, f"{loc}.{key} ({len(copy[key])}) exceeds {cap}")
                if "fg_sub_1" in copy:
                    self.assertIsInstance(copy["fg_sub_1"], str)
                    self.assertTrue(copy["fg_sub_1"].strip(), f"{loc}.fg_sub_1 is empty")
                    self.assertLessEqual(len(copy["fg_sub_1"]), 44, f"{loc}.fg_sub_1 exceeds 44")
                for pkey in REQUIRED_PILLS:
                    self.assertLessEqual(len(pills[pkey]["title"]), 21, f"{loc}.pills.{pkey}.title too long")
                    self.assertLessEqual(len(pills[pkey]["line1"]), 28, f"{loc}.pills.{pkey}.line1 too long")
                    self.assertLessEqual(len(pills[pkey]["line2"]), 28, f"{loc}.pills.{pkey}.line2 too long")

    def test_generated_svgs_are_valid_xml_for_all_locales(self) -> None:
        strings = gph.load_strings()
        for loc, copy in strings.items():
            for vx, vw in ((0, 1080), (1080, 1080), (0, 2160)):
                with self.subTest(locale=loc, view_x=vx, view_w=vw):
                    svg = gph.build_svg(loc, copy, view_x=vx, view_w=vw)
                    root = ET.fromstring(svg)
                    self.assertEqual(root.attrib["width"], str(vw))
                    self.assertEqual(root.attrib["height"], "1920")
                    self.assertEqual(root.attrib["viewBox"], f"{vx} 0 {vw} 1920")
                    lowered = svg.lower()
                    self.assertNotIn("2ms", lowered)
                    self.assertNotIn("xonotic", lowered)

    def test_prune_for_play_keeps_exactly_eight_shots(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            raw_shots = (
                "01_dashboard.png",
                "02_setup_input.png",
                "03_setup_connection.png",
                "04_connections.png",
                "05_slot_detail.png",
                "06_settings.png",
                "08_gamepad.png",
                "09_touchpad.png",
            )
            for name in raw_shots + (gph.PANEL1_NAME, gph.PANEL2_NAME):
                (d / name).write_bytes(b"stub")
            removed = gph.prune_for_play(d)
            self.assertEqual(set(removed), set(gph.PRUNED_PHONE_SCREENS))
            remaining = sorted(p.name for p in d.glob("*.png"))
            self.assertEqual(len(remaining), 8)
            self.assertEqual(remaining[:2], [gph.PANEL1_NAME, gph.PANEL2_NAME])

    def test_status_bar_detection_and_crop_clip_path(self) -> None:
        # Committed cropped captures must not trigger system-bar cropping.
        src = ANDROID_METADATA / "en-US" / "images" / "phoneScreenshots" / "05_slot_detail.png"
        self.assertFalse(gph.has_android_status_bar(src))

        # Synthetic 300x600 dark PNG with bright top-left clock and top-right icons must trigger it.
        w, h = 300, 600
        raw = bytearray()
        for y in range(h):
            raw.append(0)
            row = bytearray(w * 3)
            if 6 <= y <= 16:
                for x in range(10, 50):
                    row[x * 3 : x * 3 + 3] = b"\xe0\xe6\xff"
                for x in range(245, 290):
                    row[x * 3 : x * 3 + 3] = b"\xe0\xe6\xff"
            raw.extend(row)

        def chunk(tag: bytes, payload: bytes) -> bytes:
            return struct.pack(">I", len(payload)) + tag + payload + struct.pack(">I", zlib.crc32(tag + payload) & 0xFFFFFFFF)

        png_bytes = (
            b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(bytes(raw)))
            + chunk(b"IEND", b"")
        )
        with tempfile.TemporaryDirectory() as tmp:
            synth = Path(tmp) / "api35_capture.png"
            synth.write_bytes(png_bytes)
            self.assertTrue(gph.has_android_status_bar(synth))

        copy = gph.load_strings()["en-US"]
        svg_cropped = gph.build_svg("en-US", copy, view_x=0, view_w=1080, crop_system_bars=True)
        svg_plain = gph.build_svg("en-US", copy, view_x=0, view_w=1080, crop_system_bars=False)
        ET.fromstring(svg_cropped)
        self.assertIn('id="pixelAppClip"', svg_cropped)
        self.assertNotIn('id="pixelAppClip"', svg_plain)

    def test_generated_feature_graphic_svgs_are_valid_xml_for_all_locales(self) -> None:
        strings = gph.load_strings()
        for loc, copy in strings.items():
            for crop_bars in (False, True):
                with self.subTest(locale=loc, crop_system_bars=crop_bars):
                    svg = gph.build_feature_graphic_svg(loc, copy, crop_system_bars=crop_bars)
                    root = ET.fromstring(svg)
                    self.assertEqual(root.attrib["width"], "1024")
                    self.assertEqual(root.attrib["height"], "500")
                    self.assertEqual(root.attrib["viewBox"], "0 0 1024 500")
                    lowered = svg.lower()
                    self.assertNotIn("2ms", lowered)
                    self.assertNotIn("xonotic", lowered)
                    if crop_bars:
                        self.assertIn('id="fgAppClip"', svg)
                    else:
                        self.assertNotIn('id="fgAppClip"', svg)

    def test_committed_feature_graphics_exist_for_all_locales(self) -> None:
        for loc in sorted(gph.load_strings()):
            with self.subTest(locale=loc):
                fg_dir = gph.find_committed_locale_dir(loc) / "images" / "featureGraphic"
                pngs = sorted(fg_dir.glob("*.png"))
                self.assertEqual(
                    [p.name for p in pngs],
                    [gph.feature_graphic_name(loc)],
                    f"Expected single {gph.feature_graphic_name(loc)} in {fg_dir}",
                )
                self.assertEqual(gph.png_size(pngs[0]), gph.FEATURE_GRAPHIC_SIZE)

    @unittest.skipUnless(shutil.which("rsvg-convert"), "rsvg-convert not installed")
    def test_render_locale_end_to_end(self) -> None:
        src = ANDROID_METADATA / "en-US" / "images" / "phoneScreenshots" / "05_slot_detail.png"
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "phone"
            fg_dir = Path(tmp) / "fg"
            p1, p2 = gph.render_locale("en-US", src, out, feature_graphic_dir=fg_dir)
            fg = fg_dir / gph.feature_graphic_name("en-US")
            self.assertEqual(gph.png_size(p1), (1080, 1920))
            self.assertEqual(gph.png_size(p2), (1080, 1920))
            self.assertEqual(gph.png_size(fg), gph.FEATURE_GRAPHIC_SIZE)
            # Guard against librsvg silently dropping external <image> assets:
            # full photographic panels are always well over 300 KB and feature graphics > 150 KB.
            self.assertGreater(p1.stat().st_size, 300_000)
            self.assertGreater(p2.stat().st_size, 300_000)
            self.assertGreater(fg.stat().st_size, 150_000)


if __name__ == "__main__":
    unittest.main()
