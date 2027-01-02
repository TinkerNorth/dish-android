# Architecture

A map of the codebase aimed at people working in it. The protocol contract
lives in `satellite/docs/contract.md` (Android-side mapping:
[`contract.md`](contract.md)); the design-system tokens are in
[`DESIGN.md`](../DESIGN.md).

## Pipeline

```
gamepad / virtual pad / sensor
        │
        ▼
  Kotlin UI (per-Activity)
        │
        ▼
  hotpath/  ──── direct JNI calls, no allocations
        │
        ▼
  satellite_jni.cpp (NDK)
        │
        ▼
  encrypted UDP ───►  satellite server
```

Framework controller events (Bluetooth pads, USB Standard) enter
through the focused Activity's dispatch overrides. EVERY screen hosts
them: standard screens extend `BaseGamepadHostActivity` (ui/common),
which owns the `GamepadActivityHost` plumbing (dispatch forwarding,
the focus-loss release of the pads the window feeds, keep-screen-on,
the countdown to low power) and lays the low-power dim over the window;
`MainActivity` wires the same host itself on top of `GameActivity`,
and only `NativeUnavailableActivity` is exempt.
`StreamingScreenCoverageTest` enforces this against the manifest.
USB Direct never touches an Activity: a native poller thread per
claimed interface reads URBs and sends straight to the wire (a
wireless receiver's Direct claim opens one per slot, and a slot is a
pad of its own while a controller is paired to it,
`source/usb/ReceiverSlots.kt`). A Steam Controller paired over
Bluetooth LE is a Direct pad too (`source/bluetooth/SteamBleManager.kt`):
a GATT client of the app's own hands each notification to native in
one JNI call (`SteamBleNative.processBleReport`), which decodes and sends
it on that binder thread as a poller does a URB. That is why a Direct
pad, and only a Direct pad, can keep playing with no screen of Dish in
front (see "Where Dish is, and what keeps playing"). Events get
normalised on the JVM, cross into the native layer via the `core.jni`
objects (`PhysicalSlotNative`, `SlotReportNative`), and the native side runs the encoder + `sendto` on
the same thread the event arrived on. Discovery, motion, battery, and
touchpad take the same JNI path with their own opcodes.

Standard screens carry no chrome of their own:
`BaseGamepadHostActivity.setScaffoldContent` inflates the screen's
content layout into `@layout/screen_scaffold`, which holds the
coordinator root and the streaming overlays (the low-power and mic
chips and the stream tile) exactly once. Bespoke screens (main,
connections, configure-bindings, the input overlays) keep their own
coordinator roots and must carry those includes themselves. The
low-power dim is no include: `LowPowerDim` (ui/common) lays it over the
window's content on every screen, black from edge to edge, the strips
the system bars draw in included. While it lasts the bars are hidden and
everything else the window's content holds draws nothing: the screen,
and anything floated beside it, such as the donate pill. Its words step
across the screen so an OLED panel never holds one pixel lit for long,
and waking gives the bars and all of it back as they were. It comes on
a screen in front that holds the screen on, and on screen a pad that
plays holds it whatever was chosen for leaving (`holdsTheScreenOn`): a
Direct pad plays on off screen once someone leaves Dish, by the pill's
Background button or by going elsewhere, and not because the screen was
left alone. Under its words it says what leaving would cost
(`lowPowerNoteFor`), for as long as it lasts: not to close Dish while a
pad plays that needs Dish in front (`PlayState.playingThroughTheWindow`),
and otherwise, while a Direct pad plays, which the pill offers to leave
playing in the background, that Dish streams steadiest left dimmed.
`StreamingScreenCoverageTest` holds every layout free of it.
`DishNotifications` routes each post to the attachment
whose owner most recently RESUMED, so a banner can never render on
both sides of an activity transition.

The REST control plane (pairing, the declarative session/controller
routes, the catalog) **doesn't** go through JNI: TLS lives on the JVM
(`SatelliteHttpClient`) so the NDK build doesn't need OpenSSL. The JNI
layer carries only the encrypted UDP streams plus the enriched
heartbeat ack and the close-notify.

## Where Dish is, and what keeps playing

Android hands a framework pad's events, and the on-screen pad's touches,
to the focused window only. A Direct pad is read by its own poller. So
what can play depends on where Dish is, and four small sources say so:

- `source/system/PresenceSource` is where Dish is: `ON_SCREEN`, a
  picture-in-picture `TILE` (visible, never focused), or `OFF_SCREEN`.
  It follows the process lifecycle for "a screen is visible", and the
  screen in front tells it whether it is a tile.
- `source/store/LeaveBehaviorStore` is what the person chose for leaving:
  `BACKGROUND` (the default), `TILE`, or `PAUSE`, which is what Dish used
  to do. A choice someone made reads back as made; anything else is the
  default.
- `source/system/BackgroundAskSource` counts taps on the streaming pill's
  Background button. A tap makes the departure it starts keep playing,
  whatever was chosen, and holds until a screen of Dish is seen again
  (`composer/Departure.kt`).
- `composer/PlayComposer` folds those with the bindings, the links and
  the pads into one `PlayState`: the slots `playing`, those
  `waitingForTheWindow` and those `waitingForTheLink`. Where Dish is and
  what leaving does are folded in one step (`whereaboutsAfter`), so an ask
  never ends while Dish still reads as away. `slotNeedsTheWindow`
  (`hotpath/input/WindowFedPads.kt`) is the one rule for which is which.

**Two lifecycles.** `ProcessLifecycleOwner` is STARTED while a screen is
visible. `composer/StreamingLifecycle` is STARTED while streaming runs:
whenever a screen is visible and, off screen, for as long as background
play carries on (`streamingRunAfter`, a reducer). It carries on past the
moment of leaving only for a pad that is playing, afterwards also for one
whose link dropped, and it never starts off screen, since Android refuses
a foreground service started from there. It carries on only while that
service is up or on its way (`StreamingServiceLiveness`): without it
Android may stop Dish at any moment and nothing would say so, so a
service that is gone ends background play. Stop does not wait for that:
it ends the run itself (`streamingRunStoppedByThePerson`), before anything
is closed. A service counts from the moment it is asked for, since Android
lets a start made on screen complete after Dish has left it, and stops
counting if that start is refused. The service in
turn stays up while a pad of a running stream waits for its link, since
a link re-keys the moment a controller is first bound. `DishApplication` registers on
it what a Direct pad needs to keep playing (the slot binder, the wake and
Wi-Fi locks, the topology converge, the pad battery, the service
controller) and leaves on the process lifecycle what needs a screen by
Android's rules or only makes sense with one (the audio engines, the
framework pads' motion, the foreground reconnect, the Bluetooth
observers). A new process-wide observer has to pick one of the two.

**Letting go.** A slot sends its neutral before it lets go of its
controller (`SlotTable::unbind` and `clearAll`, inside the cold write),
so a pause never leaves an input held on the host. While Dish has no
screen in front the binder and the reachability map let go of the pads
the window feeds and keep a Direct one bound, and losing window focus
releases only the pads the window feeds.

**The tile.** `ui/common/StreamTileController`, installed beside the
gamepad host on every screen, the input overlays included (their own
touch controls stop in a tile; a Direct pad does not), tells Android the
tile's shape, its menu and whether leaving floats it (API 31), and paints
`overlay_stream_tile` in place of the shrunk screen. A tile is visible,
so nothing in the streaming code changes for it. It also owns the docked
streaming pill's words (`streamingPillFor`) and its two buttons: Floating
tile, and Background, which asks `BackgroundAskSource` and then steps
Dish back (`moveTaskToBack`). The tile's Stop wears `ic_stop`, never the
X that Android's own menu shows beside it for closing the tile.

**Feedback and limits.** `StreamingLifecycle.leaves` emits one `Leave`
per departure; `source/notification/LeaveAnnouncer` turns it into a
toast, with a notification in its place where Android says the toast did
not show (API 30). `composer/IdleStopController` stops
background play after `IDLE_STOP_MINUTES` with nothing sent
(`source/connection/SentInputReader` reads the tallies each transport
already keeps), and `source/system/BackgroundPlayLedger` notices a
process that died mid-play and tells the next launch.

**The notification.** It is the one thing of Dish's a person sees while
Dish is off screen, so what it says is decided in one tested place and
drawn in another. `composer/StreamingNotice.kt` decides: the state the
title and the words share, the buttons (the stop always last), the time
since Dish left, and whether to ask Android 16 for a live notification,
which only background play does. `composer/StreamingNotification.kt`
draws it. Six rules keep it honest:

- Nothing is said that is not so. The microphone plan
  (`source/audio/MicCapturePlan.kt`) takes "a screen of Dish is visible"
  as one of its facts, so nothing off screen is called a live microphone.
- A notification a person swiped away is not posted back at them
  (`postsAfterDismissal`): the service is told of the swipe and stays
  quiet until the state changes.
- Play that ends by itself says so. With no claimed pad left the service
  goes and `source/notification/StoppedNotice` leaves a line behind,
  taken down when a screen of Dish is next in front.
- Android's two switches are both read
  (`source/notification/NotificationAccessSource`): the one for all of
  Dish and the one for the streaming channel. Settings' Notifications
  card says which is off, and the service posts again the moment either
  comes back on.
- Nothing outlives the service. It owns the notification on one thread:
  its snapshot observer runs on the main thread, as its start and its
  end do, and its phase (`ServicePhase`: starting, in the foreground,
  stopping) gates every post, so a stopping service posts nothing. It
  removes the notification on purpose (`stopForeground` with
  `STOP_FOREGROUND_REMOVE`) before it stops, rather than leaving that to
  Android's teardown, which is asynchronous. It enters the foreground in
  `onCreate`, before anything else on the main thread can reach it, so
  Stop never finds it still owing Android the foreground start the
  controller asked for; Android crashes an app whose service ends before
  it answers one.
- Buttons never start the service. The notification's and the tile's
  Stop, mute and dismissal are broadcasts to Dish's own package, answered
  by `StreamingActions`, a receiver registered at process start; a button
  on a notification whose process has gone does nothing. A button from an
  older build's notification still reaches the service, which hands it to
  the same place.

**Stop.** `composer/StreamingStop` takes its steps in order
(`STOP_STEPS`): it quiets the service first, since the service watches the
run, the links and the Direct claims on the main thread and would post
again at the first change; ends the run, so what follows streaming lets go
of the pads and the locks; closes every satellite and Bluetooth link,
asking the managers themselves (`disconnectAll`), because the connections
summary follows them a moment later and shows a satellite idle between the
retries of a dropped link as merely saved, though it would come back by
itself; releases the Direct claims; and lets the service go. A Moonlight
session has its own service and is left alone. A link the person closed
(Stop, or Disconnect on the Connections screen) says so in its summary
(`ConnectionSummary.closedByThePerson`): no pad bound to it is playing or
waiting for it, so nothing reads as reconnecting afterwards, on the tile
or in the summary of what happened while Dish was away. A satellite stays
down until the person asks for it again
(`SatelliteConnectionManager.closedByThePerson`, kept in memory, so a new
process of Dish reconnects it as every start does), and every Reconnect
button is that ask, for the host it is about
(`ConnectionCoordinator.reconnectForThePerson`). A Bluetooth host stays
closed until its next start (`BluetoothGamepadRegistry.closedByThePerson`),
which Dish's own reconnect on its next screen still makes.

**Asking for notifications.** From Android 13 an app has them only by
asking, and a foreground service runs without them, its notification
hidden. Dish asks in two places, both apart from the leave choice, which
asks for nothing. `ui/common/NotificationsOffer` makes one offer, the
first time a Direct pad plays while the notification would be hidden
(`notificationsOfferIsDue`), on whatever screen is in front: a
`DialogFragment`, so a rotation keeps it, with a picture of the
notification drawn from the notification's own strings
(`view_notification_preview`). Declined, it says where to turn them on
later: Settings' Notifications card. Both turn them on through
`ui/common/NotificationsAsk`, which takes the way Android still allows
(`notificationsRouteFor`): its prompt while Android will show it, else
Dish's notification settings, or the streaming channel's when only that
is off. Android stops showing the prompt after a second refusal and
answers by itself; `source/store/NotificationAskStore` remembers that it
was shown, in a file every backup leaves out, since another phone has
not been asked.

`source/notification/NotificationChannels` declares every channel at
process start and on a change of language, since Android keeps a
channel's words as they were when it was made. A tap on any of Dish's
notifications brings Dish back as it was left (`OpenDish.kt`): it sends
what a launcher sends, since Android brings a task back as it stands
only for an intent equal to the one that started it. The Floating tile
button's ask is answered once. An intent Android hands the main screen
again, when it recreates the screen or a person reopens the task from
the recent apps, floats nothing (`isReplayed`).

**Counted, not predicted.** What the background costs differs by phone,
so `composer/AwayMeter` counts it where it happens: the minutes a trip
away lasted, how many heartbeat checks the PC answered
(`source/connection/HeartbeatReader`, over tallies the native session
keeps anyway) and how often the connection dropped. The main screen says
it once on return. Reply times are not in it: Dish times a reply only
while latency profiling is on.

**On a device.** `LeavingDishIntegrationTest` and
`StreamingNotificationIntegrationTest` run all of this through the real
application against the fake satellite, with Android's own home action
and picture-in-picture, and read the notification back from Android. An
emulator has no USB port, so the Direct pad is one the registry is told
of, and its reports enter its slot through the native key entry
(`DirectPadDeviceTest`).

## Top-level packages

```
com.tinkernorth.dish/
  DishApplication           Hilt entry point
  architecture/             base classes + interface contracts
  bench/                    hot-path latency bench controller (`HotPathBenchController`)
                            and variant-scoped Compose benchmark/profile fixture seeder
                            (`BenchFixtureSeeder`; 1-line `NoOpBenchFixtureSeeder` in `release`)
  composer/                 pure derivations from one or more sources (including
                            `HostTelemetryStore` and `diagnosticsBundle(...)` in
                            `DiagnosticsBundle.kt`), zero `android.*` / `androidx.*`
                            imports (enforced by Rule N2)
  core/                     pure input mapping, JNI bindings, models, net helpers,
                            the controller database (controllerdb/) and the
                            write verdict (diagnostics/), zero upward imports into
                            `source/`, `composer/`, `runtime/`, or `ui/` (Rule N1)
  di/                       Hilt modules
  hotpath/                  per-event code that must not allocate or block
  repository/               SharedPreferences-backed CRUD
  runtime/                  Android platform actuators, `StreamingService`,
                            `StreamingLifecycle`, system `BroadcastReceiver`s
                            (`StreamingActions`), audio focus/media session, and
                            foreground/discovery/idle-stop runtime controllers
  source/                   stateful wrappers (sensors, sockets, BT, stores, `PollRateStore`)
  ui/                       UI layers:
                              kit/          pure stateless Compose Foundation design kit
                              screens/      retained-tab 4-place Compose shell, leaf-isolated
                                            screens, ViewModels (`MainShellNavigationViewModel`,
                                            `SatellitePairingViewModel`, `AppLibraryViewModel`,
                                            `PlaySheetsViewModel`), `ShellCommandDispatcher`,
                                            sheets, and adaptive chrome
                              theme/        generated Compose tokens (`DishTheme.kt`)
                              common/       shared Activity plumbing (`BaseGamepadHostActivity`,
                                            `DishNavigator`, `LowPowerDim`, `StreamTileController`)
                              diagnostics/  controller/path inspector screens and shared-ticker
                                            diagnostics sources
                              main/, connections/, setup/, settings/, donate/, help/
                                            thin Activity hosts, `PlaySurfaceViewModel` +
                                            `PlaySurfaceOverlayHost`, mappers, and play overlays
```

`source/controllerdb/` fetches and stores the controller database;
`composer/` also holds the diagnostics bundle (`DiagnosticsBundle.kt` and the
`Bundle*Json.kt` writers).

`source/` and `composer/` together carry the state graph. `core/` is
the boundary to the satellite (JNI, HTTPS, wire types). `hotpath/`
holds the bits that have to honour the no-allocation rule.

## The controller database, diagnostics and the benches

**Controller database.** What the app knows about each controller (its USB and
Bluetooth ids, how it talks, its known issues, the words a person reads) is one
data set shared with every Dish client and Satellite, specified in
`dish-website/docs/controller-db.md`. The app ships a copy under
`app/src/main/assets/controllers/v1/`. `core/controllerdb/` reads whichever copy
is active (`ActiveControllerDb`) and holds the pure decisions (`ControllerDbIndex`,
`ControllerDbDecisions`, `ExpectCheck`); `source/controllerdb/` is the only code
that touches the network or the stored download (`HttpsControllerDbGateway`,
`ControllerDbUpdater`). The native recognition tables are not hand-written:
`scripts/gen_controller_tables.py` turns `controllers.json` into
`known_devices.generated.h` at build time, so the Kotlin and C++ sides read the
same records.

**Diagnostics.** The Diagnostics screens (`ui/diagnostics/`) show what the app
knows about each controller and path. A support report is built in
`composer/DiagnosticsBundle.kt` as the fleet's `dish-diagnostics.v1` file
(`dish-website/docs/diagnostics-bundle.md`): the app's own view, plus each
connected Satellite's redacted view fetched over the paired connection. The
write verdict (`core/diagnostics/WriteVerdict.kt`) decides what an output test
proved. Nothing is sent by the app: the file goes to the user's own mail app.

**Two benches share the word.** The hot-path latency bench
(`bench/HotPathBenchController.kt`, the host bench under `app/src/test/cpp`,
`tools/bench/README.md`) measures how long a report takes to leave the phone. The
inspector bench is the Diagnostics screen's test of every item of a controller
(inputs, outputs, microphone, speaker) and has nothing to do with latency.

## The hot path

The Kotlin → JNI → `sendto()` chain runs at gamepad polling rate
(≤250 Hz on most controllers) and must never block. The rules:

- No `withContext`, no `runBlocking`, no `Dispatchers.IO` on the
  send path.
- No allocations per event: the JNI uses a preallocated
  `XUSB_REPORT` and a packed `Int` for HID button + hat (a `Pair`
  would burn ~6 KB/s of garbage at 250 Hz). A pad's extended buttons
  ride the same report as one `uint32_t` in its `DeviceState`
  (`extButtons`), latched with the rest of the report, and the frame
  is 13 or 17 bytes by the session's settled protocol version, read
  once per frame like the touchpad frame's.
- The send path takes no lock. A pad's slot and its session live in
  fixed hot tables (`slot_table.h`, `session_table.h`) that the
  reporting thread finds by scanning one packed line; the pad's one
  reporting thread (its USB poller, or the UI thread for a framework
  pad) holds its slot through an epoch, which the cold path (binds,
  resets, configuration) waits out under a generation of its own. The
  datagram is framed on the stack, placed into the session's bounded
  256-slot `MpscRing` (`mpmc_ring.h`), and sealed and sent directly on
  the calling thread under the session's lock-free `TurnQueue`
  (`turn_queue.h`), keeping counters in wire order with zero
  context-switch wake-up on the common path. If another thread already
  holds the turn, the caller returns immediately and the holder drains
  its item; if a turn hits its 8-datagram cap with more work left, it
  hands the remainder to the session's `URGENT_AUDIO` overflow sender
  thread over a counting semaphore (`HandoverSemaphore`). Cold /
  low-priority callers (`runHeartbeat`, `sendBattery`) enqueue via
  `sendDeferred()` and wake the overflow sender without taking the turn,
  preventing priority inversion against real-time input threads. Close,
  open, and re-key run inside `TurnQueue::alone()` so neither overlaps a
  send under the old socket or key and stale queued items are dropped
  cleanly.
- `IP_TOS = 0xB8` (DSCP EF) and `MSG_DONTWAIT` stay set on every
  send.
- The Moonlight ENet control stream (`MoonlightControlSession.kt`) uses
  the same lock-free turn-ownership design: hot input callers enqueue
  into a preallocated 256-slot Vyukov MPSC ring
  (`MoonlightOutboundRing.kt`) and immediately attempt
  `MoonlightTurnQueue.takeTurn` (`MoonlightTurnQueue.kt`) to seal
  in-place via `MoonlightHotSealer.kt`, queue into `EnetClient.kt`'s
  zero-allocation reliable command slab (`EnetReliableSlab.kt`), and
  flush one coalesced UDP datagram directly through
  `UdpControlTransport.kt` with zero cross-thread hop or wakeup on the
  uncontended path (capped at 8 weighted commands per turn, waking the
  pump thread only on overflow or deferred cold commands). On Android,
  `UdpControlTransport.kt` routes control datagrams through
  `MoonlightControlSocket.kt` (`moonlight_control_socket.cpp`), using
  non-blocking POSIX `send(..., MSG_DONTWAIT)` and `poll()` + `eventfd`
  so UI-thread inputs send directly without tripping `BlockGuard` /
  `StrictMode`. Inbound
  `receiveInto`, AES-GCM `open`, and event callbacks run outside the
  turn, while ENet state updates, ticks, handshake, and teardown
  serialize under `alone` / `aloneExclusive`.

Anything that wants to ride the hot path lives in `hotpath/` (e.g.
`BluetoothGamepadBridge`, `RumbleRouter`); code outside that
package is forbidden from making JNI calls from the input thread
besides `sendReport`.

## Watching a PC

`ScreenController` (`source/screen/`) is what the interface calls. It delegates
session ownership to `ScreenSessionRegistry` and keeps one `PcScreenSession` for each
PC that grants its screen (backed by `ScreenProtocolClient`, `ScreenEndLedger`,
`ScreenOfferBuilder`, `ScreenGrantPoller`, and `ScreenViewerSupervisor`): every read
and write of that PC's state runs in order under its turn mutex, and the one viewer's
life follows the stream the state offers. `ScreenViewer` is the seam to native code,
and `ScreenNative` its JNI holder: a viewer is a number there, safe to use after it is
closed.

A viewer and the surface it draws on change from different threads, so `ViewerStage`
owns both: every change to either goes through its one lock, in order. A surface that
arrives before the PC's session, or while a viewer is being made, is kept and applied.
When `show(null)` returns, nothing draws on the old window any more, also while a stream
opens, is replaced or closes. The platform's calls that need a window run on the picture
thread, so the caller waits for it, for a second at most.

A native viewer (`screen_viewer.h`) is one bound socket and at most one stream on
it. A stream has three threads and the audio device's callback, and on Android 7 and 8
two more that wait on the decoder:

| Thread | Does | Hands on through |
|---|---|---|
| receive (`media_receiver`) | takes datagrams in batches, opens them, puts frames together, repairs them from parity, answers with reports | rings of frame slots and sound packets |
| picture (`picture_thread`) | feeds the decoder in frame order; shows the newest picture ready and gives any older one back unshown | the platform's surface |
| sound (`sound_thread`) | decodes Opus into a 15 to 25 ms buffer | `playback_buffer` |
| the device's callback (AAudio, or OpenSL ES on Android 7 and 8) | copies | the device |
| decoder waits, Android 7 and 8 (`waiting_decoder`) | one waits for a free input, one for a picture | the same rings the codec's callbacks fill on later versions |

None of them takes a lock, allocates once the stream is open, or waits for
another: they share single-producer rings (`spsc_ring.h`), atomics and wakes.
`viewer_laws_test` runs a whole stream with loss, a failing decoder and a window
that comes and goes, and holds each thread to an empty list of locks and to no
allocation. It counts every form of `operator new` and the C library's allocations, so
it covers Opus, the ciphers and whatever else is linked in. The locks in `ScreenViewer`
and the handle table belong to the interface's side.

The law ends where the platform begins. The tests run off the device with a stand-in
decoder and sound output, so what `AMediaCodec`, AAudio and OpenSL ES lock, allocate or wait for
inside a call is theirs and is not measured. What is proven is that this code adds
nothing around those calls.

Secrets have types that wipe themselves (`media_crypto.h`): the pairing key, the
viewer's salt and the stream's keys are gone on every path out of the function that
held them.

The codec's own callbacks run on the thread the codec works on, so they only note
which buffer is free and wake the picture thread, which makes every call. A
decoder error or a lost surface raises the decoder's *life*: frames of the old
life are left out, the reports ask for a keyframe, and the stream goes on. With no
surface at all the picture thread says so in the link it shares with the receive
thread: frames are dropped as they come and no keyframe is asked for, and a surface
that comes back asks for one at once. The same holds while a decoder is being made
again: no keyframe is asked for that no decoder is there to take. A new surface in place of another is taken
over without a new decoder where the platform can.

`AMediaCodec`'s asynchronous mode (Android 9) and AAudio (Android 8, and from
Android 9 with what the sound is for) are newer than the oldest Android the app runs
on, so both are looked up when a stream opens. Android 7 and 8 take another pair,
"Android 7 and 8" below. The decoder is asked for its lowest latency in three steps, each tried when
the one before will not start: the vendor's keys as well, Android's own keys
(`priority`, `operating-rate`, and `low-latency` from Android 11), and none. The
[platform documentation](https://source.android.com/docs/core/media/low-latency-media)
covers `low-latency`. The vendor keys are not documented by their makers; each
comes from a project that reports using it, and none has been tried on a device of
that maker here. A key a decoder does not declare changes nothing:

| Decoders | Key | Reported by |
|---|---|---|
| `c2.qti.*`, `OMX.qcom.*` | `vendor.qti-ext-dec-low-latency.enable` | [ALVR's settings](https://raw.githubusercontent.com/alvr-org/ALVR/master/alvr/session/src/settings.rs) |
| `c2.qti.*`, `OMX.qcom.*` | `vendor.qti-ext-dec-picture-order.enable` | [oxrsys #50](https://github.com/demonixis/oxrsys/pull/50) |
| `c2.exynos.*`, `OMX.Exynos.*` | `vendor.rtc-ext-dec-low-latency.enable` | [nightjar's device list](https://github.com/RamazanKara/nightjar/blob/main/docs/devices.md) |
| `OMX.MTK.*` | `vdec-lowlatency` | [SideScreen #124](https://github.com/tranvuongquocdat/SideScreen/pull/124) |
| `c2.mtk.*` | `vendor.mtk-codec2.low-latency-mode`, `vendor.mtk-codec2.game-mode` | [moonlight-android #1406](https://github.com/moonlight-stream/moonlight-android/issues/1406), on televisions that otherwise showed every other frame. It left `low-latency` out; here both are set, because other `c2.mtk` decoders know only that one |
| `OMX.amlogic.*` | `vendor.low-latency.enable`, `vdec-lowlatency` | [nightjar's decoder flags](https://github.com/RamazanKara/nightjar/blob/main/docs/decoder-flags.md) |
| `OMX.hisi.*` | `vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req` at 1, `…-rdy` at -1 | [moonlight-android #928](https://github.com/moonlight-stream/moonlight-android/issues/928) for the effect; the names are Huawei's, as that project's source has them |

The picture thread goes down those steps, and remembers per decoder how far it went for
as long as the viewer lives. It takes the next step when a decoder will not start, when
it fails before its first picture, when it is given a frame and shows nothing for 2 s,
or when it fails three times in a row within 2 s of starting. A decoder that showed
pictures and then failed is started the same way again: at once the first time, then
after 50 ms, doubling to 2 s. After the last step the decoder is *spent*: the viewer
stops asking for keyframes, `PcScreenSession` asks the PC for the other codec, and when
that is spent as well the viewing ends as one that could not be shown.

Some decoders are reported to start and then stop showing pictures. Noticing costs 2 s,
so `codec_keys.h` keeps the key from them to begin with:

| Decoders | Not told | Reported by |
|---|---|---|
| `c2.amlogic.hevc.*` | `low-latency`, and no vendor key | [moonlight-android fork #603](https://github.com/ClassicOldSong/moonlight-android/pull/603): a few pictures a second with `low-latency`; [Artemis TV 1.0.2](https://github.com/leonidas10009/artemis_android_tv/releases/tag/v1.0.2-TV): none with `vendor.low-latency.enable` |
| `c2.realtek.*`, `OMX.realtek.*` | `low-latency`, and no vendor key | [moonlight-android fork #13](https://github.com/elestopa/moonlight-android/pull/13) and [hestia #82](https://github.com/MrOz59/hestia-rs/pull/82): output stops within a second. The second suggests `vdec-lowlatency` instead, and says it is still to be tried on a television |
| `OMX.hisi.*` | `low-latency` | [nndesk #4](https://github.com/kongweiguang/nndesk-mobile/pull/4): it refuses to start |

Should one of them stop all the same, the rule above applies. Amlogic's HEVC decoder and
Realtek's know no key of their maker here, so they go from Android's keys to none and
then to the other codec. HiSilicon's goes from its maker's keys to Android's to none. A
MediaTek television that shows every other frame still shows pictures and is never taken
for a stopped one: its two keys are the cure, and without them it would stay at half the
rate. None of this has been seen on those devices, only with the stand-in decoder.

### Android 7 and 8

`media_path.h` chooses by the API level: from Android 9 (API 28) the asynchronous
decoder and AAudio, below it the decoder waited on and OpenSL ES. The two are never
mixed. Both decoders share what is done with a codec (`platform_codec`), feed the same
`DecoderEvents` and are driven by the same `PictureThread`, so counting what a decoder
holds, BEHIND, the 2 s rule and the ladder are one piece of code; `picture_thread_test`
runs every test on both.

The waiting decoder (`waiting_decoder`) has two threads, one inside
`AMediaCodec_dequeueInputBuffer` and one inside `AMediaCodec_dequeueOutputBuffer`,
without a time limit. An input is offered the moment the codec frees it, a picture the
moment it is ready, and nobody wakes while neither happens. The picture thread makes
every other call meanwhile. The NDK's documentation does not say which calls may
overlap. Android's own source does: each call is a message to the codec's one thread,
which holds one waiting call for each direction and refuses a second
([MediaCodec.cpp, Android 7.0](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-7.0.0_r1/media/libstagefright/MediaCodec.cpp),
`kFlagDequeueInputPending` and `kFlagDequeueOutputPending`; Android 8.1 is the same).
Stopping the codec ends both waits with an error. The decoder waits until both threads
have left the codec and only then deletes it, so no event comes after a stop.

`vendor.` keys reach a decoder from Android 8 only
([ACodec.cpp](https://android.googlesource.com/platform/frameworks/av/+/refs/tags/android-8.0.0_r1/media/libstagefright/ACodec.cpp),
`setVendorParameters`), so Android 7 is not given them, and a decoder that knows no
other key of its maker starts one step further down.

OpenSL ES plays bursts from a queue (`queue_output`, `opensl_output`): two of them, of the
size `AudioManager` reports for the device's fast path. Each time one has been played the
callback fills it again and gives it back, with silence when there is nothing to play,
because an empty queue asks for nothing any more. Its callbacks are given what is never
freed, as AAudio's are ("The sound device's callbacks"). When the output changes, to
headphones say, Android moves the player by itself and says nothing. If it cannot, the
requests stop: a player that has asked for nothing for 2 s, or that takes no burst, is lost,
and the sound thread opens another.

### A decoder slower than the stream

Frames that wait in a decoder make the picture older, so the viewer says when it is
behind and the PC sends fewer (`decoder_load.h`, by the contract's rule). A frame waits
when the decoder holds more than it holds when it keeps up. No platform call gives that
number, so it is learnt: the smallest count seen just after a picture left. A decoder that
holds pictures back by its nature is therefore not behind for it.

- Nothing waits before a decoder's first picture. Some need several frames before it. The
  PC sends eight frames and then one every 50 ms until that picture, so a decoder that
  starts slowly has no long pile and one that holds pictures back still gets its frames.
- A decoder that is slow from its first frame has a pile in it when that picture leaves.
  At most three of those frames are taken for its nature. The rest wait, the PC pauses,
  and because it then sends a tenth slower than the decoder works, the pile drains and
  the smallest count is reached.
- Behind for 100 ms without a picture leaving means the number was too low, so the count
  held becomes the number. If the next picture leaves with nothing new given in the last
  100 ms, the decoder was only slow and the former number is put back.
- A decoder that needs more than 100 ms for each picture cannot stay behind long enough
  for the PC to wait out a pile. There only the PC's tenth drains it. Each time the PC
  tries the stream's own rate again such a decoder gets a new pile. By the stand-in PC
  (`viewer_behind_test`) and a stream of 60 pictures a second, the oldest picture shown
  after a try is 0.8 s old with a decoder of 150 ms a picture, 1.9 s with one of 200 ms
  and 5.1 s with one of 300 ms, at the most once in 32 s. One of 100 ms or less stays
  within four decodes.

### What the frame store reserves

`FrameStore` has 16 slots: four frames that wait before the viewer says it is behind, one
filling, one being copied to the decoder, and ten that arrive during a round trip of
80 ms at 120 frames a second, before the PC has heard. Each slot is two pieces of
`maxFrameBytes` and 4 KiB, one for data and one for parity, allocated when a stream opens
and not written until a frame fills them.

With the 4,194,304 bytes a PC usually allows, that reserves 32 times 4 MiB, 134 MB of
address space. A frame touches what it fills: at 50 Mb/s and 60 frames a second about
100 KB, and as much again at most for its parity, so 16 slots settle at a few megabytes
and only a keyframe near the limit makes its own slot larger. A 64-bit phone does not
notice the reservation. In a 32-bit process on a television stick 134 MB of a space of
2 to 4 GB is noticeable but fits, and because no piece is larger than one frame it needs
no single large hole. If memory or a thread cannot be had, opening answers false and the
viewing ends as one that could not be shown; the process goes on.

### The sound device's callbacks

[AAudio's reference](https://developer.android.com/ndk/reference/group/audio) forbids
closing a stream from its callbacks and does not say that no callback is still running
once `AAudioStream_close` returns. Android's own library
[fixed crashes](https://android.googlesource.com/platform/frameworks/av/+/4719048) from
callbacks that ran during a close. So what a callback is given is never freed
(`sound_callbacks.h`): closing takes the buffer and the wake out of it, waits for a
callback that is inside, and lends the empty state to the next output. A late callback
finds nobody and plays silence.

The OpenSL ES [specification](https://registry.khronos.org/OpenSL-ES/specs/OpenSL_ES_Specification_1.0.1.pdf)
promises no more. `Destroy` makes "all references to interfaces belonging to this object"
invalid (section 8.29), callbacks "may be invoked concurrently" to the application's
threads (3.3), and nothing says that none is running when `Destroy` returns. Android's own does wait for it
([CAudioPlayer in Android 7.0](https://android.googlesource.com/platform/frameworks/wilhelm/+/refs/tags/android-7.0.0_r1/src/android/AudioPlayer_to_android.cpp)),
but the output does not rely on that: it takes the queue away from the callback first.

A sound starts once 15 ms are buffered or its oldest sample has waited that long, so a
click shorter than the buffer is played. The PC sends nothing while it is silent.

### The decoder's input

The decoder's input buffers are as large as the largest frame the PC may send
(`maxFrameBytes`). [Android's default](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/media/codec2/sfplugin/CCodecBuffers.h)
is 1 MiB, a frame that does not fit fails the decoder, and nothing but that bound
is promised, so no smaller size is safe.

## Base classes: what lives where

The `architecture/` package fixes three contracts. Subclassing the
wrong base is the most common architectural mistake in the codebase;
the package name (`abstracts/` for base classes, `interfaces/` for
pure contracts) is the first hint.

### `AbstractStateSource<S>`

Owns one piece of state, exposes it read-only as a `StateFlow<S>`,
with optional lifecycle hooks.

Use this for any class wrapping a sensor, socket, BroadcastReceiver,
system service, timer, or in-memory cache. Provides:

- `state: StateFlow<S>`: the only public read surface.
- `protected setState(...)`: atomic updates via
  `MutableStateFlow.update`.
- `DefaultLifecycleObserver` integration: opt-in. Sources whose
  lifecycle is managed elsewhere simply don't override the hooks.

Sources do **not** carry an event channel. Earlier iterations had a
shared `events: SharedFlow<E>` alongside `state`; in practice only
one class actually used it, and that class needed two flows, so the
inheritance only covered half its surface. Rare event-emitting
classes own their own `SharedFlow`s directly
(`SatelliteConnectionManager`, `DishNotifications`). Keep the base
tight: state + optional lifecycle.

A class that is purely a lifecycle hook with no observable state
(e.g. `ConnectionForegroundObserver`, `StreamingServiceController`)
implements `DefaultLifecycleObserver` directly rather than
`AbstractStateSource<Unit>`: a state holder that holds no state is
just noise. Every `AbstractStateSource` subclass therefore has a
meaningful `S`.

### `AbstractComposer<S>`

Pure derivation from one or more upstream flows into a single
`StateFlow<S>`. No external input, no events, no lifecycle of its
own.

The base provides:

- a `StateFlow<S>` named `state`, started **eagerly** on the supplied
  scope so consumers never see a one-frame flicker on Activity
  resume;
- exactly one extension point (`upstream: Flow<S>`) so subclasses
  can't smuggle in extra surface;
- explicit `initial: S` so the StateFlow has a sane value before the
  first emission.

If you find yourself reaching for an event channel inside a composer,
you're not writing an `AbstractComposer`: you're writing an
`AbstractStateSource` that happens to combine inputs. Switch base
classes rather than add the field.

The combine runs on whichever dispatcher `upstream` is collected on
(by default the composer's `scope` dispatcher). UI consumers `collect`
on `Main`.

### `Repository<K, V>` / `KeyedRepository<K, V>`

Synchronous CRUD over a single durable backing store. Lives in
`interfaces/` because it's a pure contract: no inheritable state.

- Shaped like `get / all / put / remove / clear`.
- No flows, no lifecycle, no events, no scope. Repositories are dumb
  storage.
- Threading: implementations must be safe for concurrent calls from
  any thread. The canonical pattern is a private `writeLock: Any`
  serializing read-modify-write of the value list under a single
  SharedPreferences key.
- Every concrete repository extends `AbstractRepositoryContract` (in
  `architecture/testing/`) to inherit the standard property checks.

For reactive reads, wrap a repository in an `AbstractStateSource`
that observes the backing store and republishes. Don't fold
reactivity into the repository itself.

`KeyedRepository<K, V>` is the variant where the value carries its
own id (`keyOf(value: V): K`). Most real repos in this codebase
look like this. The satellite id is `satellite:mid:<machineId>` when the
receiver advertises a stable per-install id, else `satellite:<ip>:<udpPort>`
for older satellites (see `DiscoveredServer.stableKey`). Keying on the stable
id is what stops a receiver's DHCP address change spawning a duplicate row. The
Bluetooth id is `bt:<MAC>`. The distinct `removeValue` name is
deliberate: it avoids a JVM-erasure clash with `remove(K)`.

## Patterns beyond the base classes

The three base classes cover owned state, derived state, and storage.
Five more patterns recur often enough to name, even though four are
conventions (plus one small base class) rather than a shared
supertype. Pick the one that matches what a class actually does: most
architectural drift is a class wearing the wrong one of these.

### Coordinator

Imperative orchestration over several sources, stores, or gateways. A
coordinator owns the cross-cutting commands (bind a slot, connect a
satellite, auto-reconnect) and the invariants that span more than one
store. It does not derive state (that is a composer) and it is not a
lifecycle actuator (that is a controller).

- `ConnectionCoordinator` records intent into `SlotBindingStore` and
  `ControllerTypeStore` (type BEFORE binding, so the topology composer
  never observes a binding without its type) and re-exposes
  `ConnectionsComposer.state` as `connections` directly: no
  coordinator-local mirror, which would create a two-writer race with
  the composer's `onEach`. It never touches a `SatelliteConnection`'s
  slots: `SlotTopologyComposer` derives the desired topology
  (connectionId -> slotId -> type) from the two stores, and
  `SlotTopologyController` converges every live connection to it via
  `SatelliteConnection.applyDesired`, the ONLY production write path
  into a connection's slot map. A same-type remove+add pair in one
  emission is read as a rename (a USB claim/release re-keying the
  device id), preserving the controller index so the server-side pad
  survives without an unplug/replug.
- `SatelliteConnectionManager` owns the connect/pair/retry lifecycle
  and the live `SatelliteConnection` map. Each satellite has one REST
  mutation queue for session PUT/DELETE and controller PUT/DELETE.
  Session rotation starts only after acquiring that queue; queued work
  rechecks its generation and native session handle before acting.
  Successful controller acknowledgements record the descriptor sent,
  then convergence reads the latest desired descriptor again. Changed
  intent is sent even after a missing acknowledgement; an unchanged
  failed request stops rather than retrying continuously. The queue is
  outside the JNI input and audio paths.

Rule: a coordinator may read flows and call commands, but it never
becomes the source of truth for state another class already owns.

### Gateway

The boundary to something outside the process (a socket, an HTTP
endpoint, the native library) behind a narrow Kotlin surface. A
gateway holds no domain state and never derives: it translates a call
into IO and back.

- `DiscoveryGateway` serializes native discovery and per-host HTTP.
- `SatelliteHttpClient` is the HTTPS gateway. The self-signed-cert
  trust manager and trust-on-first-use pinning live here, not in
  callers.
- The JNI wrappers (`ControllerRepository`, `PhysicalInputNative`) are
  gateways over the `core.jni` native objects (`SessionNative`,
  `SlotReportNative`, `PhysicalSlotNative`, `UsbDirectNative`,
  `ModelTableNative`, `InstrumentationNative`), one per native responsibility.

A gateway is mockable by construction: callers depend on the gateway
type, never on the raw socket or JNI object, so a test injects a fake.
Name it `*Gateway` or `*Client`, never `*Repository`: a repository is
keyed local storage, not an IO boundary.

### Reducer (pure transition or decision function)

A pure `(state, event) -> result` (or `(inputs) -> decision`) function
with sealed input and output types and no side effects, so the whole
decision space is unit-testable without standing up the machine.
Effects are returned as data and executed by the caller.

- `UsbPathMachine.reduce(UsbController, UsbEvent): Reduction` is the
  canonical full state machine: every `(phase x event)` pair is total,
  and effects (`Claim`, `SetPref`, `MarkFailure`, and so on) are a
  returned list the coordinator runs.
- `reconcileSlots`, `resolveRumble`, `resolvePathChoice`,
  `followSlotLinks` (a wireless receiver's slots after a read of their
  links) and the registry's placeholder-lifecycle transition are smaller
  pure decision functions lifted out of Android- or JNI-coupled
  coordinators for the same reason.

Rule: keep the transition pure. If you need a socket or a StateFlow
read inside the function, you are writing a coordinator, not a reducer:
read the live state once at the call site and pass it in.

### Mapper

A pure function from domain state to a UI or value shape, with no
Android view types. Mappers are the testable seam under the
humble-object Activities and Views.

- `mapPathCard`, `motionIndicatorFor`, `satelliteLinkState`,
  `connectionsVisibleInPicker`.

Rule: a mapper takes data in and returns data out. The moment it
touches a `View`, a `Context` for anything but `getString`, or a
StateFlow, it has stopped being a mapper.

### `AbstractController<S>`

A lifecycle actuator: it subscribes to one upstream `Flow<S>` and
turns each value into a side effect (a wakelock, a foreground service,
a Crashlytics opt-in). It is the mirror image of a composer: a composer
derives state from inputs, a controller drives effects from state.

The base (`architecture/abstracts/AbstractController.kt`) provides:

- `protected abstract fun upstream(): Flow<S>` and
  `protected abstract fun apply(value: S)`.
- an idempotent `onStart` (re-entrant lifecycle callbacks do not stack
  collectors), an `onStarting()` hook for setup a subclass must run
  under its own lock before the collector launches, and a
  `cancelCollection()` helper.
- an open `onStop`, because teardown genuinely differs:
  `WakeStateController` cancels and releases its wakelock under the
  `stopped` guard that drops a post-stop emission;
  `StreamingServiceController` only cancels: the service stops itself
  once idle, because a stop that lands before its `startForeground`
  crashes the app;
  `CrashReportingController` deliberately does not cancel, so the
  opt-in survives an Activity restart.

The audio engines tag each collector's plans with its lifecycle generation.
Routing, recorder joins and output opening are serialized outside the ownership
lock; stop invalidates that generation and clears published audio resources
without waiting for preparation. A late output is closed without becoming a
playback target, and a microphone restart waits for its prior capture body to
finish before opening another recorder on that route. Per-frame delivery stays
outside both locks.

Harness: `ControllerProbe` (`architecture/testing/`), the controller
analogue of `ComposerProbe` and `StateSourceProbe`.

Rule: if a class both derives a value and effects something, split it
(derive in a composer, effect in a controller) rather than collapsing
the two.

Rule: inputs keep moving while an actuator is stopped, so `apply`
must reconcile fully from the current upstream value and never trust
memory recorded before the stop. Cross-emission state (dedupe caches,
last-seen sets) may only suppress redundant work, never substitute
for looking at the world again on the post-start emission. The
phantom-slot bug was exactly this: departed devices remembered in a
set that a lifecycle stop reset.

## Capabilities

"What is and isn't available" (motion, rumble, touchpad, mouse, analog
triggers) is resolved in ONE place so the dashboard, the setup flow, and the
review screen never re-derive it. A capability is a `Feature` with a fixed
`Direction` from the phone's perspective: SEND (gamepad, motion, touchpad,
mouse) rides out, RECEIVE (rumble) rides in. The model is
`core/model/Capability.kt`.

A feature is **available** only when every layer in the path permits it, and
each layer reads its own source of truth:

- **controller** (the input): a live device probe unioned with a static
  known-model DB (`device.hasGyro || native.modelHasImu(...)`). The on-screen
  pad is the phone, so it always sources touchpad/mouse and drives the phone
  vibrator for rumble; a physical pad rumbles only with its own motor (routing
  never falls back to the phone for a physical controller, see "Rumble path").
  Touch is pad-first: a trackpad-bearing pad (DS4/DualSense families) sources
  its own touch, read from the raw report on the USB-direct path and, on a
  framework path, through pointer capture of the surface Android exposed
  (the registry's `Device.touchpadDeviceId`; `hotpath/overlay/PadTouchpadCapture`
  holds capture only while such a pad is bound to a live link and the window
  is focused, since the cursor stops while it is held); the phone screen
  substitutes only for a pad with no trackpad at all, never alongside one
  (`composer/TouchpadRouting.sourceFor`, one producer per slot). Pre-26 has no
  pointer capture, so there the surface stays a system mouse and is not offered.
- **transport** (`composer/TransportProfiles.kt`, static): a Bluetooth host
  carries only the gamepad axes; a Satellite carries everything.
- **type** (the emulated controller): the satellite's own per-type features from
  `CatalogTypeDto.features`, with `composer/BundledCatalog.kt` as the fallback
  for the slugs the app ships or a catalog not yet fetched.
- **host** (the satellite itself): `CatalogDto.hostFeatures` (mouse, keyboard,
  rumble) as a `HostFeatureSet`, seeded pre-bind from `GET /api/server/capabilities`
  (`repository/SatelliteCapabilitiesRepository.kt`).
- **user**: the per-slot toggle stores.

`composer/CapabilityResolver.kt` is the pure Reducer:
`available = controller ∩ transport ∩ type ∩ host`,
`enabled = available ∩ userEnabled`, `live = enabled - runtimeDown` (runtime
health from the apply response). `composer/CapabilityComposer.kt` is the
`AbstractComposer` that feeds the live inputs per slot; its live map is the
reactive surface for bound-slot consumers, while `capabilityForCandidate(...)`
answers "what if the type/host were X" for the draft-editing setup and configure
screens. The setup type-card table renders through `bindCapabilityRows` (`ui/setup/SetupCapabilityView.kt`) over `SetupCapabilityRow`.

The wire caps the satellite is told (`ControllerDescriptor` via
`CapabilityResolver.wireCaps` / `CapabilityComposer.motionWireBit`) are a
separate projection of the same model: a type-driven base plus motion gated on
the input gyro and the user toggle, NOT on link-liveness or the host sink.
`extendedButtons` (protocol 4) rides the controller layer alone: it is the
claim that the bound pad sources the extended-buttons word, with no user
switch, and the satellite reads the word whether or not it is claimed.
A Direct Steam Controller's `touchpadMode` comes from its per-slot trackpad
pick instead (`TrackpadPickStore`, `stick | pad | mouse | off`): the pure ladder
in `composer/TouchpadRouting.kt` (`effectiveTrackpadPick`) holds the stored pick
to what the model offers, the type's surface and the host's mouse grant, and
projects it to the wire mode. The same pick reaches the pad's native router
(`gamepad::routeSteamTrackpads`, which lands every pad position and click in
exactly one wire field) through `composer/TrackpadPickGateway.kt`, so what the
descriptor declares and what the decoder composes cannot drift.
The descriptor's `touchpadMode` is the same kind of projection
(`CapabilityComposer.touchpadWireMode` via the pure
`TouchpadRouting.wireMode`): the persisted per-satellite pick gated by the
slot's touch source, the type's advertised modes, and the host's mouse grant.
It is PULLED when the descriptor is built (like the motion bit) and converged
for every bound slot through `refreshCapsIfChanged`, so quick-binds, migrations,
and sibling slots can never declare a routing the dashboard doesn't show.

## Multi-session model

A session is a `(socket, token, key, counter, heartbeat)` tuple,
identified by a positive integer `handle` returned from `openSocket`.
Every other JNI call that touches a session takes that handle, so
multiple satellites can run side-by-side with independent sockets,
tokens, counters, and heartbeat threads.

The native session table (`session_table.cpp`) uses a fixed array and a
handle per open session. The receive thread publishes all four fields of
an enriched heartbeat ack in a single atomic word. Zero means no enriched
ack yet, including after a session reset. The presence bit distinguishes
that case from an idle PC at epoch zero. Each alive poll reads the word
once for both occupancy and reconciliation. A poll publishes only while
its session still owns the handle, even if a reconnect reuses the number.
Diagnostics reads its own snapshot through the same JNI method.

`HostBackendStatus` keeps the latest capabilities probe separate from
an explicit controller refusal. The session and controller PUTs record
their results while the transition gate still owns the session. A
refusal survives a later passive probe and a catalog refresh. An explicit
successful apply clears both flags unless the same response also reports
a backend refusal. Earlier probes can still supply controller audio
capabilities but cannot change that driver verdict. A newer probe for the
same PC supersedes the entire earlier one. Teardown or a move to another
address invalidates pending reads and clears runtime driver status while
retaining static capabilities. See the
[wire mapping](contract.md#client-behaviours-required-by-the-contract)
for the difference between driver availability and bus activity.

Slot bindings (physical Android `deviceId` → which session + which
controller index) live in `g_slots`, also keyed by id, in
`satellite_jni.cpp`; the Kotlin observer that drives them is
`hotpath/input/PhysicalSlotBindingObserver`. The same physical pad can
be reassigned between
satellites without touching the per-slot deadzone configuration:
deadzones are per-device, not per-event.

## Bluetooth lifecycle

Android's `BluetoothHidDevice` profile only allows **one registered
app per process**. The `source/bluetooth/` package squeezes the
multi-slot UI through that constraint without leaking framework
state.

```
BluetoothHidSession (one per process)
  └── AndroidHidProxyClient
        └── BluetoothHidDevice profile proxy
              └── one host at a time

BluetoothGamepadRegistry
  └── projects the single session onto a per-connection-id slot view
```

Key invariants:

- **Tear-down on every restart.** Every transition out of a
  registered state must call `unregisterAndRelease` before
  re-acquiring the proxy. The original "background → return →
  reconnect is dead" bug came from skipping this on restart.
- **Released proxies are ignored.** Callbacks arriving from a proxy
  that's already been released don't drive state changes; the
  session FSM gates on the current proxy identity.
- **Permissions can be revoked between sessions.** `BLUETOOTH_CONNECT`
  can be denied between auto-reconnect runs on API 31+, surfacing
  as `SecurityException`. The session routes that through its events
  channel as a clean `Failed` state instead of throwing.
- **Re-keying.** Discovery starts a session under a transient id
  (`bt-pending-<n>`) because the host MAC is unknown until it
  connects. On the first `BluetoothSessionState.Connected` the
  registry swaps the transient id for `bt:<MAC>`, persists the host
  through `ConnectionStore.rememberBt`, and drops the transient
  entry. The UI sees a single stable row.
- **Stale markers.** `BluetoothBondMonitor` reports `KEY_MISSING` or
  unexpected `BOND_NONE` for remembered MACs; the registry surfaces
  these as a `Stale` lift on `ConnectionCoordinator`. `KEY_MISSING` is the
  more specific signal: if both arrive for the same host, the
  registry promotes `BOND_REMOVED` to `KEY_MISSING` so the user
  copy reads *"Re-pair X"* instead of the weaker *"X was unpaired"*.

## Rumble path

Rumble flows the opposite direction to the input hot path:

```
satellite                                  dish-android
  │                                              │
  ├─ MSG_RUMBLE (encrypted UDP) ────────────────►├─ the session's receive thread (native)
                                                 │   ├─ decrypt + parse
                                                 │   └─ JNI → RumbleBridge.dispatchRumble
                                                 │         └─ RumbleRouter → actuator
                                                 │               └─ Direct pad: post to its
                                                 │                  output worker → USB OUT
```

Each session has a native receive thread (`SessionNative.startReceive`,
`runReceiveLoop` in `receive_path.cpp`), attached to the JVM once and
raised to the input threads' priority. It owns the socket's receive side
until `closeSocket`, which wakes it and joins it before the descriptor is
closed. The feedback upcalls are synchronous on that thread, so nothing
they reach may block: speaker audio goes onto a lock-free ring for the
audio dispatch thread, and a Direct pad's writes onto its output worker.

`RumbleRouter` routes each `MSG_RUMBLE` to the device that owns the
targeted slot instead of always buzzing the phone: the on-screen pad drives
the phone vibrator, a framework gamepad drives its own `InputDevice`
vibrator, and a claimed USB-direct pad gets a device-specific report written
to its USB OUT endpoint. The (session `handle`, `ctrlIdx`) pair resolves
through `FeedbackRoutes`: every bound pair's target, slot id and light-bar
source, built once from `SatelliteConnection.slots` and rebuilt on the first
lookup after a session, its state, its slots or its handle changes, so a
datagram's lookup scans two int arrays and allocates nothing.
`FeedbackRouter` resolves the light bar, trigger effects, player LEDs and
the mic lamp the same way. Routing is strict: a pad with no usable actuator
stays silent rather than buzzing the phone. Slot-kind routing,
magnitude/duration mapping, the USB report layouts, and the satellite
feature requests are in [`rumble.md`](rumble.md).

A Direct pad's OUT endpoint belongs to its output worker (`usb_output.h`),
started at attach and stopped at detach before the fd closes. Feedback
(`UsbDirectNative.sendUsbRumble` and the rest) only posts the newest value
of its kind to the pad's mailbox and wakes the worker, which writes it
(`usbparsers::runMergedRumble` and friends, 100 ms timeout); the Xbox One
poller queues its GIP acks there too instead of writing them before it
decodes. So no thread that hands the pad feedback, the receive thread and
the poller included, ever waits on a USB transfer.

A Bluetooth LE Steam Controller's worker is the same worker over a
different `OutputDevice` (`BleOutput`): each write goes up through
`SteamBleBridge` to the pad's GATT client, which blocks until the
controller answers, as a USB control transfer blocks.

A pad that forgets a write unless the host repeats it is refreshed by the
same worker: the Steam Controller (2026) turns lizard mode back on from a
firmware watchdog and stops its motors about 50 ms after the last rumble.
After every pass the worker asks its device when it next owes a write
(`OutputDevice::refresh`, `usbparsers::refreshDue`) and sleeps no longer than
that, so the poller never runs a refresh; every other pad's worker sleeps
until something is posted. A receiver slot's connect and leave are posted
to the worker the same way: the arriving controller's re-init, and for the
one that left a stop to its rumble and a pause of its refreshes.

Pure rumble helpers (`rumbleMagnitudeTo255`, `rumbleSafeDurationMs`,
`resolveSlotId`, `classifyTarget`) are covered by
`RumbleBridgeHelpersTest.kt` and `RumbleRouterTest.kt`, the route snapshot
by `FeedbackRoutesTest.kt`, and the output worker by `usb_output_test.cpp`.

## Host-testable C++ split

`app/src/main/cpp/` is split so the parts of the JNI that the JVM
can't reach are still unit-testable from a host build:

- `gamepad_input.{cpp,h}`: pure gamepad-input processing. Owns
  per-device button/axis state, the keycode → XUSB bit mapping, and
  the send-on-change gate. No Android, JNI, or sodium headers: it
  builds against `app/src/test/cpp/` with googletest.
- `wire_encoders.h`: pure byte-layout encoders for `MSG_MOTION`,
  `MSG_BATTERY`, `MSG_TOUCHPAD`, `MSG_LIGHTBAR`, the protocol 4 tail of
  `MSG_GAMEPAD_DATA` (the extended-buttons word, `EXT_BUTTON_*`, behind the
  13-byte report on a session settled at 4), and the controller-audio
  frames (`MSG_MIC_AUDIO` / `MSG_SPEAKER_AUDIO` / `MSG_MIC_LED`), plus the
  datagram ceilings the send path sizes its buffers from. Same host-build
  rule; the wire layout is type-checked against the contract
  (`satellite/docs/contract.md`).
- `audio_jitter.h`: the 2-frame reorder window for one direction of one
  controller's audio stream. Dependency-free (std only, no codec) and a
  deliberate mirror of satellite's `core/audio/audio_jitter.h`, because both
  ends of a stream have to agree on what counts as lost and what counts as
  late.
- `audio_codec.{cpp,h}`: the libopus wrapper, pinned to the two wire stream
  formats. Not header-only (it needs `<opus.h>`), but still host-buildable:
  `audio_codec_test` links the same pinned libopus the app does.
- `bridge_connection_ids.h`: the bridge thread's Java string per bound
  connection id, made on a bind's first report (which names its bind by a
  connection number) and released once the bind is gone. JNI-free (the refs
  are a template parameter), so `bridge_connection_ids_test` proves the
  one-string-per-bind rule with a fake JVM.
- `mpmc_ring.h`, `worker_wake.h`, `bridge_queue.{cpp,h}` and
  `speaker_queue.{cpp,h}`: the hand-offs to the two JVM-attached dispatch
  threads. A bounded lock-free ring of fixed-size items (Bluetooth and
  Moonlight reports, drop-oldest; mic-mute edges, never dropped; speaker and
  haptic Opus packets, drop-oldest) and a wake that costs a producer one load
  while its worker is busy and a semaphore post only when it sleeps.
- `session_table.{cpp,h}`, `slot_table.{cpp,h}`, `send_path.{cpp,h}` and
  `receive_path.{cpp,h}`: the native hot path, JNI-free. The fixed session
  table (eight entries) and its sockets, keys and send gates; the fixed slot
  table (sixteen pads), with every pad's state, its slot binding and the
  send-on-change latch; framing, sealing and `sendto` under the gate; opening
  and dispatching what the satellite sends back. What leaves through Kotlin goes
  through a sink the JNI layer implements (`BridgeSink` for Bluetooth and
  Moonlight slots, `FeedbackSink` for rumble, LEDs and audio), and the
  socket calls through `udp_socket.h`, so the host tests drive them on a
  loopback socket (`send_path_test` holds them to the bytes pinned in
  `wire_vectors.h`).
- `usb_device_table.h` and `usb_output.{cpp,h}`: the claimed USB pads' fixed
  table (their counters, and whether a receiver slot's controller is there,
  read without a lock) and each pad's output worker,
  which owns its OUT endpoint: per-kind latest-value mailboxes whose values
  name the pad they were posted for, a ring for GIP acks, a timed wake for a
  device that owes refreshes, and a fake device in `usb_output_test` standing
  in for USBDEVFS.
- `tracked_mutex.h`: every hot-path mutex is a named `TrackedMutex` and every
  thread that takes one runs in a `ThreadRole`. In the app they are a
  `std::mutex` and nothing; in the host build's `DISH_LOCK_STATS` variant they
  count each lock's acquisitions, waits and holds per role, which
  `lock_laws_test` holds to lists that only shrink and `bench_send_path_lockstats`
  reports (`tools/bench/README.md`, "Host bench").
- `screen_wire.h`, `media_crypto`, `replay_window.h`, `gf256`, `shard_rebuild`,
  `frame_store`, `lane_receiver`, `sound_decoder`, `playback_buffer.h`: the media
  lane without a socket or a clock of its own, held to the contract's vectors.
  `media_receiver`, `picture_thread`, `sound_thread` and `screen_viewer` add the
  threads and run on Linux against a PC on loopback (`screen_host.h`), with
  stand-ins only for the platform's decoder and its sound (`codec_decoder`,
  `aaudio_output`), which an instrumented test runs for real.
- `screen_jni.cpp`: `ScreenNative`'s exports, as thin as the next file.
- `satellite_jni.cpp`: the Android-only glue. Argument marshalling, the
  Kotlin upcalls, the JVM attach of the bridge and speaker-audio dispatch
  threads that make them, the GameActivity filters and the JNI registration. This file does
  **not** ship pure helpers: anything testable belongs in one of the files
  above.

The split is the reason `gamepad_input.h` mirrors Android keycodes
as integer constants instead of including `<android/keycodes.h>`:
the constants must compile on host, and the values match Android's
stable input ABI.

## Compose UI architecture and frame-pacing contract

Dish's interactive UI shell (Home, Controllers, Connections, Settings,
detail screens, and modal sheets) runs in Jetpack Compose, while native
Canvas play surfaces (`GamepadTouchView`, `TouchpadSurfaceView`,
`ScrollStripView`, `HoldButtonView`) and `MainActivity`'s `GameActivity`
input plumbing remain Views. Smooth 60/120 Hz scrolling and instant tab
switching are enforced by construction across seven invariants rather
than left to manual profiling.

### Screen ownership

[The four places](../DESIGN.md#four-places-and-their-controls-d-88)
use separate binding and controller card mappers. Home (D-89) reuses the
controller and PC row renderers. It selects unbound physical controllers
from the registry, retaining disconnecting entries for their existing
grace period. It ranks known connections by live registered slots, with
ready and idle destinations ahead of saved offline ones. A full online
destination drops out of Home but remains in Connections. These projections
preserve inventory order for ties and never reorder the other tabs.

The shell keeps the binding draft and its leave guard when Controller
settings opens on top.
Only binding changes need Apply. Controller settings write directly to
their own stores. `LightBarEnabledStore` carries the controller's choice
between Standard and Direct slots, and `PadSkinPreferenceStore` holds
the optional on-screen style override.

`ConnectionsComposer` keeps two lists on each Satellite summary.
`boundSlotIds` follows the binding store, so a controller waiting for a
slot can still be edited or retried. `registeredSlotIds` includes only
those bindings whose virtual pads Satellite has confirmed. The PC status,
slot counts and session bar use this second list. A retry can change
registration while the link and the binding stay the same.

### Upstream telemetry decoupling (`O(visible)` rule)

Live ticking telemetry MUST NEVER enter structural `StateFlow` models
(`MainViewModel.structuralUiState`, `ConnectionsUiState`) or
`PhysicalGamepadRegistry.Device`. Every high-frequency or periodic signal
lives in its own store or deadline field and is subscribed to only by
visible leaf composables:

- `source/usb/PollRateStore.kt`: holds live measured Direct-USB poll
  rates per synthetic device id, quantised to 5 Hz (`RATE_STEP_HZ`) with
  3 Hz hysteresis (`POLL_RATE_HYSTERESIS_HZ`) and `hasSubscribers` gating
  so `PollRateSampler` performs zero sampling when unobserved.
  `PhysicalGamepadRegistry.Device.pollRateHz` stores only the attach-time
  nominal descriptor rate and is never mutated by `PollRateSampler`.
- `source/inputrate/InputRateStore.kt`: exposes `uiRates`, which strips
  `SlotInputRates.lastInputAtMs` and deduplicates emissions so steady
  500 ms ticks never wake UI observers.
- `composer/HostTelemetryStore.kt`: decouples per-host RTT, peer slot
  occupancy, and retry deadlines from structural connection lists behind
  `SharingStarted.WhileSubscribed(5_000L)` off `Main`
  (`Dispatchers.Default`); periodic 1 Hz RTT polling runs only while at
  least one Satellite or Moonlight session is live.
- `source/store/BatteryStatusStore.kt`: streams physical pad battery
  samples independently of `MainViewModel.structuralUiState`.
- **Deadline timestamps over ViewModel tickers**: expiring flows carry a
  monotonic or wall deadline (`expiresAtElapsedMs`,
  `discoverableUntilElapsedMs`, `retryAtMs`) so countdowns tick locally
  inside a tiny leaf composable rather than invalidating screen state at
  1 Hz.

All live streams are collected strictly inside `O(visible)` leaf
composables in `ui/screens/ShellTelemetryLeaves.kt`
(`ControllerBatteryLeaf`, `ControllerRateLeaf`, `PcStatusTelemetryLeaf`,
`PcSessionTelemetryLeaf`, `DirectPollRateLeaf`, plus slot-scoped
`collectSlotDetailStoreSnapshot`) via `collectAsStateWithLifecycle()`.
Scrolling a populated list or receiving live telemetry ticks triggers
zero outer-card or list-level recompositions.

### Lean `compose.foundation` hot-list kit

Hot repeating list cards and controls in `ui/kit/` are built directly on
`androidx.compose.foundation` primitives matching Material 3 visual,
shape, focus, and 48 dp touch-target specifications rather than wrapping
heavy Material 3 components inside `LazyColumn` items:

- **Single-node cards and zero-coroutine controls**: `DishCard`,
  `DishControllerCard`, `DishPcCard`, `DishEmptyCard`,
  `DishPrimaryButton` / `DishTonalButton` / `DishSecondaryButton` /
  `DishTextButton` (via `DishButtonBase` in `DishButtons.kt`),
  `DishWrapRow`, `DishSegmentedChoice`, `DishSelectableRadioRow` (with
  Canvas-native `DishRadioIndicator`), `DishSlotMeter`, `DishText`,
  `DishIcon`, `DishIconButton`, and `DishStatusMark` / `DishStatusDot` /
  `DishRadioIndicator` (`DishStatusMarks.kt`) avoid Material 3's
  `Surface`, `Button`/`FilledTonalButton`/`OutlinedButton`/`TextButton`,
  `FlowRow`, `RadioButton`, and `SegmentedButton`/`FilterChip`. That
  eliminates idle `ButtonElevation`/`RadioButton`/`SegmentedButton`
  animation coroutines per card, `TextStyle.merge` and
  `LocalTextStyle`/`LocalContentColor` allocations (`DishText` wraps
  `BasicText` with a structural `ColorProducer`), `FlowRow` multi-pass
  `FlowLayoutOverflowState`/`MutableIntSet` allocations (single-pass
  `DishWrapRow` `Layout` and single-pass intrinsic-width
  `DishSegmentedChoice`), and double `.clip()` layers (`DishCard` draws
  fill, trouble band, and border in one `drawWithCache` pass and clips
  at most once when interactive or banded). `DishTwoPaneListDetailScaffold`
  (`ui/kit/DishListDetailScaffold.kt`) is likewise pure
  `compose.foundation` (no `material3-adaptive` dependencies), preserving
  LTR/RTL book-foldable vertical hinge avoidance (`LocalDishHingeBounds`),
  clamped deduplicated `360 dp`/`380 dp`/`50%` split anchors, a centered
  `48 dp × 48 dp` RTL-aware draggable split handle (`DishPaneDragHandle`),
  and layout-phase 0-recomposition drags.
  Material 3 remains strictly on low-frequency sheets, dialogs, tooltips,
  text fields, switches, sliders, and pull-to-refresh indicators.
- **Layer-isolated indeterminate motion**: `DishSpinner` (rotating via
  `Modifier.graphicsLayer { rotationZ = ... }`) and
  `DishLinearIndeterminateBar` (wrapped in its own
  `Modifier.graphicsLayer {}`) confine 60–120 Hz scan/busy invalidations
  to a small `RenderNode` so parent cards and `LazyColumn`s never redraw
  (honouring `LocalDishReduceMotion`).
- **Zero-coroutine pointer input**: `Modifier.dishSecondaryClick`
  (`DishSecondaryClickNode`, implementing `PointerInputModifierNode` on
  `PointerEventPass.Main`) handles mouse right-click with zero idle
  coroutines and updates callbacks in place; `dishLongPressOnly` likewise
  launches a timeout job only while pressed. `PointerEventPass.Initial`
  and un-remembered callback/lambda keys in `pointerInput(...)` are
  forbidden in `ui/kit/`.
- **Lazy on-demand card context menus**: `DishCardContextMenu` (wrapping
  Material 3 `DropdownMenu`) is guarded behind `if (menuItems != null)`
  at call sites and `if (!expanded || items.isEmpty()) return` internally,
  and `onResolveMenuItems` runs only when the user long-presses or
  right-clicks — composing 0 popup nodes at rest.
- **24 dp intrinsic controller vectors**: `res/drawable/ic_ctrl_*.xml`
  declare `android:width="24dp"` and `android:height="24dp"` over their
  `64 × 64` viewport so hot controller cards do not allocate oversized
  vector raster caches.

### Zero-resize scrolling and retained tab host

- **Pinned page titles** (D-90). Populated Home and the Connections
  list pane use `DishPinnedPageTitle` outside the list. Home measures
  the localized Add action in the space after DISH. The Connections
  scan label shares the heading row in short windows when both fit.
  When a GitHub update is available, `dishCompactUpdateFits` measures
  the heading at the user's text scale and reserves space for the
  update, dismissal and any page action. In tight widths the notice
  scrolls with the inventory, keeping the pinned row short.
  The bar and Bluetooth sheet status stay above their own results and
  expose the label and indeterminate state together. Native pull
  feedback follows manual refresh only.
- **Zero-resize collapsing top bar**: `DishMediumTopAppBarContainer`
  (`ui/kit/DishTopAppBar.kt`) renders a constant `64 dp`
  `DishPinnedMediumTopBar` above `Box(Modifier.weight(1f))`, paired with
  a `48 dp` `DishCollapsingExpandedTitle` as Item 0 on
  empty Home, Controllers and Settings. Surface tint, bottom hairline,
  and title cross-fade read `LazyListState` strictly inside `drawBehind` and `graphicsLayer`, so
  scroll frames trigger 0 recompositions, 0 `LazyColumn` viewport
  constraint resizes, and 0 nested-scroll conflicts with `pullToRefresh`
  on `Home` and `Connections`. `dishUsesMediumTopAppBar` gates the bar
  off in `CompactHeight` (`< 480 dp`).
- **Overlaid detail top bar**: `DishOverlayDetailTopAppBarContainer`
  (`ControllerDetailScreen`, `PcDetailScreen`, `ButtonRemapScreen`)
  supplies constant `64 dp` `topBarPadding` to a fixed-height scrollable
  body while sliding the overlaid bar strictly inside
  `Modifier.graphicsLayer { translationY = ... }` in `CompactHeight`
  (`DishOverlayTopBarState`).
- **Retained, lifecycle-paused tab host**: `DishRetainedTabHost`
  (`ui/screens/DishRetainedTabHost.kt`) instantiates each of the 4
  `DishPlace` tabs lazily on first visit, preserves its slot subtree and
  `LazyColumn` reuse pool inside `rememberSaveableStateHolder()`, clamps
  each inactive tab's synthetic `TabLifecycleOwner` (`LifecycleOwner`) to
  `Lifecycle.State.CREATED` so all `collectAsStateWithLifecycle()`
  collectors pause automatically while hidden, cross-fades active vs
  outgoing tabs strictly in `graphicsLayer { alpha = ... }`, and skips
  `measure()` and `place()` completely for settled inactive tabs
  (`RetainedTabMeasurePolicy`).
- **GPU-only single-pane transitions**: single-pane list/detail pushes
  use `AnimatedContent` with expressive springs (`dishContentTransform`
  in `ui/kit/DishTransitions.kt`) without wrapping scrolling `LazyColumn`s
  in an always-on `SharedTransitionLayout` `LookaheadScope`.
- **Single-pass chrome, layout-phase dock clearance, and sheet bounds**:
  `DishChromeMeasurePolicy` (`ui/screens/DishNavChrome.kt`) measures
  `bottomNav`, `floatingDock`, `content`, `toastHost`, and
  `WindowInsets.ime` in one `MeasureScope` pass (zero
  `BoxWithConstraints`, zero `Scaffold`, zero `onSizeChanged` feedback
  loop, and zero full-screen background repaint over `Theme.Dish`'s
  `windowBackground`). Measuring `floatingDock` before `content` and
  exposing its height through a stable `DishBottomChromeClearance`
  (`LocalDishBottomChromeClearance`, read strictly inside
  `DishBottomClearedPaddingValues.calculateBottomPadding()` via
  `rememberDishClearedContentPadding` and `Modifier.dishBottomChromePadding()`)
  gives `LazyColumn`s and footers exact clearance on Frame 1 with **0
  recompositions** when the dock appears, resizes, or dismisses.
  `Modifier.dishBoundedSheetHeight()`
  (`ui/kit/DishAdaptiveLayout.kt`) reads `WindowInsets` (`statusBars`,
  `navigationBars`, `displayCutout`, `ime`) strictly inside
  `LayoutModifierNode.measure`, keeping modal bottom sheet IME animations
  at 0 recompositions.

### Cold startup deferral, TTFD, and lazy Firebase initialization

- **Two-stage startup (`AppStartup.kt`, `StartupModule.kt`, `DishApplication.kt`)**:
  `DishApplication.onCreate()` executes only Frame-1-critical initializers
  synchronously (`ProcessDefaultsInitializer`, `StreamingCoreInitializer`,
  `SessionObserversInitializer`, `HardwareInputInitializer`,
  `InputLifecycleObserversInitializer`, `BluetoothObserversInitializer`,
  `NativeBridgesInitializer`, `BackgroundLifecycleInitializer`). Non-frame-1
  initializers (`SatelliteMetadataInitializer`, `AudioEnginesInitializer`,
  `DiagnosticsAndDatabaseInitializer`, `SystemEcosystemInitializer`) are
  multibound under `@DeferredStartup` behind Dagger `Provider<Set<...>>` so
  none of their singletons are constructed or started before Frame 1 draws.
  `DeferredStartupGate` runs them once per process strictly after Frame 1
  completes: `DishApplication.onCreate()` registers a one-shot
  `FirstActivityLifecycleTracker` (`ActivityLifecycleCallbacks`) and a
  `500 ms` headless fallback timer (for service/widget/tile/broadcast
  starts with no Activity). As soon as any Activity starts, the tracker
  suppresses the headless timer and arms a `2.5 s` activity safety
  fallback (for redirected/non-dashboard Activities).
- **Accurate TTFD (`MainActivity.kt`)**: `MainActivity.onFirstComposeFrame()`
  releases the SplashScreen hold and attaches a one-shot `FirstDrawObserver`
  (`ViewTreeObserver.OnDrawListener`); strictly after Frame 1 finishes
  drawing, `onPostFirstDraw()` invokes `reportFullyDrawn()` once per launch
  (catching `SecurityException` on API 24–28 managed/OEM devices) and
  notifies `DishApplication.onFirstFrameDrawn()`, which registers a
  post-first-frame `IdleHandler` so `@DeferredStartup` initializers run
  strictly in post-startup after ART startup completion.
- **Single-pass `ControllerDb` loading (`ControllerDbRepository.kt`,
  `ControllerDbUpdater.kt`)**: `ControllerDbUpdater.start()` runs off `Main`
  (`Dispatchers.IO`) inside deferred startup; `cachedIfNewerThan(bundledVersion)`
  inspects only the small `manifest.json` first and skips SHA-256 hashing and
  361 KB `controllers.json` decoding when a cached copy is no newer than the
  bundled asset, and `install()` publishes the already-parsed
  `DownloadedControllerDb` directly without re-reading from disk.
- **Zero-cost opted-out Firebase (`AndroidManifest.xml`,
  `CrashReportingController.kt`)**: `FirebaseInitProvider` is removed via
  `tools:node="remove"` alongside `firebase_crashlytics_collection_enabled=false`,
  so opted-out cold launches (default) incur zero `FirebaseApp` or Crashlytics
  NDK startup work. When the user opts in, `CrashReportingController` lazily
  calls `FirebaseApp.initializeApp(context)` off the Main thread before
  enabling collection. Opt-in per-ABI sideload APKs can be built with
  `-Pdish.abiSplit=true` (keeping universal APK builds unchanged by default).

### Strong-skipping stability discipline

- `ui/kit/DishStableTypes.kt` provides zero-overhead `@Immutable` inline
  wrappers (`DishList`, `DishMap`, `DishSegmentOptions`,
  `DishHingeBounds`) and `@Stable` `DishSuspendCallback` so collection
  and suspend-callback parameters are proven stable by the Compose
  compiler without runtime boxing.
- `app/compose_compiler_config.conf` declares genuinely immutable
  non-Compose domain types (`core.model.*`, Moonlight/protocol value
  types, preference/input-rate/telemetry models) and collected Flow
  handles (`StateFlow<_>`, `SharedFlow<_>`, `Flow<_>`) as stable; mutable
  classes and Android mutable structs (such as `Posture`, which holds
  mutable `android.graphics.Rect` bounds and is mapped to immutable
  `DishHingeBounds` at collection time) are never listed there.
- `DishTheme.colors` and `DishTone.foreground()` / `DishTone.fill()` are
  `@ReadOnlyComposable` (with plain `DishTone.foreground(colors)` /
  `DishTone.fill(colors)` overloads for hot call sites that already hold
  `colors`), avoiding composable group overhead.

### ART AOT and Baseline Profiles

Because Jetpack Compose ships unbundled inside the app DEX rather than in
Android's boot image, uncompiled Compose methods pay heavy JIT and
interpreter stalls during cold start, first fling, tab switches, and
sheet inflation. Release builds bundle compiled ART profiles
(`assets/dexopt/baseline.prof` plus `startup-prof.txt` with
`dexLayoutOptimization = true`) sourced from
`app/src/main/generated/baselineProfiles/baseline-prof.txt`.

To exercise populated controller/PC cards without shipping fixture code
in production APKs, `bench/BenchFixtureSeeder.kt` binds
`@ActiveBenchFixture` via Dagger `@BindsOptionalOf`:

- `debug`, `benchmark`, `nonMinifiedRelease`, and `benchmarkRelease`
  compile `app/src/benchFixtures/java` (`ActiveBenchFixtureSeeder`),
  seeding deterministic `startup`, `realistic`, and `stress` (plus live
  telemetry tick) dashboards driven by `:baselineprofile`'s
  `BaselineProfileGenerator` and `ScrollPerformanceBenchmark`.
- `release` omits `src/benchFixtures/java` completely and resolves to the
  1-line `NoOpBenchFixtureSeeder`.

On Google Play installs, Play delivers the compiled `.dm` profile
alongside the APK so Launch #1 runs AOT-compiled (`speed-profile`). On
sideloaded installs (GitHub APK, Amazon APK, or `adb install`), Launch #1
runs at `status=verify` while `androidx.profileinstaller` stages
`assets/dexopt/baseline.prof` for ART's background dexopt (`bg-dexopt`)
to compile the hot paths to `status=speed-profile`.

### Deterministic enforcement gates

Permanent automated gates prevent architectural drift and Compose performance
regressions without relying on flaky wall-clock thresholds:

1. **`ComposePerformanceRulesTest`** (`app/src/test/.../architecture/`,
   included in `:app:checkArchitecture`): static token scanner over all
   production Kotlin enforcing 9 rules — (1) no raw `collectAsState(`
   (use `collectAsStateWithLifecycle`), (2) no `BoxWithConstraints` in
   `ui/kit/`, `ui/screens/`, or any `Lazy*`/`item`/`items`/`itemsIndexed`/
   `stickyHeader` block in `ui/`, (3) no unguarded `DropdownMenu(` in
   `ui/kit/` or `ui/screens/`, or unguarded `DishCardContextMenu(`
   anywhere in `ui/`, (4) no `PointerEventPass.Initial` (qualified or
   static-imported) or un-remembered callback/lambda/function-reference
   keys in `pointerInput(...)` in `ui/kit/` or `ui/screens/`, (5) no
   `MediumTopAppBar` / `LargeTopAppBar` anywhere in `ui/kit/` or
   `ui/screens/`, (6) no `FlowRow`, `DishResponsiveRow`, or Material 3
   `Surface` / `*Card` / `*Button` / `RadioButton` / `*SegmentedButton*` /
   `*ProgressIndicator` in `DishCards.kt` or `DishCard` (block or
   expression body), (7) no `setSustainedPerformanceMode` /
   `useSustainedPerformance = true` (expression or block getter) /
   `setSustainedPerformance(true)` outside play overlays (and
   `BaseGamepadHostActivity` defaults `useSustainedPerformance` to
   `false`), (8) Rule `N11`: no `removeAllViews()` anywhere in `ui/`,
   and (9) Rule `N8`: no hidden-overlay `StateFlow` collections before an
   early visibility `return`.
2. **Layer purification, shape, and seam gates** (`app/src/test/.../architecture/`,
   included in `:app:checkArchitecture`):
   - `LayerPurificationRulesTest` (`N1`, `N2`, `N9`, `N10`): zero upward
     imports or `android.*` / `R` leakage in `core/`, zero `android.*` /
     `androidx.*` / `R` imports in `composer/` (Android actuators live in
     `runtime/`), zero `source.*` / `repository.*` imports in `@Composable`
     files, and zero hardcoded `Dispatchers.IO` / `Dispatchers.Default` /
     `Dispatchers.Main` in production sources outside DI / tests.
   - `PackageBoundaryRulesTest` (`N3`), `UiDisciplineRulesTest` (`N4`),
     `SingletonRulesTest` (`N5`): prevent ViewModels/coordinators from
     holding `Activity` references, forbid multiple modal `ComposeView`
     roots per Activity, and keep `@Singleton` ownership scoped cleanly.
   - `CodeShapeRulesTest` (`N6`, `N7`): zero non-`@Inject` `lateinit var`
     across production sources, `<= 450` code-line cap outside the
     shrinking legacy ratchet, and `<= 3` files per non-framework
     extension-function receiver type.
   - `UnitTestSeamRulesTest` (`N12`): forbids new or refactored unit tests
     from constructing `mockk<ScreenController|ConnectionCoordinator|
     SatelliteConnectionManager|MoonlightConnectionManager>(relaxed = true)`
     outside the shrinking pre-Round-4 allowlist.
3. **`BaselineProfileFreshnessTest`** (`app/src/test/.../architecture/`,
   included in `:app:checkArchitecture`): reflects over compiled bytecode
   to verify BOTH `app/src/main/generated/baselineProfiles/baseline-prof.txt`
   and `startup-prof.txt` — valid HRF `[HSP]+L` prefixes on every method
   rule, exact JVM descriptors for all 37 required hot composables,
   containers, and telemetry leaves in `baseline-prof.txt` and all 9 core
   cold-startup symbols in `startup-prof.txt`, zero stale non-synthetic
   `Lcom/tinkernorth/dish/ui/...` method or class-only rules, zero
   bench-only `ActiveBenchFixtureSeeder` entries (also filtered out via
   `baselineProfile { filter { exclude("com.tinkernorth.dish.bench.**") } }`
   in `app/build.gradle.kts`), and zero `SetupInputActivity` cold-startup
   leaks.
4. **`:app:verifyComposeMetrics`** (`VerifyComposeMetricsTask` in
   `app/build.gradle.kts`, run in CI and `scripts/ci-local.sh` with
   `-Pdish.composeMetrics=true -Pkotlin.incremental=false`): parses
   Compose compiler reports (`app-composables.csv`, `app-composables.txt`,
   `app-classes.txt`, `app-composables.log`) to guarantee every
   restartable composable across `ui.kit`, `ui.screens`, `ui.connections`,
   `ui.main`, `ui.settings`, `ui.setup`, and `ui.theme` is skippable
   (`>= 150` completeness floor on both CSV and parameter reports), zero
   non-stable parameters or Compose UI classes (`ui.kit`/`ui.screens`/
   `ui.theme`, `>= 80` class floor) outside the explicit DI/framework
   allowlist, and **literal 0** applier-inference diagnostics.
5. **`ComposePerformanceBudgetTest`** (`app/src/androidTest/.../ui/`, run
   in CI's `instrumented` job): deterministic integer recomposition-count
   and unmerged semantics-node assertions using `Composer.setTracer`
   proving 10-controller + 10-PC telemetry-tick isolation (`0`
   `DishControllerCard` / `DishPcCard` recompositions) and single-card
   structural edit isolation (`1` mutated `DishControllerCard`, `0`
   sibling controller or PC cards), Settings isolation (editing device
   name triggers `0` recompositions on `SettingsAppearanceCard`,
   `SettingsPowerLeaveCard`, or `DishSegmentedChoice`), closed-card
   budgets (`0` `onResolveMenuItems` calls, `0` popup nodes, `<= 25`
   unmerged semantics nodes per card), 100-card `HomeScreen`
   virtualization (`< 250` total unmerged nodes), `DishRetainedTabHost`
   hidden-tab `Lifecycle.State.CREATED` clamping with `0` hidden
   recompositions, and `DishMediumTopAppBarContainer` `0`-recomposition
   scroll ticks.

### Diagnostics and secondary screen discipline

- **Shared off-Main diagnostics pipeline**: `DiagnosticsSources`
  (`ui/diagnostics/DiagnosticsSources.kt`) pulses every sub-source from
  one shared 1 Hz `telemetryTicks` `SharedFlow`
  (`SharingStarted.WhileSubscribed`) and builds `world` off `Main` via
  `.flowOn(computeDispatcher)` (`Dispatchers.Default`), avoiding
  `5 + N + M` independent timer coroutines and main-thread snapshot
  churn.
- **Zero view-inflation storms**: `ui/` updates rows in place or renders
  dynamic lists in Compose with zero `removeAllViews()` calls anywhere in
  `ui/` (enforced by `ComposePerformanceRulesTest` rule 8 / `N11`).
- **Boost-clock preservation**: `window.setSustainedPerformanceMode(true)`
  is allowed only on full-screen play overlays (`BaseInputOverlayActivity`,
  `GamepadOverlayActivity`, `TouchpadOverlayActivity`,
  `MouseOverlayActivity`, dispatched via `GamepadActivityHost`);
  `BaseGamepadHostActivity` defaults `useSustainedPerformance` to `false`
  so scrollable UI screens keep full SoC CPU/GPU boost clocks.
- **PiP shell hiding**: while the `239:100` Picture-in-Picture
  `overlay_stream_tile` is active, `StreamTileController`
  (`ui/common/StreamTileController.kt`) sets `composeMainShell` to
  `View.INVISIBLE` so the main Compose shell does not paint behind the
  shrunk tile.

## Activities and navigation

Dish uses per-Activity navigation, wired through a single
`androidx.navigation` graph at `res/navigation/nav_graph.xml`. All
destinations are `<activity>` nodes; `ActivityNavigator` translates
each `navigate(actionId)` call into `startActivity(Intent)` with the
action's arguments applied as extras (argument names map 1:1).

`DishNavigator` (`ui/common/`) is a thin typed wrapper so every
navigation site is a compile-time check rather than a runtime
"extra missing" branch:

```kotlin
nav.toGamepad(connectionId = cid, skin = GamepadSkin.DualSense)
nav.toTouchpad(connectionId = cid, slotId = slotId)
nav.toPlaySurface(connectionId = cid, initialLayer = PlayLayer.GAMEPAD)
```

The input overlays (`GamepadOverlayActivity`, `TouchpadOverlayActivity`,
`MouseOverlayActivity`, and `PlaySurfaceActivity`) intentionally bypass
the activity-transition scaffolding and the edge-to-edge inset wiring:
they prioritise zero-latency display and own their own immersive-mode
setup through `BaseInputOverlayActivity`.

### Playing a PC's apps, screen, and sound (D-91)

- **Pure card & pill reducers** (`composer/PlayCardModels.kt`,
  `PlayCardStatusResolver.kt`, `PlayCardTiles.kt`, `PlayCardFacts.kt`,
  `PlayAutoBind.kt`, `PlayPillState.kt`): map `PcScreen` + `HostFeatureSet`
  + connection state to Home Play cards (`DishPlayCard` / `DishPlayTile` in
  `ui/kit/`), PC detail `Screen and sound` (`PcDetailScreenAndSoundSection`),
  and Play pill states. Launch, multi-stream join, Wake-on-LAN, local
  ending state, and modal sheets are split across `PlayLaunchCoordinator`,
  `MultiStreamJoinCoordinator`, `WakeOnLanCoordinator`, `LocalEndingStore`,
  and `PlaySheetsViewModel`.
- **Play surface** (`ui/main/PlaySurfaceActivity.kt`,
  `PlaySurfaceViewModel.kt`, `PlaySurfaceOverlayHost.kt`,
  `PlaySurfaceInputBridge.kt`, `PlaySurfaceCommandBarBinder.kt`): renders the
  PC's video on an aspect-fitted `SurfaceView` over `#000000`
  (`dish_picture_ground`), keeps the three passive XML views
  (`playTelemetryHud`, `playSummonHandle`, `playStatusBanner`) outside the
  single modal `PlaySurfaceOverlayHost` (`ComposeView`) so gameplay stays at
  0 Compose nodes and 0 overlay touch interception even when the Telemetry
  HUD is visible, requests the picture's frame rate when the display matches
  it (else highest refresh rate), disables OLED dim over picture while
  lapsing display-sleep hold after 10 minutes of a still picture, switches
  zero-latency touch layers live without restarting video, and stops the
  picture and its attached sound on Back or leaving Dish.
- **Background PC sound** (`runtime/SoundAloneCoordinator.kt`,
  `runtime/SoundMediaSession.kt`, `runtime/SoundNotification.kt`,
  `runtime/ScreenSoundFocus.kt`, `runtime/StreamingService.kt`): runs in
  `StreamingService` under `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` with its
  own channel (`dish.sound`), separate notification (`SOUND_NOTIFICATION_ID`,
  never altering the controllers' notification; every notification's id is in
  `source/notification/NotificationIds.kt`, no number there twice; the bare id
  is the service's own, which Android posts and cancels late, so what Dish
  posts itself carries `POSTED_SOUND_TAG` too), platform `MediaSession`
  (`PC sound` / `Dish`), audio focus handling (transient local mute,
  permanent/noisy stop with `audio: "none"`), and `Leaving Dish`
  independence.

Overlay input is event-driven; the shared resend loop exists only to
heal a lost edge frame (button-up, finger-up, stick-to-neutral) over
plain UDP. Pacing is `hotpath/overlay/ResendPacer.kt`: a changed state is
re-sent 3 scheduler ticks in a row (50 ms apart), then the stream
idles at a 1 Hz keepalive. There is no constant-rate re-send.
