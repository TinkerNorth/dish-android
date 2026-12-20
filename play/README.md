# Play Store assets

This directory holds the metadata, copy, and (eventually) screenshots/graphics required to submit Dish to Google Play.

## Structure

```
play/
  README.md                          ← you are here
  REVIEWER_NOTES.md                  ← test instructions for the Play reviewer (English only)
  DATA_SAFETY.md                     ← form answers for the Data Safety section
  BILLING.md                         ← tip-jar products, Play Console prerequisites, sync workflow
  products.json                      ← the product catalog scripts/play_products.py applies
  PERMISSIONS_JUSTIFICATION.md       ← per-permission rationale for Play Console
  CONTENT_RATING.md                  ← notes for the IARC content-rating questionnaire
  metadata/
    android/
      en-US/                         ← English (US), canonical listing locale
        title.txt
        short_description.txt
        full_description.txt
        video.txt
        changelogs/
          10001.txt                  ← versionCode → release notes
      de-DE/                         ← German
      es-ES/                         ← Spanish (Spain)
      fr-FR/                         ← French (France)
      pt-BR/                         ← Brazilian Portuguese
    unsupported/
      bs/                            ← Bosnian, parked: Play has no bs listing locale
```

## Tooling

The directory layout follows the [Fastlane Supply](https://docs.fastlane.tools/actions/supply/) convention so it can be uploaded with one command once a Play Console API key is configured:

```bash
fastlane supply --aab path/to/dish-1.0.0.aab --metadata_path play/metadata/android
```

Without Fastlane, the same files can be copy-pasted into the Play Console store-listing pages by hand.

## Release notes

Play keys release notes by versionCode: a tag `X.Y.Z` maps to
`X*10000 + Y*100 + Z` (1.0.1 = 10001), and Supply ships
`changelogs/<versionCode>.txt` from each locale for that release. Writing
those five files is part of cutting a release: the release workflow's
metadata lint hard-fails the Play upload for a tag whose versionCode has
no changelog in every locale.

## Tracks and promotion

A tag push uploads to the track named by the `PLAY_TRACK` repository
variable (`internal` while a release is being tested; delete the variable
to return tag pushes to production). Moving a tested release on from there
is the `Play Promote` workflow (`play-promote.yml`): it promotes the
release on one track to another through the Play API, as the console's
"Promote release" does, without rebuilding, since Play refuses a second
upload of the same versionCode. Defaults are internal to production with a
full rollout; `rollout` takes a fraction for a staged rollout and
`version_code` picks a release when the source track holds several.

## Visual assets: status

Screenshots, feature graphics, and the store icon are committed under
`play/metadata/android/<locale>/images/`. The screenshots are a reviewed
baseline (see the note below).

| Asset | Spec | Status |
|---|---|---|
| Store icon | 512x512 PNG, 32-bit, no alpha, 1 MB max | Present for every locale (same art, no text) |
| Feature graphic | 1024x500 PNG or JPG | Present for every locale |
| Phone screenshots | 2 to 8, 16:9 or 9:16, 320 to 3840 px short side | 8 per locale, committed |
| 7-inch tablet screenshots | 16:9 or 9:16, recommended for tablet surfacing | 8 per locale, committed |
| 10-inch tablet screenshots | 16:9 or 9:16, recommended for foldable/ChromeOS surfacing | 8 per locale, committed |
| Promo video | YouTube URL, 30s max landscape, optional | Not set (`video.txt` is empty) |

Note: the committed screenshots are the reviewed baseline, last refreshed 2026-07-08, not what the store shows. Every tag captures a fresh set from the build it ships (`release.yml` calls `store-screenshots.yml`) and uploads that instead; refresh the committed set with the Store Screenshots workflow whenever the screens change. See [SCREENSHOT-STRATEGY.md](SCREENSHOT-STRATEGY.md).

Fastlane Supply expects the images under `play/metadata/android/<locale>/images/`:

```
images/icon.png
images/featureGraphic.png
images/phoneScreenshots/01_dashboard.png
images/sevenInchScreenshots/01_dashboard.png
images/tenInchScreenshots/01_dashboard.png
```

The repo does not commit the flat `icon.png` / `featureGraphic.png`;
it keeps the active file as a named PNG inside `images/icon/` and
`images/featureGraphic/` (first alphabetically wins), and the workflows
flatten them to Supply's names at upload time. So when the store icon
gets exported, drop it in `images/icon/` per locale and nothing else
needs wiring.

## Locales

This listing is localized into five of the six languages the app itself supports (`values/`, `values-de/`, `values-es/`, `values-fr/`, `values-pt-rBR/`). Bosnian (`values-bs/`) stays in-app only: Google Play does not offer `bs` as a store-listing language, so its translated listing sits parked under `play/metadata/unsupported/bs/` in case Play adds it. If you add more in-app locales later, mirror them here.

Note on Play Console locale codes: `pt-BR` matches Android's `pt-rBR`. German uses `de-DE`. Spanish uses `es-ES`; switch to `es-419` later if Latin-American Spanish coverage matters more than Iberian Spanish.

## Privacy policy

Hosted at `https://dish.tinkernorth.com/privacy/dish-android/`. The `PRIVACY.md` file at the repo root is the in-repo mirror. Paste the hosted URL into the Play Console "Privacy policy" field on the App content page.

## Screenshot pipeline

See [SCREENSHOT-STRATEGY.md](SCREENSHOT-STRATEGY.md) for how the screenshots in this directory were produced, including fixture data, emulator setup, and the localized panoramic phone hero generator (`scripts/generate_play_hero.py`, source assets in [artwork/hero/README.md](artwork/hero/README.md)).
