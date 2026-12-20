# Play Store Panoramic Hero & Feature Graphic Assets

This directory holds the 100% open-source hardware cutouts, bundled OFL fonts, and per-locale copy used by `scripts/generate_play_hero.py` to generate:

- The two panoramic Google Play Store phone hero screenshots (`00a_hero_wireless.png` and `00b_hero_bigscreen.png`, each `1080×1920`, forming a continuous `2160×1920` spread across slots 1 and 2).
- The matching `1024×500` localized Google Play Store feature graphic (`hero-wireless-<locale>.png`).

None of these files are compiled into or packaged inside the Android APK/AAB.

## Regenerating locally

Requires `python3` (standard library only) and `rsvg-convert` (`brew install librsvg` on macOS, `sudo apt-get install librsvg2-bin` on Debian/Ubuntu):

```bash
# Stage all locales (8 phone shots + feature graphic) for visual review without touching play/metadata:
python3 scripts/generate_play_hero.py --all --out-root build/play-hero-stage

# Regenerate all 6 committed play/metadata/*/images/featureGraphic/ PNGs in place:
python3 scripts/generate_play_hero.py --update-feature-graphics

# Generate a single locale against a freshly captured 05_slot_detail.png (as store-screenshots.yml does):
python3 scripts/generate_play_hero.py \
  --locale en-US \
  --screenshot captures/screengrab/en-US/05_slot_detail.png \
  --out-dir captures/screengrab/en-US \
  --feature-graphic-dir captures/featureGraphic/en-US \
  --prune-for-play
```

## Asset licensing & provenance

Full third-party attributions and licenses for the controller photographs, AOSP device frames, Xonotic gameplay screenshot, and OFL fonts live in `THIRD_PARTY.md` under **Play Store panoramic hero artwork (not shipped)**.
