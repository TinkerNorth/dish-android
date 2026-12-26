# Third-party attributions

This project bundles or derives from third-party material. The app's compiled dependencies
are listed in-app (Settings → Licenses, generated into
`app/src/main/assets/licenses/licenses.json`). Material that is not a build dependency is
attributed here.

## Bundled native libraries (built from source, not Gradle dependencies)

The in-app list is generated from the release runtime classpath's POMs, so it cannot see the
C libraries `app/src/main/cpp/CMakeLists.txt` fetches and links statically into
`libsatellite.so`. Both are attributed here instead:

- **libopus** (`opus-1.6.1`, https://opus-codec.org): the controller-audio codec. The pad's
  microphone is encoded to Opus before it leaves the device and the pad's speaker stream is
  decoded on arrival (satellite `docs/contract.md` §Controller audio), as is a PC's own sound.
  Licensed BSD-3-Clause.
- **libsodium** (`1.0.22`, https://libsodium.org): ChaCha20-Poly1305 for the encrypted UDP
  wire protocol, and AES-256-GCM for a PC's picture and sound where the CPU has the instructions. Licensed ISC.

```
Copyright 2001-2023 Xiph.Org, Skype Limited, Octasic,
                    Jean-Marc Valin, Timothy B. Terriberry,
                    CSIRO, Gregory Maxwell, Mark Borgerding,
                    Erik de Castro Lopo

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions
are met:

- Redistributions of source code must retain the above copyright
notice, this list of conditions and the following disclaimer.

- Redistributions in binary form must reproduce the above copyright
notice, this list of conditions and the following disclaimer in the
documentation and/or other materials provided with the distribution.

- Neither the name of Internet Society, IETF or IETF Trust, nor the
names of specific contributors, may be used to endorse or promote
products derived from this software without specific prior written
permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
``AS IS'' AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER
OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

Opus also carries a patent grant covering the Opus Interactive Audio Codec reference
implementation; see the upstream `COPYING` file in the release tarball.

## Build, scan and release tooling (not shipped)

These run in CI and in `scripts/ci-local.sh`; none is compiled into or distributed with the app.
Each is pinned by version and by the SHA-256 of its release asset, in `scripts/tools.sh` and the
shared workflows (`.github/workflows/_security.yml`, `_release_harden.yml`), and
`scripts/tools_pins_test.py` holds the copies together. The three that publish to Google Play are
pinned in `.ruby-version` and `Gemfile.lock` and installed by `.github/actions/setup-fastlane`;
`scripts/release_toolchain_test.py` holds those.

- **googletest** (`1.18.0`, https://github.com/google/googletest): the C++ host tests' framework,
  fetched by `app/src/test/cpp/CMakeLists.txt` and never part of the app. BSD-3-Clause.
- **cosign** (`3.1.4`, https://github.com/sigstore/cosign): keyless signing of every release file.
  Apache-2.0.
- **Syft** (`1.57.2`, https://github.com/anchore/syft): the SPDX and CycloneDX SBOMs. Apache-2.0.
- **Grype** (`0.122.1`, https://github.com/anchore/grype): the vulnerability scan of the release
  artifacts. Apache-2.0.
- **OSV-Scanner** (`2.7.1`, https://github.com/google/osv-scanner): the vulnerability scan of the
  locked Maven and Ruby dependencies. Apache-2.0.
- **gitleaks** (`8.30.1`, https://github.com/gitleaks/gitleaks): the secret scan of the full
  history. MIT.
- **clang-tidy** (`23.1.4`, https://pypi.org/project/clang-tidy/): the JNI's static analysis, run
  against the debug build's compile database with the fleet's `.clang-tidy`. Apache-2.0 with LLVM
  exceptions.
- **clang-format** (`23.1.5`, https://pypi.org/project/clang-format/): the JNI's formatter.
  Apache-2.0 with LLVM exceptions.
- **Ruby** (`3.4.13`, https://www.ruby-lang.org): runs fastlane in the workflows that talk to
  Google Play, and nowhere else. The version is `.ruby-version`'s. Ruby License or BSD-2-Clause.
- **Bundler** (the version `Gemfile.lock` names under `BUNDLED WITH`, https://bundler.io): installs
  the locked gems, each checked against its SHA-256. MIT.
- **fastlane** (the version `Gemfile.lock` pins, https://fastlane.tools): its `supply` tool uploads
  the bundle, the listing and the release notes to Google Play, and promotes a release between
  tracks. MIT. Its own dependencies are the rest of `Gemfile.lock`.

## SDL (Simple DirectMedia Layer): controller IDs, Switch Pro motion scaling, Steam Controller protocols

The controller database (`app/src/main/assets/controllers/v1/controllers.json`, the fleet's
shared data set, specified in `dish-website/docs/controller-db.md`) is where this app's USB
recognition facts live. `scripts/gen_controller_tables.py` turns it into the compiled tables in
`known_devices.generated.h`, which `app/src/main/cpp/usb_parsers.cpp` includes. Some of its USB rows,
the ones its `sources` field credits to SDL, are a curated subset of the vendor/product IDs and
controller-type classifications in SDL's `src/joystick/controller_list.h`. No SDL code is compiled
into this project; only the device-identification facts were reused, remapped to this project's USB
report parsers, and flagged unverified (recognized but never auto-claimed to Direct). The database
itself is TinkerNorth's own work, distributed under this project's licence.

The default Switch Pro motion scaling in `usb_parsers.cpp` also follows SDL's
values (gyro raw / 14.2842 deg/s, accel raw / 4096 g) before remapping to
the wire scale. That is a reuse of constants only, not SDL code.

SDL is distributed under the zlib license.

```
Simple DirectMedia Layer
Copyright (C) 1997-2026 Sam Lantinga <slouken@libsdl.org>
Controller list portions Copyright (C) Valve Corporation

This software is provided 'as-is', without any express or implied
warranty.  In no event will the authors be held liable for any damages
arising from the use of this software.

Permission is granted to anyone to use this software for any purpose,
including commercial applications, and to alter it and redistribute it
freely, subject to the following restrictions:

1. The origin of this software must not be misrepresented; you must not
   claim that you wrote the original software. If you use this software
   in a product, an acknowledgment in the product documentation would be
   appreciated but is not required.
2. Altered source versions must be plainly marked as such, and must not be
   misrepresented as being the original software.
3. This notice may not be removed or altered from any source distribution.
```

The Steam Controller state-packet layout, button bit assignments, trigger full-scale, pad
rotation angle, feature-report framing, the dongle's wireless-state request, and setting/message
identifiers in the same file follow SDL's `src/joystick/hidapi/SDL_hidapi_steam.c` and the
Valve-authored headers beside it
(`src/joystick/hidapi/steam/controller_structs.h` and `controller_constants.h`, Copyright (C)
2020-2021 Valve Corporation). Protocol facts only; no SDL code is compiled in.

The Steam Controller (2026, "Triton") support in the same file follows SDL's
`src/joystick/hidapi/SDL_hidapi_steam_triton.c` and the same Valve headers: the vendor and product
IDs and the dongles' controller interfaces, the report ids and the packed state, battery and
wireless layouts, the button bits and their mapping, the settings message and the setting numbers
and values that turn lizard mode off and the raw IMU on, the sensor axis order and full scales, the
haptic rumble output report, and the 3 s and 40 ms re-send cadences. Protocol facts only; no SDL
code is compiled in.

Upstream: https://github.com/libsdl-org/SDL (`src/joystick/controller_list.h`,
`src/joystick/hidapi/steam/`, `src/joystick/hidapi/SDL_hidapi_steam_triton.c`)

## Linux kernel input/HID drivers: USB-direct rumble and motion math

The USB-direct output reports and some motion calibration in
`app/src/main/cpp/usb_parsers.cpp` reuse report byte layouts, init-packet
sequences, calibration constants, and an amplitude table documented in the
upstream Linux kernel drivers. No kernel source is compiled into this
project; only device-protocol facts were reused and remapped onto this
project's parsers:

- Xbox 360 and Xbox One (GIP) rumble reports and GIP init sequences, from
  `drivers/input/joystick/xpad.c`.
- DualShock 4 and DualSense IMU calibration (gyro 1024 units per deg/s,
  accel 8192 units per g), from `drivers/hid/hid-playstation.c`.
- Switch Pro HD-rumble amplitude table, from `drivers/hid/hid-nintendo.c`
  (`joycon_encode_rumble`, `joycon_rumble_amplitudes`).
- Steam Controller stand-alone-mode message sequence, its EPIPE retry and the dongle's
  connection-status request, from `drivers/hid/hid-steam.c` (`steam_set_lizard_mode`,
  `steam_send_report`, `steam_get_conn_status`).

The Linux kernel is licensed GPL-2.0-only. Upstream:
https://github.com/torvalds/linux

## Wolf (Games on Whales): Moonlight protocol facts

The Moonlight (GameStream) client path in `app/src/main/java/com/tinkernorth/dish/core/net/moonlight/`
and `app/src/main/java/com/tinkernorth/dish/source/connection/moonlight/` derives its wire
formats, struct layouts, pairing crypto steps, control-stream packet framing, and RTSP handshake
from Wolf's documentation and its host-side (server) implementation:

- Control packet framing and AES-GCM sealing, plus the input/event struct layouts, follow
  `src/moonlight-protocol/moonlight/control.hpp` and `docs/.../control-specs.adoc` /
  `input-data.adoc`. The unit tests pin our encoder and sealer byte-for-byte against Wolf's
  captured vectors in `tests/testControl.cpp` and `tests/testCrypto.cpp`.
- The 5-phase PIN pairing crypto (AES key derivation, ECB challenge exchange, SHA-256 hashes,
  RSA signatures) mirrors Wolf's server logic in `src/moonlight-protocol/moonlight.cpp` and
  `src/moonlight-server/rest/endpoints.hpp`, implemented as the client counterpart.
- The RTSP request/response shapes follow `docs/.../rtsp.adoc` and
  `src/moonlight-protocol/rtsp/parser.hpp`.

No Wolf code is compiled into this project; only protocol facts and struct layouts were reused
and reimplemented in Kotlin. Wolf is licensed MIT. Upstream:
https://github.com/games-on-whales/wolf

## cgutman/enet: ENet client subset (ported to Kotlin)

`app/src/main/java/com/tinkernorth/dish/core/net/moonlight/enet/` is a minimal pure-Kotlin port
of the ENet reliable-UDP client subset the Moonlight control stream needs (the connect
handshake, reliable send/receive on one channel, acknowledgements, ping and disconnect). It was
ported from the MIT-licensed C source of the cgutman/enet fork (the fork and commit Wolf pins,
`44c85e16279553d9c052e572bcbfcd745fb74abf`): `host.c`, `peer.c`, `protocol.c`, and
`include/enet/protocol.h`. Also ported: the peer liveness rules, meaning the round-trip
estimate and retransmission timeout of `enet_protocol_handle_acknowledge` and the give-up
conditions of `enet_protocol_check_timeouts`, along with `protocol.c`'s `commandSizes` table.

Only the needed subset is reproduced. This client never *sends* a fragmented, unsequenced,
throttle or bandwidth command, and does not compress; it does measure and acknowledge all of
them on receive, because a peer packs several commands into one datagram and a command whose
size is unknown costs every command behind it. ENet is licensed MIT.

```
Copyright (c) 2002-2020 Lee Salzman

Permission is hereby granted, free of charge, to any person obtaining a copy of this software
and associated documentation files (the "Software"), to deal in the Software without
restriction, including without limitation the rights to use, copy, modify, merge, publish,
distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the
Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or
substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING
BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
```

Upstream: https://github.com/cgutman/enet

## Kenney Input Prompts: controller glyphs and silhouettes

The on-screen virtual pad's button glyphs (`app/src/main/res/drawable/ic_gp_*.xml`, except
the hand-drawn `ic_gp_ps_logo`) and the controller-type silhouettes (`ic_ctrl_*.xml`) are
converted from the SVGs in Kenney's "Input Prompts" asset pack (the Xbox Series,
PlayStation Series, and Nintendo Switch sets) by `tools/svg2vd.ps1`. The pack is dedicated
to the public domain under Creative Commons CC0 1.0, so no attribution is required; it is
credited here because the art is bundled material, not a build dependency.

Upstream: https://kenney.nl/assets/input-prompts

## Play Store panoramic hero artwork (not shipped)

`play/artwork/hero/` holds the source cutouts and fonts that `scripts/generate_play_hero.py`
composites into Google Play Store phone screenshots (`00a_hero_wireless.png`,
`00b_hero_bigscreen.png`). None of these assets are compiled into or distributed inside the app.

- **AOSP Pixel 10 Pro and 4K TV device skins** (`pixel_10_pro_frame.png`, TV bezel in
  `tv_wall_soundbar.png`): derived from the Android Emulator skins (`skins/pixel_10_pro`,
  `skins/tv_4k`), Copyright The Android Open Source Project. Licensed Apache-2.0.
- **Xonotic gameplay screenshot** (inside `tv_wall_soundbar.png`): `File:Xonotic_0.8.2_rocket.jpg`
  by Xonotic developers (Wikimedia Commons). Licensed GNU General Public License (GPL).
- **PS5 DualSense Cobalt Blue** (`ctrl_dualsense_cobalt.png`):
  `File:DualSense_Wireless_Controller_Cobalt_Blue.jpg` by Sonson2 (Wikimedia Commons). CC0 1.0.
- **PS5 DualSense White** (`ctrl_ps5.png`): `File:Playstation_DualSense_Controller.png`
  (Wikimedia Commons). Licensed CC BY-SA 4.0.
- **PS4 DualShock 4** (`ctrl_ps4.png`): `File:DualShock_4.jpg` by Evan-Amos (Wikimedia Commons).
  Public domain.
- **Xbox Wireless Controller** (`ctrl_xbox.png`): `File:Microsoft-Xbox-One-controller.jpg` by
  Evan-Amos (Wikimedia Commons). Public domain.
- **Nintendo Switch Pro Controller** (`ctrl_switch.png`):
  `File:Nintendo-Switch-Pro-Controller-FL.jpg` by Evan-Amos (Wikimedia Commons). Public domain.
- **Valve Steam Controller** (`ctrl_steam.png`): `File:Steam_Controller_(25483452893).png`
  (Wikimedia Commons). Licensed CC BY-SA 2.0.
- **8BitDo Ultimate 2C Controller** (`ctrl_8bitdo.png`):
  `File:8BitDo_Ultimate_2C_Controller_and_Retro_Receiver_for_PS.png` (Wikimedia Commons). CC0 1.0.
- **Plus Jakarta Sans** (`play/artwork/hero/fonts/PlusJakartaSans-*.ttf`): Copyright 2020 The
  Plus Jakarta Sans Project Authors (Tokotype, https://github.com/tokotype/PlusJakartaSans).
  Licensed SIL Open Font License 1.1 (OFL-1.1).
- **JetBrains Mono** (`play/artwork/hero/fonts/JetBrainsMono-Bold.ttf`): Copyright 2020
  JetBrains s.r.o. (https://github.com/JetBrains/JetBrainsMono). Licensed SIL Open Font
  License 1.1 (OFL-1.1).
- **Material USB trident glyph** (inline SVG path in `scripts/generate_play_hero.py`): derived
  from Google Material Symbols (`usb`). Licensed Apache-2.0.
