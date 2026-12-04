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
  bench/                    the hot-path latency bench's one controller
  composer/                 pure derivations from one or more sources
  core/                     input mapping, JNI bindings, models, net helpers,
                            the controller database (controllerdb/) and the
                            write verdict (diagnostics/)
  di/                       Hilt modules
  hotpath/                  per-event code that must not allocate or block
  repository/               SharedPreferences-backed CRUD
  source/                   stateful wrappers (sensors, sockets, BT, stores)
  ui/                       Activities, adapters, custom views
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
  datagram is framed on the stack, then sealed and sent holding the
  session's send gate (a compare-and-swap, yielded on), which keeps the
  counters in order on the wire; a close or a re-key takes the same
  gate, so neither ever overlaps a send under the old socket or key.
- `IP_TOS = 0xB8` (DSCP EF) and `MSG_DONTWAIT` stay set on every
  send.

Anything that wants to ride the hot path lives in `hotpath/` (e.g.
`BluetoothGamepadBridge`, `RumbleRouter`); code outside that
package is forbidden from making JNI calls from the input thread
besides `sendReport`.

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

The session table lives in `satellite_jni.cpp` under
`g_sessions: std::unordered_map<int, std::shared_ptr<Session>>` with
its own mutex; the hot-path lookup is `getSession(handle)` returning
a shared pointer, after which the lock is released.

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
- `satellite_jni.cpp`: the Android-only glue. Argument marshalling, the
  Kotlin upcalls, the JVM attach of the bridge and speaker-audio dispatch
  threads that make them, the GameActivity filters and the JNI registration. This file does
  **not** ship pure helpers: anything testable belongs in one of the files
  above.

The split is the reason `gamepad_input.h` mirrors Android keycodes
as integer constants instead of including `<android/keycodes.h>`:
the constants must compile on host, and the values match Android's
stable input ABI.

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
nav.toGamepad(connectionId = cid, usePsLayout = true)
nav.toTouchpad(connectionId = cid, slotId = slotId)
```

The input overlays (`GamepadOverlayActivity`, `TouchpadOverlayActivity`)
intentionally bypass the activity-transition scaffolding and the
edge-to-edge inset wiring: they prioritise zero-latency display and
own their own immersive-mode setup through `BaseInputOverlayActivity`.

Overlay input is event-driven; the shared resend loop exists only to
heal a lost edge frame (button-up, finger-up, stick-to-neutral) over
plain UDP. Pacing is `ui/common/ResendPacer`: a changed state is
re-sent 3 scheduler ticks in a row (50 ms apart), then the stream
idles at a 1 Hz keepalive. There is no constant-rate re-send.
