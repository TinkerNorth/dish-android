# Changelog

What's new in each version of Dish, in plain language. Newest first.

Some updates need the matching version of the free Satellite app on your
computer. Those lines say "update Satellite too".

The version number comes from the git tag, `X.Y.Z` with no prefix, and nothing
else: `release.yml` derives versionName and versionCode (`X*10000 + Y*100 + Z`)
from it. `version-consistency.yml` fails a pull request whose newest heading
below lacks its Play release notes in every locale, and `release.yml` fails the
tag build when the tag and the newest heading disagree.

Cross-repo coordination: a change to the wire protocol or the pairing flow that
needs a matching update in `satellite` or in another Dish client (`dish-ios`,
`dish-mac`, `dish-windows`, `dish-linux`) is marked `[wire-coordinated]`. The
clients are tagged in the order the fleet's release procedure lists, not in
lockstep, and do not share a version number.

---

## [Unreleased]

### Added

- **HDR10 screen viewing, Host pipeline details, and per-stage telemetry.**
  Dish now advertises 10-bit HDR10 display and HEVC Main10 hardware decoder
  capabilities to Satellite, configures `AMediaCodec` and the play window for
  BT.2020 PQ output with clean mid-stream SDR/HDR10 reconfiguration, parses
  additive Protocol 6 per-stage timing and cursor headers lock-free into a
  canonical 14-field telemetry snapshot, and shows a read-only *Host pipeline*
  summary (with a calm note when the PC uses software encoding) in
  *Connections › PC › Screen and sound* across phones, tablets, and TVs.
  Update Satellite too. `[wire-coordinated]`
- **Watch and play your PC's screen on Google TV, Android TV, and Amazon
  Fire TV.** Dish now opens directly on Home on televisions with a D-pad
  three-place drawer (*Home*, *Connections*, and *Settings*), horizontal
  16:9 app lanes, a remote-friendly 4-digit PIN picker for pairing, a
  full-screen play surface with low-latency display mode and a focusable
  Play pill menu, and an on-screen QR code and web address whenever an
  external link is opened so Dish never launches a TV browser. Leaving
  Dish on a TV stops both picture and sound with no background service or
  notification. Update Satellite too. `[wire-coordinated]`
- **Play your PC's apps, screen, and sound on phones and tablets.** Paired
  Satellite PCs that allow screen and sound now appear in a *Play* section
  at the top of Home and in a *Screen and sound* section on the PC's page
  under *Connections*. Tap an app tile to watch it on this device, send it
  to a Cast TV, or switch apps where the picture already shows; playing
  binds connected unbound physical controllers automatically (with *Undo*
  when the card stays in view). Over a picture, switch live between no
  controls, the on-screen gamepad, touchpad, or mouse without restarting
  video, check live picture figures or close an app from the Play pill, or
  take the PC's sound on its own to keep listening in the background with
  its own notification and system media control. Update Satellite too.
  `[wire-coordinated]`

### Changed

- **Home shows your bindings, available controllers and connections.**
  See what each controller sends and receives, both input rates when
  available and why a binding is paused. Tap a card to edit the binding.
  Open the gamepad or touchpad from the editor. Changes stay in a draft
  until you tap *Bind* or *Apply*.
- **Collapse session controls to icons.** Expand them to see details
  and choose which PC to control with the mouse.
- **Controllers shows your hardware and what it supports.** Choose whether
  each light bar follows the game. Open the on-screen controller to change
  its style, arrange the controls or hide its title bar.
- **Connections shows each PC's live session and slots.** Open a binding
  from the PC, bind another controller, copy an address or edit a custom
  address. Dish checks the PC's identity before moving a paired connection.

### Fixed

- **A faulty USB controller can no longer freeze Dish while it connects.**
  A controller that described its reports as impossibly long kept Dish
  busy for many seconds. Dish now ignores the part that cannot be true.
- **A Moonlight host you forget stays forgotten.** When Dish was asking
  the host about itself at that moment, the host could come back to your
  list as paired.
- **A slow PC no longer holds up a support report.** While Dish prepares the
  report it asks each connected Satellite about the connection, for two
  seconds at the most. A PC that was slow at every step could keep it
  waiting several times as long.
- **A Moonlight session keeps the phone awake for as long as it lasts.** Dish
  used to stop doing so after six hours, and with the screen off your
  controllers could stall.
- **A Moonlight session takes its notification with it when it ends.** If the
  host let go in the same moment, the notification could stay, and it could
  not be swiped away.
- **A phone set up from another phone's backup is a phone of its own.** It
  used to arrive with the first phone's identity, so a PC took the two for
  one device and pairing either ended the other's pairing. The new phone
  pairs once, and both stay paired.
- **Add a binding stays beside DISH** as soon as Home has equipment or
  bindings. When the label needs more room, use the plus button. In a
  narrow split screen, the update notice moves into the list so each
  button has room.
- **Search progress stays in view** as you scroll through Connections
  and the list of nearby Bluetooth devices.
- **The PC card counts only controllers the PC accepted.** If Satellite
  refuses a controller, its binding stays available for retry without
  taking a slot or making an idle PC appear to be streaming.
- **An idle PC no longer reports a missing controller driver.** Satellite
  closes its virtual controller bus when the last controller leaves.
  Diagnostics now shows *Idle* then. Dish still warns when Satellite
  reports a driver failure or the bus closes with controllers active.

## [2.10.0] - 2026-12-04

### Added

- **A Moonlight host on another port can be added.** Under *Add Moonlight host*,
  type the port after the address and a colon, such as `192.168.1.20:48000`;
  without one Dish asks on 47989, Sunshine's default, as before. A host found by a
  scan is asked on the port it advertises, and the HTTPS port is the one the host
  names itself, so a Sunshine whose port setting moved pairs and plays. Two hosts
  at one address on different ports are two hosts. (#266)
- **The on-screen controller can be arranged.** *Arrange controls*, in the
  on-screen controller's menu or under *Settings* → *On-screen controller*, shows
  the controls of one controller style: drag a control to move it, or tap it,
  then make it *Larger* or *Smaller* (from half to twice its own size, as far as
  the screen allows) or *Hide* it. The on-screen controller plays as arranged.
  Each style keeps its own arrangement, and *Reset this style* puts one back.
  (#225)
- **The on-screen controller's title bar can be hidden.** *Hide title bar* in its
  menu gives the controls the room the name, readouts and menu took; the *Title
  bar* switch under *Settings* → *On-screen controller* brings it back. (#225)

### Fixed

- **Forgetting a Satellite lets you pair again at its address.** When a Satellite's
  identity changes, Dish tells you to forget it and pair again, and that could fail with
  the same warning. The goodbye Dish sends the Satellite you forget, or a request already
  on its way to it, made Dish trust its old certificate again, and a pairing that had
  failed, on a wrong PIN for one, left a certificate trusted that *Forget* did not remove.
  Now nothing Dish sends after *Forget* trusts anything new, *Forget* removes what a
  failed pairing trusted, and the goodbye reaches only the Satellite you forgot: before, if
  another computer answered at that address, it got the goodbye, with the proof of your
  pairing.
- **A reinstalled Satellite's controller microphone and speaker come back.** Dish kept a
  second copy of each Satellite's certificate for one read, the one where the Satellite
  says what it offers, and *Forget* never removed it. Once Satellite was reinstalled and
  paired again, Dish refused that read without telling you, so what only that read
  reports, the controller microphone and speaker among it, was not offered for that
  computer again. The copy is gone, and Dish deletes the ones earlier versions kept.
- **On Android 10 and older, the on-screen controller keeps the whole screen.** Opening
  its connection or motion details brought the status and navigation bars back, and they
  stayed once the details closed, so the controls moved into the room the bars left. The
  touchpad and the mouse did the same. The bars now go again when the details close, and
  when the menu of the controller or of *Arrange controls* closes, so a control sits where
  you arranged it.

## [2.9.0] - 2026-12-04

### Added

- **A controller in Direct mode keeps playing when you leave Dish.** Settings has a
  new choice, *Leaving Dish*: *Background*, the default, *Floating tile*, or
  *Pause*, which is how Dish used to work. With *Background* the controller keeps
  streaming with another app in front or the screen off, and stops by itself after 15
  minutes without input. Left on screen, Dish keeps the screen on and dims it,
  as before. With *Floating tile* Dish shrinks to a small picture-in-picture
  window that shows what is streaming, and the screen stays on;
  from Android 12 it shrinks by itself when you go home. Whatever you chose, the
  streaming pill has a *Floating tile* button and a *Background* button for the time
  you leave by it, on every screen, the mouse, touchpad and on-screen controller
  screens included. A controller on Standard, a Bluetooth controller and the on-screen
  controller still need Dish on screen and pause until it is back, because Android
  delivers their input only to the app in front. Not yet measured on real phones:
  with Dish in the background or the screen off, replies from the PC (rumble) may come
  later than they do with Dish on screen.
- **Dish tells you what your controllers are doing when you leave it.** A short
  message says whether they are still streaming or paused, and the notification says
  the same for as long as it lasts, with a button for the floating tile and one to
  stop. While Dish streams in the background the notification counts the time since
  you left, and on Android 16 and newer it is a live notification: Dish's icon and
  that timer sit in the status bar, or "Waiting" while the connection is down. You
  can switch the live part off for Dish in Android's settings.
- **Dish offers its notifications the first time a controller in Direct mode plays.**
  It shows a picture of the notification you would get, with what is streaming and
  its Stop button, and lets you bring up Android's prompt or not. Say no and it tells
  you where to turn them on later: Settings has a *Notifications* card of its own,
  apart from *Leaving Dish*.
- **If background play stops by itself after 15 minutes without input, a notification
  stays to say so** until you swipe it away or open Dish.
- **If Android closes Dish while it streams in the background, Dish says so the next
  time you open it,** with the way to the battery setting where that usually decides
  it. When Android closed it to free memory it says that instead, and when you
  stopped it yourself it says nothing.
- **Dish counts what happened while it streamed in the background.** After a minute
  or more away, the main screen says once how long it streamed, how many of its
  connection checks your PC answered, and how many times the connection dropped.

### Fixed

- **Dish asks for the notification permission.** On Android 13 and newer it had never
  asked, so its streaming notification, with its Stop button, stayed hidden unless you
  had turned notifications on by hand in Android's settings. It asks once, when your
  first controller in Direct mode plays, and Settings' *Notifications* card asks again
  whenever you like.
- **Stop ends play at once and leaves nothing behind.** After Stop on the notification or the
  floating tile, its notification could stay up, or come back for a moment as "Reconnecting",
  and the summary of what happened while Dish was away could count your own Stop as a dropped
  connection. A satellite or Bluetooth link that was reconnecting, faltering or waiting to try
  again when you tapped Stop was left to come back on its own, and the floating tile was left
  saying "Reconnecting". Stop now ends play first, closes every satellite and Bluetooth link,
  and removes the notification itself. A link you stopped or disconnected no longer reads as
  reconnecting: a satellite stays closed until you connect it again or Dish restarts, and a
  Bluetooth link until Dish reconnects it, as it does when you next open Dish.
- **Reconnect works on a satellite you stopped or disconnected.** The Reconnect button on a
  controller's row, on its binding screen and on the touchpad, mouse and on-screen controller
  screens did nothing for a satellite you had stopped or disconnected, until you connected it
  again from the Connections screen. It now connects the satellite the button is about.
- **The floating tile's Stop button no longer looks like Android's close button.** It
  wore the same X, right beside Android's own, though one closes the tile and the
  other ends every stream.
- **The notification's title says what state Dish is in.** It read "Streaming" even
  while the text under it said the controllers were paused or waiting for the PC.
- **A tap on the notification brings Dish back where you left it.** From any screen
  but the main one it used to lay a second main screen over the one you were on.
- **A notification you swipe away stays away** until Dish has something new to say,
  where it used to come back at the next change.
- **Nothing is called a live microphone while Dish is off screen.** Android stops
  the microphone there, and the notification could still say "Mic live".
- **Settings notices when only the streaming notification is switched off,** not just
  when all of Dish's notifications are, and takes you to the right switch.
- **The names of Dish's notification categories follow a change of the phone's
  language.**
- **A held button is let go when a controller pauses.** A controller in Direct mode
  that was holding a button or a stick when you left Dish could stay held on the PC
  until you came back. The PC now sees it released.
- **Pulling down the notification shade no longer drops a Direct controller's
  input.** A controller in Direct mode does not need Dish's window, so it is left
  alone when the window loses focus; before, what it held was let go for a moment.
- **A link that falters for a moment no longer drops the streaming notification and
  the hold on the CPU,** which came back only when the link steadied. While a
  controller waits for its PC, the notification stays and says it is waiting. Before,
  the notification could also vanish for good right after a controller was first bound,
  until Dish was next opened.
- **The donate pill's heart rests while nobody can see it.** On older versions of
  Android it kept beating with Dish in the background, busy with a heart nobody saw.
  It rests beneath the dimmed screen too.

### Changed

- **The dimmed screen is kind to OLED screens.** When Dish dims the screen, it now
  goes black from edge to edge, the status and navigation bars included. A small
  clock and a line saying what streams where move slowly across it, so the screen
  never keeps one picture lit long enough to burn it in. How to wake it shows for
  the first seconds only. While a controller plays that pauses when you leave Dish,
  such as the on-screen controller or one on Standard, the dim also says not to
  close Dish. When every controller that plays could carry on in the background, it
  says instead that the stream is steadiest with Dish left dimmed, and may be less
  reliable in the background. Either note stays for as long as the dim lasts. A tap
  brings everything back as it was.
- **The README says where Dish for iOS is.** Its first release, 1.1.0, is an unsigned
  IPA on GitHub and is not on the App Store yet; the table of apps said "Not yet
  released". The table of supported versions in `SECURITY.md` names the releases of
  2026-12-01.

## [2.8.2] - 2026-12-01

### Fixed

- **Pairing with a Sunshine or Wolf host works on a phone whose language writes
  its own digits.** On a phone set to Arabic, Persian, Bengali, Marathi, Nepali,
  Burmese and some others, the pairing PIN was shown in that language's digits,
  and the app then worked out its side of the pairing from a PIN the host could
  never have, so pairing failed every time. The PIN is now the digits 0 to 9 on
  every phone.
- **A release reaches every store it is meant for, or none.** 2.8.0 was published
  on GitHub while its upload to Google Play had failed, so GitHub had a version
  Google Play never got, until 2.8.1. A release now finishes everything that can
  fail beforehand (the vulnerability scan, the signatures and provenance, the
  measurements, the store screenshots), then goes to the stores, and is published
  on GitHub only when the store uploads succeeded.
- **The tools that upload to Google Play are installed on every pull request.**
  The 2.8.0 upload failed because the tag was the first time anything ran that
  install. A pull request now installs the same Ruby, Bundler and fastlane the
  same way the release does, and checks that every option the release passes to
  fastlane is one that fastlane has.
- **A debug build has a fast audio codec.** Debug builds compiled Opus without
  optimisation, which is too slow for controller audio in real time; Opus said so
  in the build log. It is optimised in debug builds now, and a warning from the
  native build fails the build.

### Changed

- **Code scanning leaves out three checks that misread Kotlin.** They made up
  102 of its 105 remaining findings: one mistakes Kotlin's `and` for Java's `&`,
  one reports a variable the Kotlin compiler adds to every data class, and one
  repeats a warning the compiler already gives. What they would rightly catch
  already fails the build.
- **Code scanning reports on the app's own code only.** It was also reporting
  on code the build downloads (the Opus audio codec) and on code the build
  writes for itself, which made up 85 of the 190 findings it had open and none
  of which is ours to change. Those are filtered out before the results are
  uploaded, so what is listed is what can be fixed here.
- **Code scanning reads every build of the app again.** To get 2.8.1 out, the
  CodeQL analysis was narrowed to the GitHub build, which left the Google Play
  billing code and the Amazon build unread. It reads all three again, and it no
  longer fails on a pull request that changes no source file.
- **The code checks read all of the app's code.** The style and bug checks
  had been reading only the code every build shares and its tests, so the code
  of the GitHub, Google Play and Amazon builds alone went unchecked. They read
  all of it now, and what they then found is fixed. A new check also fails any
  number the app would write in the digits of the phone's language where it
  needs the digits 0 to 9, the mistake that broke Moonlight pairing.
- **Every gem fastlane needs is pinned by checksum.** `Gemfile.lock` names a
  SHA-256 for each one and the install refuses a gem that does not match. The
  Ruby is one exact release (3.4.13, in `.ruby-version`), Bundler is 4.1.1 and the
  setup-ruby action is 1.345.0.

## [2.8.1] - 2026-11-24

### Fixed

- **Install fastlane in GitHub Actions.** Set up Ruby and Bundler before
  fastlane runs so releasing to Google Play succeeds.

## [2.8.0] - 2026-11-23

The licence list in Settings is correct again, the audio codec and the encryption library are
current, and every release is built, checked and signed in a way anyone can verify.

### Fixed

- **A Switch Pro Controller on USB Direct no longer gets claimed and then sends nothing.**
  On phones whose system had already set the controller up (seen on a Pixel 8
  with Android 17), Dish's start sequence silenced it. Dish now looks at what the
  controller sends: one that is already streaming is left alone, and one that
  stays silent is started step by step, the way Linux's driver does it.
- **Settings, Licenses lists what the app really contains.** The list had stopped
  updating when the app grew its three builds, so it still named older versions
  of several libraries and left out Google Play Billing. It is regenerated from
  the libraries each build ships, and a pull request that changes one without
  regenerating the list now fails.
- **The Google Play listing no longer says Satellite runs on macOS.** It runs on
  Windows and Linux; on macOS it is a stub that creates no controllers.

### Changed

- **Newer building blocks.** The audio codec (Opus 1.6.1) and the encryption
  library (libsodium 1.0.22) are updated, along with Android Gradle Plugin
  9.5.2 and the Android lifecycle libraries 2.11.1.
- **A README for people who want to use Dish.** It starts with where to get
  it (Google Play, or the APK from GitHub), how to get a controller working on
  your PC, what the app does, what it needs, and what leaves your device; the
  build instructions moved to the end. It also says what is known about the
  signing keys of the Google Play build and the GitHub APK, and that the Amazon
  Appstore build is not published.
- **The Play and Amazon builds are now built and checked on every pull request**
  (unsigned), including the check that the release build keeps every method the
  native code calls, so a problem that only showed at release time shows
  earlier.
- **The native code is held to clang-tidy.** Every source of the native layer now passes clang-tidy
  23.1.4 with the fleet's checks, run on every pull request. The byte-level assembly in the wire
  codecs, the USB report decoders and the HID reader takes no signed operand any more, and the
  tests pin it at the values a wrong shift or sign extension gets wrong. Nothing a user can see
  changed.

### Added

- **The dependencies the app ships are pinned and scanned.** Their exact versions
  are committed in `app/gradle.lockfile`, a vulnerability scanner reads that
  file on every pull request, and a pull request that changes a dependency
  without updating it fails.
- **Releases are signed one file at a time with cosign 3.** Each file in a
  release has its own `<file>.sigstore.json` instead of a `.sig` and a `.crt`,
  and the signing identity is the shared `_release_harden.yml` at the tag;
  `SECURITY.md` has both forms of the check, the new one and the one for
  releases up to 2.7.0. Each release also carries `dish-android-components.spdx.json`, a bill of
  materials of every library in the app (its Gradle lockfile) and the two C libraries it builds in,
  with versions and licences, which the vulnerability scan reads.

## [2.7.0] - 2026-11-23

A controller list that can update itself, diagnostics at every level, and a
way to report a problem to support with both ends of the connection in the
file.

### Added

- **Dish checks for newer controller support.** The controllers Dish
  recognises now come from one controller database, shared by every Dish app
  and published at dish.tinkernorth.com. The app ships a copy and, about ten
  seconds after launch and then every six hours while it runs, asks the
  website whether a newer one exists; only then does it download it, and it
  uses the download only once every file matches the sizes and checksums the
  website published. A controller a newer database adds is recognised at its
  next plug-in without an app update. Settings has *Check for controller
  updates automatically*, on by default, and *Check now*; with the switch off
  nothing is requested. The Google Play and Amazon Appstore builds make this
  check too, and still never check GitHub for app updates. The privacy
  policy says what the request carries and what the website sees.
- **Diagnostics shows what Dish knows about each controller.** A
  controller's Diagnostics card names its record in the database, the name it
  goes by there, whether it was verified on hardware (an unconfirmed one
  reads "Layout guessed"), any known issue for that controller on your phone,
  and, for a Direct controller, anything its USB description does not match
  in the record, such as a missing output endpoint.
- **Diagnostics shows the controller database.** A *Controller database*
  section names the version built into the app, the version in use and
  whether it is built in or downloaded, and when the last check ran and how
  it ended.
- **Last write.** For a controller in Direct mode, Diagnostics and the
  binding inspector show the last output Dish wrote to it: which report, by
  which route, and whether the controller took it ("report 02 · bulk OUT 0x03
  · OK, 12 ms ago", or the error it gave). A controller with no way to take
  output says so.
- **"Did it work?"** When each test in the controller inspector ends (rumble,
  trigger rumble, light bar, player lights, adaptive triggers, mic lamp, test
  tone, haptics, microphone, and the stick drift and range tests), Dish asks
  whether it worked and shows the last answer. Each answer is kept for the
  run with the time its test ended.
- **The inspector tests the haptics.** A DualSense whose own audio endpoint
  the phone reaches at full width has *Haptics* beside its controller sound:
  the same two-note test tone, played on the haptic actuators instead of the
  speaker.
- **A test leaves the controller as the game had it.** When the light bar,
  player lights, adaptive trigger and mic lamp tests end, they put back what
  the game last set instead of turning the light or the effect off; one the
  game never set goes back off. While a test runs, the game's changes to that
  light or effect wait and are the ones put back, and everything else keeps
  following the game. Leaving the screen mid-test puts it back too.
- **Report a problem, or ask a question.** The Diagnostics page has *Report
  a problem* and *Ask a question*, one screen in two starting categories. You
  pick what it is about (controller not recognised, no rumble or feedback,
  connection or latency, audio, something else, a question), say what
  happened, and pick the controller it concerns. The screen lists in plain
  words what the file will hold, shows the file itself with *Preview file*,
  and *Continue in mail app* hands it to your own mail app addressed to
  support@tinkernorth.com, your words first in the message and the subject
  "Dish support:" with the category in your language. Nothing is sent until
  you press Send. Hosts appear as "Host 1", "Host 2"; the file never holds
  pairing keys, fingerprints, IP addresses, Wi-Fi names or the names of your
  computers.
- **The file sees both ends of the connection.** For each connection it
  holds the app's own view of the session (each controller slot, the type
  asked for and the type the computer plugged, the last heartbeat answer,
  round-trip times, and how many of each message went each way) and, from a
  Satellite 2.3.0 or later, what Satellite says about the same session;
  from an older Satellite, what the app last read of it; from a Moonlight
  host, the version and state it reports. Update Satellite too for its side.
- **Every controller path, in and out.** Each controller in the file says
  how the phone reads it (Direct, standard, Bluetooth, or the on-screen pad),
  how many reports came in and the last one, and for each output (rumble,
  trigger rumble, light bar, player lights, trigger effects, mic lamp) how
  many arrived, the last value and where it went, with the speaker and
  haptics outputs' state. The phone's battery, temperature, power saving,
  Wi-Fi band, signal and speed (never the network's name) and USB host
  support ride along.
- **Capture this controller.** A Direct controller's Diagnostics card has
  *Capture*, which keeps its USB descriptors, its HID report descriptor and
  twenty input reports at rest; it rides your next report when you pick that
  controller, so support can add a controller nobody on the team owns.
- **The file names the radio and the driver.** A controller paired over both
  Bluetooth radios now says which one it is on (read from the service list
  your phone cached when it paired, nothing scanned), and each Satellite
  controller slot names the driver backing it, as the computer reported it.
- **A report waits two seconds for a host, not four.** Connecting to a
  Satellite for its snapshot and reading its answer now share one two-second
  limit.

### Changed

- **The mic lamp test lasts two seconds.** *On* and *Pulse* light or pulse
  the lamp for two seconds and then give it back to the game, so the lamp's
  row in the inspector no longer has an *Off* button.
- **The two PowerA FUSION controllers (24C6:551A and 24C6:561A) are read as
  Xbox One controllers, and no longer start in Direct mode on their own.**
  The app's controller list named each of them twice, once as an Xbox 360
  controller and once as an Xbox One one, and only the Xbox 360 entry was
  ever used. The shared controller database keeps them as the Xbox One
  controllers the Linux kernel and SDL say they are, marked as not yet
  confirmed on hardware, so Direct mode is theirs only if you pick it. Nobody
  has confirmed either way on a real controller yet; if yours misbehaves,
  Report a problem on the Diagnostics page tells us.
- **The privacy policy names the inspector's microphone test.** The test,
  which is older than this release, opens the microphone for up to eight
  seconds when you start it and asks for the microphone permission if the
  app does not have it yet. It shows a level meter only: what it hears is
  not recorded, kept or sent. The policy said the permission is asked for
  only from a controller's Microphone switch; it now names both places.

### Fixed

- **What the computer sends back reaches your controller in the store and
  GitHub builds.** Since 2.4.0 the builds on Google Play, the Amazon
  Appstore and GitHub left out parts of the app that the controller code
  calls, so these never worked there (they did in builds made from the
  source): the light bar, player LEDs, adaptive triggers and mic lamp a
  Satellite game sets; a game's controller sound to the controller's speaker
  and its HD haptics to a DualSense; a DualSense's own mute button; and a controller in Direct mode or
  on Bluetooth reaching a Moonlight host (Sunshine, Apollo, Wolf), its buttons,
  motion and touchpad. Since 2.6.0, a Steam Controller paired over Bluetooth
  never took what Dish wrote to it: its settings, its rumble and its trackpad
  setup. All of them work now, and a build missing any of them can no longer
  be published. Rumble and the Bluetooth gamepad mode were never affected.
- **The mic lamp tests appear only where the lamp can light.** The inspector
  offered *On* and *Pulse* on any controller with a microphone, including
  ones whose lamp Dish cannot reach, and hid them on a DualSense in Direct
  mode with no microphone. They now appear on a controller in Direct mode
  whose reports carry the lamp, the DualSense, whatever its microphone.
- **Every test gets its "Did it work?".** Two tests run together on
  different outputs, such as the light bar and the player lights, each ask
  in turn, in the order they ended, instead of the second replacing the
  first. A controller unplugged before you answer takes its questions with
  it.
- **A controller plugged in when Dish starts uses a downloaded database.**
  One that only the downloaded controller list knows was classified before
  that list loaded, and stayed in standard mode until it was plugged in
  again; it now takes the mode the list gives it as soon as the list loads.
- **A downloaded database that no longer reads is downloaded again.** One
  damaged on the phone made the next check answer *Up to date* while Dish ran
  on its built-in list; the check now fetches it again. A check that fails
  in an unexpected way says *The download did not check out* and the next
  one still runs.
- **The report never leaves you without a way to send it.** When your mail
  app cannot take the file, *Continue in mail app* opens the whole share
  sheet instead of an empty one.
- **The report's file names no computer.** Dish's own log lines, which ride
  in the file, no longer carry a computer's name, its unique id or its
  certificate's fingerprint, even for a computer you no longer use.

## [2.6.1] - 2026-11-19

### Fixed

- **A controller's microphone, speaker and haptics are promised to the
  computer only when the phone will carry them.** The app told Satellite it
  would play a DualSense's haptics as audio whenever the controller's sound
  output had four channels and Controller sound was on, and the same for the
  speaker and the microphone, but it opened the player, or the microphone,
  only once Satellite had also said it carries that direction, and never for
  an output the phone refused to open. Satellite trusts the promise: for the
  haptics lane it sends the game's haptics as audio instead of turning them
  into rumble, so in that gap a game's haptics went silent while every screen
  said all was well. The promise now follows the same rule as the player: the
  controller's output, the emulated controller type, Satellite's own switch as
  the app last read it, the Controller sound switch, and an output the phone
  actually opened. An output the phone cannot open takes its lane off the
  promise until the controller is plugged in again or the app comes back to
  the foreground, and Satellite turns the haptics into rumble meanwhile.
  Satellite's switches reach a connected phone at its next session, as they
  did for the card's pills before.

## [2.6.0] - 2026-11-15

Steam Controllers over Bluetooth, a trackpad pick for each, and extra buttons
for the controllers that have them.

### Added

- **A Steam Controller paired over Bluetooth is a controller.** Pair a Steam
  Controller, the 2015 model or the 2026 one, with your phone in Android's
  Bluetooth settings and Dish takes it over as it does on a cable or through
  its receiver: out of its keyboard-and-mouse mode, as a Direct controller with
  its own card, its trackpad pick and its back buttons. Motion works on both;
  rumble on the 2026 model (the 2015 model has none on any connection). Dish
  cannot read the controller's own battery over Bluetooth, so the computer is
  told the phone's. When the controller sleeps or Bluetooth goes off its card
  goes away, and it comes back when the controller wakes. On Android 12 and
  later this needs the Bluetooth permission; without it Dish says so and the
  connections screen asks for it. Not tried on a real Steam Controller yet.
- **Steam Controller trackpads, your pick per controller.** A Steam Controller
  in Direct mode now has a Trackpads row on its configure screen: Right stick
  (the 2015 model's usual role for its right trackpad), Touchpad (both pads on
  the emulated controller's touch surface, left half and right half), Mouse
  (the right pad moves the pointer, the left pad scrolls, right pad click is the
  left button and left pad click the right button) or Off. The 2015 model starts
  on Right stick and the 2026 model on Touchpad where the emulated controller
  has one, else Off; Mouse is always your choice. Whichever you pick, a trackpad
  or its click lands in exactly one place, never on the stick and the touch
  surface at once. Not tried on a real Steam Controller yet.
- **A controller's extra buttons reach the computer.** On a Satellite that
  speaks protocol 4 (update Satellite too), a Steam Controller in Direct mode
  sends its back buttons: the 2015 model's two grips, its trigger clicks and a
  click on its left trackpad while a finger rests on it; the 2026 model's four
  back paddles, its "..." button, its trackpad and trigger clicks and its
  stick and grip touches. A DualSense Edge sends its two back buttons and two
  Fn buttons, and a Switch Pro Controller its Capture button. What the
  computer makes of them is up to the controller type Dish emulates there,
  which the next updates extend. Not tried on a real Steam Controller or
  DualSense Edge yet.
- **The controller inspector shows a controller's extra buttons.** Its live
  input now names a back paddle, the Misc 1 button (a Switch Pro Controller's
  Capture, the new Steam Controller's "..."), a trackpad or trigger click and a
  stick or grip touch as you press them, next to the usual buttons. With a
  Steam Controller's trackpads set to Mouse, its right click and scroll wheel
  show under the touchpad. Before, the inspector showed only the buttons an
  Xbox controller has.
- **DualSense Edge as a controller type.** A Satellite that offers it (update
  Satellite too) can be asked to plug in a DualSense Edge: a DualSense whose
  two back buttons and two Fn buttons are the extra buttons a controller sends
  on protocol 4, so a Steam Controller's back buttons or a real Edge's reach the
  game. It sits last in the list and Dish never picks it on its own.
- **Room on the wire for a controller's extra buttons.** `[wire-coordinated]`
  Protocol 4. Dish now speaks Satellite protocol 4: on a connection that
  settled on it, every controller report carries a second word for the buttons
  an Xbox pad does not have (back paddles, the Steam Controller's "..." button,
  trackpad and trigger clicks, the capacitive touches), and a controller that
  sources them says so in its capabilities. This update adds the word and the
  claim; the controllers that fill it follow. Update Satellite too: an older
  Satellite keeps working at protocol 3 and sees exactly what it saw before.
- **The new Steam Controller (2026) can be tried in Direct mode.** On its
  cable, or on its Puck or other wireless adapter, it can now be switched to
  Direct: Dish turns off the controller's own keyboard-and-mouse mode and
  sends the computer its sticks, triggers, buttons, motion and battery, and
  plays the game's rumble on it. This follows SDL's support for the
  controller and has not been tried on one yet, so Dish never picks Direct
  for it on its own. Switched back to Standard, it is a keyboard and mouse
  again within a few seconds. Bluetooth is not supported.
- **A Steam Controller wireless adapter serves every controller paired to
  it.** In Direct mode, the original Steam Controller's dongle and the new
  controller's Puck and other adapter used to reach only the first of their
  four controller slots. Dish now listens on all four: each controller that
  is switched on shows up as a controller of its own, with its own card and
  its own binding, within half a second; one that is switched off leaves,
  and comes back to the same card and binding when it is switched on again.
  Direct stays one choice for the whole adapter. Two adapters of the same
  model plugged in together each get their own slots. This follows SDL and the
  Linux driver and has not been tried on an adapter yet.

### Changed

- **Your computer is told the lower of the controller's battery and the
  phone's, for every controller.** A controller on a USB cable that reports
  its own charge, such as a DualShock 4, DualSense or Switch Pro, used to send
  only the phone's battery to Satellite and Moonlight, whatever the controller
  said. It now counts the same as a Bluetooth one: the computer hears
  whichever of the two is lower, so its warning is about whichever runs out
  first. A controller with no battery still sends the phone's, the on-screen
  pad still sends the phone's, and the controller card still shows the
  controller's own charge.
- **The privacy policy describes the battery rule, the trackpad pick and
  Steam Controllers on Bluetooth.** It now says that your phone's battery level
  and charging state go, in a controller's battery report, only to the
  computer that controller is bound to; that each Steam Controller's trackpad
  pick is kept on your phone; and that to find a Steam Controller paired over
  Bluetooth, Dish checks the names of the devices paired with your phone,
  keeps nothing about the others, and connects only to the controller.

### Fixed

- **The controller inspector names Start, Back and Guide in your language.**
  Its Pressed line showed those three buttons in English whatever language
  Dish was in, next to the extra buttons in your own. They now follow the
  app's language too; the d-pad arrows and the letter buttons (A, B, X, Y,
  LB, RB, LS, RS) read the same in every language, as before.
- **Two controllers of the same model each work in Direct mode.** Two
  DualSense pads on USB cables, two Steam Controller receivers or two of the
  new Steam Controller's adapters used to share one entry in Dish: only one of
  them was read, and unplugging either one stopped the one being read. Each now
  gets its own Direct claim and its own slots, unplugging one leaves the other
  running, and one that cannot switch to Direct leaves the other on it. Direct
  or Standard is still one choice for the model. Not tried with two identical
  controllers yet.
- **The 8BitDo Ultimate 2 Wireless works in X-input mode.** With its switch on
  X-input, many phones never saw it at all: their Android is older than the
  Linux driver that knows this controller. Dish now recognises it and reads it
  in Direct mode on its own, the way it already reads the Ultimate 2C.
- **The Rumble pill on a controller's card no longer says "on" when its rumble
  switch is off.** It now dims, the way the Motion pill does, while the switch
  is off.
- **The new Steam Controller's wireless adapters are read from the right
  part.** On the Puck and the other adapter, Dish now uses only the parts of
  the adapter that SDL and Steam read controllers from, instead of the first
  one that looked like a controller. This follows SDL and Steam and has not
  been tried on an adapter yet.
- **A Switch Pro Controller on a USB cable gets the wake-up it streams after.**
  Dish used to send the pad a handshake and then the command that keeps it
  reporting, and the pad answered the handshake and stayed silent unless the
  phone's own Nintendo driver had already woken it before Dish took over. Dish
  now sends what Linux and SDL send: the handshake, the switch to the pad's
  faster link speed, the handshake again and then the keep-reporting command.
  The 8BitDo adapters and the Nintendo 64 controller for Switch Online, which
  share the wake-up, get the same. That the pad needs the faster-link step was
  shown on a Pro Controller over macOS; the new wake-up has not yet been run on
  an Android device.
- **A Switch Pro Controller on a USB cable sends its motion.** Dish woke the
  pad but never switched its motion sensors on, so every motion reading it
  sent for the pad was zero unless the phone's own Nintendo driver had
  switched them on first. Dish now sends the switch-on Linux and SDL send,
  right after the wake-up. That the pad needs it, and that its accelerometer
  then reads gravity at rest, was shown on a Pro Controller over macOS; the
  step has not yet been run on an Android device.
- **The new Steam Controller's battery report is accepted at the length SDL
  accepts.** The controller's own battery message is 15 bytes; Dish asked for
  17, so a message of SDL's length would have been thrown away and the
  controller's charge never shown or sent. This follows SDL and has not been
  tried on a controller yet.
- **The new Steam Controller's motion is sent once per reading.** The
  controller stamps each motion reading with its own clock, and a report can
  carry a reading the last one already did. Dish now sends a reading to the
  computer only when that stamp has moved, as SDL does, instead of once per
  report. This follows SDL and has not been tried on a controller yet.

## [2.5.0] - 2026-11-02

Steadier input when several controllers, the on-screen pad and voice chat are
in use at once.

### Added

- **Every release on GitHub now carries a measurement of the input path.** Two
  files, `measurements-<version>.md` and `.json`, show how long Dish's input
  code takes to send each controller report, timed on GitHub's build machines
  rather than on a phone, and confirm that no controller, on-screen pad or
  incoming message waits on a lock. A release that fails that check is not
  published on GitHub.

### Changed

- **Controller input no longer waits its turn behind other controllers.** A
  press from a USB controller, a Bluetooth one or the on-screen pad used to
  queue for a moment behind whatever another controller or the microphone was
  sending. Each now goes straight out, in order, without waiting on the others.
- **Rumble and lights on a USB controller no longer hold up what your computer
  sends next.** Each USB controller now has a helper of its own that writes
  its rumble, light bar and LEDs, so a slow USB write never delays the next
  message from Satellite, and a newer rumble or color simply replaces one that
  has not been written yet.
- **Messages from Satellite are received on a dedicated, high-priority
  thread**, the same priority the controllers' own input already had.

## [2.4.1] - 2026-10-25

Controllers that Android also reads as a keyboard, and a Diagnostics list of
the input devices Dish leaves alone.

### Fixed

- **A controller that Android also reads as a full keyboard now shows up in
  Dish.** Some pads carry a keyboard alongside their buttons and sticks, and
  Android can then call the whole device an alphabetic keyboard. Dish used to
  leave every such device alone, so the pad never appeared and never reached
  the computer. It now goes by the gamepad and joystick inputs alone.

### Added

- **Diagnostics lists the input devices Dish does not treat as controllers**,
  under the controllers, with what Android reports for each one: its inputs,
  keyboard type, hardware ID and raw source bits. A pad in a mode Dish
  cannot read shows up there with the reason instead of nowhere.

## [2.4.0] - 2026-10-25

The Nintendo 64 controller for Switch Online, Dish on the 32-bit Fire tablets
with a build for the Amazon Appstore, the Guide button and the Xbox Elite
Series 2 and 8BitDo controllers on both paths, and fixes for Moonlight hosts,
controller settings and audio.

### Added

- **The Nintendo 64 controller for Switch Online works with Dish.** Over a
  USB-C cable, direct mode wakes it the way it wakes the Switch Pro
  Controller, with rumble, battery and player lights. Over Bluetooth, the
  buttons land in the right places on phones with and without Nintendo's
  kernel driver. On the computer, A and B stay A and B, Z and ZR are the
  triggers, L and R the shoulders, Start is Start, Home is the guide button,
  Capture is Back, and the four C buttons move the right stick, which is
  where N64 emulators look for them.
- **The native library now ships for 32-bit ARM**, so Dish installs on
  devices with no 64-bit side at all, such as the Amazon Fire HD 8 (2018 and
  2020), Fire 7 (2019) and Fire HD 10 (2019). Before, Google Play did not
  offer Dish on them and the GitHub APK refused to install.
- **The release now also builds an APK for the Amazon Appstore.** It is the
  same app, it leaves updates to the Appstore instead of checking GitHub, and
  it asks for no tips: no donate button, banner or Settings card.

### Fixed

- **Adding a Bluetooth PC on Android 11 and older lists your paired devices
  and offers a button that opens Bluetooth settings for a new one.** Those
  Android versions report nearby devices only to an app with the location
  permission, which Dish does not ask for, so the scan in the picker could
  never find anything.
- **The screen shown when Dish's native library cannot load no longer tells
  you to reinstall from the Play Store**, which was wrong for every build
  installed from somewhere else. It now says to reinstall Dish from where you
  got it.
- **A Moonlight host's rumble or motion request that overtakes an earlier
  packet is no longer lost.** It now waits for the packet it overtook, the way
  ENet's own clients do, instead of being dropped with it. The link also
  refuses a host answer meant for another connection, ignores stale packets
  from an earlier session on the same port, resends on ENet's own schedule,
  ends a session with the termination type Wolf's control protocol names while
  still reading the older one, and sends the keepalive in the form captured
  from a real client.
- **DualSense HD haptics play again.** The host's word that it carries the
  haptics lane was dropped on the way into the app and reset by every catalog
  read, so the lane was never opened and the host, told the pad plays haptics,
  never sent rumble in its place either. The lane now rides the same merge as
  the mic and the speaker and survives a catalog write.
- **The mic-mute bit stays off the Moonlight wire.** A DualSense claimed in
  Direct mode sets bit 0x0800 on every muted frame; a Moonlight host has no
  button there. The frame mask and the advertised buttons now leave it out.
- **The onboarding help says crash reports are on by default and can be turned
  off**, which is what the switch does; it said "opt-in".
- **A controller setting changed while the previous change was still on its
  way reaches the satellite as your final choice.** Dish sends a satellite its
  session and controller changes one at a time, re-reads what you chose once
  each answer lands, and records what the satellite acknowledged rather than
  what the app wanted at the time, so a toggle flipped and flipped back no
  longer leaves the satellite on the first choice while the app shows the
  second. Reconnecting right after a disconnect also waits for the old session
  to close first, since a satellite keeps its connection id across sessions.
- **Controller audio stays off once you leave the app.** Audio that finished
  setting up after Dish had stopped could start a microphone capture or open a
  speaker output anyway; a stopped engine now ignores it, and a microphone that
  restarts waits for its previous capture to end, so no stale samples are sent.
- **The Guide button reaches the PC from a controller on the Standard path.** It
  was never forwarded; it arrives as Guide on a satellite and Home on a
  Moonlight host.
- **An Xbox controller Android has no key layout for drives the right stick and
  the triggers correctly on the Standard path.** The Elite Series 2 over USB,
  among others, puts its triggers on the axes Android calls Z and RZ, which
  rest at their minimum, so the right stick sat pinned up-left and the triggers
  read empty. On a Microsoft pad that reports no trigger axis of its own, Dish
  now reads those two axes as the triggers and RX and RY as the right stick.
- **An Xbox One or Elite Series 2 controller's Guide button no longer sticks on
  Direct.** The pad retransmits that report until it is acknowledged; Dish now
  answers it the way the kernel driver does.
- **8BitDo pads in D-input mode send Heart as Guide, and L and R drive one
  trigger each.** On the Standard path the pad's analog trigger echoes, which
  are swapped over USB, are left alone and the digital L and R drive the
  triggers. On Direct the M30 and both 8BitDo USB wireless adapters are known
  models whose buttons decode in 8BitDo's order: Z and C are the shoulders,
  Select is Back and Start is Start.
- **The PlayStation Classic controller decodes on Direct**, with its d-pad read
  as a d-pad rather than a stick.
- **A Sony or Switch controller identity that sends nothing is not claimed
  Direct.** Those families report whether or not anything moved, so a quiet pad
  with their identity is an adapter in another mode; it stays on the Standard
  path instead of in a Direct slot that streams nothing. The Switch Pro
  handshake also goes out as the full 64-byte packets the 8BitDo USB Wireless
  Adapter 2 needs.
- **The known-controller table no longer lists the Elite Series 2's Bluetooth
  identities as USB models**, and the 8BitDo FC30 Pro, N30 Pro and the SN30
  Pro's Bluetooth identity, none of which speaks XInput, no longer claim a
  quiet pad as a dead Xbox 360 controller.

### Changed

- **Diagnostics names the two new per-controller quirks**, 8BitDo D-input and
  Xbox triggers on Z/RZ, beside the existing ones.

## [2.3.2] - 2026-10-13

Two fixes from crash reports: Moonlight hosts on some devices, and a freeze when a
controller changes.

### Fixed

- **Moonlight hosts answer again on devices where Dish crashed the moment it
  checked its pairing** (seen on the Shield TV and the Retroid Pocket 4 Pro).
  The client certificate now goes to the TLS handshake directly instead of
  through a keystore that could not hold its key.
- **A controller being plugged in, woken or changed no longer freezes the
  app.** Dish asked Android about the controller on the thread that draws the
  screen, and on one phone the answer took long enough to trigger "Dish isn't
  responding". Those lookups now run on their own thread.

## [2.3.1] - 2026-10-12

A new app icon.

### Changed

- **The dish faces its signal.** The dish glyph aimed up and to the left while
  the signal arcs sat at the upper right. The reflector now points at the
  signal in every state glyph and in the app mark, so the launcher icon, the
  themed icon, the notification icon and the Play listing's icon read the
  same way.
- Updated libraries under the hood.

## [2.3.0] - 2026-10-04

Controller fixes, mostly for the DualSense, and a smoother Moonlight setup.

### Added

- **Your controller stays paired to its Moonlight host.** Restart the app or
  reconnect and it picks up where it left off.
- **Diagnostics now says why a controller's mic or speaker is off**, so you can
  see at a glance whether it is Android, the host or the cable.

### Changed

- **If a game disappears from your Moonlight host, Dish tells you** instead of
  quietly launching whatever is first in the list.

### Fixed

- **DualSense and DualShock 4 mics work over USB on Android 10 to 15.** Dish
  was looking for the controller's audio under the wrong name. The speaker
  stays off on Android 14 and newer: Android hides it on purpose, so a
  plugged-in controller never takes over your tablet's sound.
- **DualSense rumble in USB Direct mode.** Dish now asks the controller for
  rumble the way the official drivers do, and uses the newer rumble mode on
  recent firmware.
- **Moonlight pairing is cleaner.** Cancel really cancels, Back cancels too,
  turning your phone mid-pairing no longer breaks it, and a host found twice
  is one host, not two.
- **Light bars behave on Standard and Bluetooth controllers.** They come back
  after Dish was in the background and never borrow another controller's
  colour. Update Satellite too.
- **Rumble off means trigger rumble off too**, and a Direct controller's
  trigger motors stop when the host stops asking.
- Smaller things: pairing keys live in Android's secure keystore, a saved host
  keeps its trust after an update, and input stays smooth on a busy phone.

## [2.2.0] - 2026-09-21

### Added

- **The GitHub build tells you about new releases.** The APK from our
  releases page had no way to learn that a newer Dish existed. It now asks
  GitHub for the newest release while the app is on screen (about 15 seconds
  after opening, at most once an hour, then every four hours) and, when
  there is one, shows a notice on the main screen and a row in Settings that
  open the release page in your browser. Skip a version you do not want, or
  switch the check off in Settings; off means no request at all. The request
  carries nothing about you, and the Play build never makes it, because Play
  updates it. This is the same update check Dish for Windows and Linux run.
- **DualSense haptics on a USB DualSense.** Games like 007 First Light and
  God of War drive the DualSense's vibration as audio into its actuators and
  never touch the motors, so a controller streamed through Satellite stayed
  still in them. With a DualSense on USB whose sound output the phone opens at
  four channels, the app now plays that vibration straight into the
  controller, exactly as the game intended; for any other controller, or the
  on-screen pad, Satellite turns it into ordinary rumble instead. It rides the
  "Controller sound" switch and the host's own haptics switch, and shows as a
  Haptics row where it applies. Update Satellite too. The app now speaks
  protocol 3; older Satellites keep working as before.
- **The touchpad works without Direct.** A DualShock 4 or DualSense on
  Bluetooth, or on USB in Standard mode, used to give the game nothing from
  its touchpad: Android treats the pad's surface as a mouse. While such a
  controller is streaming and the app is on screen, the app now reads the
  surface itself (Android's pointer capture, Android 8 and up) and forwards
  both fingers and the click, exactly as it does in Direct mode; the pad's
  touchpad stops moving Android's cursor for as long as that lasts, and goes
  back to being a mouse when the app leaves the screen or the controller
  disconnects. It works over Satellite and over Moonlight hosts alike.
- **A Direct controller shows its own battery.** In Direct mode the app
  reads the DualShock 4, DualSense and Switch Pro's charge straight out of
  their input reports (the same bytes Linux's own drivers read), so the
  controller card shows the pad's charge and whether it is charging instead
  of the phone's. What Satellite is told stays the phone battery, the rule
  for any USB controller.
- **Controller sound and microphone without Direct.** A DualSense or
  DualShock 4 left on Android's own USB path now gets the same microphone,
  speaker and haptics routes as a Direct one: the pad's audio function is the
  system's on either path. Bluetooth pads are unchanged (they have none).
- The controller light bar follows the game over Bluetooth now, not just on a
  USB controller in Direct mode. On Android 12 or newer, a DualShock 4 or
  DualSense paired over Bluetooth shows the color the game picks, as long as
  your phone's controller driver exposes the light. It works over Satellite
  (update Satellite too) and over Moonlight hosts, the same as the USB light
  bar. When a controller stops streaming, its light bar turns off. A USB
  controller left in Standard mode still needs Direct mode for its light bar,
  because Android does not let an app write those lights over USB.

## [2.1.3] - 2026-09-15

### Fixed

- Changing your monthly supporter plan in the Google Play build works. Google
  Play refuses a time-prorated switch between the plans of one subscription,
  so 2.1.2 showed an error instead of the plan-change sheet; the switch now
  takes effect immediately and the new amount is charged from your next
  renewal.
- The support screen re-reads your subscription from Google Play every time
  it opens, shows it in its own card with a link to manage or cancel it, and
  marks your plan among the amounts by its plan id rather than its price.
- The donation banner no longer appears while you have an active monthly
  plan.

## [2.1.2] - 2026-09-15

### Fixed

- The support screen in the Google Play build now shows your monthly plan:
  a supporter panel names the amount you pay, your plan's button is marked,
  and picking another amount changes the plan, with Google Play prorating
  the difference. Before this fix the screen looked the same whether or
  not you were subscribed.

## [2.1.1] - 2026-09-14

### Fixed

- The support screen in the Google Play build no longer sits on
  "Contacting Google Play..." forever. 2.1.0 asked Google Play for the
  tips and the monthly plan in one request, which Google Play's billing
  library rejects, so the screen never got its prices; the two are now
  fetched separately.

## [2.1.0] - 2026-09-07

### Added

- The Google Play build can take tips again. Google Play's Payments policy
  requires payments inside a Play-distributed app to go through Google
  Play's billing system, so the donate screen in the Play build now sells
  one-time tips and a monthly supporter plan through Google Play instead of
  linking out. A tip unlocks nothing; Dish stays the same for everyone, and
  the monthly plan can be cancelled any time from Google Play. The GitHub
  build keeps its GitHub Sponsors, Ko-fi, and Buy Me a Coffee links.
- The heart button, the support pill, and the Settings support card are back
  in the Play build; they open the new screen. The billing client only
  connects when that screen opens, so streaming is untouched.

## [2.0.0] - 2026-09-06

Everything below ships as 2.0.0, the release where the whole Dish and
Satellite family moves to one shared version number. The headline since
1.1.4: your controller gains a microphone, a speaker and a working mute
light, and Dish can now stream from Moonlight hosts (Sunshine, Apollo,
Wolf) as well as Satellite.

### Added

- Your controller has a microphone now. A DualShock 4 v2 or DualSense
  plugged into a PC has its own microphone and its own speaker, and games
  and voice chat use them. Dish can give the emulated pad the same thing:
  switch Microphone on for a controller and the phone's microphone becomes
  the pad's microphone, so party chat on the PC hears you through the
  controller (update Satellite too, and turn Controller audio on there).
- It is off until you turn it on, per controller. Turning it on is what
  asks for microphone permission, and the switch only appears where the
  whole path can carry one: an emulated DualSense or DualShock 4 v2, on a
  Satellite with controller audio enabled. Bluetooth and Moonlight hosts do
  not offer it, because those protocols have no microphone channel.
- Mute means muted. The on-screen DualSense now has the mute button the
  real one has, under the PS button, and the mute button on a
  USB-connected DualSense works too; both toggle the same thing. While
  muted, Dish stops capturing rather than sending silence, so nothing
  leaves your phone at all, and the PC sees the pad's mute button held down
  the way it would on the real controller.
- You can always see, and silence, the microphone. While any controller has
  a live microphone, a small chip floats on every screen of the app: red
  means the mic is hot, grey and slashed means it is muted, and one tap
  mutes or unmutes everything at once. The streaming notification shows the
  same state with a Mute mic / Unmute mic button, so it works even from the
  notification shade with the app in the background.
- The on-screen mute button tells the truth. Its face (the slashed glyph
  and the amber wash) always shows what your mute actually is, and the ring
  around it shows what the game on the PC thinks; PC software that toggles
  its own mute can no longer make the button look stuck or lie about
  whether you are muted. Presses near the bottom edge of the screen also
  land on the mute button now instead of the PS button beneath it.
- Audio never touches storage and never leaves your network: it goes only
  to the PC you paired with, over the same encrypted connection as your
  controller input, one 20 ms slice at a time, and is discarded as soon as
  it is sent. It is never sent to us, and never included in crash reports.
- And the controller has a speaker now. Whatever a game or a chat app plays
  through the pad's own speaker on the PC comes out of your phone, in stereo,
  the moment it is played. Controller sound is on by default per controller;
  turning it off stops the PC sending it at all, rather than just muting it
  here.
- A DualShock 4 v2 or DualSense plugged in by USB (Direct mode) uses its own
  microphone and its own speaker or headset instead of the phone's, when
  Android hands us its audio. The Microphone and Controller sound rows appear
  for a plugged pad only while that is true: if the phone does not pick up the
  pad's audio, Dish says so instead of promising sound it cannot deliver, and
  the rows appear and disappear with the cable.
- The mute light works on a plugged-in DualSense too. A game that lights, or
  breathes, the pad's mute lamp now lights the real one, and the pad's own
  microphone is switched off behind it rather than left listening. The
  on-screen DualSense shows the same thing on its mute button.
- Controller lights follow the game. On a USB-connected (Direct mode)
  DualShock 4 or DualSense, the light bar now shows the color the game picks;
  a DualSense's player lights and a Switch Pro's player LEDs light up too.
  Works over Satellite (update Satellite too) and over Moonlight hosts.
- The on-screen controller joins in: its skin draws the light bar color
  around the trackpad, shows the player lights, marks the triggers while a
  game shapes them (adaptive triggers), and buzzes the phone for trigger
  rumble. The setup and binding screens list every one of these per
  controller and destination, so you can see what will work before you bind.
- DualSense adaptive triggers, end to end: a game driving the virtual
  DualSense's trigger effects on the PC now shapes the real triggers of a
  USB-connected DualSense (update Satellite too).
- Trigger rumble on Xbox One / Series pads over Moonlight: the impulse
  motors in the triggers now fire when the host asks.
- The on-screen triggers are analog now, like the real thing: slide your
  finger along the trigger rail for a partial pull (the rail fills to show
  how far in you are), or tap the marked top zone for an instant full press.
  A divider line shows where the full zone starts. Pads emulating a type
  without analog triggers (Switch Pro) keep the plain press.
- Moonlight hosts now receive controller motion (when the game asks for it),
  the DualShock/DualSense touchpad (from the pad itself in Direct mode, or
  from the phone screen) and battery levels, the same telemetry the
  Satellite path already carried.

## [1.1.4] - 2026-08-24

### Changed

- The APK on GitHub Releases is now also published under the stable name
  `dish.apk`, so
  `github.com/TinkerNorth/dish-android/releases/latest/download/dish.apk`
  always delivers the newest release. dish.tinkernorth.com links it, which
  makes the name a public API: do not rename or drop it. Nothing changes
  inside the app.

## [1.1.3] - 2026-08-18

### Changed

- The Google Play version of Dish no longer has the "Support Dish"
  screen, the heart button in the toolbar, or the donation banner.
  Google Play's Payments policy only permits in-app donations through
  Google Play Billing, which takes a cut of every donation and would
  mean building a payment system into an app that has never charged for
  anything. Removing the links was the better trade.
- The version you download from GitHub or tinkernorth.com keeps all of
  it, and nothing about it changed. If you would like to support Dish,
  GitHub Sponsors, Ko-fi, and Buy Me a Coffee are all still there, and
  dish.tinkernorth.com/donate lists every option.
- Everything else is identical in both versions: same controllers, same
  latency, same features, still free, ad-free, and analytics-free with
  nothing held back. Satellite does not need updating for this release.

---

## [1.1.2] - 2026-08-18

### Fixed

- The Xbox/Guide button on XInput-style wired USB controllers (Xbox 360
  and its many licensed clones, plus the Amazon Luna Controller) now
  works. Before this fix, pressing it did nothing.
- Plugging in a controller that is already connected over Bluetooth no
  longer leaves the cable doing nothing. The controller card now shows
  "USB available" with a "Use wired" button that walks you through
  switching to the cable; Dish never switches on its own, so charging
  while you keep playing over Bluetooth works exactly as before.

---

## [1.1.1] - 2026-08-17

### Fixed

- PDP wired Switch controllers (Faceoff, Faceoff Deluxe, Faceoff
  Deluxe+ Audio, Wired Fight Pad Pro, Rock Candy) now work the way the
  pad is labeled. Before this fix, A did nothing, the right bumper and
  Home were dead, and most other buttons landed on the wrong action.
  Now every button does what it says, ZL and ZR act as the triggers,
  and Home is the guide button, in both Standard and Direct mode.
- Switching a controller to Direct mode no longer fails while the pad
  sits untouched. Pads that stay silent until you press something
  (like the Amazon Luna Controller) used to switch over only if you
  were moving a stick at the same time.

### Added

- Steam Controller support over USB, wired or through its dongle
  (opt-in). Sticks, triggers, buttons, motion, and the right trackpad
  as a right stick. While Dish is using it, it stops doubling as a
  mouse and keyboard for the phone, and it is handed back exactly as
  it was. If it drops off the dongle, no input stays stuck, and it
  sets itself up again when it reconnects.
- The Amazon Luna Controller is fully supported over USB, verified on
  real hardware: every button, both sticks, both triggers, and rumble.

---

## [1.0.1] - 2026-07-25

The first public release.

- Turn a controller or your phone into a wireless gamepad for a PC,
  console, or set-top box.
- Two ways to connect: Wi-Fi with the free Satellite app, or Bluetooth
  with no extra software.
- Play with the on-screen pad, a USB controller, or a Bluetooth
  controller.
- Wide controller support, including Xbox, PlayStation, Switch Pro,
  and many third-party pads. Wired pads can run in Direct mode, where
  Dish reads them directly so extras like motion, the touchpad, and
  rumble work.
- Pick what the game should see: Xbox, DualShock 4, DualSense, or
  Switch Pro.
- Guided setup walks you through your first connection, and remembered
  setups reconnect on their own.
- Motion aim, touchpad, and rumble on the Wi-Fi path.
- Diagnostics screen to check sticks, buttons, motion, rumble, and
  connection quality.
- No ads and no analytics. Optional crash reporting, and you can turn
  it off in Settings.
- Free and open source (LGPL-3.0).

Earlier test builds (0.0.x) are only documented in the git history.

[2.0.0]: https://github.com/TinkerNorth/dish-android/releases/tag/2.0.0
[1.1.4]: https://github.com/TinkerNorth/dish-android/releases/tag/1.1.4
[1.1.1]: https://github.com/TinkerNorth/dish-android/releases/tag/1.1.1
[1.0.1]: https://github.com/TinkerNorth/dish-android/releases/tag/1.0.1
