# USB Direct-mode follow-ups

What is still owed on the USB Direct path and the work around it, kept so each item can be picked up
on its own. Item numbers are stable, so other documents can refer to one. Verify file:line against
current code first.

- **Open** (work nobody has done): items 6 and 11.
- **Implemented, needs hardware** (the code is written and tested against fixtures, but no one has run
  it on the device): items 1, 2, 7, 8, 9, 10, 12 and 13.
- **Done**: items 3, 4 and 5.

---

## Open

### 6. Move USB claim/detach off the main thread (safely)

**Context:** `doClaim` (USB init handshake + decode probe, up to ~400ms) and `detachUsbDevice`
(joins the native poll thread) still run synchronously on the broadcast/main thread, so a plug-in or
unplug briefly hitches the UI. A first attempt to move them to `Dispatchers.IO` regressed streaming
and was reverted: the claim path mutates `PhysicalGamepadRegistry` state that Android's
`InputManager` callbacks write on the main thread, so off-main `addUsbSynthetic` raced
`onInputDeviceRemoved/Changed` for the just-stolen device and dropped the synthetic (no virtual
controller, multi-second "connecting", no timeout screen).

**Already done:** `reconcile` is idempotent (no-ops in the resolved state, skips a vid/pid with a
recorded `directFailed`), so the repeated full-claim stall on every `onResume` is gone. The
`PhysicalGamepadRegistry` writes are `_devices.update {}`; `directFailed` is a `ConcurrentHashMap`,
and `claimedConns` is a plain `HashMap` mutated on the main thread.

**Task:** Move `doClaim` / `detachUsbDevice` to `Dispatchers.IO`, with an in-flight guard so an
unplug-during-claim cannot leave a stale synthetic. That is the actual fix for the plug-in hitch.

**Where:** `UsbGamepadManager.kt` (`runClaim`, `doClaim`, `releaseToFramework`).

**Acceptance:** A recognised controller plugged at app start causes no UI hitch; repeated plug/unplug
stress never drops the synthetic device or its host registration.

---

### 11. Controller database and diagnostics: what 2.7.0 left out

**Context:** 2.7.0 bundles the fleet's controller database (`app/src/main/assets/controllers/v1`),
generates the compiled identity tables from it (`scripts/gen_controller_tables.py`, run by both
CMake builds through `app/src/main/cpp/controller_tables.cmake`), checks dish.tinkernorth.com for a
newer copy (`source/controllerdb/`), hands the active usb rows to native
(`ModelTableNative.setServedModels`, `usbparsers::setServedDevices`), records each Direct pad's last
write verdict, asks "Did it work?" after the inspector's tests, and sends a support report with a
diagnostics bundle that carries both ends of each connection.
These pieces were deferred or deliberately shaped differently from the contracts:

- **The guided per-button capture is deferred.** "Capture this controller" keeps the USB and HID
  descriptors and twenty reports at rest only. Walking the person through each button and recording
  the report each press produces needs its own inspector flow and a bundle format for it.
- **The report capture reads the poller.** The twenty reports at rest can only come from the pad's
  own poller, so `keepIfCapturing` in `usb_host.cpp` costs the report path one relaxed atomic load
  per URB while no capture is armed (the same cost as the inspector's `SlotTable::inspect_`), and a
  fixed-slot copy for the twenty reports after a person arms it. Nothing else added in 2.7.0 touches
  the report path. The measurement on a slow phone is owed.
- **Served rows are usb only and carry no name natively.** The parallel arrays carry the record's
  `identity.usb` rows; a served Bluetooth identity has no native lookup to reach
  (`lookupBluetoothModel` is the Steam BLE pads' GATT path and stays compiled-only). A served row's
  `KnownDevice::name` is null, so native calls it "USB controller" and the controller card falls back
  to the pad's product string; Diagnostics names it from the database's strings ("Known as").
  Feeding the database's name into `friendlyUsbName` is the follow-up.
- **The first attach after launch may precede the served rows.** The bundled copy and any cached
  download are loaded off the main thread at startup; a pad already plugged in that only a cached
  download knows is classified by its interface until its next attach.
- **Expect checks compare endpoints only.** Schema 1's `expect` names `endpoints.in` and
  `endpoints.out`; the interface count is recorded in the bundle's hardware facts but there is no
  field to compare it against.
- **The bundle's `probe` is omitted.** The probe outcome at attach is not kept on the JVM; the
  bundle carries `rateHz` and the last write instead.
- **The init verdict is the sequence's last write.** A multi-packet init (GIP, Switch Pro, the
  Steam Controllers' feature reports) records the verdict of the packet it stopped at, or of its
  last packet; GIP acks and the Steam Controller (2026)'s settings refreshes record none.
- **The report's second cut carries what the client holds today, and names nulls for the rest.**
  `speaker.frames` and `haptics.frames` are null: the receive path counts speaker and haptic
  datagrams per session (`received.speaker`, `received.haptic`), not per controller. A Moonlight
  session has no ack and no RTT window, and counts only the reports it sent; a Bluetooth host only
  its reports.
- **Two hot-path additions, both one increment.** `send_path.cpp` `countFor` adds one relaxed
  load and store under the session's gate per datagram (`sentByKind`, `message_tally.h`), the same
  shape as the existing per-controller tallies; `receive_path.cpp` adds one relaxed `fetch_add` per
  datagram that opened (`receivedByKind`). On the Kotlin receive path `FeedbackActivityStore.note`
  now keeps each lane's count, last value and time in per-slot atomic arrays: it no longer allocates
  a `FeedbackActivity` per packet, but its count is an `incrementAndGet` (no relaxed increment below
  API 33). Both measurements are owed.
- **A pad's last state is read by a mirror refresh.** The bundle's `input.last` comes from
  `SlotTable::refreshMirrors`, the inspector's open-time copy, taken once when the report is
  prepared; it is the slot's current state, which for a quiet pad is the last one it published.
- **The capabilities fallback's protocol floor is written, not read.** Capabilities name only the
  ceiling the host speaks, so `protocol` is `[1, ceiling]`: every Satellite accepts from 1, and its
  own floor is only ever stated in a 409.
- **A Moonlight host carries its version only.** The plaintext serverinfo the app parses reports
  every host free and every caller unpaired, so `state` and `pairStatus` are null; the mutual-TLS
  serverinfo would know both, and is not asked for a report.
- **An older Satellite is decided by its version.** `isOlderSatellite` reads the serverVersion from
  the capabilities the app last fetched (else the catalog's); an older host is never asked, and a
  404 from 2.3.0 or later is `unknownConnection`. A host whose version the app never read is asked.
**Where:** `app/src/main/cpp/usb_host.cpp`, `app/src/main/cpp/usb_parsers.cpp`,
`app/src/main/java/com/tinkernorth/dish/source/usb/ControllerCapturer.kt`,
`app/src/main/java/com/tinkernorth/dish/core/controllerdb/`.

---

## Implemented, needs hardware

### 1. Xbox One (GIP) coverage is partial

**Context:** `decodeXboxOneGip` handles input report `0x20` and the Guide button (decoded from the
virtual-key `0x07` report and merged as a sticky `XUSB_GUIDE` bit via `ParserState`, covered by
`usb_parsers_test.cpp`). Two gaps remain: the init is now a 3-packet GIP sequence (power-on, LED-on,
auth-done) built by `buildGipInitPacket` for `InitKind::XBOX_ONE_POWERON`, with an extra set-mode
packet for the Xbox One S and Elite Series 2 (`InitKind::XBOX_ONE_S`). This starts many controllers
but still omits the full GIP announce/identify handshake some Series models expect, and
`probeDecodable` gives up after ~320ms, so a slow-to-start GIP pad falls back to Routed.

**Where:** `app/src/main/cpp/usb_parsers.cpp` (`buildGipInitPacket`), `app/src/main/cpp/usb_host.cpp`
(`probeDecodable` timeouts).

**Task:** Add the fuller GIP announce/identify handshake for the silent models, and re-evaluate the
probe timeout/attempt counts so slow starters are not dropped. Both need that hardware to verify.

**Acceptance:** A Series X|S and an Elite Series 2 reach Direct mode reliably from cold plug-in.
End-to-end Guide also needs the satellite to forward `wButtons` bit `0x0400` to ViGEm.

---

### 2. Switch Pro: the USB start sequence has not run on Android, and the IMU signs are unverified

**Context, start sequence:** No fixed list of USB packets starts every Switch Pro, so Dish no longer
sends one: `usbparsers::SwitchStart` (`usb_parsers.h`) decides from what the pad sends, and
dish-mac's `SwitchStreamWatch` is the same machine on a 250 ms tick. The evidence behind it:

- A Pixel 8 on Android 17 (Pro Controller 057e:2009, bcdDevice 0210, endpoints IN `0x81` / OUT
  `0x01`), Dish 2.7.0: in Standard the Pro works and Android lists "Nintendo Switch Pro Controller
  IMU", so the phone's kernel has hid-nintendo and had already started the pad. On USB Direct the
  log read `Switch Pro USB init sequence sent` and `attach ok`, the write verdict was OK and
  `input.frames` stayed 0: claimed and never streaming. With the list shortened to the handshake,
  the timeout disable and the subcommands (no `80 03`, 87588ec) the same pad on the same phone
  streamed. So a pad the kernel started goes silent when it is sent the 3 Mbit step.
- dish-mac PR 101's probe table, each run from a cold, plugged-in, silent Pro on macOS (nothing
  there starts it): `80 02, 80 04, report mode`, `80 02, 80 03, 80 04` and `80 02, 80 03, 80 02`
  all stay silent; only `80 02, 80 03, 80 02, 80 04` streams (about 75 reports a second). So a cold
  pad needs the 3 Mbit step and the second handshake.
- Linux's hid-nintendo, `joycon_init` in `drivers/hid/hid-nintendo.c`: handshake, the 3 Mbit step
  (`JC_USB_CMD_BAUDRATE_3M`, "we can function with the default baudrate ... continuing anyway" when
  it fails), the handshake again, then the timeout disable, each waiting for the previous command's
  reply (up to a second) before the next goes out.

Android's old sender differed from both references the same way: it wrote blind, 40 ms apart, never
read the IN endpoint, and never looked at whether the pad already streamed. The machine reads the
endpoint while the claim waits (at most 4 s, `startSwitchPad` in `usb_host.cpp`): a pad that streams
from the claim is sent no USB command, only the report-mode, vibration and IMU subcommands; a pad
still silent after 300 ms is walked through `80 02, 80 03, 80 02, 80 04`, each step waiting for its
reply (`81 02`, `81 03`) or 250 ms, a missing 3 Mbit reply being non-fatal as in hid-nintendo and
SDL, and the USB commands stop the moment full reports arrive; then the subcommands. A pad that
streams nothing after one whole sequence is refused as before, which keeps an 8BitDo adapter in
another mode on the Standard path. The tests replay both pads (`SwitchStart.*` in
`usb_parsers_test.cpp`, with dish-mac's captured replies) and fail on the old seven-packet list and
on the five-packet list.

**Unverified:** a cold Pro on an Android device without hid-nintendo (the Pixel 8 run covers the
kernel-started pad only; the cold order was run on macOS and is replayed here, not run on a phone);
the 8BitDo USB adapters and the N64 Online pad, which share `InitKind::SWITCH_PRO_HANDSHAKE` and so
take the same machine (their pre-change behaviour was not recorded, and an adapter that streams only
after something else keeps being refused, as the probe rule always did); a stream that stalls after
the claim is not restarted (dish-mac restarts it after two seconds).

**Context, IMU enable:** Until subcommand `0x40` with argument `0x01` is sent, every IMU word of the
Pro's 0x30 reports reads zero. Shown on a Pro over macOS through dish-mac's own reader: with the
report-mode subcommand alone, 282 motion samples at rest read six zeros; with the IMU enable sent
after it, the accelerometer reads about 1 g at rest (dish-mac PR 101 saw the zeros, and dish-mac
PR 109 sends the enable and carries the run). Dish sends it as the last step of
the start, after the vibration enable, non-fatal as in SDL. It has not yet been run on
an Android device, and whether the Android pitch and yaw confirmation below relied on the kernel
driver having turned the IMU on first is not known.

**Context, IMU:** The Switch Pro IMU scaling is correct (`32767/28568` gyro, `32767/16384` accel),
and the axis order is now rotated onto the DS4 wire convention with pitch and yaw
hardware-confirmed. Roll's sign and the three accel signs are still unverified (the code notes
exactly this).

**Where:** `app/src/main/cpp/usb_parsers.cpp` (`SwitchStart`, `kSwitchStartPackets`;
`decodeSwitchProUsb`, IMU block) and `usb_host.cpp` (`startSwitchPad`).

**Task:** With a real Switch Pro on a phone whose kernel has no hid-nintendo, confirm the pad streams
from its plugged-in state through Dish's own sequence, with non-zero IMU words. Then, in Direct mode,
confirm gyro/accel axis directions against the satellite's motion expectation and flip signs /
reorder axes as needed.

**Acceptance:** A Pro Controller plugged in cold reaches Direct mode and streams on a phone whose
kernel never woke it. Tilting/rotating the controller moves the in-game motion in the matching
direction on all three axes.

---

### 7. USB-direct rumble output (implemented, needs hardware verification)

**Status:** Implemented from the Linux kernel drivers, not yet verified on hardware. Builders exist
for Xbox 360, Xbox One GIP, DualShock 4, DualSense, and Switch Pro. The write path, report layouts,
counter handling, and sources are in `docs/rumble.md`.

**Remaining work:**
- Verify each builder on real hardware (motor mapping, magnitude feel, and that no controller NAKs
  the report). The Xbox One GIP `/512` divisor caps at half scale, matching xpad; revisit if weak.
- Stadia uses a SET_REPORT control transfer (not interrupt OUT), so it has no builder yet; the
  generic-HID parser has none either. Both stay silent rather than guess.
- Trigger-motor haptics on GIP pads need the wire-format change in `docs/rumble.md` FR-2.

**Where:** `app/src/main/cpp/usb_parsers.cpp` (`runMergedRumble`, `switchEncodeMotor`, `runInit`),
`app/src/main/cpp/usb_host.cpp` (`sendRumble`, `DeviceCtx`), `app/src/main/cpp/satellite_jni.cpp`
(`sendUsbRumble` JNI), `UsbDirectNative.kt` / `PhysicalInputNative.kt`,
`app/src/main/java/.../hotpath/input/RumbleRouter.kt`.

**Acceptance:** A claimed USB-direct pad of each verified family rumbles on `MSG_RUMBLE` and stops on
the 0,0 packet (or the safety auto-stop), with no effect on input latency. Unverified families either
work or stay silent; none receives a malformed report.

---

### 8. Steam Controller (implemented, needs hardware verification)

**Status:** Implemented from SDL and `hid-steam` (see `THIRD_PARTY.md`), never run against the
hardware. `Parser::STEAM_CONTROLLER` decodes the state packet; `InitKind::STEAM_QUIET` stops the
firmware's stand-alone keyboard/mouse emulation at attach and `runTeardown` restores it on every
exit path whose handle is live: a release to Standard, a Standard pick from a card, the app's exit.
A detach that follows a physical unplug writes nothing to the dead handle (`DeviceCtx::unplugged`,
set when the poller reaps `ENODEV`); an unplugged wired pad lost the volatile settings with its
power anyway. The restore loads the firmware's stand-alone defaults, not a snapshot of
the pre-claim state; that is deliberate and mirrors SDL's close sequence, and Steam re-pushes its
own configuration whenever the pad reconnects to it. Listed in `kImported`, so Direct is opt-in and
never auto-claimed.

Because the released pad re-enumerates as a keyboard and mouse, never as a framework gamepad, the
path FSM settles Standard immediately on release (`frameworkExpected` in `UsbPathMachine`) instead
of waiting for a re-enumeration that cannot come and stranding in RestoreStuck. The foreground
service also stays up while any Direct claim is held, so backgrounding the app does not leave the
process (and the pending restore) at the mercy of the low-memory killer.

Dongle connect/disconnect events (`ID_CONTROLLER_WIRELESS`, same endpoint as input) are classified
by `checkWirelessEvent`, read as SDL reads them: any payload of one byte or more, 0x01 disconnected,
0x02 connected, 0x03 newly paired (a connect). A disconnect publishes a neutral state, since a powering-off pad would
otherwise leave its last input latched on the wire, plausibly the held Steam button of the
power-off gesture; a connect re-runs the quiet init, since the pad rebooted into stand-alone
defaults and would stream without motion while its lizard keyboard leaked into the phone. The
re-init runs on the pad's output worker (`OutputWorker::postReconnected`), so the poller never
waits on its control transfers.

**Unverified and worth checking first:**
- IMU axis order and signs. Gyro is mapped pitch/yaw/roll from raw X/Z/Y and accel from X/Z/-Y,
  following SDL's sensor block; the same signs are unverified for the Switch Pro (item 2).
- Right pad as right stick. It recentres on lift and carries SDL's 15-degree shell rotation but not
  SDL's extra +1000 offset, which would park the stick off centre. Feel is untested; an outer
  radius or response curve may be needed.
- Whether the settings survive an unplug. They are assumed volatile. A wired pad powers down when
  unplugged, but a controller left paired to the dongle stays powered, so an app kill between attach
  and teardown leaves it mute as a desktop mouse until its own power cycle (hold the Steam button)
  or until the relaunched app re-claims it.
- The wireless event framing and the reconnect re-init, which follow `hid-steam` but have never
  seen a real dongle, and with them everything about the dongle's slots below.

**The dongle's four slots (implemented, needs hardware verification):** the wired pad enumerates
as mouse, keyboard, pad; the dongle enumerates as keyboard then four pad interfaces, one per paired
controller. A Direct claim of the dongle opens all four (`interfacesToClaim` and `receiverSlotsOf`
in `ReceiverSlots.kt`, `claimTargetsOf` in `UsbGamepadManager.kt`), each attached as a receiver
slot under a synthetic id of its own: no init and no probe at attach, one
`ID_DONGLE_GET_WIRELESS_STATE` feature report asking the slot what it holds
(`runReceiverStateRequest`, as SDL's `HIDAPI_DriverSteam_InitDevice` and `hid-steam`'s
`steam_get_conn_status` do), and from then on its poller follows the slot's link (`slotLinkStep`):
a connect event, or a state report from a slot that held nothing, marks the controller there and
posts the quiet init to the output worker; a disconnect marks it away, publishes neutral, stops the
worker's refreshes and drops the battery reading, which was that controller's (`controllerLeft`).
The JVM reads each slot's link every 500 ms (`isUsbPadLinked`,
`followSlotLinks` in `ReceiverSlotLinks.kt`): a slot whose controller is there is a pad of its own
on the list, with its own card and binding; an empty slot is no pad; a controller that comes back is
the same pad on the same slot, bound as it left. The model's Direct opt-in is one choice for all
four slots, switching any slot's card to Standard releases the whole dongle, and the teardown
restores stand-alone mode only on a slot whose controller is there (`controllerIsThere`). A dongle
takes four of the eight native USB entries (`MAX_USB_DEVICES`).

Nothing receiver-side has met a dongle, there is none here: the slot layout, the state request and
its answer, the event framing and the newly-paired value, the arrival on a missed connect, the
per-slot init on arrival, the restore on release and the 500 ms cadence are all unverified.

**Two dongles of one model:** each physical device runs its own path FSM, keyed by
`UsbUnitKey` (the model and a unit; `UsbUnits.kt`), and is told from its twin by its
`UsbDevice.deviceName`. A second dongle beside the first gets a claim, slots and pads of its own,
and unplugging one leaves the other's (`UsbSameModelDevicesTest`). The path preference stays the
model's, as on the desktops. Two limits remain, both because Android does not say which framework
`InputDevice` belongs to which `UsbDevice`: every device of a model follows the model's first live
framework card (`liveFrameworkFor`), so two pads of one model switched back to Standard together
settle on the same card, and the registry's card marks (the transition hold, needs-replug,
restore-stuck and the Direct failure shown on a card) are the model's. Unverified with two
identical devices.

The wired pad's interface pick also assumes the emulated keyboard and mouse declare the HID boot
subclass. `hid-steam` deliberately does not rely on that, distinguishing the real pad by its report
descriptor instead. If the assumption is wrong the config packets go to the wrong interface, stall,
and the claim falls back to routed after roughly a second. The dongle's slots are opened by
interface number, 1 to 4, whatever they declare.

**Extended buttons (protocol 4, `steamExtendedButtons`):** the two grips ride the INPUT word as
`leftPaddle1` and `rightPaddle1` (SDL's `STEAM_BUTTON_BACK_LEFT/RIGHT_MASK` are its two paddles),
the full-pull trigger bits as `leftTriggerClick` and `rightTriggerClick`, and a click on the left
pad while a finger rests on it as `leftPadClick`; with no finger that click stays the stick's L3.
The right pad's click stays R3 while the right pad is the right stick (SDL maps it to RIGHT_STICK
too), so no position or click lands in two wire fields. Which type renders which bit is the
satellite's (contract.md "Extended buttons"); unverified on hardware like the rest of the decoder.

**Trackpads (the per-slot pick, `gamepad::routeSteamTrackpads`):** the configure screen's
Trackpads row picks `stick` (the right pad as the right stick with its click as R3, the default),
`pad` (both pads on the type's touch surface, left half and right half, either click the surface
click), `mouse` (the right pad as the cursor, the left pad as the wheel and right button) or `off`
(clicks in the extended-buttons word). One pick covers both pads, and the router test pins that a
position or a click lands in exactly one wire field, so the double actuation the earlier text
warned about cannot happen. Unverified on hardware like the rest.

**Deliberately absent:**
- Rumble. The pad has no motors, only trackpad voice coils driven by `ID_TRIGGER_HAPTIC_PULSE`
  pulse trains; the simple rumble command is Steam Deck firmware only, and `hid-steam` gates force
  feedback on the Deck quirk. `parserHasRumble` is false, so nothing is advertised.
- Bluetooth on this path. The pad speaks Valve's own BLE protocol, not HID over GATT, so it never
  reaches the framework as a gamepad; item 10 claims it over the app's own GATT client instead.

**Where:** `app/src/main/cpp/usb_parsers.cpp` (`decodeSteamController`, `buildSteamConfigPacket`,
`checkWirelessEvent`, `modelExpectsFrameworkGamepad`, `runInit`, `runTeardown`, `slotLinkStep`,
`controllerIsThere`, `buildReceiverStateRequest`, `runReceiverStateRequest`),
`app/src/main/cpp/usb_host.cpp` (`attachDevice`, `attachReceiverSlot`, `followSlotLink`,
`pollLoop`, `shutdownLocked`, `isPadLinked`),
`app/src/main/java/.../source/usb/UsbPathMachine.kt` (`frameworkExpected`, `receiver`, `slotPads`),
`app/src/main/java/.../source/usb/ReceiverSlots.kt`, `ReceiverSlotLinks.kt`,
`app/src/main/java/.../source/usb/UsbGamepadManager.kt` (`claimTargetsOf`, `listenOnSlots`,
`followSlotLinksOf`, `releaseAllDirect`),
`app/src/main/java/.../composer/StreamingServiceController.kt` (claim-hold).

**Acceptance:** A wired Steam Controller picked as Direct streams sticks, triggers, buttons and
motion, drives nothing on the phone while claimed, and works as a desktop mouse again after being
unplugged or switched back to Standard.

---

### 9. Steam Controller (2026, "Triton") (implemented from SDL, needs hardware verification)

**Status:** Ported from SDL's `src/joystick/hidapi/SDL_hidapi_steam_triton.c` and the Valve headers
beside it (see `THIRD_PARTY.md`), never run against the hardware. It covers the wired pad
(28DE:1302) and both wireless dongles, the Proteus "Puck" (1304) and the Nereid (1305), on
`Parser::STEAM_TRITON` and `InitKind::STEAM_TRITON_QUIET`. Listed in `kImported`, so Direct is opt-in
and never auto-claimed.

- **Init:** two settings feature reports (report id 1, `ID_SET_SETTINGS_VALUES`), lizard mode off
  and then the IMU mode raw accel plus raw gyro, each exactly as SDL builds it
  (`buildTritonSettingsReport`). SDL sends the second when an app enables sensors; here both go out
  before the probe.
- **Lizard watchdog:** the firmware turns lizard mode back on unless it hears the switch again, so
  SDL re-sends it every 3 s while the pad is open. Here the pad's output worker does it
  (`refreshDue` and `nextRefreshInMs`, `OutputDevice::refresh`, `WorkerWake::sleepUnlessFor`): the
  worker sleeps no longer than the next refresh it owes, the poller never runs one, and a pad of any
  other family still sleeps until something is posted. A refresh is one attempt, stamped when tried,
  so a refused write waits for the next turn instead of spinning.
- **Input** (`decodeSteamTriton`): the three state reports (0x42, 0x45 and the timestamped 0x47)
  share the buttons, triggers and sticks, and the six IMU words sit at the same offsets in all three.
  Buttons follow SDL's mapping onto XUSB positions, triggers scale SDL's 0..32767 onto a byte, the
  sticks pass through (both Y axes are already up-positive), and gyro (x, z, -y) and accel
  (x, z, -y) follow SDL's sensor block onto the wire's +-2000 deg/s and +-4 g. Motion goes out
  only for a report whose IMU tick (the u32 at 30 of 0x42 and 0x45, the u16 at 32 of 0x47) differs
  from the last one published, SDL's own gate, so a report that repeats a sample is input and not
  motion; the last tick is per pad, in `ParserState`, and starts at 0 as SDL's does.
- **Battery** (`decodePadBatteryReport`): report 0x43 carries the charge state and the percent. It
  never publishes as input (that would flash a neutral pad on the wire) and feeds the Direct battery
  reading, so `BatteryRouting.route` weighs it against the phone's like any other pad's.
- **Dongle events:** reports 0x79 and 0x46 carry connect and disconnect (`checkWirelessEvent`); a
  disconnect publishes neutral and a connect re-runs the quiet init on the output worker, as for the
  2015 pad.
- **Rumble:** host `MSG_RUMBLE` becomes the haptic rumble output report 0x80 (`docs/rumble.md`),
  re-sent every 40 ms while it is non-zero, inside the firmware's ~50 ms motor timeout.
  `parserHasRumble` is true.
- **Release:** mirrors SDL, whose close does nothing: no teardown is written, and the firmware's
  watchdog restores lizard mode within about 3 s of the last refresh. `modelExpectsFrameworkGamepad`
  is false, so the path FSM settles Standard at once (`frameworkExpected`), as for the 2015 pad.

**Unverified and worth checking first:**
- The wired pad's interface pick. It assumes the lizard keyboard and mouse declare the HID boot
  subclass, as item 8 does for the 2015 pad; SDL accepts any interface of the wired pad and names
  nothing else about the layout. A dongle is opened on interfaces 2 to 5 by number, as SDL does,
  whatever they declare.
- Whether the gamepad interface has an interrupt OUT endpoint. Rumble goes there when it does and as
  a SET_REPORT(Output) on the control pipe when it does not (`outputRouteFor`), which is how hidapi
  writes an output report; neither route has met the firmware.
- The BACK and START mapping: SDL maps MENU to BACK and VIEW to START, the opposite of what the names
  suggest on an Xbox pad, and this port follows SDL.
- IMU axis order and signs, SDL's and unverified here, as for items 2 and 8.
- That 3 s stays inside the firmware's watchdog for this pad (it is SDL's cadence, not a measured
  margin), and that a running rumble refreshed every 40 ms feels continuous. The worker's timed
  sleep takes a realtime deadline (`sem_timedwait` has no other clock everywhere this builds), so a
  wall-clock step backwards during a wait can delay one refresh by the size of the step.
- The battery percent's range. SDL passes it through; anything above 100 reads unknown here.
- The dongle event framing, the reconnect re-init and the slot following below.

**The dongles' four slots (implemented, needs hardware verification):** each paired controller is
its own HID interface, numbered 2..5, and a Direct claim of a Proteus or a Nereid opens all four as
receiver slots, as item 8 describes for the 2015 dongle: each slot is a pad of its own while a
controller is paired to it, listed within 500 ms of its arrival and unlisted on its disconnect. The
2026 dongles are asked nothing at attach (SDL asks nothing either): a slot's controller is there
once its 0x79/0x46 connect event or its first state report arrives, and away on its disconnect
event. While a slot's controller is away its worker owes no refresh (`FeedbackState.controllerAway`,
`refreshDue`, `nextRefreshInMs`), so the lizard switch no longer goes to an empty slot every 3 s,
and the rumble that was playing and the battery reading go with the controller that left. Two
Pucks, or two Nereids, plugged in together are two entries, as item 8 notes. Everything
receiver-side is unverified on hardware; there is no dongle here.

**Extended buttons (protocol 4, `tritonExtendedButtons`):** QAM rides the INPUT word as `misc1`,
R4/L4/R5/L5 as `rightPaddle1`/`leftPaddle1`/`rightPaddle2`/`leftPaddle2`, the two pad clicks and
the two trigger clicks as their own bits, and the stick and grip touches as the four capsense
bits, all in SDL's names from `SDL_hidapi_steam_triton.c`. The pad touch bits have no slot in the
word. Unverified on hardware like the rest of the decoder.

**Trackpads:** as item 8's pick, without `stick` (this pad has a real right stick): `pad` when the
emulated type has a touch surface, else `off`, and `mouse` by choice. The pads' pressure has no
field on the wire.

**Deliberately absent:**
- Bluetooth LE (28DE:1303) on this path. The pad speaks Valve's own protocol over GATT, not HID over
  GATT, so it never reaches the framework as a gamepad; item 10 claims it over the app's own GATT
  client instead.
- The other haptic reports (pulse, tone, sweep, script).

**Where:** `app/src/main/cpp/usb_parsers.cpp` (`decodeSteamTriton`, `decodePadBatteryReport`,
`checkWirelessEvent`, `buildTritonSettingsReport`, `refreshDue`, `nextRefreshInMs`,
`outputRouteFor`, `runTritonQuietInit`, `runSettingsRefresh`, `runMergedRumble`),
`app/src/main/cpp/usb_output.{h,cpp}` (`OutputDevice::refresh`, `OutputDevice::left`,
`postReconnected`, `postLeft`), `app/src/main/cpp/worker_wake.h` (`sleepUnlessFor`),
`app/src/main/cpp/usb_host.cpp` (`UsbOutput`, `publishReport`, `publishWirelessEvent`,
`followSlotLink`), and the slot files item 8 lists.

**Acceptance:** A wired Steam Controller (2026) picked as Direct streams sticks, triggers, buttons
and motion for minutes with no lizard keyboard or mouse input reaching the phone, rumbles for as long
as the game asks, shows its own battery on the card, and is a desktop mouse again a few seconds after
being switched back to Standard or unplugged.

---

### 10. Steam Controllers on Bluetooth LE (implemented from SDL, needs hardware verification)

**Status:** Ported from SDL's Android `HIDDeviceManager.java` and `HIDDeviceBLESteamController.java`
(how the controller is found and connected, and how reports and writes are framed over GATT) and
from the drivers item 8 and item 9 name, never run against the hardware. A Steam Controller paired
to the phone in Android's Bluetooth settings is claimed as a Direct pad by a GATT client of the
app's own, beside the system's HID-over-GATT one, which binds the controller's lizard keyboard and
mouse. The Bluetooth identities are SDL's: 28DE:1106 for the 2015 pad (`Parser::STEAM_CONTROLLER_BLE`)
and 28DE:1303 for the 2026 one (`Parser::STEAM_TRITON`), in their own table (`lookupBluetoothModel`)
so a USB device is never classified as either.

What SDL does over Bluetooth LE, and so what is built:

| | 2015 | 2026 |
|---|---|---|
| State | yes: segments of 18 bytes on 100F6C33, assembled into option-masked chunks | yes: report 0x45 on 100F6C7A or 0x47 on 100F6C7C, the USB layouts without their id |
| Lizard mode off | yes, once: SDL's ResetSteamController feature reports | yes, re-sent every 3 s against the watchdog |
| IMU | yes: SDL's sensor enable, then the accel and gyro chunks | yes: the raw IMU setting, then the state reports' IMU block |
| Rumble | no (SDL has none on any transport) | yes: output report 0x80 on 100F6CB5, re-sent every 40 ms while running |
| Battery | no (SDL reads none on any transport) | no: SDL subscribes only to the state characteristic, so report 0x43 never arrives |

- **Finding the controller:** the paired devices whose name is `SteamController` or starts with
  `Steam Ctrl` and that speak LE, at start and on `ACTION_ACL_CONNECTED`, as SDL does.
- **Bring-up** (`SteamBleLink`): connect over LE (not a background connection), discover services,
  take the model from the input characteristic the Valve service (100F6C32) lists last, ask a 2026
  controller for the 517-byte MTU its 45-byte reports need, switch on the input characteristic's
  notifications, then claim: native attaches the pad, writes its quiet sequence and starts its
  output worker, and the card is listed. A start that fails part way hands the 2015 pad back with
  its restore sequence over the link that is still up.
- **Framing:** a notification goes to native with the report id SDL's bridge puts back in front of
  it (`bleInputReport`), so the 2026 pad's reports reach `decodeSteamTriton` unchanged and the 2015
  pad's segments reach the new `decodeSteamControllerBle` as SDL's assembler sees them. A write goes
  out as SDL's bridge writes it: the report without its first byte and without its last
  (`buildSteamBleConfigWrite`, `buildSteamBleSettingsRefresh`, `buildSteamBleRumbleWrite`), a
  feature report to the report characteristic (100F6C34) and an output report to the characteristic
  0x35 past its id. A 2015 feature report goes as SDL's one-segment frame (header 0xC0).
- **Writes:** native's output worker times them as it does a USB pad's and hands each up through
  `SteamBleBridge`; the link writes it and blocks until the controller answers, as a USB control
  transfer does, or until the link drops.
- **Lifecycle:** a lost link (the controller asleep or out of range, `ACTION_ACL_DISCONNECTED`, or
  the GATT client's own disconnect), Bluetooth turned off or the permission taken away ends the claim
  without a word to the pad; the next connect is a new claim with a new id from the allocator the
  USB pads share, so the two never collide. Native retires the pad's entry before it tears it down,
  waiting out a notification on its way (`UsbDeviceTable::retire`).
- **Permission:** BLUETOOTH_CONNECT from Android 12; below it the manifest's install-time BLUETOOTH.
  Refused, nothing is connected (`SteamBleStatus.PERMISSION_REFUSED`), and when the controller's
  keyboard and mouse are there, carrying its Bluetooth identity, the main screen says so and points
  to the connections screen's grant.

**Unverified and worth checking first:**
- All of it on hardware: there is no Bluetooth Steam Controller here.
- That the 2015 pad sends the chunked state packets once its wireless packet version is 2 (SDL sets
  it and decodes them; the `ValveInReport_t` forms SDL also accepts are not decoded here, as on USB).
- That the HID-over-GATT keyboard and mouse carry 28DE:1106 or 28DE:1303 on Android, which the
  permission notice relies on; SDL's Windows and macOS paths see those identities.
- That the trimmed writes land: SDL's bridge drops each report's last byte, and this port writes the
  same bytes rather than guess what the firmware would make of one more.

**Deliberately absent (SDL-only workarounds and choices to revisit):**
- The 2015 pad's battery and the 2026 pad's (report 0x43 would sit on 100F6C78, which SDL never
  subscribes to); the wire carries the phone's battery for these pads, as for a USB pad that reports
  none.
- SDL's attributes query in its reset (its one use is the sensor rate), its 500 ms delay and second
  try on the notification switch (an Amazon Fire TV quirk), and its Chromebook polling.
- A Standard path: a Bluetooth Steam Controller is always claimed; there is no switch back to its
  lizard keyboard and mouse while the app runs.

**Where:** `app/src/main/cpp/usb_parsers.cpp` (`decodeSteamControllerBle`, `bleInputReport`,
`buildSteamBleConfigWrite`, `buildSteamBleSettingsRefresh`, `buildSteamBleRumbleWrite`,
`lookupBluetoothModel`), `app/src/main/cpp/usb_device_table.h` (`ReportSink`, `deliver`, `retire`),
`app/src/main/cpp/usb_host.cpp` (`attachBlePad`, `startBlePad`, `deliverBleReport`, `detachBlePad`,
`BleOutput`), `app/src/main/cpp/satellite_jni.cpp` (`dispatch::writeBlePad`, `SteamBleNative`),
`source/bluetooth/SteamBleModel.kt`, `SteamBleLink.kt`, `SteamBleLinks.kt`, `AndroidSteamGatt.kt`,
`SteamBleManager.kt`, `hotpath/input/SteamBleBridge.kt`.

**Acceptance:** A Steam Controller of each model, paired to the phone, becomes a Direct card within a
few seconds of waking, streams sticks, triggers, buttons, trackpads and motion with no lizard
keyboard or mouse input reaching the phone, rumbles (2026) for as long as the game asks, ends its
card when it sleeps or Bluetooth goes off, and comes back as a card when it wakes.

---

### 12. The inspector's bench: how it keeps the game's state

**Context:** The bench tests every item its path carries, as the fleet's diagnostics contract
("The bench") defines them: rumble, trigger rumble, light bar, player LEDs, adaptive triggers, mic
lamp, the test tone on the speaker and on the haptic lane, microphone level, and the stick drift and
range tests, each asked about when it ends, with the time it ended. A light bar, player LED,
adaptive trigger or mic lamp test holds its surface while it runs, and its end puts back what the
game last set. Each target keeps the game's last value in one place: `DirectSurfaces` for a Direct
pad (the phone cannot read back what a claimed pad shows), `FrameworkLightGateway` for a framework
pad's light bar (which already kept the host's color), and `VirtualPadFeedbackStore` for the
on-screen pad, whose skin the bench never borrows. These pieces are shaped this way on purpose:

- **One hot-path addition, on the Kotlin receive path.** Each light bar, player LED, trigger effect
  and mic lamp message for a Direct pad now costs one `ConcurrentHashMap` read by slot id, one atomic
  store, one atomic read and two atomic increments (`DirectSurfaces`), with no lock and no
  allocation once the pad's slot has been seen (`DirectSurfacesTest` measures it); the trigger
  blocks kept are the array the message arrived in. A framework pad's light bar adds one scan of the bench-hold list, usually
  empty, under the gateway's existing lock. The native receive path is unchanged: every game write
  to a Direct pad already passes through `FeedbackRouter`.
- **A test's write is the last one, at its start and at its end.** Each game write that a
  surface's hold check lets through counts itself as started before the check and as done once it
  is posted to the pad's output worker. A test that takes the surface writes its value again while
  a game write it could not stop was still on its way, so a value the game sent just before the
  hold cannot stand over the trigger pulse or the lamp for the whole test. The give-back at the end
  writes the game's last value until it holds still.
- **A surface the game never set goes back off.** A Direct pad's light bar goes to 000000, its
  player LEDs to 0, its triggers to mode 0 and its lamp off, which is what the bench did before; the
  pad's own color at claim time is not something the phone can read, so it is not what comes back.
- **The haptics test plays on its own track.** Like the speaker's test tone, it opens the pad's
  4-channel endpoint itself and writes the haptic pair; while a session's haptics voice is open on
  the same endpoint the platform mixes the two.

**Where:** `app/src/main/java/com/tinkernorth/dish/hotpath/input/DirectSurfaces.kt`,
`hotpath/input/FeedbackRouter.kt`, `source/lights/FrameworkLightGateway.kt`,
`source/audio/SpeakerTestTone.kt`, `ui/diagnostics/InputInspectorViewModel.kt`.

**Acceptance:** On a Direct DualSense in a game that sets the light bar, player LEDs, adaptive
triggers and mic lamp, each test shows its pattern and then the pad shows the game's state again;
the haptics test buzzes the grips with the two notes; a framework DualSense on Bluetooth gets its
game color back after the light bar test.

---

### 13. Direct pads keep playing off screen (implemented, needs hardware)

**Status:** Implemented and tested on the JVM, on the host and on an emulator.
`TilePresenceIntegrationTest` (Android 17 and 15) holds the facts the tile is built on: a floated
screen stays started, loses window focus, keeps foreground importance. `LeavingDishIntegrationTest`
(Android 17) runs the whole feature through the real application against the fake satellite: with
*Background* chosen a press made after going home reaches the satellite and its answers keep being
counted; with *Pause* the held button is released there and nothing more is sent; the pill's
Floating tile button floats Dish, from the mouse screen too, and its Background button keeps the pad
playing behind another app whatever was chosen; going home floats it by itself when the tile is the choice; opening another screen of
Dish floats nothing; closing the tile releases what the pad held with *Pause* chosen and leaves it playing with
*Background*; with no choice saved, going home keeps it playing; Stop on the notification ends
background play. The pad in those tests is one the
registry is told of, since an emulator has no USB host port, and its reports enter the slot through
the native key entry. So no poller has streamed through this, on any phone, and Android never stops
or throttles a process under instrumentation, which is the very thing left to find out.
`docs/ARCHITECTURE.md`, "Where Dish is, and what keeps playing", is the map.

**Unverified and worth checking first:**
- That input keeps reaching the host with another app in front, with the screen off, and after the
  phone has sat still long enough to enter Doze. Android's source keeps the network and a partial
  wake lock for a process at foreground-service state (`PowerManagerService`,
  `NetworkPolicyManager`); its documentation does not say so.
- What it costs. Nothing here is measured. Android applies the low-latency Wi-Fi lock only with the
  screen on and the app at foreground importance (`WifiLockManager`), which a tile keeps and a
  service alone does not; from API 29 to 33 the high-performance lock held beside it should cover
  the rest, and from API 34 nothing does. The leave message says "may be slower" from API 34 for that
  reason and for no measured one.
- That the phone maker's battery manager leaves the service alone. `BackgroundPlayLedger` only
  notices afterwards.
- That the tile holds the screen on (it sets the same window flag a full screen does), and what the
  tile looks like at its smallest on a small phone.
- That a toast shows over the next app on each Android version, and that the fallback notification
  appears where it does not.
- The idle stop against a pad with stick drift past the dead zone, which never stops sending.
- The live notification on phones that are not Pixels. It was seen on the Android 17 emulator
  (Dish's icon and the timer beside the clock, the notification at the top of the shade); phone
  makers may add their own rules for which notifications they promote.
- What a stop from Android's own list of active apps leaves on the PC. Android ends the whole
  process there without telling it, so Dish cannot release a held button; the PC lets go only when
  Satellite times the session out. Dish's own Stop button releases at once.

**How to measure:** the hot-path bench (`tools/bench/README.md`) runs from a broadcast, so it works
with Dish off screen. Take the USB-read-to-send percentiles, the heartbeat round trip with its
missed replies, and the pad's report rate in four states: Dish on screen, another app in front,
screen off, and Doze forced over wireless adb (`adb shell dumpsys deviceidle force-idle`; the USB
port is taken by the pad).

In the app itself, the main screen says once, after a trip away of a minute or more, how long Dish
streamed off screen, how many of its heartbeat checks the PC answered and how often the connection
dropped (`AwayMeter`). Those are counts Dish keeps at all times. Reply times are not among them:
a reply is timed only while latency profiling is on (Diagnostics), by design, so the cost in
milliseconds is the bench's to give. With profiling on, Diagnostics shows the last two minutes'
round trip, which right after a return is the end of the time away.

**Deliberately absent:**
- The microphone and controller sound off screen. Android lets a microphone start only while the
  app is visible, and Android 17 holds background audio to the same rule; both work in the tile.
- Background play for a pad the window feeds. Android delivers its events to the focused window
  only; an overlay window that holds focus, or an accessibility service, would be the ways round.
- Floating on leave below API 31. `onUserLeaveHint` also fires when a screen opens another, so
  there the tile is the pill's Floating tile button.

**Where:** `composer/PlayComposer.kt`, `composer/StreamingLifecycle.kt`,
`composer/IdleStop.kt`, `composer/WakeStateController.kt`, `composer/StreamingService.kt`,
`ui/common/StreamTileController.kt`, `source/notification/LeaveAnnouncer.kt`,
`source/system/BackgroundPlayLedger.kt`, `app/src/main/cpp/slot_table.cpp` (`letGo`).

**Acceptance:** With *Background* chosen, a Direct pad plays a game for an hour with the phone's
screen off, the PC sees every input and no input held after the pad is put down, rumble arrives,
and the stream ends by itself fifteen minutes after the last input. With *Floating tile* chosen,
going home shrinks Dish to the tile, the pad keeps playing, and closing the tile releases whatever
it held.

---

## Done

### 3. Generic HID parser was unreachable (resolved)

**Resolved.** A per-controller path toggle (`PathCard` / `ControllerAdapter`) routes an unrecognised
gamepad-shaped device to the generic parser behind a "layout is guessed, may read wrong" confirm.
Auto-claim still requires a known model (`resolvePath` defaults unknown models to Standard), so the
generic parser is reached only through that deliberate, reversible action. No silent generic claims.

---

### 4. Output mutex held across encrypt + sendto (resolved)

**Resolved.** The send path takes no lock any more: a pad's slot and its session live in fixed hot
tables, the datagram is framed on the stack, and sealing and sending hold only the session's send
gate, which keeps the counters in order on the wire (`docs/ARCHITECTURE.md`, "The hot path"). The
measurement this item asked for, four controllers at their native rate, is the "After" section of
`tools/bench/README.md`, and `measurements.yml` records it for each release.

---

### 5. Framework device state leaked on lane switch (resolved)

**Resolved.** `PhysicalSlotNative.forgetPhysicalDevice` (calling `dispatch::forgetDevice`) is invoked by
`PhysicalSlotBindingObserver` for every departed framework device id (claimed synthetics are still
freed by `detachUsbDevice`), so `g_devices` returns to baseline a few seconds after a plug, claim,
unplug cycle.
