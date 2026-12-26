#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Unit tests for Android TV metadata validation in scripts/check_play_metadata.py."""

import struct
import tempfile
import unittest
from pathlib import Path

import check_play_metadata


def write_fake_png(path: Path, width: int, height: int, color_type: int = 2):
    path.parent.mkdir(parents=True, exist_ok=True)
    ihdr = struct.pack(">IIBBBBB", width, height, 8, color_type, 0, 0, 0)
    data = b"\x89PNG\r\n\x1a\n" + struct.pack(">I", len(ihdr)) + b"IHDR" + ihdr + b"\x00\x00\x00\x00"
    path.write_bytes(data)


class PlayTvMetadataTest(unittest.TestCase):
    def test_absent_tv_folders_produce_no_errors(self):
        with tempfile.TemporaryDirectory() as tmp:
            images = Path(tmp) / "images"
            images.mkdir()
            errors = []
            check_play_metadata.check_tv_assets("en-US", images, errors)
            self.assertEqual([], errors)

    def test_empty_tv_folders_fail_once_created(self):
        with tempfile.TemporaryDirectory() as tmp:
            images = Path(tmp) / "images"
            (images / "tvScreenshots").mkdir(parents=True)
            (images / "tvBanner").mkdir(parents=True)
            errors = []
            check_play_metadata.check_tv_assets("en-US", images, errors)
            self.assertEqual(2, len(errors))
            self.assertTrue(any("tvScreenshots" in e for e in errors))
            self.assertTrue(any("tvBanner" in e for e in errors))

    def test_valid_tv_banner_and_screenshots_pass(self):
        with tempfile.TemporaryDirectory() as tmp:
            images = Path(tmp) / "images"
            write_fake_png(images / "tvBanner" / "banner.png", 1280, 720, color_type=2)
            write_fake_png(images / "tvScreenshots" / "01.png", 1920, 1080, color_type=2)
            write_fake_png(images / "tvScreenshots" / "02.png", 1280, 720, color_type=6)
            errors = []
            check_play_metadata.check_tv_assets("en-US", images, errors)
            self.assertEqual([], errors)

    def test_rejects_portrait_screenshot_and_alpha_banner(self):
        with tempfile.TemporaryDirectory() as tmp:
            images = Path(tmp) / "images"
            write_fake_png(images / "tvBanner" / "banner.png", 1280, 720, color_type=6)
            write_fake_png(images / "tvScreenshots" / "01.png", 1080, 1920, color_type=2)
            write_fake_png(images / "tvScreenshots" / "02.png", 640, 360, color_type=2)
            errors = []
            check_play_metadata.check_tv_assets("en-US", images, errors)
            self.assertEqual(4, len(errors))
            self.assertTrue(any("opaque" in e for e in errors))
            self.assertTrue(any("landscape 16:9" in e for e in errors))
            self.assertTrue(any("outside 1280x720..3840x2160" in e for e in errors))


if __name__ == "__main__":
    unittest.main()
