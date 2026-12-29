# Dish ↔ Satellite contract: client notes

The protocol contract (REST surface, UDP streams, crypto, liveness, identity)
lives in ONE place: **`satellite/docs/contract.md`** in the
[TinkerNorth/satellite](https://github.com/TinkerNorth/satellite) repo. This
client implements protocol 8 against it (`DISH_PROTOCOL_CURRENT` in
`core/net/DishProtocol.kt`; it offers 8 and downgrades inside 1 to 8 on a
Satellite's 409 echo); this file only records the Android-side mapping.

What each protocol version added, as this client meets it:

- **3** added HAPTIC_AUDIO 0x0015. It plays into a USB DualSense's own
  4-channel endpoint as a second quad `AudioTrack` beside the speaker one
  (`source/audio/SpeakerPlayoutPlan.kt`, `SpeakerPlayout.kt`); a slot that
  cannot play the waveform advertises no `hapticAudio` cap and takes the
  satellite's rumble reduction instead.
- **4** added the extended-buttons word behind the INPUT report (17 bytes
  instead of 13) and the descriptor cap `extendedButtons`. See "Extended
  buttons and the Steam Controller's extras" below.
- **5** added session-scoped `MSG_POINTER` (`0x0016`, 18-byte pointer frame
  without `ctrlIdx`, usable with 0 bound controllers) and `MSG_POINTER_REFUSED`
  (`0x0017`, 1-byte UIPI refusal state `1` = active / `0` = cleared), wired
  through `wire_encoders.h`, `send_path.cpp`, `receive_path.cpp`,
  `bridge_queue.cpp`, `FeedbackBridge`, `PointerRefusedStore`, and
  `MouseOverlayActivity`.
- **6** added the PC's screen, sound and apps: the host feature `screen`,
  `/api/screen`, `MSG_SCREEN_STATE` (`0x0018`), the screen epoch in the
  heartbeat and its ack, and the media lane, a sealed UDP stream of its own.
  See "The PC's screen, sound and apps" below.
- **7** extended `MSG_POINTER` (`0x0016`) to 24 bytes (`scrollH` + `eventTimeUs`),
  added desktop/game input & sync messages `MSG_KEYBOARD` (`0x0019`),
  `MSG_TEXT` (`0x001A`), `MSG_POINTER_ABS` (`0x001B`), `MSG_POINTER_REL` (`0x001C`),
  `MSG_TOUCH` (`0x001D`), `MSG_PEN` (`0x001E`), `MSG_CLIPBOARD` (`0x001F`), and
  `MSG_SESSION_MODE` (`0x0020`), plus AV1, YUV 4:4:4, 5.1/7.1 Opus Multistream,
  hardware cursor standard shapes (`0x04`), `/api/host`, `/api/screen/library`,
  `/api/screen/apps/{id}/art`, and `/api/host/sleep`.

## Where the contract lands in this app

| Contract concept | Android home |
|---|---|
| `hmacProof`, HKDF session key | `core/net/SessionCrypto.kt` (pinned interop vectors in `SessionCryptoTest`) |
| ControllerDescriptor JSON | `core/net/ControllerDescriptor.kt` |
| REST routes (PUT/GET/DELETE session + controllers, pair, unpair, catalog) | `core/net/SatelliteHttpClient.kt` via `core/net/DiscoveryGateway.kt` |
| Wire DTOs (SessionResponse, apply results, catalog) | `core/model/Models.kt` |
| Session lifecycle, desired vs applied slots, epoch reference | `source/connection/SatelliteConnection.kt` |
| Connect flow, terminal 401, exponential backoff, reconcile, self-unpair | `source/connection/SatelliteConnectionManager.kt` |
| UDP streams, enriched heartbeat ack and close-notify | `app/src/main/cpp/receive_path.cpp`, `session_table.h`, `satellite_jni.cpp` and `core/model/HostBackendState.kt` |
| Catalog cache (ETag, per-satellite) | `repository/SatelliteCatalogRepository.kt` |
| Host capabilities (`GET /api/server/capabilities`) pre-bind read | `repository/SatelliteCapabilitiesRepository.kt` → host layer + `source/store/SatelliteHostRuntimeStore.kt` |
| Feedback return paths (RUMBLE 0x0009, LIGHTBAR 0x000D, TRIGGER_EFFECTS 0x0010, PLAYER_LEDS 0x0011) | native decode in `satellite_jni.cpp` → `hotpath/input/RumbleBridge.kt` + `hotpath/input/FeedbackBridge.kt` → `RumbleRouter` / `FeedbackRouter` |
| Controller audio down (SPEAKER_AUDIO 0x0013, HAPTIC_AUDIO 0x0015) | native reorder + Opus decode per lane in `satellite_jni.cpp` → `hotpath/audio/SpeakerAudioBridge.kt` → `source/audio/SpeakerEngine.kt`, one `AudioTrack` per slot and lane at the pad endpoint's own width |
| Extended buttons (INPUT 0x0001, 17 B on a session settled at protocol 4) | the word is sourced per pad in `app/src/main/cpp/gamepad_input.cpp` and `usb_parsers.cpp`, held in `slot_table.cpp`, and framed by `send_path.cpp` from the session's settled version; the cap `extendedButtons` is written by `core/net/ControllerDescriptor.kt` |
| Controller database (`https://dish.tinkernorth.com/controllers/v1/`) | the fleet's contract is `dish-website/docs/controller-db.md`; the bundled copy is `app/src/main/assets/controllers/v1/`, read through `core/controllerdb/`, fetched by `source/controllerdb/HttpsControllerDbGateway.kt` and `ControllerDbUpdater.kt`, and turned into the native tables at build time by `scripts/gen_controller_tables.py` |
| Connection diagnostics (`GET /api/connections/{id}/diagnostics`, Satellite 2.3.0) | `core/net/SatelliteHttpClient.getConnectionDiagnostics`, asked for while a support report is prepared; the answer becomes the host's `snapshot` in `composer/BundleHostJson.kt` |
| Host feature `screen`: the ask and the grant | `core/model/ScreenGrant.kt`, `source/connection/SatelliteScreenSession.kt`, `source/store/ScreenGrantStore.kt` |
| What a PC last answered about its screen, across starts | `repository/RememberedScreenGrantRepository.kt`, kept and dropped with the pairing by `ConnectionStore.kt`, offered as `ScreenController.rememberedGrants` |
| Screen epoch (HEARTBEAT, HEARTBEAT_ACK, SCREEN_STATE 0x0018) | `send_path.cpp` and `receive_path.cpp` → `source/store/ScreenNoticeStore.kt` |
| `/api/screen` (GET, POST), `/api/screen/apps/{id}` (DELETE) and `/api/screen/targets` | `core/net/ScreenRoutes.kt`, `core/model/ScreenState.kt` and `ScreenWire.kt`, `source/connection/SatelliteScreenApi.kt` |
| What a write asks for, and what a state does to the viewer | `composer/ScreenDecisions.kt`, `source/screen/PcScreenSession.kt` behind `ScreenController.kt`, with the viewer and its surface held by `ViewerStage.kt` |
| Media lane: messages, keys, replay window | `app/src/main/cpp/screen_wire.h`, `viewer_identity.cpp`, `media_crypto.cpp`, `replay_window.h` |
| Media lane: shards, parity, the five frame rules, reports | `gf256.cpp`, `shard_rebuild.cpp`, `frame_store.cpp`, `lane_receiver.cpp` |
| A viewer that is behind (BEHIND) | `decoder_load.h`, judged by `picture_thread.cpp` and reported by `lane_receiver.cpp` |
| Media lane: socket, decoder, sound | `media_receiver.cpp`, `picture_thread.cpp` and `codec_decoder.cpp`, `sound_thread.cpp` and `aaudio_output.cpp`, held together by `screen_viewer.cpp` |
| Outbound telemetry destinations (satellite UDP vs Moonlight control stream) | `source/connection/TelemetrySink.kt`, resolved per slot by `composer/PhysicalReachabilityComposer.kt` |

## Extended buttons and the Steam Controller's extras

`wButtons` is full, so protocol 4 gives INPUT a second word, `extButtons`
(u32 little-endian), for the buttons an XInput pad does not have: the four
paddles, `misc1` (Capture, Share, the Steam "..." button), the Steam
Controller's trackpad clicks, trigger clicks and stick touches. The bits are
levels, like `wButtons`. The native send path frames 17 bytes on a session
settled at 4 and 13 below that, so a slot that talks to an older satellite
loses only the tail. A slot advertises the `extendedButtons` cap only when its
pad sources the word. The bit table lives in the satellite's contract
("Extended buttons").

The Steam Controller (2015 over USB or Bluetooth, 2026 over Bluetooth LE) is
the pad with the most extras. Each trackpad has a per-slot pick, Right stick,
Touchpad, Mouse or Off (`ui/common/TrackpadPickLabels.kt`); a click rides
`extButtons` as `leftPadClick` or `rightPadClick` only when the pick does not
consume it. The desktop clients never offer the Mouse pick.

## The PC's screen, sound and apps

`docs/ARCHITECTURE.md` ("Watching a PC") says how the viewer is built. What this
client does where the contract leaves the choice to it:

- It asks for `screen` with every session at protocol 6, on every Android version it runs on.
- A frame counts as decoded, for `refFrame`, once it was handed to the decoder;
  `ackFrame` and `ackMask` name the frames that left it.
- `echoSendTimeUs`, `echoArrivalUs` and `holdUs` speak of the newest datagram
  that carries a `sendTimeUs` (VIDEO, AUDIO, IDLE). With nothing to echo,
  `echoSendTimeUs` and `echoArrivalUs` are 0 and `holdUs` is 65,535; an echo
  held for 65,535 µs or longer keeps its real `echoArrivalUs`.
- With no surface to draw on, no keyframe could be shown, so none is asked for:
  frames are dropped as they come, and the reports leave NEED_KEYFRAME out until
  there is a surface, then set it at once. A decoder that failed and is being made
  anew still asks.
- Every write (`POST /api/screen`) carries only the fields the person changed
  (`composer/ScreenDecisions.kt`). A tile (`ScreenAsk.Play`) names `app` and adds
  `video` `self` only when the picture is nowhere; `PlayHere` names `app` and
  `video` `self`; `ShowHere`, `PlayOnCast` and `TakeTheSoundHere` name `desktop`
  only when no app is current. Bringing the picture here adds `audio` `picture`
  when the route read `none`; no other write touches a sound the person did not
  change.
- Closing an app asks for that and changes nothing here: the viewer runs until the
  PC says the picture has gone.
- Whether a PC granted its screen (or why it did not) and the list of apps it last
  offered are remembered across starts of the app (`RememberedScreenGrantRepository`,
  `RememberedScreenAppsRepository`) so Play cards stay live while reconnecting, and
  never live screen contents. Both go with the pairing and stay excluded from cloud
  backup.
- It sends `keep` with every write while this device has a stream, except when a
  picture joins a stream made for the sound alone (which gets a stream of its own,
  because the first one was described and opened without a decoder). When a kept
  stream drops its picture and carries sound alone, the native viewer stops its
  `PictureThread` and frees its `FrameStore` buffers while audio keeps playing.
- A viewer's salt is minted in native code when the viewer is made
  (`viewer_identity.h`). It leaves only for the POST that asks for a stream, in a
  `ViewerSalt` whose text hides it, and nothing keeps or logs it. The same class
  refuses a stream whose `viewerTag` is another viewer's, one whose id or salt it has
  derived keys for before, and every stream after its 256th: none is forgotten to
  make room.
- A stream is opened when its `viewerTag` is this viewer's and this viewer has not
  opened it. A state that puts the picture or the sound on this device for a viewer the
  app does not hold, as after the app was closed, is answered with a sparse write
  taking off only what is here (`video` `none`, and `audio` `none` for a sound held
  under the `device` route).
- An `audio.route` or an `ended.what` this version does not know reads as not said.
- An epoch the app has not read is read again whenever the PC repeats it, and sooner
  after an answer that could not be had: after 250 ms, doubling to 2 s.
- After END `restarted` the viewer and its socket stay for the 10 s the PC keeps a
  stream nobody opened, and the read is tried again until the new stream is there.
- BEHIND, `decode10us` (mean of the last four waiting-picture intervals within 2 s,
  in units of 10 µs), and what a decoder holds by its nature are `decoder_load.h`.
  When a decoder's first picture leaves, at most three frames still in it are taken
  to be its nature; any more are taken to wait.
- On a stream with a picture, `lane_receiver.cpp` tracks one-way delay against a 10 s
  windowed minimum (`WindowedMinimum`) and reports at once when a datagram arrives
  late by more than a frame interval and 10 ms, with each completed frame and at least
  every frame interval while that lasts, and at once on the first datagram that is no
  longer late.
- A gap is reported only while a decoder could use what comes back, with a keyframe
  that has begun to arrive as the one exception.
- `pipelineUs` is 0 until a picture has left the decoder, as `ackFrame` is.
- A decoder that cannot show the stream in any way it can be started is given up
  ("Watching a PC" in `docs/ARCHITECTURE.md`): the app asks again without `keep` for the
  other codec, and then takes the picture off this device and shows the ending of a
  viewer that failed. No message tells the PC why.
- `ended` is shown as it is read, and once a person has read it, not again: the PC
  leaves out what this device asked for and lets an old ending lapse. A reason this
  version does not know reads as `stopped`.
- 422 `nothingPlayable` is an answer of its own (`ScreenAnswer.NothingPlayable`)
  and ends nothing: the next ask may be served.
- Additive protocol 6 screen extensions: `screen_wire.h` reads the `VIDEO` (`0x01`)
  `capture10us` (`bytes 2..3` BE), `encode10us` (`bytes 22..23` BE), and `VIDEO_HDR10`
  (`0x04`) flag as well as optional `CURSOR` (`0x07`) packets without heap allocations
  or locks; `frame_store.cpp` and `lane_receiver.cpp` propagate per-stage timings and
  reset them unconditionally to `0` on legacy `0/0` frames into `ScreenTelemetrySnapshot`
  (`source/screen/ScreenTelemetrySnapshotMapper.kt`). `ViewerDeviceSource` probes
  display `HDR_TYPE_HDR10` and `MediaCodecList` 10-bit hardware profiles to advertise
  `viewer.video[].hdr10` and `viewer.display.{hdr10,maxLuminanceNits}`, while
  `platform_codec.cpp` and `picture_thread.cpp` configure BT.2020 PQ colorimetry and
  reconfigure cleanly on mid-stream SDR/HDR10 transitions. Additive
  `capabilities.host.{screen,sound}` and `stream.{video,audio,telemetry}` fields parse
  leniently and stay omitted on pre-D-95 hosts.

The test vectors in `app/src/test/cpp/screen-vectors/` are the satellite's, byte
for byte. `tools/screen-reference/screen_reference.py` writes them again from the
contract's words, CI holds the two equal, and `scripts/screen_reference_test.py` pins
the files to the satellite's commit.

## Controller database

Every client and the satellite share one controller database. This client
ships a copy, checks the website's manifest ten seconds after launch and every
six hours (`ControllerDbUpdater`), downloads a newer version only when the
manifest names one, and uses it only when every file matches the sizes and
SHA-256 values the manifest publishes; otherwise it keeps the copy it has. The
schema, the manifest and the rules for what a record may say are
`dish-website/docs/controller-db.md`.

## Diagnostics

`GET /api/connections/{id}/diagnostics` is authenticated like the reconcile
read and returns the satellite's own redacted view of one session
(`satellite-connection-diagnostics.v1`). The client asks for it only when the
person taps Report a problem, with a deadline of its own, and files the answer
as the host's `snapshot` in its `dish-diagnostics.v1` bundle
(`dish-website/docs/diagnostics-bundle.md`). A 404 to a valid proof means an
older satellite, and the client falls back to what it already read from
`/api/server/capabilities`. Nothing on UDP changes.

## Client behaviours required by the contract

- **Declarative topology.** A bind carries the FULL descriptor (type, caps,
  touchpad routing); the satellite plugs the right virtual device on the
  first try. While live, single-slot changes ride
  `PUT /api/connections/{id}/controllers/{idx}` so the session token never
  rotates for a toggle; the full-session `PUT /api/connections` runs only on
  connect and reconcile.
- **Terminal 401.** `code: NOT_PAIRED | BAD_PROOF` drops the stored pairing
  key, marks the satellite row "needs pairing", and STOPS retrying. Only a
  re-pair recovers.
- **Virtual controller bus.** In an enriched `HEARTBEAT_ACK` (0x0003),
  byte 0 says whether the bus is open. A closed bus and zero active
  controllers across the PC means idle. A closed bus with a positive
  count means a live failure. Before an enriched ack, bus state is
  unknown. Driver availability comes from `GET /api/server/capabilities`
  and the controller results in the session and controller PUT responses.
  An explicit `backendUnavailable` outranks an idle bus. The diagnostics
  bundle records the original ack fields even when a probe disagrees.
- **Reconcile loop.** Each enriched heartbeat ack carries the session epoch and the
  active-controller bitmap. On mismatch with the last applied state the
  client GETs the session; if applied ≠ desired it re-PUTs (free, the server
  converges).
- **Close-notify (0x000F).** Authenticated and immediate: `unpaired` is
  terminal, `replaced` stays down (the replacement session is already live),
  `shutdown`/`kicked` re-enter the bounded backoff (1 s → 60 s cap).
- **Host-feature grant.** `hostFeatures.mouseControl` is requested in the
  session PUT and the server computes the grant ONLY there. A mid-session
  toggle to `mouse` leaves wants ≠ granted even after a successful
  controller PUT, so `syncSlot` escalates to the reconcile path, whose
  full session re-PUT carries the request. The grant is part of the
  applied view the reconcile GET compares against.
- **Identity.** Satellites are keyed on `machineId` only. The pairing key is
  never used on the UDP path: each session derives
  `HKDF(pairingKey, sessionSalt, token)`.
- **Catalog.** The "Emulate" picker renders from `GET /api/catalog`
  (Accept-Language, ETag-cached). Known slugs (`xbox360`, `ds4`) keep bundled
  labels; an unknown type still renders from server strings; unknown
  feature/hostFeature slugs are silently not offered. The DS4 PAD mode is gated
  on the type's `features.touchpad.modes` containing `ds4` (read, not inferred
  from the type id); an absent `modes` array falls back to the legacy assumption.
- **Feedback caps advertise the actuator.** The descriptor's `lightbar`,
  `triggerEffects` and `playerLeds` caps ride only when the bound input can
  actually land them: a Direct-claimed pad whose family has the surface
  (DS4/DualSense lightbar, DualSense trigger effects + player LEDs, Switch
  Pro player lights), or the virtual pad, whose skin renders the lights the
  phone lacks (`VirtualPadFeedbackStore` → `GamepadTouchView`: lightbar ring
  around the trackpad, player-LED row, trigger-effect accents) and whose
  vibrator folds Moonlight trigger rumble through the rumble path. A
  framework-path pad (no raw output writer, no LED API) never advertises,
  so the satellite never sends it those messages.
- **Host features.** The host layer reads `hostFeatures.mouseControl`,
  `keyboardControl`, and `rumble`. Rumble is opt-OUT (absent slug → assumed, for
  back-compat with satellites predating it); keyboard is opt-IN (absent → not
  offered, and it stays unoffered until a phone-side source exists).
- **Pre-bind host read.** `GET /api/server/capabilities` carries a `host` block
  (capability presence + runtime). The setup flow probes it before binding so the
  host layer reflects the real receiver before the catalog round-trip
  (`setIfAbsent`, so a richer catalog still wins) and the candidate report can show
  a feature present-but-currently-down (motion backend) pre-bind. A server omitting
  the block (`host.catalog.supported == false`) leaves the optimistic default.
