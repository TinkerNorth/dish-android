#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-3.0-or-later
# Copyright (C) 2026 Dish contributors.
"""Generate localized panoramic Google Play Store hero phone screenshots and feature graphics.

Renders a continuous 2160x1920 two-panel spread ("C1-A" layout) directly into
two Play-compliant 1080x1920 portrait PNGs:

  - 00a_hero_wireless.png  (left panel: DualSense -> USB-C -> Pixel 10 Pro + PS5/PS4/Xbox pills)
  - 00b_hero_bigscreen.png (right panel: Wi-Fi waves -> Wall-mounted 4K OLED TV + Switch/Steam/8BitDo pills)

And optionally renders the matching 1024x500 Google Play Store feature graphic
(`hero-wireless-<locale>.png`) sharing the same hardware cutouts, OFL fonts,
and audited localized copy.

Every locale's freshly captured `05_slot_detail.png` is composited live inside
the AOSP Pixel 10 Pro bezel frame, and typography uses bundled OFL static fonts
via a private Fontconfig configuration so Linux CI and macOS produce identical
renders.

Dependencies: Python 3 standard library + `rsvg-convert` (`librsvg2-bin` on
Debian/Ubuntu, `librsvg` on macOS).
"""

from __future__ import annotations

import argparse
import concurrent.futures
import html
import json
import math
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import zlib
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
HERO_DIR = REPO_ROOT / "play" / "artwork" / "hero"
ASSETS_DIR = HERO_DIR / "assets"
FONTS_DIR = HERO_DIR / "fonts"
STRINGS_PATH = HERO_DIR / "strings.json"

PANEL1_NAME = "00a_hero_wireless.png"
PANEL2_NAME = "00b_hero_bigscreen.png"
FEATURE_GRAPHIC_SIZE = (1024, 500)
SOURCE_SCREEN_NAME = "05_slot_detail.png"
# Google Play allows 2..8 screenshots per form factor. Adding the 2 panoramic
# hero panels replaces 05_slot_detail.png (already featured inside the Pixel 10
# Pro on panel 1) and 06_settings.png so the final phoneScreenshots/ set stays
# at exactly 8 images.
PRUNED_PHONE_SCREENS = ("05_slot_detail.png", "06_settings.png")

REQUIRED_ASSETS = (
    "ctrl_dualsense_cobalt.png",
    "ctrl_ps5.png",
    "ctrl_ps4.png",
    "ctrl_xbox.png",
    "ctrl_switch.png",
    "ctrl_steam.png",
    "ctrl_8bitdo.png",
    "dish_logo_cyan.png",
    "pixel_10_pro_frame.png",
    "tv_wall_soundbar.png",
)

REQUIRED_FONTS = (
    "PlusJakartaSans-Medium.ttf",
    "PlusJakartaSans-SemiBold.ttf",
    "PlusJakartaSans-Bold.ttf",
    "PlusJakartaSans-ExtraBold.ttf",
    "JetBrainsMono-Bold.ttf",
)

SANS_FONT = "Plus Jakarta Sans"
MONO_FONT = "JetBrains Mono"

CONTROLLERS = (
    {
        "key": "ps5",
        "panel": 1,
        "col": 0,
        "img": "ctrl_ps5.png",
        "brand_tag": "PS5",
        "brand_primary": "#0070D1",
        "brand_bright": "#5CC8FF",
        "brand_glow": "#2D9CFF",
        "tag_bg": "#0070D1",
        "tag_fg": "#FFFFFF",
        "card_bg_top": "#122346",
        "card_bg_bot": "#070E22",
        "rot": -4.0,
        "scale": 1.04,
    },
    {
        "key": "ps4",
        "panel": 1,
        "col": 1,
        "img": "ctrl_ps4.png",
        "brand_tag": "PS4",
        "brand_primary": "#003791",
        "brand_bright": "#4DA6FF",
        "brand_glow": "#0066CC",
        "tag_bg": "#003791",
        "tag_fg": "#FFFFFF",
        "card_bg_top": "#0A1B42",
        "card_bg_bot": "#050B1D",
        "rot": -3.0,
        "scale": 1.03,
    },
    {
        "key": "xbox",
        "panel": 1,
        "col": 2,
        "img": "ctrl_xbox.png",
        "brand_tag": "XBOX",
        "brand_primary": "#107C10",
        "brand_bright": "#4CE05A",
        "brand_glow": "#107C10",
        "tag_bg": "#107C10",
        "tag_fg": "#FFFFFF",
        "card_bg_top": "#0B2412",
        "card_bg_bot": "#050E09",
        "rot": 3.0,
        "scale": 1.04,
    },
    {
        "key": "switch",
        "panel": 2,
        "col": 0,
        "img": "ctrl_switch.png",
        "brand_tag": "SWITCH",
        "brand_primary": "#E60012",
        "brand_bright": "#FF5B66",
        "brand_glow": "#E60012",
        "tag_bg": "#E60012",
        "tag_fg": "#FFFFFF",
        "card_bg_top": "#2A0B13",
        "card_bg_bot": "#10060B",
        "rot": -3.0,
        "scale": 1.04,
    },
    {
        "key": "steam",
        "panel": 2,
        "col": 1,
        "img": "ctrl_steam.png",
        "brand_tag": "STEAM",
        "brand_primary": "#2A475E",
        "brand_bright": "#66C0F4",
        "brand_glow": "#66C0F4",
        "tag_bg": "#1B2838",
        "tag_fg": "#66C0F4",
        "card_bg_top": "#182A3F",
        "card_bg_bot": "#0A121E",
        "rot": 0.0,
        "scale": 1.04,
    },
    {
        "key": "8bitdo",
        "panel": 2,
        "col": 2,
        "img": "ctrl_8bitdo.png",
        "brand_tag": "8BITDO+",
        "brand_primary": "#D94F4F",
        "brand_bright": "#FF9E8F",
        "brand_glow": "#F28B82",
        "tag_bg": "#C83E4D",
        "tag_fg": "#FFFFFF",
        "card_bg_top": "#251424",
        "card_bg_bot": "#0C0918",
        "rot": -3.0,
        "scale": 1.03,
    },
)


def esc(text: str) -> str:
    return html.escape(text, quote=True)


def feature_graphic_name(locale_id: str) -> str:
    return f"hero-wireless-{locale_id}.png"


def load_strings(path: Path = STRINGS_PATH) -> dict[str, dict]:
    return json.loads(path.read_text(encoding="utf-8"))


def fit_font_size(text: str, base: float, max_chars: int, floor: float) -> float:
    """Gently reduce font size for longer translations so lines stay within column bounds."""
    n = len(text)
    if n <= max_chars:
        return base
    scaled = base * (max_chars / n)
    return max(floor, round(scaled, 1))


def png_size(path: Path) -> tuple[int, int] | None:
    with open(path, "rb") as f:
        header = f.read(24)
    if len(header) < 24 or header[:8] != b"\x89PNG\r\n\x1a\n":
        return None
    return struct.unpack(">II", header[16:24])


def has_android_status_bar(path: Path) -> bool:
    """Detect whether a portrait PNG capture includes an Android system status bar.

    API 35 emulator captures (Store Screenshots workflow) include the real
    Android status bar (clock on top-left, Wi-Fi/signal/battery on top-right,
    dark center punch-hole band) and bottom gesture bar, whereas older cropped
    captures start directly at Dish's top app content. Inspecting only the top
    ~3.2% scanlines lets the Pixel 10 Pro bezel strip the emulator's duplicate
    system bars cleanly without requiring Pillow.
    """
    data = path.read_bytes()
    if len(data) < 24 or data[:8] != b"\x89PNG\r\n\x1a\n":
        return False
    pos = 8
    w = h = bd = ct = 0
    idat = bytearray()
    while pos + 12 <= len(data):
        ln = struct.unpack(">I", data[pos : pos + 4])[0]
        typ = data[pos + 4 : pos + 8]
        chunk = data[pos + 8 : pos + 8 + ln]
        pos += 12 + ln
        if typ == b"IHDR" and len(chunk) >= 10:
            w, h, bd, ct = struct.unpack(">IIBB", chunk[:10])
        elif typ == b"IDAT":
            idat.extend(chunk)
    if bd != 8 or ct not in (2, 6) or h < 200 or w < 200:
        return False

    bpp = 4 if ct == 6 else 3
    stride = w * bpp
    y_min = max(4, int(h * 0.004))
    y_max = min(h, max(56, int(h * 0.032)))
    try:
        raw = zlib.decompressobj().decompress(bytes(idat), y_max * (stride + 1))
    except zlib.error:
        return False
    if len(raw) < y_max * (stride + 1):
        return False

    prev = bytearray(stride)
    idx = 0
    left_bright = right_bright = mid_bright = 0
    x_left_end = int(w * 0.25)
    x_right_start = int(w * 0.75)
    x_mid_start = int(w * 0.38)
    x_mid_end = int(w * 0.62)

    for y in range(y_max):
        flt = raw[idx]
        idx += 1
        row = bytearray(raw[idx : idx + stride])
        idx += stride
        if flt == 1:
            for j in range(bpp, stride):
                row[j] = (row[j] + row[j - bpp]) & 0xFF
        elif flt == 2:
            for j in range(stride):
                row[j] = (row[j] + prev[j]) & 0xFF
        elif flt == 3:
            for j in range(stride):
                a = row[j - bpp] if j >= bpp else 0
                row[j] = (row[j] + ((a + prev[j]) >> 1)) & 0xFF
        elif flt == 4:
            for j in range(stride):
                a = row[j - bpp] if j >= bpp else 0
                b = prev[j]
                c = prev[j - bpp] if j >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
                row[j] = (row[j] + pr) & 0xFF
        prev = row
        if y < y_min:
            continue
        for x in range(0, w, 2):
            off = x * bpp
            if max(row[off], row[off + 1], row[off + 2]) > 140:
                if x < x_left_end:
                    left_bright += 1
                elif x >= x_right_start:
                    right_bright += 1
                elif x_mid_start <= x < x_mid_end:
                    mid_bright += 1

    return left_bright >= 40 and right_bright >= 60 and mid_bright < 40


def _plug_straight(x: float, y: float, angle: float, uid: str) -> str:
    return f"""
    <g transform="translate({x:.1f},{y:.1f}) rotate({angle:.1f})">
      <defs>
        <linearGradient id="sp_{uid}" x1="0%" y1="0%" x2="100%" y2="0%">
          <stop offset="0%" stop-color="#192136"/><stop offset="32%" stop-color="#51658B"/>
          <stop offset="65%" stop-color="#293652"/><stop offset="100%" stop-color="#0F1524"/>
        </linearGradient>
      </defs>
      <rect x="-8.5" y="-4" width="17" height="7" rx="2" fill="#8C9DBB"/>
      <rect x="-11.5" y="1" width="23" height="34" rx="5" fill="url(#sp_{uid})" stroke="#6880AA" stroke-opacity="0.55" stroke-width="1.2"/>
      <rect x="-11.5" y="9" width="23" height="4" fill="#4FE3FF"/>
      <path d="M -7.5,35 L 7.5,35 L 5.5,48 L -5.5,48 Z" fill="#172034" stroke="#364666" stroke-width="1"/>
    </g>"""


def _plug_right_angle(x: float, y: float, angle: float, uid: str) -> str:
    return f"""
    <g transform="translate({x:.1f},{y:.1f}) rotate({angle:.1f})">
      <defs>
        <linearGradient id="rp_{uid}" x1="0%" y1="0%" x2="0%" y2="100%">
          <stop offset="0%" stop-color="#536891"/><stop offset="45%" stop-color="#26334E"/><stop offset="100%" stop-color="#111829"/>
        </linearGradient>
      </defs>
      <rect x="-8.5" y="-4" width="17" height="7" rx="2" fill="#95A7C7"/>
      <path d="M -11,1 L 11,1 A 4,4 0 0 1 15,5 L 15,21 A 6,6 0 0 1 9,27 L -26,27 L -26,9 L -11,9 Z"
            fill="url(#rp_{uid})" stroke="#6880AA" stroke-opacity="0.58" stroke-width="1.2"/>
      <rect x="-20" y="9" width="4.5" height="18" fill="#4FE3FF"/>
      <path d="M -26,11 L -26,25 L -40,23 L -40,13 Z" fill="#172034" stroke="#364666" stroke-width="1"/>
    </g>"""


def _build_cable_90(
    uid: str,
    ctrl_port: tuple[float, float],
    ctrl_angle: float,
    phone_port: tuple[float, float],
    ph_rot: float,
    ds_cx: float,
    ds_w: float,
    ph_cx: float,
    ph_w: float,
) -> str:
    cx, cy = ctrl_port
    px, py = phone_port
    cr = math.radians(ctrl_angle)
    cdx, cdy = -math.sin(cr), math.cos(cr)
    c_tip_x, c_tip_y = cx + 46 * cdx, cy + 46 * cdy

    pr = math.radians(ph_rot)
    cos_p, sin_p = math.cos(pr), math.sin(pr)
    lx, ly = -39.0, 18.0
    p_tip_x = px + lx * cos_p - ly * sin_p
    p_tip_y = py + lx * sin_p + ly * cos_p
    pdx, pdy = -cos_p, -sin_p

    ds_right = ds_cx + ds_w * 0.48
    ph_left = ph_cx - ph_w * 0.50
    mx = max(min((ds_right + ph_left) / 2.0 + 18.0, ph_left - 24.0), ds_right + 44.0)
    my = (cy + py) * 0.50 + 18.0
    m_tx, m_ty = 0.20, 0.98
    p1x, p1y = c_tip_x + cdx * 108.0, c_tip_y + cdy * 108.0
    p2x, p2y = mx - m_tx * 150.0, my - m_ty * 150.0
    q1x, q1y = mx + m_tx * 228.0, my + m_ty * 228.0
    q2x, q2y = p_tip_x + pdx * 215.0, p_tip_y + pdy * 215.0

    path_d = (
        f"M {c_tip_x:.1f},{c_tip_y:.1f} "
        f"C {p1x:.1f},{p1y:.1f} {p2x:.1f},{p2y:.1f} {mx:.1f},{my:.1f} "
        f"C {q1x:.1f},{q1y:.1f} {q2x:.1f},{q2y:.1f} {p_tip_x:.1f},{p_tip_y:.1f}"
    )
    cord = f"""
    <g fill="none" stroke-linecap="round" filter="url(#cordSh)">
      <path d="{path_d}" stroke="#4FE3FF" stroke-width="16" opacity="0.14" filter="url(#blur14)"/>
      <path d="{path_d}" stroke="#11182B" stroke-width="12.5"/>
      <path d="{path_d}" stroke="#23304D" stroke-width="8.5"/>
      <path d="{path_d}" stroke="#475C85" stroke-width="6.5" stroke-dasharray="3 6" opacity="0.34"/>
      <path d="{path_d}" stroke="#8EB3E6" stroke-width="2.0" stroke-opacity="0.46"/>
      <path d="{path_d}" stroke="#4FE3FF" stroke-width="2.2" stroke-dasharray="18 42" opacity="0.72"/>
    </g>"""
    return (
        f"<g>{cord}"
        f"{_plug_straight(cx, cy, ctrl_angle, uid + 'c')}"
        f"{_plug_right_angle(px, py, ph_rot, uid + 'p')}</g>"
    )


def _build_phone_composite(
    ph_cx: float,
    ph_cy: float,
    ph_w: float,
    ph_rot: float,
    status_pill_text: str,
    screen_href: str,
    *,
    crop_system_bars: bool = False,
) -> str:
    """Composite a locale's live 05_slot_detail.png inside the real AOSP Pixel 10 Pro bezel."""
    # Exact AOSP skins/pixel_10_pro layout ratios:
    # outer bezel: 1408 x 2965, display window: x=59, y=60, w=1280, h=2856, corner_radius=99
    ph_h = ph_w * (2965.0 / 1408.0)
    sx = -ph_w / 2.0 + ph_w * (59.0 / 1408.0)
    sy = -ph_h / 2.0 + ph_h * (60.0 / 2965.0)
    sw = ph_w * (1280.0 / 1408.0)
    sh = ph_h * (2856.0 / 2965.0)
    sr = ph_w * (99.0 / 1408.0)

    # Top status bar (9:41 + Wi-Fi + battery) and bottom Dish streaming pill + gesture bar
    status_h = sh * 0.056
    pill_fs = fit_font_size(status_pill_text, 10.6, 23, 8.8)

    if crop_system_bars:
        # Live API 35 captures include the emulator's own top Android status bar
        # (~3.6% of height) and bottom gesture pill (~2.5% of height). Clip both
        # out so only the Pixel 10 Pro's clean 9:41 status bar and Dish's bottom
        # streaming pill appear, with minimal horizontal zoom (1.03x).
        img_w = sw * 1.03
        img_h = img_w * (1920.0 / 1080.0)
        img_x = sx - (img_w - sw) / 2.0
        top_trim = img_h * 0.036
        bot_trim = img_h * 0.025
        top_pad = 16.0
        app_clip_y = sy + status_h + top_pad
        app_clip_h = img_h - top_trim - bot_trim
        img_y = app_clip_y - top_trim
        footer_y = app_clip_y + app_clip_h
        footer_h = (sy + sh) - footer_y
        pill_y = footer_y + (footer_h - 34.0 - 20.0) / 2.0
        app_markup = f"""
            <g clip-path="url(#pixelAppClip)">
              <image x="{img_x:.2f}" y="{img_y:.2f}" width="{img_w:.2f}" height="{img_h:.2f}" href="{screen_href}" preserveAspectRatio="xMidYMin slice"/>
            </g>"""
        app_clip_def = f"""
          <clipPath id="pixelAppClip">
            <rect x="{sx:.2f}" y="{app_clip_y:.2f}" width="{sw:.2f}" height="{app_clip_h:.2f}"/>
          </clipPath>"""
    else:
        footer_h = sh * 0.088
        footer_y = sy + sh - footer_h
        app_y = sy + status_h
        app_h = sh - status_h - footer_h
        pill_y = footer_y + 14.0
        app_markup = f"""
            <image x="{sx:.2f}" y="{app_y:.2f}" width="{sw:.2f}" height="{app_h:.2f}" href="{screen_href}" preserveAspectRatio="xMidYMin slice"/>"""
        app_clip_def = ""

    return f"""
      <g transform="translate({ph_cx:.1f},{ph_cy:.1f}) rotate({ph_rot:.1f})">
        <defs>
          <clipPath id="pixelScreenClip">
            <rect x="{sx:.2f}" y="{sy:.2f}" width="{sw:.2f}" height="{sh:.2f}" rx="{sr:.2f}"/>
          </clipPath>{app_clip_def}
        </defs>
        <rect x="{-ph_w/2 - 8:.1f}" y="{-ph_h/2 - 8:.1f}" width="{ph_w + 16:.1f}" height="{ph_h + 16:.1f}" rx="60" fill="#4FE3FF" opacity="0.20" filter="url(#blur48)"/>
        <g filter="url(#phSh)">
          <g clip-path="url(#pixelScreenClip)">
            <!-- Deep Dish app surface backing -->
            <rect x="{sx:.2f}" y="{sy:.2f}" width="{sw:.2f}" height="{sh:.2f}" fill="#060818"/>
            <!-- Clean demo Android status bar (9:41 + signal/battery) -->
            <text x="{sx + 28:.2f}" y="{sy + 31:.2f}" font-family="{SANS_FONT}" font-weight="600" font-size="13.5" fill="#DCE6FF">9:41</text>
            <g transform="translate({sx + sw - 54:.2f}, {sy + 21:.2f})" fill="none" stroke="#DCE6FF" stroke-width="1.4" stroke-linecap="round">
              <path d="M 0,6 A 7,7 0 0 1 11,6"/>
              <path d="M 2.3,8.2 A 4,4 0 0 1 8.7,8.2"/>
              <circle cx="5.5" cy="10.4" r="1.0" fill="#DCE6FF" stroke="none"/>
              <rect x="17" y="2.5" width="17" height="9" rx="2.4" stroke-opacity="0.85"/>
              <rect x="19" y="4.5" width="12.5" height="5" rx="1.2" fill="#4FE3FF" stroke="none"/>
              <rect x="35" y="5" width="1.8" height="4" rx="0.8" fill="#DCE6FF" stroke="none"/>
            </g>
            <!-- Locale's real Dish 05_slot_detail.png capture -->{app_markup}
            <!-- Bottom dark fade + Dish streaming pill + Android gesture bar -->
            <rect x="{sx:.2f}" y="{footer_y:.2f}" width="{sw:.2f}" height="{footer_h:.2f}" fill="#060818"/>
            <g transform="translate({sx + sw * 0.13:.2f}, {pill_y:.2f})">
              <rect x="0" y="0" width="{sw * 0.74:.2f}" height="34" rx="17" fill="#0B152E" stroke="#4FE3FF" stroke-opacity="0.44" stroke-width="1.2"/>
              <circle cx="22" cy="17" r="3.6" fill="#22C55E"/>
              <text x="{sw * 0.37 + 8:.2f}" y="20.8" text-anchor="middle" font-family="{MONO_FONT}" font-weight="700" font-size="{pill_fs:.1f}" letter-spacing="1.2" fill="#9BC3E6">{esc(status_pill_text)}</text>
            </g>
            <rect x="{sx + sw * 0.32:.2f}" y="{sy + sh - 16:.2f}" width="{sw * 0.36:.2f}" height="4.2" rx="2.1" fill="#DCE6FF" opacity="0.55"/>
          </g>
          <!-- Real AOSP Pixel 10 Pro titanium frame + rounded corners + punch-hole camera -->
          <image x="{-ph_w/2:.2f}" y="{-ph_h/2:.2f}" width="{ph_w:.2f}" height="{ph_h:.2f}" href="pixel_10_pro_frame.png"/>
        </g>
      </g>"""


def _build_footer_pills(locale_id: str, copy: dict) -> str:
    cw, ch, gap, fy = 294, 212, 18, 1644
    uid = locale_id.replace("-", "_")
    k1 = copy["footer_kicker_1"]
    k2 = copy["footer_kicker_2"]
    k1_fs = fit_font_size(k1, 18.8, 44, 15.8)
    k2_fs = fit_font_size(k2, 18.8, 49, 15.6)
    k1_ls = 2.6 if len(k1) <= 44 else 1.8
    k2_ls = 2.6 if len(k2) <= 49 else 1.6

    defs: list[str] = []
    pills: list[str] = [
        '<line x1="82" y1="1542" x2="1000" y2="1542" stroke="#4FE3FF" stroke-opacity="0.22" stroke-width="1.5"/>',
        '<line x1="1162" y1="1542" x2="2080" y2="1542" stroke="#4FE3FF" stroke-opacity="0.22" stroke-width="1.5"/>',
        f'<text x="82" y="1578" font-family="{MONO_FONT}" font-weight="700" font-size="{k1_fs:.1f}" letter-spacing="{k1_ls:.1f}" fill="#4FE3FF">{esc(k1)}</text>',
        f'<text x="1162" y="1578" font-family="{MONO_FONT}" font-weight="700" font-size="{k2_fs:.1f}" letter-spacing="{k2_ls:.1f}" fill="#4FE3FF">{esc(k2)}</text>',
    ]

    pill_copy = copy["pills"]
    for c in CONTROLLERS:
        k = c["key"]
        pc = pill_copy[k]
        base_x = 82 if c["panel"] == 1 else 1162
        x = base_x + c["col"] * (cw + gap)
        gid = f"po_{uid}_{k}"
        defs.append(f"""
        <linearGradient id="{gid}_bg" x1="0%" y1="0%" x2="0%" y2="100%">
          <stop offset="0%" stop-color="{c['card_bg_top']}"/>
          <stop offset="100%" stop-color="{c['card_bg_bot']}"/>
        </linearGradient>
        <clipPath id="{gid}_clip"><rect x="0" y="0" width="{cw}" height="{ch}" rx="28"/></clipPath>""")

        tag_w = len(c["brand_tag"]) * 10.0 + 22
        tag_stroke = ' stroke="#66C0F4" stroke-opacity="0.65" stroke-width="1.2"' if k == "steam" else ""
        img_w = 148.0 * c["scale"]
        img_h = 112.0 * c["scale"]
        img_cx = cw - 72.0
        img_cy = 34.0

        t_fs = fit_font_size(pc["title"], 21.6, 17, 18.2)
        l1_fs = fit_font_size(pc["line1"], 15.8, 26, 13.8)
        l2_fs = fit_font_size(pc["line2"], 15.2, 27, 13.4)

        pills.append(f"""
        <g transform="translate({x:.1f},{fy})">
          <g clip-path="url(#{gid}_clip)">
            <rect x="0" y="0" width="{cw}" height="{ch}" rx="28" fill="url(#{gid}_bg)"/>
            <ellipse cx="{img_cx:.1f}" cy="44" rx="115" ry="78" fill="{c['brand_glow']}" opacity="0.34" filter="url(#blur24)"/>
            <rect x="0" y="0" width="{cw}" height="5" fill="{c['brand_primary']}"/>
            <rect x="0" y="0" width="128" height="5" fill="{c['brand_bright']}" opacity="0.85"/>
          </g>
          <rect x="0" y="0" width="{cw}" height="{ch}" rx="28" fill="none" stroke="{c['brand_bright']}" stroke-opacity="0.52" stroke-width="2"/>

          <rect x="18" y="22" width="{tag_w:.1f}" height="28" rx="14" fill="{c['tag_bg']}"{tag_stroke}/>
          <text x="{18 + tag_w/2:.1f}" y="41" text-anchor="middle" font-family="{MONO_FONT}" font-weight="700" font-size="13.5" letter-spacing="0.9" fill="{c['tag_fg']}">{esc(c['brand_tag'])}</text>

          <g transform="translate({img_cx:.1f},{img_cy:.1f}) rotate({c['rot']:.1f})">
            <image x="{-img_w/2:.1f}" y="{-img_h/2:.1f}" width="{img_w:.1f}" height="{img_h:.1f}" href="{c['img']}" preserveAspectRatio="xMidYMid meet" filter="url(#pillCtrlSh)"/>
          </g>

          <line x1="18" y1="104" x2="{cw - 18}" y2="104" stroke="{c['brand_bright']}" stroke-opacity="0.18" stroke-width="1.2"/>
          <text x="18" y="136" font-family="{SANS_FONT}" font-weight="800" font-size="{t_fs:.1f}" fill="#F0F5FF">{esc(pc['title'])}</text>
          <text x="18" y="167" font-family="{SANS_FONT}" font-weight="600" font-size="{l1_fs:.1f}" fill="{c['brand_bright']}">{esc(pc['line1'])}</text>
          <text x="18" y="193" font-family="{SANS_FONT}" font-weight="500" font-size="{l2_fs:.1f}" fill="#A2B2D8">{esc(pc['line2'])}</text>
        </g>""")
    return f"<defs>{''.join(defs)}</defs>" + "".join(pills)


def build_svg(
    locale_id: str,
    copy: dict,
    *,
    view_x: int = 0,
    view_w: int = 2160,
    screen_href: str = "phone_screen.png",
    crop_system_bars: bool = False,
) -> str:
    """Build the complete C1-A SVG document for a full panorama or a single 1080x1920 slice."""
    ds_cx, ds_cy, ds_w, ds_rot = 264.0, 1058.0, 454.0, -10.0
    ph_cx, ph_cy, ph_w, ph_rot = 870.0, 948.0, 448.0, -2.5
    tv_cx, tv_cy, tv_w = 1664.0, 1052.0, 822.0

    ds_h = ds_w * (730.0 / 800.0)
    lu, lv = (0.700 - 0.5) * ds_w, (0.160 - 0.5) * ds_h
    ds_r = math.radians(ds_rot)
    ctrl_port = (
        ds_cx + lu * math.cos(ds_r) - lv * math.sin(ds_r),
        ds_cy + lu * math.sin(ds_r) + lv * math.cos(ds_r),
    )
    ctrl_angle = 209.0 + ds_rot

    ph_h = ph_w * (2965.0 / 1408.0)
    pr = math.radians(ph_rot)
    phone_port = (ph_cx - (ph_h / 2) * math.sin(pr), ph_cy + (ph_h / 2) * math.cos(pr))

    tv_h = tv_w * (681.0 / 1000.0)
    tx, ty = tv_cx - tv_w / 2, tv_cy - tv_h / 2

    ox = ph_cx + ph_w * 0.48
    oy = tv_cy - tv_h * 0.06
    waves = f"""
    <g>
      <ellipse cx="{ox + 95:.1f}" cy="{oy:.1f}" rx="165" ry="125" fill="#4FE3FF" opacity="0.18" filter="url(#blur48)"/>
      <g fill="none" stroke-linecap="round">
        <path d="M {ox + 26:.1f},{oy - 48:.1f} A 68,68 0 0 1 {ox + 26:.1f},{oy + 48:.1f}" stroke="#4FE3FF" stroke-width="10" opacity="0.28" filter="url(#blur14)"/>
        <path d="M {ox + 64:.1f},{oy - 82:.1f} A 116,116 0 0 1 {ox + 64:.1f},{oy + 82:.1f}" stroke="#4FE3FF" stroke-width="10" opacity="0.22" filter="url(#blur14)"/>
        <path d="M {ox + 26:.1f},{oy - 48:.1f} A 68,68 0 0 1 {ox + 26:.1f},{oy + 48:.1f}" stroke="#4FE3FF" stroke-width="5.5" opacity="0.98"/>
        <path d="M {ox + 64:.1f},{oy - 82:.1f} A 116,116 0 0 1 {ox + 64:.1f},{oy + 82:.1f}" stroke="#4FE3FF" stroke-width="4.5" opacity="0.78"/>
        <path d="M {ox + 104:.1f},{oy - 116:.1f} A 164,164 0 0 1 {ox + 104:.1f},{oy + 116:.1f}" stroke="#4FE3FF" stroke-width="3.5" opacity="0.52"/>
        <path d="M {ox + 144:.1f},{oy - 148:.1f} A 212,212 0 0 1 {ox + 144:.1f},{oy + 148:.1f}" stroke="#4FE3FF" stroke-width="2.5" stroke-dasharray="9 11" opacity="0.34"/>
        <circle cx="{ox:.1f}" cy="{oy:.1f}" r="8.5" fill="#4FE3FF"/>
        <circle cx="{ox:.1f}" cy="{oy:.1f}" r="19" fill="#4FE3FF" opacity="0.28"/>
      </g>
    </g>"""

    # Adaptive font sizing for localized headlines, subtitles, and step pills
    p1_t_max = max(len(copy["p1_title_1"]), len(copy["p1_title_2"]))
    p2_t_max = max(len(copy["p2_title_1"]), len(copy["p2_title_2"]))
    p1_t_fs = fit_font_size("x" * p1_t_max, 84.0, 16, 70.0)
    p2_t_fs = fit_font_size("x" * p2_t_max, 84.0, 16, 68.0)

    p1_sub_max = max(len(copy["p1_sub_1"]), len(copy["p1_sub_2"]))
    p2_sub_max = max(len(copy["p2_sub_1"]), len(copy["p2_sub_2"]))
    p1_sub_fs = fit_font_size("x" * p1_sub_max, 30.0, 42, 26.0)
    p2_sub_fs = fit_font_size("x" * p2_sub_max, 30.0, 42, 26.0)

    p1_k_fs = fit_font_size(copy["p1_kicker"], 20.5, 32, 17.5)
    p2_k_fs = fit_font_size(copy["p2_kicker"], 20.5, 42, 17.0)
    p2_k_ls = 3.2 if len(copy["p2_kicker"]) <= 41 else 2.2

    step1_title_fs = fit_font_size(copy["step1_title"], 25.0, 20, 21.5)
    step1_sub_fs = fit_font_size(copy["step1_sub"], 16.5, 29, 14.5)
    step2_title_fs = fit_font_size(copy["step2_title"], 24.0, 31, 21.0)
    step2_sub_fs = fit_font_size(copy["step2_sub"], 16.5, 38, 14.8)

    pill2_w = 556 if len(copy["step2_title"]) > 30 or len(copy["step2_sub"]) > 36 else 532
    pill2_x = min(tv_cx - pill2_w / 2.0, 2086.0 - pill2_w)
    step_y = 508
    uid = locale_id.replace("-", "_")

    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="{view_w}" height="1920" viewBox="{view_x} 0 {view_w} 1920">
      <defs>
        <filter id="blur48" x="-40%" y="-40%" width="180%" height="180%"><feGaussianBlur stdDeviation="48"/></filter>
        <filter id="blur24" x="-40%" y="-40%" width="180%" height="180%"><feGaussianBlur stdDeviation="24"/></filter>
        <filter id="blur14" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="14"/></filter>
        <filter id="ctrlSh" x="-25%" y="-25%" width="150%" height="150%"><feDropShadow dx="0" dy="26" stdDeviation="22" flood-color="#000108" flood-opacity="0.80"/></filter>
        <filter id="pillCtrlSh" x="-25%" y="-25%" width="150%" height="150%"><feDropShadow dx="0" dy="10" stdDeviation="9" flood-color="#000108" flood-opacity="0.72"/></filter>
        <filter id="phSh" x="-25%" y="-20%" width="150%" height="150%"><feDropShadow dx="0" dy="26" stdDeviation="28" flood-color="#00020A" flood-opacity="0.76"/></filter>
        <filter id="tvSh" x="-20%" y="-20%" width="140%" height="140%"><feDropShadow dx="0" dy="28" stdDeviation="26" flood-color="#00020A" flood-opacity="0.84"/></filter>
        <filter id="cardSh" x="-20%" y="-20%" width="140%" height="140%"><feDropShadow dx="0" dy="14" stdDeviation="16" flood-color="#00020C" flood-opacity="0.65"/></filter>
        <filter id="cordSh" x="-20%" y="-20%" width="140%" height="140%"><feDropShadow dx="0" dy="12" stdDeviation="10" flood-color="#00020A" flood-opacity="0.68"/></filter>
        <radialGradient id="navyRad" cx="50%" cy="50%" r="68%">
          <stop offset="0%" stop-color="#0E1C3D"/><stop offset="48%" stop-color="#080F24"/><stop offset="100%" stop-color="#050714"/>
        </radialGradient>
        <linearGradient id="auroraRibbon" x1="0%" y1="0%" x2="100%" y2="0%">
          <stop offset="0%" stop-color="#2C93AD" stop-opacity="0.0"/><stop offset="22%" stop-color="#4FE3FF" stop-opacity="0.55"/>
          <stop offset="52%" stop-color="#4FE3FF" stop-opacity="0.90"/><stop offset="82%" stop-color="#22B8DA" stop-opacity="0.50"/>
          <stop offset="100%" stop-color="#0D748E" stop-opacity="0.0"/>
        </linearGradient>
        <pattern id="dots" width="38" height="38" patternUnits="userSpaceOnUse">
          <circle cx="19" cy="19" r="2.0" fill="#4FE3FF" opacity="0.13"/>
        </pattern>
        <radialGradient id="dotMaskGrad" cx="50%" cy="50%" r="55%">
          <stop offset="0%" stop-color="#FFFFFF" stop-opacity="0.92"/><stop offset="100%" stop-color="#FFFFFF" stop-opacity="0.0"/>
        </radialGradient>
        <mask id="dotMask"><rect width="2160" height="1920" fill="url(#dotMaskGrad)"/></mask>
      </defs>

      <!-- Dish Deep-Space Navy + Cyan Signal Aurora Backdrop -->
      <rect width="2160" height="1920" fill="url(#navyRad)"/>
      <g fill="none">
        <path d="M -80,960 C 380,1055 760,980 1120,915 C 1480,850 1820,880 2240,955" stroke="url(#auroraRibbon)" stroke-width="140" opacity="0.16" filter="url(#blur48)"/>
        <path d="M -80,970 C 400,1040 780,965 1120,910 C 1460,855 1800,890 2240,945" stroke="url(#auroraRibbon)" stroke-width="14" opacity="0.32" filter="url(#blur14)"/>
        <path d="M -80,970 C 400,1040 780,965 1120,910 C 1460,855 1800,890 2240,945" stroke="url(#auroraRibbon)" stroke-width="3.5" opacity="0.72"/>
        <path d="M -80,1002 C 420,1070 760,1005 1100,940 C 1440,875 1820,918 2240,980" stroke="url(#auroraRibbon)" stroke-width="2" opacity="0.45"/>
      </g>
      <rect width="2160" height="1920" fill="url(#dots)" mask="url(#dotMask)"/>
      <ellipse cx="{tv_cx:.1f}" cy="{tv_cy - 30:.1f}" rx="425" ry="265" fill="#4FE3FF" opacity="0.28" filter="url(#blur48)"/>
      <ellipse cx="{tv_cx + 60:.1f}" cy="{tv_cy - 55:.1f}" rx="255" ry="160" fill="#F59E0B" opacity="0.15" filter="url(#blur48)"/>

      <!-- Localized Panel 1 Top Headline -->
      <g transform="translate(82, 86)">
        <image x="0" y="-8" width="44" height="44" href="dish_logo_cyan.png"/>
        <text x="60" y="22" font-family="{MONO_FONT}" font-weight="700" font-size="{p1_k_fs:.1f}" letter-spacing="3.2" fill="#4FE3FF">{esc(copy['p1_kicker'])}</text>
        <text x="0" y="120" font-family="{SANS_FONT}" font-weight="800" font-size="{p1_t_fs:.1f}" letter-spacing="-2.4" fill="#F0F5FF">{esc(copy['p1_title_1'])}</text>
        <text x="0" y="206" font-family="{SANS_FONT}" font-weight="800" font-size="{p1_t_fs:.1f}" letter-spacing="-2.4" fill="#4FE3FF">{esc(copy['p1_title_2'])}</text>
        <text x="2" y="268" font-family="{SANS_FONT}" font-weight="500" font-size="{p1_sub_fs:.1f}" fill="#A6B4DA">{esc(copy['p1_sub_1'])}</text>
        <text x="2" y="310" font-family="{SANS_FONT}" font-weight="500" font-size="{p1_sub_fs:.1f}" fill="#A6B4DA">{esc(copy['p1_sub_2'])}</text>
      </g>

      <!-- Localized Panel 2 Top Headline -->
      <g transform="translate(1162, 86)">
        <text x="0" y="22" font-family="{MONO_FONT}" font-weight="700" font-size="{p2_k_fs:.1f}" letter-spacing="{p2_k_ls:.1f}" fill="#4FE3FF">{esc(copy['p2_kicker'])}</text>
        <text x="0" y="120" font-family="{SANS_FONT}" font-weight="800" font-size="{p2_t_fs:.1f}" letter-spacing="-2.4" fill="#F0F5FF">{esc(copy['p2_title_1'])}</text>
        <text x="0" y="206" font-family="{SANS_FONT}" font-weight="800" font-size="{p2_t_fs:.1f}" letter-spacing="-2.4" fill="#4FE3FF">{esc(copy['p2_title_2'])}</text>
        <text x="2" y="268" font-family="{SANS_FONT}" font-weight="500" font-size="{p2_sub_fs:.1f}" fill="#A6B4DA">{esc(copy['p2_sub_1'])}</text>
        <text x="2" y="310" font-family="{SANS_FONT}" font-weight="500" font-size="{p2_sub_fs:.1f}" fill="#A6B4DA">{esc(copy['p2_sub_2'])}</text>
      </g>

      <!-- Wall-Mounted Flat 4K OLED + Floating Soundbar -->
      <image x="{tx:.1f}" y="{ty:.1f}" width="{tv_w:.1f}" height="{tv_h:.1f}" href="tv_wall_soundbar.png" filter="url(#tvSh)"/>

      {waves}
      {_build_cable_90(uid, ctrl_port, ctrl_angle, phone_port, ph_rot, ds_cx, ds_w, ph_cx, ph_w)}

      {_build_phone_composite(ph_cx, ph_cy, ph_w, ph_rot, copy['phone_status_pill'], screen_href, crop_system_bars=crop_system_bars)}

      <!-- Real Cobalt Blue PS5 DualSense (CC0) -->
      <g transform="translate({ds_cx:.1f},{ds_cy:.1f}) rotate({ds_rot:.1f})">
        <ellipse cx="0" cy="30" rx="{ds_w * 0.40:.1f}" ry="{ds_h * 0.26:.1f}" fill="#4FE3FF" opacity="0.15" filter="url(#blur48)"/>
        <image x="{-ds_w/2:.1f}" y="{-ds_h/2:.1f}" width="{ds_w:.1f}" height="{ds_h:.1f}" href="ctrl_dualsense_cobalt.png" filter="url(#ctrlSh)"/>
      </g>

      <!-- Step 1 Badge (Material USB Trident + Localized Copy) -->
      <g transform="translate(82, {step_y})" filter="url(#cardSh)">
        <rect x="0" y="0" width="466" height="92" rx="22" fill="#0B142E" stroke="#4FE3FF" stroke-opacity="0.58" stroke-width="2"/>
        <rect x="14" y="14" width="64" height="64" rx="16" fill="#13294A"/>
        <g transform="translate(22.6, 22.6) scale(1.95)" fill="#4FE3FF">
          <polygon points="12,2.2 8.8,6.6 15.2,6.6"/>
          <path d="M 12,6.0 V 18.2 M 12,15.4 L 6.6,12.2 V 9.4 M 12,13.6 L 17.4,10.6 V 8.0"
                fill="none" stroke="#4FE3FF" stroke-width="2.0" stroke-linecap="round" stroke-linejoin="round"/>
          <circle cx="12" cy="19.6" r="2.2"/>
          <circle cx="6.6" cy="8.4" r="1.75"/>
          <rect x="15.6" y="5.6" width="3.6" height="3.6" rx="0.7"/>
        </g>
        <text x="98" y="43" font-family="{SANS_FONT}" font-weight="800" font-size="{step1_title_fs:.1f}" fill="#F0F5FF">{esc(copy['step1_title'])}</text>
        <text x="98" y="73" font-family="{MONO_FONT}" font-weight="700" font-size="{step1_sub_fs:.1f}" letter-spacing="0.8" fill="#4FE3FF">{esc(copy['step1_sub'])}</text>
      </g>

      <!-- Step 2 Badge -->
      <g transform="translate({pill2_x:.1f}, {step_y})" filter="url(#cardSh)">
        <rect x="0" y="0" width="{pill2_w}" height="82" rx="41" fill="#0B1530" stroke="#22C55E" stroke-opacity="0.72" stroke-width="2.2"/>
        <circle cx="41" cy="41" r="8.5" fill="#22C55E"/><circle cx="41" cy="41" r="17" fill="#22C55E" opacity="0.25"/>
        <text x="69" y="37" font-family="{SANS_FONT}" font-weight="700" font-size="{step2_title_fs:.1f}" fill="#F0F5FF">{esc(copy['step2_title'])}</text>
        <text x="69" y="64" font-family="{MONO_FONT}" font-weight="700" font-size="{step2_sub_fs:.1f}" letter-spacing="0.8" fill="#8FCFE3">{esc(copy['step2_sub'])}</text>
      </g>

      {_build_footer_pills(locale_id, copy)}
    </svg>"""


def _build_fg_plug_straight(x: float, y: float, angle: float, uid: str, sc: float = 0.36) -> str:
    return f"""
    <g transform="translate({x:.1f},{y:.1f}) rotate({angle:.1f}) scale({sc:.3f})">
      <defs>
        <linearGradient id="fg_sp_{uid}" x1="0%" y1="0%" x2="100%" y2="0%">
          <stop offset="0%" stop-color="#192136"/><stop offset="32%" stop-color="#51658B"/>
          <stop offset="65%" stop-color="#293652"/><stop offset="100%" stop-color="#0F1524"/>
        </linearGradient>
      </defs>
      <rect x="-8.5" y="-4" width="17" height="7" rx="2" fill="#8C9DBB"/>
      <rect x="-11.5" y="1" width="23" height="34" rx="5" fill="url(#fg_sp_{uid})" stroke="#6880AA" stroke-opacity="0.6" stroke-width="1.4"/>
      <rect x="-11.5" y="9" width="23" height="4.5" fill="#4FE3FF"/>
      <path d="M -7.5,35 L 7.5,35 L 5.5,48 L -5.5,48 Z" fill="#172034" stroke="#364666" stroke-width="1.2"/>
    </g>"""


def _build_fg_plug_right_angle(x: float, y: float, angle: float, uid: str, sc: float = 0.34) -> str:
    return f"""
    <g transform="translate({x:.1f},{y:.1f}) rotate({angle:.1f}) scale({sc:.3f})">
      <defs>
        <linearGradient id="fg_rp_{uid}" x1="0%" y1="0%" x2="0%" y2="100%">
          <stop offset="0%" stop-color="#536891"/><stop offset="45%" stop-color="#26334E"/><stop offset="100%" stop-color="#111829"/>
        </linearGradient>
      </defs>
      <rect x="-8.5" y="-4" width="17" height="7" rx="2" fill="#95A7C7"/>
      <path d="M -11,1 L 11,1 A 4,4 0 0 1 15,5 L 15,21 A 6,6 0 0 1 9,27 L -26,27 L -26,9 L -11,9 Z"
            fill="url(#fg_rp_{uid})" stroke="#6880AA" stroke-opacity="0.62" stroke-width="1.4"/>
      <rect x="-20" y="9" width="5" height="18" fill="#4FE3FF"/>
      <path d="M -26,11 L -26,25 L -40,23 L -40,13 Z" fill="#172034" stroke="#364666" stroke-width="1.2"/>
    </g>"""


def _build_fg_cable(
    uid: str,
    ctrl_port: tuple[float, float],
    ctrl_angle: float,
    phone_port: tuple[float, float],
    ph_rot: float,
    ds_cx: float,
    ds_w: float,
    ph_cx: float,
    ph_w: float,
) -> str:
    cx, cy = ctrl_port
    px, py = phone_port
    sc_c, sc_p = 0.36, 0.34
    cr = math.radians(ctrl_angle)
    cdx, cdy = -math.sin(cr), math.cos(cr)
    c_tip_x, c_tip_y = cx + 46.0 * sc_c * cdx, cy + 46.0 * sc_c * cdy

    pr = math.radians(ph_rot)
    cos_p, sin_p = math.cos(pr), math.sin(pr)
    lx, ly = -39.0 * sc_p, 18.0 * sc_p
    p_tip_x = px + lx * cos_p - ly * sin_p
    p_tip_y = py + lx * sin_p + ly * cos_p
    pdx, pdy = -cos_p, -sin_p

    ds_right = ds_cx + ds_w * 0.45
    ph_left = ph_cx - ph_w * 0.50
    mx = (ds_right + ph_left) * 0.50 + 2.0
    my = (cy + py) * 0.50 + 7.0
    m_tx, m_ty = 0.20, 0.98
    p1x, p1y = c_tip_x + cdx * 38.0, c_tip_y + cdy * 38.0
    p2x, p2y = mx - m_tx * 44.0, my - m_ty * 44.0
    q1x, q1y = mx + m_tx * 74.0, my + m_ty * 74.0
    q2x, q2y = p_tip_x + pdx * 70.0, p_tip_y + pdy * 70.0

    path_d = (
        f"M {c_tip_x:.1f},{c_tip_y:.1f} "
        f"C {p1x:.1f},{p1y:.1f} {p2x:.1f},{p2y:.1f} {mx:.1f},{my:.1f} "
        f"C {q1x:.1f},{q1y:.1f} {q2x:.1f},{q2y:.1f} {p_tip_x:.1f},{p_tip_y:.1f}"
    )
    cord = f"""
    <g fill="none" stroke-linecap="round" filter="url(#cordSh)">
      <path d="{path_d}" stroke="#4FE3FF" stroke-width="7.5" opacity="0.18" filter="url(#blur8)"/>
      <path d="{path_d}" stroke="#11182B" stroke-width="5.4"/>
      <path d="{path_d}" stroke="#253454" stroke-width="3.6"/>
      <path d="{path_d}" stroke="#4F6694" stroke-width="2.5" stroke-dasharray="2 3.5" opacity="0.36"/>
      <path d="{path_d}" stroke="#95B9EB" stroke-width="1.0" stroke-opacity="0.52"/>
      <path d="{path_d}" stroke="#4FE3FF" stroke-width="1.15" stroke-dasharray="9 20" opacity="0.78"/>
    </g>"""
    return (
        f"<g>{cord}"
        f"{_build_fg_plug_straight(cx, cy, ctrl_angle, uid + 'c', sc_c)}"
        f"{_build_fg_plug_right_angle(px, py, ph_rot, uid + 'p', sc_p)}</g>"
    )


def _build_fg_phone(
    ph_cx: float,
    ph_cy: float,
    ph_w: float,
    ph_rot: float,
    status_pill_text: str,
    screen_href: str,
    *,
    crop_system_bars: bool = False,
) -> str:
    ph_h = ph_w * (2965.0 / 1408.0)
    sx = -ph_w / 2.0 + ph_w * (59.0 / 1408.0)
    sy = -ph_h / 2.0 + ph_h * (60.0 / 2965.0)
    sw = ph_w * (1280.0 / 1408.0)
    sh = ph_h * (2856.0 / 2965.0)
    sr = ph_w * (99.0 / 1408.0)

    status_h = sh * 0.056
    pill_h = 8.8
    pill_fs = fit_font_size(status_pill_text, 2.75, 23, 2.25)

    if crop_system_bars:
        img_w = sw * 1.03
        img_h = img_w * (1920.0 / 1080.0)
        img_x = sx - (img_w - sw) / 2.0
        top_trim = img_h * 0.036
        bot_trim = img_h * 0.025
        top_pad = 3.8
        app_clip_y = sy + status_h + top_pad
        app_clip_h = img_h - top_trim - bot_trim
        img_y = app_clip_y - top_trim
        footer_y = app_clip_y + app_clip_h
        footer_h = (sy + sh) - footer_y
        pill_y = footer_y + (footer_h - pill_h - 4.5) / 2.0
        app_markup = f"""
            <g clip-path="url(#fgAppClip)">
              <image x="{img_x:.2f}" y="{img_y:.2f}" width="{img_w:.2f}" height="{img_h:.2f}" href="{screen_href}" preserveAspectRatio="xMidYMin slice"/>
            </g>"""
        app_clip_def = f"""
          <clipPath id="fgAppClip">
            <rect x="{sx:.2f}" y="{app_clip_y:.2f}" width="{sw:.2f}" height="{app_clip_h:.2f}"/>
          </clipPath>"""
    else:
        footer_h = sh * 0.095
        footer_y = sy + sh - footer_h
        app_y = sy + status_h
        app_h = sh - status_h - footer_h
        pill_y = footer_y + 3.2
        app_markup = f"""
            <image x="{sx:.2f}" y="{app_y:.2f}" width="{sw:.2f}" height="{app_h:.2f}" href="{screen_href}" preserveAspectRatio="xMidYMin slice"/>"""
        app_clip_def = ""

    return f"""
      <g transform="translate({ph_cx:.1f},{ph_cy:.1f}) rotate({ph_rot:.1f})">
        <defs>
          <clipPath id="fgScreenClip">
            <rect x="{sx:.2f}" y="{sy:.2f}" width="{sw:.2f}" height="{sh:.2f}" rx="{sr:.2f}"/>
          </clipPath>{app_clip_def}
        </defs>
        <rect x="{-ph_w/2 - 4:.1f}" y="{-ph_h/2 - 4:.1f}" width="{ph_w + 8:.1f}" height="{ph_h + 8:.1f}" rx="17" fill="#4FE3FF" opacity="0.22" filter="url(#blur20)"/>
        <g filter="url(#phSh)">
          <g clip-path="url(#fgScreenClip)">
            <rect x="{sx:.2f}" y="{sy:.2f}" width="{sw:.2f}" height="{sh:.2f}" fill="#060818"/>
            <text x="{sx + 6.8:.2f}" y="{sy + 7.7:.2f}" font-family="{SANS_FONT}" font-weight="600" font-size="3.6" fill="#DCE6FF">9:41</text>
            <g transform="translate({sx + sw - 14.0:.2f}, {sy + 5.1:.2f}) scale(0.26)" fill="none" stroke="#DCE6FF" stroke-width="1.6" stroke-linecap="round">
              <path d="M 0,6 A 7,7 0 0 1 11,6"/>
              <path d="M 2.3,8.2 A 4,4 0 0 1 8.7,8.2"/>
              <circle cx="5.5" cy="10.4" r="1.1" fill="#DCE6FF" stroke="none"/>
              <rect x="17" y="2.5" width="17" height="9" rx="2.4" stroke-opacity="0.85"/>
              <rect x="19" y="4.5" width="12.5" height="5" rx="1.2" fill="#4FE3FF" stroke="none"/>
              <rect x="35" y="5" width="1.8" height="4" rx="0.8" fill="#DCE6FF" stroke="none"/>
            </g>{app_markup}
            <rect x="{sx:.2f}" y="{footer_y:.2f}" width="{sw:.2f}" height="{footer_h:.2f}" fill="#060818"/>
            <g transform="translate({sx + sw * 0.11:.2f}, {pill_y:.2f})">
              <rect x="0" y="0" width="{sw * 0.78:.2f}" height="{pill_h:.2f}" rx="{pill_h/2:.2f}" fill="#0B152E" stroke="#4FE3FF" stroke-opacity="0.52" stroke-width="0.55"/>
              <circle cx="6.0" cy="{pill_h/2:.2f}" r="1.15" fill="#22C55E"/>
              <text x="{sw * 0.39 + 1.8:.2f}" y="{pill_h/2 + 1.05:.2f}" text-anchor="middle" font-family="{MONO_FONT}" font-weight="700" font-size="{pill_fs:.2f}" letter-spacing="0.3" fill="#9BC3E6">{esc(status_pill_text)}</text>
            </g>
            <rect x="{sx + sw * 0.32:.2f}" y="{sy + sh - 4.2:.2f}" width="{sw * 0.36:.2f}" height="1.15" rx="0.6" fill="#DCE6FF" opacity="0.55"/>
          </g>
          <image x="{-ph_w/2:.2f}" y="{-ph_h/2:.2f}" width="{ph_w:.2f}" height="{ph_h:.2f}" href="pixel_10_pro_frame.png"/>
        </g>
      </g>"""


def _build_fg_footer_pills(locale_id: str, copy: dict) -> str:
    cw, ch, gap, fy = 146.0, 96.0, 12.0, 382.0
    start_x = 44.0
    uid = locale_id.replace("-", "_")

    k1 = copy["footer_kicker_1"]
    k2 = copy["footer_kicker_2"]
    k1_fs = fit_font_size(k1, 9.8, 44, 8.2)
    k2_fs = fit_font_size(k2, 9.6, 49, 8.0)
    k1_ls = 1.5 if len(k1) <= 44 else 1.0
    k2_ls = 1.4 if len(k2) <= 49 else 0.9

    defs: list[str] = []
    parts: list[str] = [
        '<line x1="44" y1="338" x2="980" y2="338" stroke="#4FE3FF" stroke-opacity="0.22" stroke-width="1.2"/>',
        f'<text x="44" y="357" font-family="{MONO_FONT}" font-weight="700" font-size="{k1_fs:.1f}" letter-spacing="{k1_ls:.1f}" fill="#4FE3FF">{esc(k1)}</text>',
        f'<text x="980" y="357" text-anchor="end" font-family="{MONO_FONT}" font-weight="700" font-size="{k2_fs:.1f}" letter-spacing="{k2_ls:.1f}" fill="#7D96C4">{esc(k2)}</text>',
    ]

    pill_copy = copy["pills"]
    for idx, c in enumerate(CONTROLLERS):
        k = c["key"]
        pc = pill_copy[k]
        x = start_x + idx * (cw + gap)
        gid = f"fgp_{uid}_{k}"
        defs.append(f"""
        <linearGradient id="{gid}_bg" x1="0%" y1="0%" x2="0%" y2="100%">
          <stop offset="0%" stop-color="{c['card_bg_top']}"/>
          <stop offset="100%" stop-color="{c['card_bg_bot']}"/>
        </linearGradient>
        <clipPath id="{gid}_clip"><rect x="0" y="0" width="{cw:.1f}" height="{ch:.1f}" rx="15"/></clipPath>""")

        tag_w = len(c["brand_tag"]) * 5.8 + 12.5
        tag_stroke = ' stroke="#66C0F4" stroke-opacity="0.72" stroke-width="0.9"' if k == "steam" else ""
        img_w = 72.0 * c["scale"]
        img_h = 53.0 * c["scale"]
        img_cx = cw - 34.5 if k in ("switch", "steam", "8bitdo") else cw - 37.0
        img_cy = 14.0

        t_fs = fit_font_size(pc["title"], 11.0, 17, 9.2)
        l1_fs = fit_font_size(pc["line1"], 8.5, 25, 7.2)
        l2_fs = fit_font_size(pc["line2"], 8.1, 26, 7.0)

        parts.append(f"""
        <g transform="translate({x:.1f},{fy:.1f})">
          <g clip-path="url(#{gid}_clip)">
            <rect x="0" y="0" width="{cw:.1f}" height="{ch:.1f}" rx="15" fill="url(#{gid}_bg)"/>
            <ellipse cx="{img_cx:.1f}" cy="22" rx="54" ry="36" fill="{c['brand_glow']}" opacity="0.34" filter="url(#blur14)"/>
            <rect x="0" y="0" width="{cw:.1f}" height="3" fill="{c['brand_primary']}"/>
            <rect x="0" y="0" width="66" height="3" fill="{c['brand_bright']}" opacity="0.88"/>
          </g>
          <rect x="0" y="0" width="{cw:.1f}" height="{ch:.1f}" rx="15" fill="none" stroke="{c['brand_bright']}" stroke-opacity="0.52" stroke-width="1.25"/>

          <rect x="9" y="10" width="{tag_w:.1f}" height="16.5" rx="8.25" fill="{c['tag_bg']}"{tag_stroke}/>
          <text x="{9 + tag_w/2:.1f}" y="21.2" text-anchor="middle" font-family="{MONO_FONT}" font-weight="700" font-size="8.4" letter-spacing="0.45" fill="{c['tag_fg']}">{esc(c['brand_tag'])}</text>

          <g transform="translate({img_cx:.1f},{img_cy:.1f}) rotate({c['rot']:.1f})">
            <image x="{-img_w/2:.1f}" y="{-img_h/2:.1f}" width="{img_w:.1f}" height="{img_h:.1f}" href="{c['img']}" preserveAspectRatio="xMidYMid meet" filter="url(#pillCtrlSh)"/>
          </g>

          <line x1="9" y1="44" x2="{cw - 9:.1f}" y2="44" stroke="{c['brand_bright']}" stroke-opacity="0.18" stroke-width="0.9"/>
          <text x="9" y="59.5" font-family="{SANS_FONT}" font-weight="800" font-size="{t_fs:.1f}" fill="#F0F5FF">{esc(pc['title'])}</text>
          <text x="9" y="73.5" font-family="{SANS_FONT}" font-weight="600" font-size="{l1_fs:.1f}" fill="{c['brand_bright']}">{esc(pc['line1'])}</text>
          <text x="9" y="86.5" font-family="{SANS_FONT}" font-weight="500" font-size="{l2_fs:.1f}" fill="#A2B2D8">{esc(pc['line2'])}</text>
        </g>""")
    return f"<defs>{''.join(defs)}</defs>" + "".join(parts)


def build_feature_graphic_svg(
    locale_id: str,
    copy: dict,
    *,
    screen_href: str = "phone_screen.png",
    crop_system_bars: bool = False,
) -> str:
    """Build the 1024x500 Google Play Store feature graphic matching the panoramic hero strategy."""
    uid = locale_id.replace("-", "_")
    ds_cx, ds_cy, ds_w, ds_rot = 528.0, 218.0, 162.0, -10.0
    ph_cx, ph_cy, ph_w, ph_rot = 674.0, 200.0, 104.0, -2.5
    tv_cx, tv_cy, tv_w = 876.0, 202.0, 206.0

    ds_h = ds_w * (730.0 / 800.0)
    lu, lv = (0.700 - 0.5) * ds_w, (0.160 - 0.5) * ds_h
    ds_r = math.radians(ds_rot)
    ctrl_port = (
        ds_cx + lu * math.cos(ds_r) - lv * math.sin(ds_r),
        ds_cy + lu * math.sin(ds_r) + lv * math.cos(ds_r),
    )
    ctrl_angle = 209.0 + ds_rot

    ph_h = ph_w * (2965.0 / 1408.0)
    pr = math.radians(ph_rot)
    phone_port = (ph_cx - (ph_h / 2) * math.sin(pr), ph_cy + (ph_h / 2) * math.cos(pr))

    tv_h = tv_w * (681.0 / 1000.0)
    tx, ty = tv_cx - tv_w / 2.0, tv_cy - tv_h / 2.0

    ox = ph_cx + ph_w * 0.49
    oy = tv_cy - tv_h * 0.05
    waves = f"""
    <g>
      <ellipse cx="{ox + 22:.1f}" cy="{oy:.1f}" rx="42" ry="34" fill="#4FE3FF" opacity="0.24" filter="url(#blur20)"/>
      <g fill="none" stroke-linecap="round">
        <path d="M {ox + 8:.1f},{oy - 14:.1f} A 19,19 0 0 1 {ox + 8:.1f},{oy + 14:.1f}" stroke="#4FE3FF" stroke-width="5" opacity="0.30" filter="url(#blur6)"/>
        <path d="M {ox + 18:.1f},{oy - 25:.1f} A 33,33 0 0 1 {ox + 18:.1f},{oy + 25:.1f}" stroke="#4FE3FF" stroke-width="5" opacity="0.24" filter="url(#blur6)"/>
        <path d="M {ox + 8:.1f},{oy - 14:.1f} A 19,19 0 0 1 {ox + 8:.1f},{oy + 14:.1f}" stroke="#4FE3FF" stroke-width="2.6" opacity="0.98"/>
        <path d="M {ox + 18:.1f},{oy - 25:.1f} A 33,33 0 0 1 {ox + 18:.1f},{oy + 25:.1f}" stroke="#4FE3FF" stroke-width="2.2" opacity="0.82"/>
        <path d="M {ox + 29:.1f},{oy - 36:.1f} A 47,47 0 0 1 {ox + 29:.1f},{oy + 36:.1f}" stroke="#4FE3FF" stroke-width="1.8" opacity="0.58"/>
        <path d="M {ox + 40:.1f},{oy - 46:.1f} A 60,60 0 0 1 {ox + 40:.1f},{oy + 46:.1f}" stroke="#4FE3FF" stroke-width="1.4" stroke-dasharray="4 5" opacity="0.38"/>
        <circle cx="{ox:.1f}" cy="{oy:.1f}" r="3.2" fill="#4FE3FF"/>
        <circle cx="{ox:.1f}" cy="{oy:.1f}" r="7.0" fill="#4FE3FF" opacity="0.30"/>
      </g>
    </g>"""

    title_1 = copy["p2_title_1"]
    title_2 = copy["p2_title_2"]
    sub_1 = copy.get("fg_sub_1", copy["p1_sub_1"])
    sub_2 = copy["p1_sub_2"]

    k_fs = fit_font_size(copy["p1_kicker"], 12.2, 30, 10.2)
    t_max = max(len(title_1), len(title_2))
    t_fs = fit_font_size("x" * t_max, 49.0, 16, 40.0)
    s_max = max(len(sub_1), len(sub_2))
    s_fs = fit_font_size("x" * s_max, 17.6, 41, 15.0)

    st1_t_fs = fit_font_size(copy["step1_title"], 12.4, 20, 10.6)
    st1_s_fs = fit_font_size(copy["step1_sub"], 8.6, 27, 7.4)
    st2_t_fs = fit_font_size(copy["step2_title"], 12.0, 29, 9.8)
    st2_s_fs = fit_font_size(copy["step2_sub"], 8.4, 35, 7.2)

    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="500" viewBox="0 0 1024 500">
      <defs>
        <filter id="blur24" x="-40%" y="-40%" width="180%" height="180%"><feGaussianBlur stdDeviation="24"/></filter>
        <filter id="blur20" x="-40%" y="-40%" width="180%" height="180%"><feGaussianBlur stdDeviation="20"/></filter>
        <filter id="blur14" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="14"/></filter>
        <filter id="blur8" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="8"/></filter>
        <filter id="blur6" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="6"/></filter>
        <filter id="ctrlSh" x="-25%" y="-25%" width="150%" height="150%"><feDropShadow dx="0" dy="11" stdDeviation="9" flood-color="#000108" flood-opacity="0.82"/></filter>
        <filter id="pillCtrlSh" x="-25%" y="-25%" width="150%" height="150%"><feDropShadow dx="0" dy="5" stdDeviation="4.5" flood-color="#000108" flood-opacity="0.76"/></filter>
        <filter id="phSh" x="-25%" y="-20%" width="150%" height="150%"><feDropShadow dx="0" dy="10" stdDeviation="10" flood-color="#00020A" flood-opacity="0.78"/></filter>
        <filter id="tvSh" x="-20%" y="-20%" width="140%" height="140%"><feDropShadow dx="0" dy="12" stdDeviation="12" flood-color="#00020A" flood-opacity="0.86"/></filter>
        <filter id="cardSh" x="-20%" y="-20%" width="140%" height="140%"><feDropShadow dx="0" dy="6" stdDeviation="8" flood-color="#00020C" flood-opacity="0.65"/></filter>
        <filter id="cordSh" x="-20%" y="-20%" width="140%" height="140%"><feDropShadow dx="0" dy="5" stdDeviation="4" flood-color="#00020A" flood-opacity="0.70"/></filter>
        <radialGradient id="navyRad" cx="60%" cy="44%" r="68%">
          <stop offset="0%" stop-color="#0F1F44"/><stop offset="50%" stop-color="#080F24"/><stop offset="100%" stop-color="#050714"/>
        </radialGradient>
        <linearGradient id="auroraRibbon" x1="0%" y1="0%" x2="100%" y2="0%">
          <stop offset="0%" stop-color="#2C93AD" stop-opacity="0.0"/><stop offset="28%" stop-color="#4FE3FF" stop-opacity="0.46"/>
          <stop offset="62%" stop-color="#4FE3FF" stop-opacity="0.86"/><stop offset="88%" stop-color="#22B8DA" stop-opacity="0.48"/>
          <stop offset="100%" stop-color="#0D748E" stop-opacity="0.0"/>
        </linearGradient>
        <pattern id="dots" width="22" height="22" patternUnits="userSpaceOnUse">
          <circle cx="11" cy="11" r="1.2" fill="#4FE3FF" opacity="0.14"/>
        </pattern>
        <radialGradient id="dotMaskGrad" cx="62%" cy="44%" r="58%">
          <stop offset="0%" stop-color="#FFFFFF" stop-opacity="0.95"/><stop offset="100%" stop-color="#FFFFFF" stop-opacity="0.0"/>
        </radialGradient>
        <mask id="dotMask"><rect width="1024" height="500" fill="url(#dotMaskGrad)"/></mask>
      </defs>

      <!-- Dish Deep-Space Navy + Cyan Signal Aurora Backdrop -->
      <rect width="1024" height="500" fill="url(#navyRad)"/>
      <g fill="none">
        <path d="M -40,242 C 240,280 460,236 660,204 C 810,182 920,192 1064,216" stroke="url(#auroraRibbon)" stroke-width="70" opacity="0.16" filter="url(#blur24)"/>
        <path d="M -40,246 C 240,274 460,232 660,202 C 810,182 920,196 1064,212" stroke="url(#auroraRibbon)" stroke-width="7.5" opacity="0.32" filter="url(#blur8)"/>
        <path d="M -40,246 C 240,274 460,232 660,202 C 810,182 920,196 1064,212" stroke="url(#auroraRibbon)" stroke-width="2.0" opacity="0.72"/>
        <path d="M -40,260 C 250,288 460,248 655,218 C 805,196 925,208 1064,228" stroke="url(#auroraRibbon)" stroke-width="1.2" opacity="0.42"/>
      </g>
      <rect width="1024" height="500" fill="url(#dots)" mask="url(#dotMask)"/>

      <!-- Ambient TV Backlight Glow -->
      <ellipse cx="{tv_cx:.1f}" cy="{tv_cy - 8:.1f}" rx="124" ry="82" fill="#4FE3FF" opacity="0.28" filter="url(#blur24)"/>
      <ellipse cx="{tv_cx + 16:.1f}" cy="{tv_cy - 14:.1f}" rx="72" ry="48" fill="#F59E0B" opacity="0.16" filter="url(#blur24)"/>

      <!-- Left Column: Main & Secondary CTAs -->
      <g>
        <image x="44" y="38" width="28" height="28" href="dish_logo_cyan.png"/>
        <text x="82" y="57" font-family="{MONO_FONT}" font-weight="700" font-size="{k_fs:.1f}" letter-spacing="2.2" fill="#4FE3FF">{esc(copy['p1_kicker'])}</text>

        <text x="44" y="144" font-family="{SANS_FONT}" font-weight="800" font-size="{t_fs:.1f}" letter-spacing="-1.6" fill="#F0F5FF">{esc(title_1)}</text>
        <text x="44" y="198" font-family="{SANS_FONT}" font-weight="800" font-size="{t_fs:.1f}" letter-spacing="-1.6" fill="#4FE3FF">{esc(title_2)}</text>

        <text x="45" y="246" font-family="{SANS_FONT}" font-weight="500" font-size="{s_fs:.1f}" fill="#A6B4DA">{esc(sub_1)}</text>
        <text x="45" y="273" font-family="{SANS_FONT}" font-weight="500" font-size="{s_fs:.1f}" fill="#A6B4DA">{esc(sub_2)}</text>
      </g>

      <!-- Right Stage: Wall-Mounted 4K OLED -> Wi-Fi Arcs -> Pixel 10 Pro -> USB-C -> DualSense -->
      <image x="{tx:.1f}" y="{ty:.1f}" width="{tv_w:.1f}" height="{tv_h:.1f}" href="tv_wall_soundbar.png" filter="url(#tvSh)"/>

      {waves}
      {_build_fg_cable(uid, ctrl_port, ctrl_angle, phone_port, ph_rot, ds_cx, ds_w, ph_cx, ph_w)}
      {_build_fg_phone(ph_cx, ph_cy, ph_w, ph_rot, copy['phone_status_pill'], screen_href, crop_system_bars=crop_system_bars)}

      <!-- Real Cobalt Blue PS5 DualSense (CC0) -->
      <g transform="translate({ds_cx:.1f},{ds_cy:.1f}) rotate({ds_rot:.1f})">
        <ellipse cx="0" cy="10" rx="{ds_w * 0.40:.1f}" ry="{ds_h * 0.28:.1f}" fill="#4FE3FF" opacity="0.18" filter="url(#blur20)"/>
        <image x="{-ds_w/2:.1f}" y="{-ds_h/2:.1f}" width="{ds_w:.1f}" height="{ds_h:.1f}" href="ctrl_dualsense_cobalt.png" filter="url(#ctrlSh)"/>
      </g>

      <!-- Step 1 Badge (Material USB Trident) -->
      <g transform="translate(442, 30)" filter="url(#cardSh)">
        <rect x="0" y="0" width="236" height="44" rx="12" fill="#0B142E" stroke="#4FE3FF" stroke-opacity="0.60" stroke-width="1.25"/>
        <rect x="6" y="6" width="32" height="32" rx="8" fill="#13294A"/>
        <g transform="translate(10.5, 10.5) scale(0.96)" fill="#4FE3FF">
          <polygon points="12,2.2 8.8,6.6 15.2,6.6"/>
          <path d="M 12,6.0 V 18.2 M 12,15.4 L 6.6,12.2 V 9.4 M 12,13.6 L 17.4,10.6 V 8.0"
                fill="none" stroke="#4FE3FF" stroke-width="2.0" stroke-linecap="round" stroke-linejoin="round"/>
          <circle cx="12" cy="19.6" r="2.2"/>
          <circle cx="6.6" cy="8.4" r="1.75"/>
          <rect x="15.6" y="5.6" width="3.6" height="3.6" rx="0.7"/>
        </g>
        <text x="46" y="20.5" font-family="{SANS_FONT}" font-weight="800" font-size="{st1_t_fs:.1f}" fill="#F0F5FF">{esc(copy['step1_title'])}</text>
        <text x="46" y="35.5" font-family="{MONO_FONT}" font-weight="700" font-size="{st1_s_fs:.1f}" letter-spacing="0.4" fill="#4FE3FF">{esc(copy['step1_sub'])}</text>
      </g>

      <!-- Step 2 Badge -->
      <g transform="translate(708, 30)" filter="url(#cardSh)">
        <rect x="0" y="0" width="272" height="44" rx="22" fill="#0B1530" stroke="#22C55E" stroke-opacity="0.72" stroke-width="1.35"/>
        <circle cx="22" cy="22" r="4.5" fill="#22C55E"/><circle cx="22" cy="22" r="8.8" fill="#22C55E" opacity="0.26"/>
        <text x="38" y="20.5" font-family="{SANS_FONT}" font-weight="700" font-size="{st2_t_fs:.1f}" fill="#F0F5FF">{esc(copy['step2_title'])}</text>
        <text x="38" y="35.2" font-family="{MONO_FONT}" font-weight="700" font-size="{st2_s_fs:.1f}" letter-spacing="0.4" fill="#8FCFE3">{esc(copy['step2_sub'])}</text>
      </g>

      <!-- Bottom Full-Width Strip: All 6 Branded Real-Photo Controller Pills -->
      {_build_fg_footer_pills(locale_id, copy)}
    </svg>"""


def _write_fontconfig(work_dir: Path, fonts_dir: Path) -> Path:
    conf = work_dir / "fonts.conf"
    cache_dir = work_dir / "fc-cache"
    cache_dir.mkdir(exist_ok=True)
    conf.write_text(
        f"""<?xml version="1.0"?>
<!DOCTYPE fontconfig SYSTEM "urn:fontconfig:fonts.dtd">
<fontconfig>
  <dir>{esc(str(fonts_dir.resolve()))}</dir>
  <cachedir>{esc(str(cache_dir.resolve()))}</cachedir>
</fontconfig>
""",
        encoding="utf-8",
    )
    return conf


def _stage_assets(work_dir: Path, screenshot_path: Path) -> None:
    # Copy (never symlink) into work_dir: librsvg resolves canonical paths and
    # rejects symlinks whose target lies outside the SVG's own directory.
    for name in REQUIRED_ASSETS:
        src = ASSETS_DIR / name
        if not src.is_file():
            raise FileNotFoundError(f"Missing hero asset: {src}")
        shutil.copy2(src, work_dir / name)
    shutil.copy2(screenshot_path, work_dir / "phone_screen.png")


def prune_for_play(out_dir: Path) -> list[str]:
    """Remove redundant phone captures so phoneScreenshots stays within Play's 2..8 cap."""
    removed: list[str] = []
    for name in PRUNED_PHONE_SCREENS:
        target = out_dir / name
        if target.exists():
            target.unlink()
            removed.append(name)
    return removed


def render_feature_graphic(
    locale_id: str,
    screenshot_path: Path,
    out_path: Path,
    *,
    strings: dict[str, dict] | None = None,
) -> Path:
    if shutil.which("rsvg-convert") is None:
        raise RuntimeError(
            "rsvg-convert not found on PATH. Install librsvg2-bin (Debian/Ubuntu) or librsvg (macOS)."
        )
    all_strings = strings if strings is not None else load_strings()
    if locale_id not in all_strings:
        raise KeyError(f"Unsupported locale {locale_id!r}; available: {sorted(all_strings)}")
    if not screenshot_path.is_file():
        raise FileNotFoundError(f"Source screenshot not found: {screenshot_path}")

    copy = all_strings[locale_id]
    out_path.parent.mkdir(parents=True, exist_ok=True)
    crop_system_bars = has_android_status_bar(screenshot_path)

    with tempfile.TemporaryDirectory(prefix=f"dish_fg_{locale_id}_") as tmp:
        work = Path(tmp)
        _stage_assets(work, screenshot_path)
        fc_conf = _write_fontconfig(work, FONTS_DIR)
        env = os.environ.copy()
        env["FONTCONFIG_FILE"] = str(fc_conf)

        svg_path = work / "feature_graphic.svg"
        svg_path.write_text(
            build_feature_graphic_svg(
                locale_id,
                copy,
                screen_href="phone_screen.png",
                crop_system_bars=crop_system_bars,
            ),
            encoding="utf-8",
        )
        subprocess.run(
            ["rsvg-convert", str(svg_path), "-o", str(out_path)],
            check=True,
            env=env,
        )

    dims = png_size(out_path)
    if dims != FEATURE_GRAPHIC_SIZE:
        raise RuntimeError(f"Expected {FEATURE_GRAPHIC_SIZE[0]}x{FEATURE_GRAPHIC_SIZE[1]} for {out_path}, got {dims}")
    return out_path


def render_locale(
    locale_id: str,
    screenshot_path: Path,
    out_dir: Path,
    *,
    strings: dict[str, dict] | None = None,
    do_prune: bool = False,
    write_panorama: bool = False,
    feature_graphic_dir: Path | None = None,
) -> tuple[Path, Path]:
    if shutil.which("rsvg-convert") is None:
        raise RuntimeError(
            "rsvg-convert not found on PATH. Install librsvg2-bin (Debian/Ubuntu) or librsvg (macOS)."
        )
    all_strings = strings if strings is not None else load_strings()
    if locale_id not in all_strings:
        raise KeyError(f"Unsupported locale {locale_id!r}; available: {sorted(all_strings)}")
    if not screenshot_path.is_file():
        raise FileNotFoundError(f"Source screenshot not found: {screenshot_path}")

    copy = all_strings[locale_id]
    out_dir.mkdir(parents=True, exist_ok=True)
    p1_out = out_dir / PANEL1_NAME
    p2_out = out_dir / PANEL2_NAME
    fg_out: Path | None = None
    if feature_graphic_dir is not None:
        feature_graphic_dir.mkdir(parents=True, exist_ok=True)
        fg_out = feature_graphic_dir / feature_graphic_name(locale_id)

    crop_system_bars = has_android_status_bar(screenshot_path)

    with tempfile.TemporaryDirectory(prefix=f"dish_hero_{locale_id}_") as tmp:
        work = Path(tmp)
        _stage_assets(work, screenshot_path)
        fc_conf = _write_fontconfig(work, FONTS_DIR)
        env = os.environ.copy()
        env["FONTCONFIG_FILE"] = str(fc_conf)

        renders = [
            (0, 1080, p1_out, "p1.svg"),
            (1080, 1080, p2_out, "p2.svg"),
        ]
        if write_panorama:
            renders.append((0, 2160, out_dir / f"{locale_id}_panorama_2160x1920.png", "pano.svg"))

        for vx, vw, out_png, svg_name in renders:
            svg_path = work / svg_name
            svg_path.write_text(
                build_svg(
                    locale_id,
                    copy,
                    view_x=vx,
                    view_w=vw,
                    screen_href="phone_screen.png",
                    crop_system_bars=crop_system_bars,
                ),
                encoding="utf-8",
            )
            subprocess.run(
                ["rsvg-convert", str(svg_path), "-o", str(out_png)],
                check=True,
                env=env,
            )

        if fg_out is not None:
            fg_svg = work / "feature_graphic.svg"
            fg_svg.write_text(
                build_feature_graphic_svg(
                    locale_id,
                    copy,
                    screen_href="phone_screen.png",
                    crop_system_bars=crop_system_bars,
                ),
                encoding="utf-8",
            )
            subprocess.run(
                ["rsvg-convert", str(fg_svg), "-o", str(fg_out)],
                check=True,
                env=env,
            )

    for out_png in (p1_out, p2_out):
        dims = png_size(out_png)
        if dims != (1080, 1920):
            raise RuntimeError(f"Expected 1080x1920 for {out_png}, got {dims}")

    if fg_out is not None:
        fg_dims = png_size(fg_out)
        if fg_dims != FEATURE_GRAPHIC_SIZE:
            raise RuntimeError(
                f"Expected {FEATURE_GRAPHIC_SIZE[0]}x{FEATURE_GRAPHIC_SIZE[1]} for {fg_out}, got {fg_dims}"
            )

    if do_prune:
        prune_for_play(out_dir)

    return p1_out, p2_out


def find_committed_locale_dir(locale_id: str) -> Path:
    for base in (REPO_ROOT / "play" / "metadata" / "android", REPO_ROOT / "play" / "metadata" / "unsupported"):
        cand = base / locale_id
        if cand.is_dir():
            return cand
    raise FileNotFoundError(f"No metadata directory found for locale {locale_id!r}")


def stage_all_locales(out_root: Path, *, write_panorama: bool = False) -> list[tuple[str, Path, Path]]:
    """Copy committed phoneScreenshots for every locale into out_root and generate the upload-ready 8-shot set and feature graphics."""
    all_strings = load_strings()
    jobs: list[tuple[str, Path, Path, Path]] = []
    for locale_id in sorted(all_strings):
        src_locale = find_committed_locale_dir(locale_id)
        rel_bucket = "android" if (REPO_ROOT / "play" / "metadata" / "android" / locale_id).is_dir() else "unsupported"
        src_shots = src_locale / "images" / "phoneScreenshots"
        src_screen = src_shots / SOURCE_SCREEN_NAME
        dst_images = out_root / "play" / "metadata" / rel_bucket / locale_id / "images"
        dst_shots = dst_images / "phoneScreenshots"
        dst_fg = dst_images / "featureGraphic"
        if dst_shots.exists():
            shutil.rmtree(dst_shots)
        shutil.copytree(src_shots, dst_shots)
        jobs.append((locale_id, src_screen, dst_shots, dst_fg))

    results: list[tuple[str, Path, Path]] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=min(6, len(jobs))) as ex:
        futs = {
            ex.submit(
                render_locale,
                loc,
                src_screen,
                dst_shots,
                strings=all_strings,
                do_prune=True,
                write_panorama=write_panorama,
                feature_graphic_dir=dst_fg,
            ): loc
            for loc, src_screen, dst_shots, dst_fg in jobs
        }
        for fut in concurrent.futures.as_completed(futs):
            loc = futs[fut]
            p1, p2 = fut.result()
            results.append((loc, p1, p2))
    return sorted(results, key=lambda r: r[0])


def update_committed_feature_graphics() -> list[tuple[str, Path]]:
    """Regenerate the committed 1024x500 featureGraphic PNG for every supported locale."""
    all_strings = load_strings()
    jobs: list[tuple[str, Path, Path]] = []
    for locale_id in sorted(all_strings):
        loc_dir = find_committed_locale_dir(locale_id)
        src_screen = loc_dir / "images" / "phoneScreenshots" / SOURCE_SCREEN_NAME
        fg_dir = loc_dir / "images" / "featureGraphic"
        fg_dir.mkdir(parents=True, exist_ok=True)
        for stale in fg_dir.glob("*.png"):
            if stale.name != feature_graphic_name(locale_id):
                stale.unlink()
        jobs.append((locale_id, src_screen, fg_dir / feature_graphic_name(locale_id)))

    results: list[tuple[str, Path]] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=min(6, len(jobs))) as ex:
        futs = {
            ex.submit(render_feature_graphic, loc, src_screen, dst_png, strings=all_strings): loc
            for loc, src_screen, dst_png in jobs
        }
        for fut in concurrent.futures.as_completed(futs):
            loc = futs[fut]
            results.append((loc, fut.result()))
    return sorted(results, key=lambda r: r[0])


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--locale", help="Single locale tag to render (e.g. en-US, de-DE, bs)")
    parser.add_argument("--screenshot", type=Path, help="Path to the locale's 05_slot_detail.png capture")
    parser.add_argument("--out-dir", type=Path, help="Destination directory for 00a/00b PNGs")
    parser.add_argument("--feature-graphic-dir", type=Path, help="Optional destination directory for the 1024x500 hero-wireless-<locale>.png feature graphic")
    parser.add_argument("--prune-for-play", action="store_true", help="Drop 05_slot_detail.png and 06_settings.png from --out-dir so phoneScreenshots stays at 8 PNGs")
    parser.add_argument("--all", action="store_true", help="Stage upload-ready 8-shot phoneScreenshots and feature graphics for every supported locale")
    parser.add_argument("--out-root", type=Path, help="Output root when using --all (e.g. build/play-hero-stage)")
    parser.add_argument("--update-feature-graphics", action="store_true", help="Regenerate committed play/metadata/*/images/featureGraphic/*.png for all locales")
    parser.add_argument("--panorama", action="store_true", help="Also write a 2160x1920 panorama PNG beside the slices")
    args = parser.parse_args(argv)

    if args.update_feature_graphics:
        for loc, fg_path in update_committed_feature_graphics():
            print(f"[{loc}] updated {fg_path}")
        return 0

    if args.all:
        if not args.out_root:
            parser.error("--all requires --out-root")
        results = stage_all_locales(args.out_root, write_panorama=args.panorama)
        for loc, p1, p2 in results:
            count = len(list(p1.parent.glob("*.png")))
            print(f"[{loc}] generated {p1.name}, {p2.name}, and {feature_graphic_name(loc)} ({count} phone PNGs in {p1.parent})")
        return 0

    if not (args.locale and args.screenshot and args.out_dir):
        parser.error("Provide --update-feature-graphics, --all --out-root DIR, or --locale LOC --screenshot PNG --out-dir DIR")

    p1, p2 = render_locale(
        args.locale,
        args.screenshot,
        args.out_dir,
        do_prune=args.prune_for_play,
        write_panorama=args.panorama,
        feature_graphic_dir=args.feature_graphic_dir,
    )
    msg = f"[{args.locale}] generated {p1} and {p2}"
    if args.feature_graphic_dir is not None:
        msg += f" + {args.feature_graphic_dir / feature_graphic_name(args.locale)}"
    print(msg)
    return 0


if __name__ == "__main__":
    sys.exit(main())
