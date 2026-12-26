# Permission justifications for Play Console

These are the user-facing explanations for the Play Console "Sensitive Permissions" form. Permissions that Play does not flag as sensitive are included for completeness so the full posture is in one place.

## FOREGROUND_SERVICE / FOREGROUND_SERVICE_CONNECTED_DEVICE

**Why we declare it**: Dish holds a user-initiated session between a game controller plugged into the phone and a paired host (the user's PC or console). The service shows the ongoing notification with its Stop button while a controller streams, and keeps a controller claimed in Direct mode until it can be handed back to Android. With *Background* under Settings, *Leaving Dish*, which is the default, it also keeps a controller in Direct mode streaming while another app is in front or the screen is off, and stops by itself after 15 minutes without input; the streaming pill's *Background* button does the same for the one departure it starts, whatever was chosen. With *Pause*, input stops when the user leaves the app. The service is always started while the app is on screen, never from the background. The `connectedDevice` service type is the correct match per Play policy: this is a user-initiated session to connected physical devices (the controller over USB or Bluetooth, and the host).

## RECORD_AUDIO

**Why we declare it**: A DualShock 4 v2 or DualSense plugged into a PC presents its own microphone endpoint, and games and voice chat on the PC use it. When Dish emulates one of those controllers, the phone's microphone stands in for that endpoint, so the user can talk through the emulated pad the same way they would through a real one.

**When it is requested**: at runtime, when the user turns on Microphone under Controllers or taps *Allow* for a controller whose microphone needs permission. The switch is off by default and is offered only where the whole path can carry a microphone (an audio-capable emulated controller type, on a Satellite host with controller audio enabled). The controller inspector also asks when the user starts the microphone test. It opens the microphone for up to eight seconds to draw a level meter on screen, and what it hears is measured and dropped on the phone, never sent or stored. Declining leaves the rest of the app working; the row says it needs permission instead of pretending to capture.

**What happens to the audio**: it is captured in 20 ms windows, Opus-encoded, and sent over the same encrypted UDP session as the controller input to the user's own paired PC on their local network. It is never written to storage, never uploaded to the internet, never included in crash reports, and never sent to TinkerNorth (whose only server the app contacts is dish.tinkernorth.com, for the controller database, and it never carries audio). There is no recording feature.

**How the user stops it**: turning the switch off, muting (the mute button on the on-screen controller, or the mute button on a connected DualSense), unbinding the controller, or revoking the permission. Mute is enforced by stopping the capture rather than by sending silence, so a muted controller sends no audio packets at all.

## FOREGROUND_SERVICE_MICROPHONE

**Why we declare it**: the same streaming session that carries controller input carries the controller's microphone. Dish captures only while one of its screens is visible, which includes its picture-in-picture tile, and stops capturing when it is off screen. The `microphone` service type is added to the session's types ONLY while a controller with the Microphone switch on is actually streaming, and it is always accompanied by `connectedDevice`. A session with no controller microphone in it never claims the type, so the microphone indicator in the status bar always corresponds to a microphone Dish is really using. The type is claimed from the foreground (the controller or binding screen, the permission prompt, or the controller overlay), which is what the Android 12+ while-in-use rule requires.

## FOREGROUND_SERVICE_MEDIA_PLAYBACK

**Why we declare it**: when a paired Satellite PC allows screen and sound, the user can choose to listen to that PC's audio on their phone or tablet on its own (for example, wearing headphones while watching the PC on a TV). Unlike a picture, which stops when Dish leaves the screen, PC sound taken alone keeps playing in the background and with the display off. Dish claims the `mediaPlayback` foreground service type ONLY while PC sound is actively playing alone, backs it with a platform `MediaSession` (`PC sound` / `Dish`, never naming the PC on the lock screen) and its own notification, and stops the foreground type as soon as the user pauses or stops playback, headphones unplug, or another app takes audio focus.

## BLUETOOTH_CONNECT (API 31+) / BLUETOOTH / BLUETOOTH_ADMIN (API ≤30 fallback)

**Why we declare it**: For Bluetooth-host mode, Dish pairs with the user's PC, console, or set-top box and presents itself as a standard Bluetooth HID gamepad. Dish can also connect a Bluetooth game controller as an input source. The permission is requested at runtime, only when the user starts a Bluetooth setup step or taps Add under Bluetooth Hosts in the Connections screen. Declining still lets the app run, since Wi-Fi mode does not need Bluetooth.

## BLUETOOTH_SCAN (API 31+)

**Why we declare it**: Dish scans for nearby Bluetooth devices so the user can discover and pair two things: a Bluetooth host to act as a gamepad for, and a Bluetooth game controller to forward input from. It is declared with the `neverForLocation` flag because Dish does not derive location from Bluetooth scan results. The permission is requested at runtime, alongside the Bluetooth setup steps and the Add action under Bluetooth Hosts. Declining still lets the app run, since Wi-Fi mode does not need Bluetooth.

## POST_NOTIFICATIONS (API 33+)

**Why we declare it**: We surface a sticky session notification while a controller is actively streaming, plus actionable error banners (satellite disconnected mid-game, discoverability expired, etc.). Declining is graceful: the app runs normally, just without the visible notification.

**When it is requested**: at runtime, in two places. Once, the first time a controller in Direct mode streams while Dish's notifications are off: Dish first explains, with a picture of the notification, that it is the one place that shows the session still streaming off screen and carries its Stop button, and Android's prompt comes up only if the user chooses to turn notifications on. And whenever the user taps the button on Settings' *Notifications* card. It is requested at no other time; choosing what leaving Dish does asks for nothing.

## POST_PROMOTED_NOTIFICATIONS (API 36+)

**Why we declare it**: While a controller keeps streaming with Dish off screen, which happens with *Background* under *Leaving Dish* (the default) or after the user taps the streaming pill's *Background* button, the session notification asks to be shown as a live notification: a chip in the status bar with Dish's icon and the time since the user left, or "Waiting" while the connection to the host is down. The activity is ongoing, started by the user, and has a start and an end; the notification stops asking the moment Dish is back on screen or the session ends. It is never used for anything else, and the user can switch live notifications off for Dish in Android's settings.

## WAKE_LOCK

**Why we declare it**: Prevents the CPU from sleeping while a controller is streaming to a host. Input latency on a sleeping CPU spikes from ~10ms to multi-100ms during sleep-wake transitions, which is unplayable. The wake lock is held only while a controller streams, from the streaming foreground service, with a ten-minute timeout that is renewed while it is needed. With the screen off it is held only while a controller streams in the background, with *Background* under *Leaving Dish* (the default) or after the user taps the streaming pill's *Background* button, and it is released at the latest 15 minutes after the last input.

## VIBRATE

**Why we declare it**: In-game rumble events from the host (PlayStation-style force feedback) are routed to the phone's vibration motor via `MSG_RUMBLE` packets.

## CHANGE_WIFI_MULTICAST_STATE

**Why we declare it**: Required to receive mDNS / Bonjour service-discovery beacons from the Satellite running on the LAN. Without it, the phone cannot find Satellites announcing themselves on `_satellite._udp` over `224.0.0.251:5353`.

## INTERNET / ACCESS_NETWORK_STATE / ACCESS_WIFI_STATE

**Why we declare it**: Standard "we send and receive UDP packets on the local network" permissions. The HTTPS pairing handshake and the UDP gamepad stream both target the user's own LAN Satellite. The connections that leave the local network are few and each is listed in `PRIVACY.md`: crash diagnostics to Firebase Crashlytics (opt-out), the check for newer controller definitions against `dish.tinkernorth.com` (every build, data only, opt-out in Settings), Google Play Billing for tips in the Play build, and, in the GitHub build only, an update check against github.com.

## ACCESS_LOCAL_NETWORK

**Why we declare it**: Android 17 (API 37) gates connections to devices on the local network behind this permission, and Dish's whole purpose is talking to a Satellite or a Moonlight host on the user's own Wi-Fi: mDNS discovery, the pairing handshake and the UDP stream. On older Android versions the permission does nothing and `INTERNET` implies the access. It is requested at runtime on Android 17 and later, when Dish first needs to reach a host on the network. Declining leaves the app running but unable to find or reach a host on the network. Dish uses it for nothing but reaching the user's own hosts.

## Permissions Dish does NOT request (deliberate)

Worth calling out in the listing copy / reviewer notes:

- No location (any API level).
- No advertising ID (`com.google.android.gms.permission.AD_ID`). Firebase Analytics is deliberately omitted from the build to avoid auto-injection.
- No camera, contacts, calendar, SMS, call log, photos, or files.
- The microphone is the only sensitive permission Dish requests, it is opt-in per controller, and the audio it captures is never recorded or uploaded (see RECORD_AUDIO above).
