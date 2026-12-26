#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
"""Lint play/metadata against Play Console limits before anything ships.

Errors (exit 1): text over Play's length caps, screenshot counts outside
2..8, PNG dimensions outside the allowed range for the form factor,
wrongly sized feature graphics or icons, TV screenshots/banners once their
directories exist (missing TV assets fail only once the folder exists so
empty directories are never populated with fake captures), and, when
EXPECTED_VERSION_CODE is set (the release workflow passes the code derived
from the tag), a locale missing changelogs/<code>.txt so a release can
never ship without its per-locale release notes.
Warnings (exit 0): assets Play treats as optional-but-recommended that are
missing from a locale (its feature graphic or the 512x512 icon).

Zero dependencies: PNG dimensions and color type come straight from IHDR.
"""

import os
import struct
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent / "play" / "metadata" / "android"
EXPECTED_CODE = os.environ.get("EXPECTED_VERSION_CODE", "").strip()

TEXT_LIMITS = {
    "title.txt": 30,
    "short_description.txt": 80,
    "full_description.txt": 4000,
}
CHANGELOG_LIMIT = 500

SCREENSHOT_DIRS = {
    "phoneScreenshots": (320, 3840),
    "sevenInchScreenshots": (320, 3840),
    "tenInchScreenshots": (1080, 7680),
}
TV_SCREENSHOT_DIR = "tvScreenshots"
TV_SCREENSHOT_WIDTH_RANGE = (1280, 3840)
TV_SCREENSHOT_HEIGHT_RANGE = (720, 2160)
TV_BANNER_DIR = "tvBanner"
TV_BANNER_SIZE = (1280, 720)

SHOT_COUNT_RANGE = (2, 8)
FEATURE_GRAPHIC_SIZE = (1024, 500)
ICON_SIZE = (512, 512)
PNG_ALPHA_COLOR_TYPES = (4, 6)  # grayscale+alpha, RGBA


def png_info(path):
    """Returns (width, height, color_type) from a PNG IHDR chunk, or None."""
    with open(path, "rb") as f:
        header = f.read(26)
    if len(header) < 26 or header[:8] != b"\x89PNG\r\n\x1a\n" or header[12:16] != b"IHDR":
        return None
    width, height = struct.unpack(">II", header[16:24])
    color_type = header[25]
    return width, height, color_type


def png_size(path):
    info = png_info(path)
    return (info[0], info[1]) if info is not None else None


def check_tv_assets(locale, images, errors):
    """Validate Android TV Play Console assets only once their folders exist."""
    tv_shots_dir = images / TV_SCREENSHOT_DIR
    if tv_shots_dir.is_dir():
        shots = sorted(tv_shots_dir.glob("*.png"))
        low, high = SHOT_COUNT_RANGE
        if not shots:
            errors.append(f"{locale}/images/{TV_SCREENSHOT_DIR}: no TV screenshots committed")
        elif not low <= len(shots) <= high:
            errors.append(
                f"{locale}/images/{TV_SCREENSHOT_DIR}: {len(shots)} screenshots, Play allows {low} to {high}"
            )
        w_min, w_max = TV_SCREENSHOT_WIDTH_RANGE
        h_min, h_max = TV_SCREENSHOT_HEIGHT_RANGE
        for shot in shots:
            info = png_info(shot)
            if info is None:
                errors.append(f"{locale}: {shot.name} in {TV_SCREENSHOT_DIR} is not a valid PNG")
                continue
            w, h, _ = info
            if w <= h or w * 9 != h * 16:
                errors.append(
                    f"{locale}/images/{TV_SCREENSHOT_DIR}/{shot.name}: {w}x{h} must be landscape 16:9"
                )
            if not (w_min <= w <= w_max and h_min <= h <= h_max):
                errors.append(
                    f"{locale}/images/{TV_SCREENSHOT_DIR}/{shot.name}: {w}x{h} outside "
                    f"{w_min}x{h_min}..{w_max}x{h_max}"
                )

    tv_banner_dir = images / TV_BANNER_DIR
    if tv_banner_dir.is_dir():
        banners = sorted(tv_banner_dir.glob("*.png"))
        if not banners:
            errors.append(f"{locale}/images/{TV_BANNER_DIR}: no 1280x720 TV banner committed")
        for banner in banners:
            info = png_info(banner)
            if info is None:
                errors.append(f"{locale}: {banner.name} in {TV_BANNER_DIR} is not a valid PNG")
                continue
            w, h, color_type = info
            if (w, h) != TV_BANNER_SIZE:
                errors.append(
                    f"{locale}/images/{TV_BANNER_DIR}/{banner.name}: must be "
                    f"{TV_BANNER_SIZE[0]}x{TV_BANNER_SIZE[1]}, got {(w, h)}"
                )
            if color_type in PNG_ALPHA_COLOR_TYPES:
                errors.append(
                    f"{locale}/images/{TV_BANNER_DIR}/{banner.name}: Play TV banner must be opaque (no alpha channel)"
                )


def check_locale(locale_dir, expected_code=EXPECTED_CODE, errors=None, warnings=None):
    if errors is None:
        errors = []
    if warnings is None:
        warnings = []
    locale = locale_dir.name
    for name, limit in TEXT_LIMITS.items():
        path = locale_dir / name
        if not path.exists():
            errors.append(f"{locale}: missing {name}")
            continue
        length = len(path.read_text(encoding="utf-8").rstrip("\n"))
        if length > limit:
            errors.append(f"{locale}/{name}: {length} chars exceeds Play's {limit}")
    for changelog in sorted((locale_dir / "changelogs").glob("*.txt")):
        length = len(changelog.read_text(encoding="utf-8").rstrip("\n"))
        if length > CHANGELOG_LIMIT:
            errors.append(
                f"{locale}/changelogs/{changelog.name}: {length} chars exceeds Play's {CHANGELOG_LIMIT}"
            )
    if expected_code and not (locale_dir / "changelogs" / f"{expected_code}.txt").exists():
        errors.append(
            f"{locale}: missing changelogs/{expected_code}.txt, write the release notes before tagging"
        )
    images = locale_dir / "images"
    for dirname, (side_min, side_max) in SCREENSHOT_DIRS.items():
        shots = sorted((images / dirname).glob("*.png"))
        low, high = SHOT_COUNT_RANGE
        if not shots:
            errors.append(f"{locale}/images/{dirname}: no screenshots committed")
            continue
        if not low <= len(shots) <= high:
            errors.append(
                f"{locale}/images/{dirname}: {len(shots)} screenshots, Play allows {low} to {high}"
            )
        for shot in shots:
            size = png_size(shot)
            if size is None:
                errors.append(f"{locale}: {shot.name} in {dirname} is not a valid PNG")
                continue
            w, h = size
            ratio_ok = (w * 9 == h * 16) or (w * 16 == h * 9)
            if not ratio_ok:
                errors.append(f"{locale}/images/{dirname}/{shot.name}: {w}x{h} is not 16:9 or 9:16")
            if not (side_min <= w <= side_max and side_min <= h <= side_max):
                errors.append(
                    f"{locale}/images/{dirname}/{shot.name}: {w}x{h} outside {side_min}..{side_max} per side"
                )
    graphics = sorted((images / "featureGraphic").glob("*.png"))
    if not graphics:
        warnings.append(f"{locale}: no feature graphic committed")
    for graphic in graphics:
        if png_size(graphic) != FEATURE_GRAPHIC_SIZE:
            errors.append(
                f"{locale}/images/featureGraphic/{graphic.name}: must be "
                f"{FEATURE_GRAPHIC_SIZE[0]}x{FEATURE_GRAPHIC_SIZE[1]}, got {png_size(graphic)}"
            )
    icons = sorted((images / "icon").glob("*.png"))
    if not icons:
        warnings.append(f"{locale}: no 512x512 store icon committed")
    for icon in icons:
        if png_size(icon) != ICON_SIZE:
            errors.append(f"{locale}/images/icon/{icon.name}: must be 512x512, got {png_size(icon)}")
    check_tv_assets(locale, images, errors)
    return errors, warnings


def main():
    if not ROOT.is_dir():
        print(f"::error::{ROOT} not found")
        return 1
    errors = []
    warnings = []
    locales = sorted(d for d in ROOT.iterdir() if d.is_dir())
    for locale_dir in locales:
        check_locale(locale_dir, expected_code=EXPECTED_CODE, errors=errors, warnings=warnings)
    for message in warnings:
        print(f"::warning::{message}")
    for message in errors:
        print(f"::error::{message}")
    print(f"Checked {len(locales)} locales: {len(errors)} errors, {len(warnings)} warnings.")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
