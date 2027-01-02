# Dish for Android: Privacy Policy

**Effective date:** 2026-12-25.
**Hosted copy:** [`https://dish.tinkernorth.com/privacy/dish-android/`](https://dish.tinkernorth.com/privacy/dish-android/).
The hosted copy at that URL is the canonical version; this file mirrors it
in-repo so the code and the policy ship together. Google Play points at the
hosted URL.

This document describes what data the Dish Android app collects, why, how
long it is retained, and the choices you have over it. The product as a
whole spans several repositories (`satellite`, `dish-android`,
`dish-windows`, `dish-linux`, `dish-mac`); this policy is specific to the
Android client. The server (`satellite`) runs on your own PC and has its own
policy, as do the desktop clients; do not read one as describing another.

---

## 1. Short version

- Dish is a **LAN-only** wireless gamepad and PC screen viewer. Controller
  input goes from your phone, over your Wi-Fi (encrypted) or Bluetooth, to
  your own PC: a `satellite` server, a Moonlight host (Sunshine, Apollo,
  Wolf) or a Bluetooth host you paired with. When a paired `satellite` PC
  allows screen and sound, its picture and audio stream directly from that
  PC to your device over the same local network, encrypted end to end.
  Nothing is recorded, stored, or sent to any TinkerNorth-operated server.
- **Every build** (GitHub, Google Play and Amazon Appstore) checks
  `dish.tinkernorth.com` for a newer list of the controllers it recognises,
  about ten seconds after launch and every six hours while it runs. The
  request carries no identifier; the host sees your IP address and the time.
  *Check for controller updates automatically* in Settings turns it off, and
  then no request for it leaves your phone (section 2.6).
- **Reporting a problem** happens only when you tap *Report a problem* or *Ask
  a question* and then *Continue in mail app*: the app writes one file and
  hands it, with your own words, to your own mail app, addressed to
  `support@tinkernorth.com`. Nothing is sent until you press Send there
  (section 2.7).
- We do not sell, share, or rent your data. We do not show ads. We do not
  profile you for marketing.
- If you choose to opt in, we collect **crash reports** via Google Firebase
  Crashlytics so we can diagnose bugs (off by default). Crash reports contain
  stack traces, device model, Android version, and an auto-generated install
  ID. They do not contain the names of the satellites you pair with, your IP
  address, or your controller input.
- The **GitHub build** (the APK from our releases page) checks for a newer
  release by fetching one small file from GitHub while the app is open, at
  most once an hour, and sends nothing about you. You can turn that off in
  Settings. The Google Play and Amazon Appstore builds never check GitHub for
  app updates: each store updates its build itself. They do make the
  controller database check above, unless you switch it off.
- Dish can act as your controller's **microphone**, so voice chat on your
  PC hears you through the emulated pad. That is off unless you switch it
  on for a controller, it needs the microphone permission, and the audio
  goes only to the PC you paired with, only while that controller is
  streaming. It is never recorded, never stored, and never sent to us. Mute
  stops it at the source: while muted, no audio packet leaves your phone at
  all. The one other time the microphone opens is the controller inspector's
  microphone test, which you start yourself: it shows a level meter for up to
  eight seconds, and what it hears is not recorded, kept or sent.
- Crash reporting is **off by default (opt-in)**. You can turn it on or off at
  any time from Settings → *Diagnostics and support* → *Share crash reports*.
  The app manifest keeps Crashlytics disabled at process start until you opt
  in; your choice persists across launches and is honoured before any crash
  can be uploaded on the next start. Any reports uploaded while enabled are
  retained by Firebase for 90 days, then deleted.

---

## 2. What data is processed

### 2.1 Stays on your device

The following data never leaves your phone except to your own
`satellite` server on your LAN:

| Data | Stored where | Used for |
|---|---|---|
| Remembered satellite servers (name, IP, port) | App-private SharedPreferences (`connection_store.xml`) | Reconnecting to known hosts. Excluded from cloud backup and device transfer. |
| Remembered satellite screen permissions and app lists | Same SharedPreferences (`connection_store.xml`) | Showing each allowed PC's Play card and app tiles while reconnecting. Cleared when you unpair, forget the PC, or its identity proof is rejected. Excluded from cloud backup and device transfer. |
| Decoded PC video frames and PC audio while watching or listening | In-memory only | Shown on screen or played through your device's audio output, then discarded immediately. Never recorded, written to storage, or sent elsewhere. |
| Libsodium-derived shared keys (one per paired satellite), server TLS certificate pins, and explicit PC pairing-refusal flags | Same SharedPreferences (`connection_store.xml`) | Encrypting the gamepad wire protocol (ChaCha20-Poly1305), verifying host identity on reconnect (TOFU), distinguishing a PC that refused this device from an unpaired restored entry, and deriving per-stream media lane keys (HKDF-SHA256 / AES-256-GCM or ChaCha20-Poly1305). Cleared when you forget the PC. Excluded from cloud backup and device transfer. |
| Remembered Bluetooth HID host MACs and labels | Same SharedPreferences (`connection_store.xml`) | Reconnecting to known BT hosts. Cleared when you forget the host. |
| Remembered Moonlight hosts (name, address, ports, host id, the app last launched there, the controller type you chose) and per-pad Moonlight bindings | Same SharedPreferences (`connection_store.xml`) | Reconnecting to Moonlight hosts you paired with and restoring each physical controller's binding by pad identity. Cleared when you forget the PC. |
| Remembered Wake-on-LAN MAC addresses and optional per-PC protocol preference | App-private SharedPreferences (`dish_host_network_prefs.xml`) | Sending Wake-on-LAN magic packets to a remembered PC and honouring any manual protocol override. Cleared when you forget the PC. Included in cloud backup and device transfer. |
| Global default stream quality settings (resolution, refresh rate, HDR, bitrate, frame pacing, codec, chroma, audio channels, display/session/sound strategy) | App-private SharedPreferences (`dish_global_stream_settings.xml`) | Applying your chosen device-wide stream defaults to every PC unless overridden. Included in cloud backup and device transfer. |
| Per-PC stream quality overrides | App-private SharedPreferences (`dish_stream_quick_settings.xml`) | Overriding global stream defaults for one specific PC. Cleared when you forget the PC. Included in cloud backup and device transfer. |
| Per-game stream quality overrides | App-private SharedPreferences (`dish_per_game_stream_settings.xml`) | Overriding stream defaults for one specific game on a PC. Cleared when you forget the PC. Included in cloud backup and device transfer. |
| Touch-overlay controls preferences (opacity, scale, stick behaviour, haptics, hybrid preset, quick-pill placement) and per-(PC, app) play control mode | App-private SharedPreferences (`dish_play_control_mode.xml`) | Remembering how the play overlay behaves globally and which input mode you last picked for an app on a PC. Per-PC app mode entries are cleared when you forget the PC. Included in cloud backup and device transfer. |
| Cached game cover artwork and HTTP `ETag` validators | App-private cache (`cache/app_art/`) | Displaying game artwork on Play cards and game libraries without re-downloading unchanged images on your LAN. Evicted for a PC when you forget that PC, or whenever Android clears the app's cache. |
| Per-slot gyroscope/motion switches | App-private SharedPreferences (`motion_preferences.xml`) | Remembering whether motion forwarding is switched on for each controller slot. Included in cloud backup and device transfer. |
| Controller inspector stick drift/range test history and suggested deadzone per controller model | App-private SharedPreferences (`stick_test_history.xml`) | Showing your last stick test results and deadzone recommendation in the controller inspector. Included in cloud backup and device transfer. |
| The random id a satellite knows this phone by | App-private SharedPreferences (`satellite.xml`) | Telling a satellite which of its paired devices is asking. Sent only to your satellites, never to us. Left out of cloud backup and device transfer: a phone set up from another phone's backup makes an id of its own. |
| Moonlight client identity: an RSA key pair with a self-signed certificate, plus a random client id | The private key in the Android Keystore, where it cannot be exported; the certificate and id in app-private storage (the id in `moonlight.xml`) | Proving to a Moonlight host that this is the phone it paired with. Sent only to Moonlight hosts you pair with, never to us. Left out of cloud backup and device transfer: a phone set up from another phone's backup makes an identity of its own. |
| Active per-slot controller binding (slot → satellite/BT/Moonlight host) | In-memory only | Routing each controller's input and feedback to its bound host during the run. (Persistent Moonlight per-pad bindings are listed under `connection_store.xml` above.) |
| Per-slot battery readings (transient) | In-memory only | Showing the battery indicator on the controller card. |
| Your phone's battery level and charging state | In-memory only | Read from Android's battery status broadcast (`ACTION_BATTERY_CHANGED`) every 30 seconds while Dish is on screen, or streaming in the background if you chose that (below); while it is, Dish also listens to that broadcast so a change in charging state is reported at once. Sent in a controller's battery report to the satellite or Moonlight host that controller is bound to, under the rule in section 2.2. |
| Gamepad input events (button presses, sticks, gyroscope) | In-memory only | Forwarded over encrypted UDP to the satellite you paired with, or over Bluetooth HID. Not logged or stored. |
| What leaving Dish should do: *Pause*, *Floating tile* or *Background* | App-private SharedPreferences (`user_preferences.xml`) | Deciding whether controllers in Direct mode keep streaming when Dish is not the app on screen. *Background* is the default. Included in cloud backup. |
| Whether Dish has shown Android's notifications prompt, and whether you answered its offer to turn notifications on | App-private SharedPreferences (`notification_asks.xml`) | Offering notifications once, and knowing when Android will no longer show its prompt, so the button leads to Android's settings instead. Left out of cloud backup and device transfer: it describes what this phone was asked. |
| Whether Dish has shown Android's local network prompt, and whether you turned it down for good (Android 17 and later) | App-private SharedPreferences (`local_network_asks.xml`) | Knowing when Android will no longer show its prompt, so the button leads to Android's settings instead. Left out of cloud backup and device transfer: it describes what this phone was asked. |
| A marker that Dish is streaming in the background, with the time that began | An app-private file in Android's no-backup directory | It exists only while Dish streams off screen. If the app's process dies in that time, the next launch finds the marker, tells you, and removes it. Never backed up, never sent anywhere. |
| What Dish counted while it streamed in the background: the minutes, how many connection checks the host answered, how many times the connection dropped | In-memory only | Shown once on the main screen when you are back, then dropped. Not written to storage, not sent anywhere. |
| Why and when Android last closed the app's process, as Android itself records it | In-memory only | On Android 11 and later, read once at launch and only after such a marker was found, to tell a crash or your own stop from Android closing Dish. Not written to storage, not sent anywhere. |
| Per-slot Microphone / Controller sound switches | App-private SharedPreferences (`user_preferences.xml`) | Remembering which controllers you gave a microphone or a speaker. The microphone switch defaults to off. |
| Per-slot Steam Controller trackpad pick (Right stick, Touchpad, Mouse or Off) | App-private SharedPreferences (`trackpad_pick_preferences.xml`) | Remembering what each Steam Controller's trackpads do. A slot with no pick takes its model's default. Included in cloud backup and device transfer. |
| How you arranged the on-screen controller for each controller style: where each control sits, how big it is and whether it is hidden | App-private SharedPreferences (`pad_arrangements.xml`) | Drawing the on-screen controller the way you arranged it. A style you never arranged, or reset, keeps its own layout. Included in cloud backup and device transfer. |
| Whether a controller's light bar follows the game | App-private SharedPreferences (`user_preferences.xml`) | Applying your choice to that controller, including when you switch between Standard and Direct. Included in cloud backup. |
| Whether the on-screen controller shows its title bar, the style you selected and the last style you used | App-private SharedPreferences (`user_preferences.xml`) | Opening the on-screen gamepad and *Arrange controls* with your preferred layout. Included in cloud backup. |
| The names and device types of the Bluetooth devices paired with your phone, and the addresses of the Steam Controllers among them | In-memory only | Finding Steam Controllers paired over Bluetooth (below). Each name is checked and dropped; only a Steam Controller's address is kept, until the controller disconnects, Bluetooth goes off or the Bluetooth permission is withdrawn. |
| Microphone audio, while the controller microphone is on and unmuted | In-memory only, one 20 ms window at a time | Encoded and forwarded over the same encrypted UDP session to the satellite you paired with. Never written to storage, never logged, never sent to TinkerNorth. |
| Microphone level, during the controller inspector's microphone test | In-memory only, for up to eight seconds | Measured to draw a level meter, then dropped. Never encoded, never written to storage, never sent anywhere. |
| Controller database preferences (every build): the *Check for controller updates automatically* switch, when the last check ran, how it ended, and the last manifest's `ETag` | App-private SharedPreferences (`user_preferences.xml`) | Deciding whether to check `dish.tinkernorth.com` and sending `If-None-Match` so an unchanged list is not downloaded again (section 2.6). Included in cloud backup, like the crash-reporting choice. |
| The controller database the app last downloaded | App-private files (`files/controller-db/v1/`) | Recognising controllers this release does not list yet (section 2.6). Checked against its manifest's SHA-256 every time it is read. |
| The file of your last support report: your words and everything section 2.7 lists | App-private cache (`cache/diagnostics/`) | Written when you tap *Continue in mail app*, so your mail app can attach it. It stays until you start your next report, which replaces it, or until Android clears the app's cache; to remove it sooner, tap *Clear cache* in Dish's storage page in Android's settings. The app never sends it anywhere itself. |
| Controller test answers ("Did it work?") and a controller capture you asked for | In-memory only, for the run | Shown in the inspector and carried in a support report's file only if you send one (section 2.7). |
| Update preferences (GitHub build only): the *Check for updates automatically* switch, the one version you skipped, and when the last check ran | App-private SharedPreferences (`user_preferences.xml`) | Deciding whether and when to ask GitHub for a newer release (section 2.5). Included in cloud backup, like the crash-reporting choice. |

**When Dish is not on screen.** What a controller in Direct mode does when
Dish leaves the screen is chosen under *Settings*, *Leaving Dish*. With
*Background*, the default, it keeps streaming while another app is in front
or the screen is off, to the same host as before and under the same
encryption, until 15 minutes pass with no input, when it stops by itself.
The streaming pill's *Background* button does the same for the one time you
leave by it, whatever you chose. With *Floating tile* Dish shrinks to a
small picture-in-picture window, which keeps it visible, and a controller in
Direct mode keeps streaming. With *Pause* a controller stops sending input
the moment Dish leaves the screen, and what it held is let go. With
*Background* or *Floating tile* the ongoing notification says so and carries
a Stop button, and the controller microphone and controller sound work only
while Dish is visible, the tile included. Controllers that are not in Direct
mode pause until Dish is back: Android delivers their input only to the app
in front. A PC's picture shown on this device (and any sound that came with
it) stops as soon as you leave the play surface or Dish. On a phone or
tablet, a PC's sound taken on its own plays on in the background whatever
*Leaving Dish* says, with its own notification (*Dish · Playing sound*)
and a system media control whose title and artist read *PC sound* and
*Dish* so your PC's name is never exposed on a lock screen. On Google TV,
Android TV and Amazon Fire TV, Dish does not forward controllers, never
runs background sound, posts no notifications, stops both picture and
sound as soon as you leave Dish, and shows external web addresses as a QR
code and URL on screen instead of opening a browser.

**Steam Controllers paired over Bluetooth.** While Dish is running, with
Bluetooth on and the Bluetooth permission granted, it lists the devices
paired with your phone and reads each one's name and device type to pick out
Steam Controllers: a Bluetooth LE device named `SteamController`, or with a
name starting `Steam Ctrl`. It makes the same check for any Bluetooth device
that connects later; when a device disconnects it reads only its address, to
let go of a controller it was using. It does not scan for Steam Controllers;
it looks only at devices already paired with your phone. Nothing it reads
about your other devices is kept, written to storage, or sent anywhere. Dish
opens a Bluetooth LE (GATT) connection only to a Steam Controller found this
way, beside the keyboard-and-mouse connection Android keeps for it. Over that
connection it reads which characteristics Valve's service offers, to tell the
2015 model from the 2026 one; subscribes to the controller's input reports;
and writes the controller's settings (out of its keyboard-and-mouse mode
while Dish uses it, and back when Dish lets go) and, on a model that has it,
rumble. Nothing from this connection is written to storage; the controller's
slot keeps the per-slot settings in the table above, such as its trackpad
pick. The controller's input goes where a controller on a USB cable's does,
to the host its slot is bound to, with the battery report described in
section 2.2, and nowhere else.

### 2.2 Sent to your own LAN (not to TinkerNorth)

- **Discovery.** When you tap *Scan*, the app browses for the
  `_satellite._udp` mDNS / Bonjour service on the multicast address
  `224.0.0.251:5353` and also listens for legacy UDP broadcast beacons
  on port 9879. All of this stays on your local network.
- **Pairing handshake.** When you enter the 4-digit PIN displayed on
  your satellite, the app makes one HTTPS POST to the satellite on
  port 9443. The request body contains a 32-byte X25519 public key,
  the PIN, the device identifier, and the device label. The satellite
  verifies the PIN, computes the shared secret with `crypto_scalarmult`,
  and both ends derive a 256-bit ChaCha20-Poly1305 session key without
  ever sending the key on the wire. The PIN is consumed once and
  destroyed.
- **Gamepad stream.** Once paired, the app sends ChaCha20-Poly1305-
  authenticated UDP packets to the satellite on port 9876. The payload
  is your controller state (a 12-byte XUSB report, followed on a
  protocol-4 session by a 4-byte word of the extra buttons a pad has,
  such as paddles and trackpad clicks, plus optional encrypted
  MSG_MOTION, MSG_BATTERY, and MSG_TOUCHPAD frames). The app
  also listens on the same socket for MSG_RUMBLE and MSG_LIGHTBAR
  return-path packets from the satellite.
- **Controller audio.** A satellite can give its emulated pad the audio
  endpoints a real DualShock 4 v2 or DualSense has. If you switch the
  Microphone on for a controller, the app captures the phone microphone in
  20 ms windows, encodes each one with Opus, and sends it over the SAME
  encrypted UDP session as your controller input (`MSG_MIC_AUDIO`, port
  9876) so it arrives on the PC as the pad's own microphone. If you switch
  Controller sound on, the pad's audio comes back the same way
  (`MSG_SPEAKER_AUDIO`). Nothing is buffered to disk and nothing is kept
  after the window is sent. Capture runs only while all of the following
  hold: the controller is bound and streaming to a satellite, the
  Microphone switch is on, the microphone permission is granted, and the
  controller is not muted. Muting is enforced by stopping the capture, not
  by sending silence, so a muted controller sends no audio packets at all.
  The controller inspector's microphone test, under Diagnostics, opens the
  same microphone for up to eight seconds when you start it, to show a level
  meter. What it hears is measured and dropped: never encoded, stored or
  sent.
- **PC screen and sound.** When you allow screen and sound in Satellite on
  your own PC, Dish exchanges screen state and app actions with that PC
  over the paired local HTTPS channel (port 9443) and receives encrypted
  UDP video and audio frames directly from that PC on your local network.
  When you open *Show on* on a PC's detail page, Dish asks Satellite for
  Cast devices on your local network only while that picker is open. Video
  and audio frames are decoded and played transiently in memory, never
  recorded or saved to disk, and never sent outside your local network.
- **Moonlight hosts.** Dish can also be the controller for a Sunshine,
  Apollo or Wolf host, speaking the Moonlight (GameStream) protocol instead
  of the satellite one. Hosts are found over mDNS (`_nvstream._tcp`) or
  added by address. Pairing follows that protocol: a few HTTP requests to
  the host on its HTTP port, 47989 unless the host advertises another or you
  type one after its address, which the protocol fixes as plain HTTP because
  no shared secret exists yet. The PIN never travels over the wire; both sides
  derive a key from it and prove they hold it. From then on every call is
  mutual TLS on the HTTPS port the host names (47984 by default) with the
  phone's client certificate, and the host's certificate is pinned so a
  swapped host is refused. To open a controller session the app launches or
  resumes an app on the host, then sends your controller input, motion,
  touchpad and battery over the protocol's encrypted (AES-GCM) control
  channel. The host also streams its
  screen and audio at the lowest settings it allows, because the protocol
  needs a stream to hold the session open; Dish discards those packets
  without decoding them and never stores or shows them. The host learns the
  phone's client id, a device name and the client certificate. All of this
  stays on your local network.
- **Battery.** Each controller bound to a satellite or Moonlight host sends
  that host a battery report, a level and a charging state, every 30 seconds
  while Dish is on screen, and again whenever the phone's charging state
  changes or a controller or binding comes or goes. The report carries the
  lower of the controller's own battery and the phone's: a reading whose level
  is unknown counts as the higher one, a tie goes to the controller, and a
  controller with no battery reading of its own sends the phone's. The
  on-screen controller sends the phone's. A satellite receives the report in
  the same encrypted UDP session as your input (`MSG_BATTERY`); a Moonlight
  host receives it on the protocol's encrypted control channel. Bluetooth HID
  hosts receive no battery report. The controller card keeps showing the
  controller's own charge.
- **Bluetooth HID.** As an alternative to Wi-Fi, the app can present
  itself to a paired host as a Bluetooth HID gamepad. In that mode no
  data crosses Wi-Fi; the host receives a standard HID report. Bluetooth
  and Moonlight hosts carry no controller audio at all: neither protocol
  has a microphone channel, so the switches are not offered for them.

### 2.3 Sent to Google (Crashlytics, opt-in only)

Only if you explicitly enable *Share crash reports* in Settings (off by
default), when the app crashes (an unhandled exception in Kotlin, a fatal
signal in the native JNI layer, or an ANR), it uploads a crash report to
Firebase Crashlytics. The report contains:

- Stack trace (Kotlin and/or native)
- Device model, manufacturer, Android version, locale, free RAM, free disk
- App version code and version name
- An auto-generated Firebase Installation ID (a UUID that lets us count
  unique affected installs without identifying you personally)
- The last few log lines we explicitly flagged as relevant (we do not
  upload general `logcat` content)

Crashlytics **does not** receive:

- The names, IPs, or MAC addresses of satellites, Moonlight hosts or
  Bluetooth hosts you pair with.
- Your gamepad input events.
- Any microphone audio, or any audio at all.
- Any PC screen video frames or PC sound streams.
- Your Wi-Fi SSID or IP address.
- Any contact information.

Crashlytics retains crash data for 90 days, then deletes it. See Google's
[Firebase Privacy and Security policy](https://firebase.google.com/support/privacy).

---

### 2.4 Sent to Google (tips through Google Play, Play build only)

The Google Play build of Dish lets you tip the developer, once or monthly,
through Google Play's billing system. Google, not Dish, takes the payment:
your payment method, billing address and receipt are handled by Google Play
under [Google's Privacy Policy](https://policies.google.com/privacy) and the
Google Play Terms of Service. Dish never sees them.

What Dish receives from Google Play, on your device only, is the list of
products you own and a purchase token per purchase. Dish uses them to mark
a tip as delivered, so Google Play can close it out, and to show you that a
monthly plan is active. Nothing about a purchase is stored by Dish, sent to
TinkerNorth, or included in crash reports.

The build distributed on GitHub and tinkernorth.com contains none of this.
It links to third-party donation pages instead, and their own privacy
policies apply once you leave the app.

The Amazon Appstore build offers no tips at all: it has no billing code and
no donation links, so nothing about payments is processed by it.

---

### 2.5 Sent to GitHub (update check, GitHub build only)

The build you download from our GitHub releases page has no store to
update it, so it checks for a newer release itself. When *Check for updates
automatically* is on, which is the default, the app sends an HTTPS `GET` to
`github.com` for the file `latest.json` attached to the newest release of
this project. GitHub answers with a redirect to its own download CDN, so the
request finishes against `objects.githubusercontent.com`. The file is about
a kilobyte of JSON: a version number, a download link, a size and a SHA-256
checksum.

**When it happens.** About 15 seconds after the app comes on screen, at most
once an hour; every four hours while it stays on screen; and whenever you tap
*Check for updates* in Settings. Nothing runs while the app is in the
background or closed. There is no service, no scheduled job, and no update
agent.

**What the request carries.** Your IP address, as GitHub sees it, which is
unavoidable for any HTTPS request. A `User-Agent` header of the form
`Dish/<version> (Android)`. Nothing else. No device id, no account data, no
settings, no usage data, no cookies, no query parameters, and no
conditional-request identifiers. GitHub's own
[privacy statement](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement)
governs what GitHub logs about the request.

**What the app does with the answer.** It compares the version number with
its own. If a newer release exists, a notice appears on the main screen and
in Settings; tapping it opens the release page in your browser. The app never
downloads or installs anything itself: you download the APK from GitHub and
Android's installer takes it from there. *Skip this version* on the notice
mutes that one version until a newer one is published. A release can declare
an oldest supported version; below it the notice cannot be skipped, so a
build with a security fix or a protocol break behind it keeps saying so.

**Turning it off.** *Check for updates automatically* in Settings is the
master switch. Off means the app makes no update-related network request of
any kind, including from the *Check for updates* button.

**The Google Play build** never contacts GitHub for this. Play updates it, as
Google's policy requires, and the update code is not compiled into that
build at all. **The Amazon Appstore build** is the same: the Appstore
updates it, and it carries no update code either. Both store builds do make
the controller database check in section 2.6, which fetches data about
controllers, never code, and which you can switch off.

### 2.6 Controller database updates (every build)

Dish ships with a list of the controllers it recognises: their USB and
Bluetooth ids, how each one talks, and the known issues its Diagnostics card
shows. So that a newly supported controller does not wait for an app
release, the app checks for a newer list. About ten seconds after launch, and
then every six hours while it runs, it fetches a small manifest from
`https://dish.tinkernorth.com/controllers/v1/` that names the newest version.
Only when that version is newer than the one the app has does it fetch the
rest: the controller list and its text in each language. These files are
data, never code. The app checks each one's size and SHA-256 checksum against
the manifest before using it, and keeps the copy it has when anything does
not match.

**Where it goes.** `dish.tinkernorth.com` is an Amazon S3 bucket behind
Amazon CloudFront, operated for TinkerNorth by Amazon Web Services. The
requests carry no identifier, no cookie and no query, and use the system's
default User-Agent; the manifest request also sends the `ETag` of the last
manifest (`If-None-Match`), so an unchanged list costs one small reply. What
the host's access logs can see is what any web server sees: the IP address
the request came from, and the time. We use those logs as we use the rest of
the website's: for capacity planning and abuse detection only.

**Turning it off.** *Check for controller updates automatically* in Settings,
on by default, turns the check off. With it off, no request for the
controller list leaves your device, *Check now* is disabled, and the app
keeps using the copy it has. *Check now* runs one check when you tap it. The
Google Play and Amazon Appstore builds make this check too. They still never
contact GitHub for app updates (section 2.5): their stores update them.

### 2.7 Reporting a problem

When something does not work, or you have a question, you can write to us
from the app's Diagnostics page with *Report a problem* or *Ask a question*.
Nothing happens unless you start it there. You pick what it is about, write
what happened in your own words, and may pick the controller it concerns. The
screen lists what the file will hold, and *Preview file* shows you the file
itself before anything moves. *Continue in mail app* writes one file and
hands it to your own mail app, in a new message addressed to
`support@tinkernorth.com`, with your words first and a summary under them.
Nothing is sent until you press Send in your mail app, and you can read the
file or remove it first. The message then travels like any email you send,
through your own mail provider.

The file holds:

- **Your report:** the category you picked, your words exactly as you wrote
  them (trimmed of spaces at either end), and which controller you picked,
  by its record in the controller database or the name it gives itself.
  Whatever you type is yours to choose; the app does not edit it.
- The app's version and build, and which build it is (GitHub, Google Play or
  Amazon Appstore).
- Your device model, Android version and processor architecture, its battery
  level and whether it is charging, how hot it is running (as the four steps
  nominal, fair, serious, critical), whether battery saver is on, whether it
  can be a USB host, and its Wi-Fi band, signal strength and link speed. Never
  the Wi-Fi network's name, its address or yours. None of these needs a
  permission the app did not already have.
- Which controller database version the app uses, where it came from, and
  when the last check ran and how it ended.
- For each controller, the on-screen one included, its identity and hardware
  facts: the USB or Bluetooth ids, the product and maker names the controller
  reports, its USB interfaces and endpoints, its firmware version, and how the
  phone reads it (Direct, standard, Bluetooth, or on screen). For a Bluetooth
  controller, its profile and link type, never its Bluetooth address. For a
  phone-paired controller that supports both Bluetooth radios, the app reads
  the service list your phone cached when it paired (a local read that
  needs the Bluetooth permission the app already asks for, and no scan) to
  tell which radio it uses; only the answer, "classic" or "le", enters the
  file, never the list. How many
  input reports arrived and the last one (the buttons, sticks and triggers it
  held at that moment, nothing earlier), and for each output, such as rumble
  or the light bar, how many arrived, the last value and where it went, plus
  whether its speaker and haptics outputs were open. Counts and last values
  only, never a recording.
- The hosts you use, as "Host 1", "Host 2", with their kind, version and link
  state, never their names or addresses. For each, the app's own view of the
  session: its controller slots, the controller type asked for and the one
  the computer plugged, the last heartbeat answer, round-trip times, and how
  many of each kind of message went each way.
- **The Satellite connection snapshot.** While the file is prepared, the app
  asks each Satellite you are connected to, over the same encrypted and
  paired connection your controllers use, for its own view of this
  connection, and waits at most two seconds in all, connecting and reading together. A Satellite 2.3.0 or later
  answers with its version and platform, its controller backends and their
  driver versions, the virtual controllers it plugged for this connection
  with their input and output counts, the audio it grants, its message
  counters and this connection's own log lines. Satellite removes its
  computer's name, other devices' names and addresses and every secret
  before it answers, and the app replaces that computer's own name and
  address with "Host 1" (or its number) wherever the answer mentions them,
  then passes it through the same removal as its own log. From an older Satellite, or when one cannot answer, the
  file holds what the app last read from it (its version, protocol, backends
  and audio switches) and says why. From a Moonlight host it holds only the
  version the host already reported, never its name. Nothing is sent to a host for this but the request itself.
- The app's in-app log and its own logcat lines, nothing from other apps.
- The results of the tests you ran on a controller and confirmed, such as
  whether you felt the rumble.
- Only if you took a capture of the controller you picked: its USB
  descriptors and twenty input reports taken while you were not pressing
  anything.

It never holds pairing keys or secrets, certificate fingerprints, IP
addresses, Wi-Fi names, the names of your paired hosts or devices, or any
microphone or speaker audio. The controller's serial number is never read.
We use what you send only to look into the problem you wrote to us about.

---

## 3. Permissions and why we ask for them

| Permission | Why | When asked |
|---|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | Sending the encrypted UDP stream and discovery beacons over your local network. | Install-time (normal permissions). |
| `ACCESS_LOCAL_NETWORK` (Android 17 and later) | Android 17 gates connections to devices on your local network behind this permission. Dish needs it to find and talk to a Satellite or a Moonlight host on your own Wi-Fi. On older Android versions it does nothing. It is used for nothing else. | Runtime, on Android 17 and later, when Dish first needs to reach a host. Declining leaves the app running but unable to find or reach a host. |
| `BLUETOOTH_CONNECT` (API 31+) | Pairing with a Bluetooth host (PC, console, set-top box) and presenting as a HID gamepad, or connecting a Bluetooth game controller. It also lets Dish look through the devices paired with your phone for a Steam Controller and connect to it (section 2.1). | Runtime, when you add a Bluetooth host or controller. When a Steam Controller paired over Bluetooth is waiting on it, the main screen says so and *Connections* asks for it. |
| `BLUETOOTH_SCAN` (API 31+) | Discovering nearby Bluetooth hosts and controllers so you can pair them. Declared with `neverForLocation`: we do not derive your location from Bluetooth results and collect no scan data. | Runtime, when you scan for a Bluetooth host or controller. |
| `BLUETOOTH`, `BLUETOOTH_ADMIN` (API ≤ 30 only) | Legacy Bluetooth equivalent for Android ≤ 11. Those versions report nearby devices only to an app holding a location permission, which Dish does not request, so there Dish lists paired devices only and you pair a new one in the system Bluetooth settings. | Install-time. |
| `POST_NOTIFICATIONS` (API 33+) | Showing the ongoing-session notification while a controller is streaming, the short pop-up that says what your controllers are doing when Dish leaves the screen (only if Android did not show the brief message), plus actionable error banners. | Runtime, on Android 13 and later: once, the first time a controller in Direct mode plays while the notification is hidden, and only after you choose to turn notifications on in Dish's own explanation; and whenever you tap the button on Settings' *Notifications* card. Declining still lets the app run; the notification just isn't visible, and the card says so. |
| `POST_PROMOTED_NOTIFICATIONS` (Android 16 and later) | Letting the ongoing-session notification be shown as a live notification, with Dish's icon and a timer in the status bar, while Dish streams in the background. It shows nothing the notification does not. | Install-time. You can switch live notifications off for Dish in Android's settings. |
| `RECORD_AUDIO` | Acting as the emulated controller's own microphone, so voice chat on your PC hears you through the pad. | Runtime, when you switch Microphone on for a controller, choose *Allow* to restore access or start the inspector's microphone test. Declining leaves everything else working. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Showing the ongoing notification while a controller streams, keeping a controller claimed in Direct mode until it can be handed back, and keeping controllers in Direct mode streaming while Dish is not on screen: with *Background* under *Leaving Dish*, the default, or for the one time you leave by the streaming pill's *Background* button. With *Pause*, input stops when you leave the app. | Install-time. |
| `FOREGROUND_SERVICE_MICROPHONE` | Telling Android that the streaming session carries a microphone while a controller's Microphone switch is on. Dish captures only while one of its screens is visible, the floating tile included, and stops when it is off screen. The microphone service type is claimed only while a controller with the Microphone switch on is streaming, never by default. | Install-time. |
| `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Telling Android that Dish is playing a paired PC's sound in the background when you take only its sound on this device. Claimed only while PC sound plays alone, paired with its own notification and system media control (`PC sound` / `Dish`), and released as soon as sound pauses or stops. | Install-time. |
| `WAKE_LOCK` | Keeping the CPU awake while a controller is streaming, so input latency stays low. If you chose *Background*, that includes the time the screen is off. It is released when streaming stops, which in the background is at the latest 15 minutes after the last input. | Install-time. |
| `VIBRATE` | Routing in-game rumble from the satellite to the phone's vibration motor. | Install-time. |

We do **not** request: location, contacts, camera, calendar, SMS, call log,
photos, files, or device admin. The microphone is the one sensitive
permission Dish asks for. Dish uses it only for your controller's microphone
and the inspector's microphone test.

---

## 4. Data sharing and processors

- **Google LLC**, via Firebase Crashlytics, processes crash data on our
  behalf in the US/EU. We are the data controller; Google is the
  processor. See Google's [Data Processing and Security Terms](https://firebase.google.com/terms/data-processing-terms).
- **GitHub, Inc.** receives the update check described in **section 2.5**
  from the GitHub build: a plain HTTPS request carrying your IP address and
  a `User-Agent` header, nothing else. GitHub is not our processor for it;
  its own privacy statement applies, and you can turn the check off.
- **Amazon Web Services** hosts `dish.tinkernorth.com` for us and sees the IP
  address and time of each controller database check (**section 2.6**).
- A support report you send (**section 2.7**) reaches us through your own
  mail provider, under that provider's terms.
- We do **not** share data with advertising networks or analytics vendors
  beyond Crashlytics (we have not enabled Firebase Analytics). The only
  TinkerNorth-operated server the app contacts is `dish.tinkernorth.com`, for
  the controller database, and never with your controller input.

We do not sell personal information as defined under California's CCPA
or comparable laws in other jurisdictions.

---

## 5. Your choices

- **Crash reporting (opt-in, off by default):** open Settings → *Diagnostics
  and support* → *Share crash reports*. The switch is **off by default**, and
  the app manifest declares `firebase_crashlytics_collection_enabled="false"`
  so no crash data is collected on first launch before you opt in. Toggling it
  calls `FirebaseCrashlytics.setCrashlyticsCollectionEnabled(...)` and persists
  the choice (in app-private storage, included in cloud backup so it survives
  device transfers). The next app start applies the saved preference before
  any code path that could produce a crash report.
- **Update check opt-out (GitHub build):** tap the gear icon on the main
  screen, then flip *Check for updates automatically* off. Off means no
  update-related request at all, including from the *Check for updates*
  button. *Skip this version* on the update notice mutes that one version
  instead. The Play and Amazon Appstore builds have neither, because their
  stores update them.
- **Controller database opt-out (every build):** tap the gear icon on the
  main screen, then flip *Check for controller updates automatically* off.
  Off means no request for the controller list leaves the phone, and *Check
  now* is disabled; the app keeps the copy it has.
- **Streaming when Dish is not on screen:** on by default for a controller
  in Direct mode. To turn it off, tap the gear icon on the main screen and
  pick *Pause* under *Leaving Dish*; Dish then streams off screen only when
  you tap the streaming pill's *Background* button. While it runs, the
  notification's Stop button ends it at once.
- **Reporting a problem:** only ever sent by you, from your own mail app,
  after you have seen what the file holds.
- **Controller microphone opt-out:** it is off until you switch it on, per
  controller, under *Controllers*. Switching it off stops
  capture and stops the client advertising a microphone to the host at all.
  Muting (the mute button on the on-screen controller, or the one on a
  connected DualSense) stops capture immediately without changing the
  switch. Revoking the microphone permission in system settings stops it
  too. The controller and its binding show when permission is needed.
- **Forget a satellite or host:** *Connections → Forget* deletes the
  satellite's entry, its shared key and its pinned certificate (for a
  Moonlight host, its entry and pinned certificate) from
  `connection_store.xml`, and asks the satellite to drop its pairing with
  this phone. Until Dish closes, it keeps in memory which certificate the
  forgotten satellite had, so the requests already on their way reach that
  computer and no other. There is no server-side record to delete because
  there is no TinkerNorth server. A Moonlight host keeps its own list of
  paired clients, which you clear in that host's settings.
- **Wipe everything:** Uninstall the app. All app-private storage,
  including paired keys, the Moonlight identity in the Keystore and the
  crash-reporting preference, is removed by Android.

---

## 6. Children's privacy

Dish is rated for general audiences. We do not knowingly collect any
data from children under 13 (or the equivalent minimum age in your
jurisdiction). If you believe we have collected such data, please
contact `privacy@tinkernorth.com` and we will delete it.

---

## 7. International transfers

Crash data may be processed in Google data centres outside your country
of residence. Google publishes the relevant transfer-mechanism
documentation (Standard Contractual Clauses, etc.) on its terms page
linked above. The controller database check (section 2.6) is answered by
Amazon CloudFront, which may serve it from any country where it operates,
including the United States.

---

## 8. Changes to this policy

We will update the *Effective date* at the top whenever this policy
changes. Material changes (new data collection, new processors) will
also be flagged in the app's next release notes. The previous version
of this policy will remain accessible in the git history of this file.

---

## 9. Contact

- Privacy questions: `privacy@tinkernorth.com`
- Security disclosures: see [`SECURITY.md`](SECURITY.md)
- General contact / bug reports: open an issue in this repository
