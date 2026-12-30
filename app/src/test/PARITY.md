# Parity: dish-android's own ledger

> **What this is.** The ledger for this client: what it does against the fleet's contracts, what
> is deferred and why, and every suppression and build-tool deprecation that is still in the tree.
> **A pull request that changes a row updates this file in the same change**, and a reviewer checks
> the row. Coverage is not mapped here: the suites under `app/src/test`, `app/src/androidTest` and
> `app/src/test/cpp` are the coverage truth and CI runs them. The cross-client matrix, with a column
> per client, is in `dish-mac`'s `Tests/PARITY.md`; this file holds Android's rows in the same
> vocabulary.
>
> Legend: works · shipped but not verified on real hardware · not available · deferred. Verified
> against the code on 2026-12-19.

## 1. What this client does

| Feature | State |
|---|---|
| Satellite protocol | 6 (`DISH_PROTOCOL_CURRENT`); offers 6, downgrades once inside 1 to 6 on a 409. `docs/contract.md` names the number and a test holds the two equal |
| Extended buttons (INPUT 17 bytes) | works on a session settled at 4; the cap is claimed only for a pad that sources the word |
| The PC's screen and sound (protocol 6) | works on phones, tablets and Google TV / Android TV / Fire TV (Home Play cards and TV lanes, PC detail Screen and sound, full-screen Play surface with live touch layers and phone/TV Play pill, D-pad PIN picker and QR/URL external link screen on TV, and background PC sound with `mediaPlayback` service and `MediaSession` on phones and tablets only), verified on emulators (API 24, 27, 28, 35 and Android TV API 36); real phone and TV hardware verification is still pending |
| Controller database | bundled copy, fetched update from `dish.tinkernorth.com/controllers/v1/` after launch and every six hours, size and SHA-256 checked, opt-out in Settings |
| Diagnostics bundle | works; the host `snapshot` is the Satellite's own view from `GET /api/connections/{id}/diagnostics` (Satellite 2.3.0), with the capabilities fallback for older ones |
| Steam Controllers (USB and Bluetooth LE) | shipped, not verified on hardware (`docs/usb-direct-mode-followups.md`, items 8 to 10) |
| USB Direct: Xbox One, USB rumble | shipped, not verified on hardware (followups items 1 and 7) |
| USB Direct: Switch Pro | started by what the pad sends (`SwitchStart`): a pad the kernel started streams untouched, a cold one is walked through the hid-nintendo order. Run on a Pixel 8 (kernel-started pad) by the maintainer; a cold Pro on an Android device is not run, and neither are the 8BitDo adapters and the N64 Online pad (followups item 2) |
| Distribution | GitHub universal APK (phones, tablets and TVs, self-update notice), Google Play AABs (phone/tablet bundle and separate `-Pdish.playFormFactor=tv` Android TV bundle, Play Billing tips), Amazon Appstore universal APK (32-bit Fire tablets and Fire TV through ARM translation) |

## 2. Deferred

| Item | Why it waits |
|---|---|
| Forwarding controllers connected to a TV (D-92) | a TV shows the PC's picture and sound while controllers stay paired to Dish on a phone; while TV-attached controllers are not forwarded, four rules hold on TV (no Controllers place in navigation, no bindings or Add a binding on Home, no Forwarded features in Settings, and Set up Dish skipped on launch) and all four lift together if TV controller forwarding is added later |
| Vendor low-latency decoder keys on real chips | `codec_keys.h` holds keys that other projects report, not the chip makers' own documentation; no phone or television has run them here (Qualcomm, Exynos, MediaTek, Amlogic, HiSilicon). A decoder that refuses them is started without them. The Amlogic HEVC and Realtek decoders are reported to start with `low-latency` and then stop showing pictures, so they are told nothing; what they do without it is unmeasured here |
| A moving picture on the Android 9 emulator | its H.264 encoder makes black from every input, so `ScreenViewerIntegrationTest` checks there that every frame arrives, is repaired and is shown, and on newer versions also that the picture moves |
| A picture that stays current on a decoder slower than 100 ms a picture | the protocol lets a viewer be behind for 100 ms at most, so frames that pile up at the start drain slowly there (`VerySlowDecoder` in `viewer_behind_test`: about 50 s at 300 ms a picture). No decoder in use is known to be that slow |
| Telling the PC why a viewer gave up | protocol 6 has no message for it: the app takes the picture off this device and shows the reason here only |
| `AMediaCodec`, AAudio and OpenSL ES under the lock and allocation laws | the native tests use stand-ins for them, so what those calls do inside is not measured |
| Sound at the device's own rate when that is not 48 kHz | the PC's sound is 48 kHz, and a player at another rate than the device's is kept off Android's fast path, so it sounds later there. Converting in the app would keep the path, as Android's own audio library Oboe does; it takes a device with another rate to show the gain, and the emulators (API 24 and 27) report 48 kHz |
| AV1, HDR and surround for the PC's screen | the first version is SDR, 8 bits, H.264 or HEVC, stereo |
| Baseline-profile generation on pull requests | `:baselineprofile:assembleBenchmarkRelease` compiles and assembles on every pull request in `android-ci.yml` so the generator module cannot bitrot, and `BaselineProfileFreshnessTest` (in `:app:checkArchitecture` / JVM unit tests) verifies BOTH `baseline-prof.txt` and `startup-prof.txt` on every PR (HRF `[HSP]+L` prefixes, exact JVM descriptors for required hot composables and core cold-startup symbols, zero stale non-synthetic `com/tinkernorth/dish/ui/` method or class rules, zero `ActiveBenchFixtureSeeder` rules, and zero `SetupInputActivity` startup leaks); Compose regressions are further gated on every PR by `:app:verifyComposeMetrics`, `ComposePerformanceRulesTest`, and `ComposePerformanceBudgetTest` (in `instrumented`). Full emulator profile generation runs on demand (`./gradlew :app:generateBaselineProfile`) and at tag-time in `release.yml` because it needs a dedicated ~15-minute KVM emulator lane; the release then runs `BaselineProfileFreshnessTest` on what was generated before it builds what ships, and the copy into `src` fails on a missing profile, because a generator run whose tests never started is reported as passed (`scripts/release_toolchain_test.py`) |
| The 32-bit ARM qemu lane on a laptop | the pacing-sensitive tests (`LockLaws.TheRunReachedEveryRoleAndEveryPath`, `send_path_bench_smoke`) miss their deadlines under qemu on a Mac; `ci-local.sh --with-armv7` runs it in a container on a machine you can leave alone, CI runs it on a runner |
| Vulnerability scanning of the fetched C sources | libsodium and Opus are fetched by CMake at configure time and pinned by version and SHA-256. OSV-Scanner reads no manifest for them, and CodeQL skips them (`.github/codeql/codeql-config.yml`). `.github/workflows/native-advisories.yml` now builds the components SBOM (`scripts/sbom.py`) and scans them by CPE with SHA-256-pinned Grype both weekly (between releases) and on every PR/push touching `CMakeLists.txt`, `app/gradle.lockfile`, or `scripts/sbom.py`, alongside the release hardening dry run |
| The upload to Google Play on pull requests | it needs `PLAY_SERVICE_ACCOUNT_JSON`, which a pull request does not get. A pull request installs the tools the same way ("Release tooling") and holds the workflows' `fastlane supply` options to the installed fastlane (`scripts/check_fastlane_options.py`); the upload itself is rehearsed by hand before a tag, with "Play Listing Sync" left on `validate_only` (CONTRIBUTING, "The dry run before the tag") |
| Ruby 4.0 for fastlane | fastlane runs on Ruby 3.4.13, the line 2.8.1 was released on and which is maintained until 2028-03. Ruby 4.0.10 is the current stable release. The install and fastlane's start are proven on every pull request, but supply's signed-in upload is not, so the move waits for a release window in which the dry run before the tag can prove it |
| The Amazon Appstore channel | built by `release.yml` and not uploaded: the `AMAZON_APPSTORE_*` secrets and variable are not set, so nothing publishes there (CONTRIBUTING, "The channels today") |
| What Google Play signs with | the bundle is uploaded signed with the release key, but the key Play signs delivered APKs with is in the Play Console (App integrity) and not readable from here, so whether the Play build installs over the GitHub APK is unconfirmed |
| Locking the Gradle plugin classpath | only the shipped runtime classpaths are locked (`app/gradle.lockfile`); build plugins remain unlocked intentionally because locking AGP/Firebase build-time transitive jars exposes OSV-Scanner to unshipped build-tool advisories |
| detekt's type-resolution rules | `./gradlew detekt` runs detekt without a classpath, so the 31 rules that are active by default and marked `@RequiresTypeResolution` in the 1.23.8 rule sources (`UnreachableCode`, `UnsafeCast`, `IgnoredReturnValue`, `RedundantSuspendModifier`, `UnnecessarySafeCall`, `VarCouldBeVal` and the rest) do not run. Under AGP's built-in Kotlin the 1.23.8 Gradle plugin, which this build no longer uses, registered no `detekt<Variant>` task (it waits for `kotlin-android`), and detekt given the `playDebug` classpath and `jvmTarget = "17"` by hand is not sound: its embedded Kotlin 2.0 compiler reads metadata up to 2.1.0, and everything this build compiles against is newer (`kotlin.Unit` 2.4.0, kotlinx-coroutines 2.2.0). Measured on 2026-11-29: 7,962 "compiled with an incompatible version of Kotlin" errors, then 399 findings, 334 `UnreachableCode` and 44 `RedundantSuspendModifier` among them, both false in the cases read (the body of a `scope.launch` in `TipJarSource`, a `suspend fun` in `PlayBillingGateway` that awaits the billing client). Upstream: https://github.com/detekt/detekt/issues/8865 (no 1.x release planned) and https://github.com/detekt/detekt/issues/8320 (built-in Kotlin, in the 2.0 line); 2.0 (`dev.detekt`) is still a pre-release and https://github.com/detekt/detekt/issues/9402 (generated classes under built-in Kotlin) is open. The default-locale number format that broke the pairing PIN is not among them: `ImplicitDefaultLocale` needs no type resolution and reads only `String.format(...)`, and `NumberFormatLocaleTest` holds it |
| `play/` documents against the Console | `CONTENT_RATING.md`, `DATA_SAFETY.md`, `PERMISSIONS_JUSTIFICATION.md` and `REVIEWER_NOTES.md` mirror what is declared by hand in the Play Console; each change to them needs the same change there |

## 3. Suppressions

Every suppression that predates the rule "warnings are fixed, never silenced" (CONTRIBUTING, "Zero
warnings"), found with a search for `@Suppress`, `@SuppressLint`, `tools:ignore`, `NOLINT`,
`noinspection`, `-Wno-` and any `lint.xml`, lint or detekt baseline (none of the last three exists).
Each is deferred because its real fix is outside this wave's reach; the reason and the fix are in the
row. Remove a row's suppression in the change that does the fix.

| File | Rule | Real fix | Why it waits |
|---|---|---|---|
| `ui/common/ActivityExtensions.kt` (`overridePendingTransitionLegacy`) | `DEPRECATION` | `overrideActivityTransition` everywhere, which needs minSdk 34 | minSdk is a platform floor (24) and does not move without the maintainer |
| `source/connection/NsdServiceResolver.kt` (`resolveViaListener`, `legacyHostAddress`) | `DEPRECATION` | `registerServiceInfoCallback` and `hostAddresses`, minSdk 34 | floor |
| `source/system/WifiLinkSource.kt` | `DEPRECATION` | the network's `TransportInfo` on every device, minSdk 31 | floor |
| `source/bluetooth/AndroidSteamGatt.kt` (`legacyConnect`) | `DEPRECATION` | `connectGatt(settings, executor, callback)`, minSdk 37 | floor |
| `source/bluetooth/AndroidSteamGatt.kt` (`onCharacteristicChanged`) | `OVERRIDE_DEPRECATION`, `DEPRECATION` | the value-carrying overload only, minSdk 33 | floor |
| `source/bluetooth/AndroidSteamGatt.kt` (`legacyWriteDescriptor`, `legacyWriteCharacteristic`) | `DEPRECATION` | `writeDescriptor(descriptor, value)` and the characteristic form, minSdk 33 | floor |
| `hotpath/input/RumbleRouter.kt` | `DEPRECATION` | `VibrationEffect` on every device, minSdk 26 | floor |
| `hotpath/input/InputDeviceVibrators.kt` | `DEPRECATION` | `InputDevice.getVibratorManager`, minSdk 31 | floor |
| `app/src/test/.../LegacyVibratorApi.kt` (two helpers) | `DEPRECATION` | none of its own: it exists to test the two rows above, and goes with them | follows `RumbleRouter` and `InputDeviceVibrators` |
| `core/net/TofuTrustManager.kt` | `CustomX509TrustManager` | none short of a CA: a Satellite's certificate is self-signed and pinned on first use, which the platform's network security config cannot express | the pairing design; a lint rule that cannot be satisfied |
| `core/net/moonlight/MoonlightCrypto.kt` | `GetInstance` | a protocol revision upstream: the Moonlight pairing prescribes AES-128-ECB blobs | a protocol this client does not own |
| `core/jni/PhysicalSlotNative.kt`, `core/jni/SlotReportNative.kt`, `hotpath/input/MoonlightGamepadBridge.kt` | `LongParameterList` | a parameter object, which costs an allocation or a `GetFieldID` per field per event on the input hot path | the JNI signature is the contract with `satellite_jni.cpp`; changing hot-path code to satisfy detekt is not a safe change in this wave |
| `app/src/main/cpp/CMakeLists.txt` (`sodium_static`) | `-Wno-unused-function`, `-Wno-unused-variable` | none in this tree: the warnings are in libsodium's own sources, which this build compiles without its configure step | third-party code |
| `app/build.gradle.kts` (`lint { informational += ... }`) | `AndroidGradlePluginVersion`, `GradleDependency`, `NewerVersionAvailable` lowered to informational | none: they fire when someone else publishes a release and say nothing about this code; Dependabot acts on them weekly | a maintainer decision: gating on them turns a green pull request red with nothing changed |
| `app/detekt.yml` | thresholds still above defaults (`TooManyFunctions` 30 for classes / 20 for objects, `LongParameterList` 10, `ReturnCount` 4, `LoopWithTooManyJumpStatements` 2, `MaxLineLength` 140, `CyclomaticComplexMethod` with `ignoreSimpleWhenEntries: true`), `LargeClass` (400, tightened below default 600) excluding tests and 10 untouched protocol/hotpath/Canvas legacy files, `TooManyFunctions` excluding tests and 10 untouched legacy files, `LateinitUsage` active (`ignoreAnnotated: ['Inject']`, 0 production excludes), `MagicNumber` off, `SwallowedException` ignoring `SerializationException` and `IllegalArgumentException` | name every constant; reduce remaining `ReturnCount` and legacy protocol/hotpath/Canvas `LargeClass` / `TooManyFunctions` counts without boxing hot-path primitive parameter lists | `LongParameterList` protects zero-allocation hot-path signatures; `LongMethod` (60), `ComplexCondition` (4), `CyclomaticComplexMethod` (15), `LateinitUsage`, and production `LargeClass` (400) meet or exceed detekt's defaults |

Fixed in this wave, each proven by the lint run that used to need it: `BluetoothPadLinkReader`'s two
`@SuppressLint("MissingPermission")`, by making each read do its permission-gated calls inside its own
`try` that catches `SecurityException`; and the three `tools:ignore="UseCompoundDrawables"` rows
(`activity_setup_usb.xml`, `activity_setup_bluetooth_host.xml`, `help_faq_row.xml`), by replacing each
`LinearLayout` row with `ConstraintLayout`.

## 4. Build tool warnings that are not ours to fix

`./gradlew --warning-mode fail --no-configuration-cache help` passes: no build script or plugin
of this build calls a Gradle API that Gradle has deprecated. CI's "Build, test, lint, format" job
runs it, so a change that brings one in fails. Until 2.10.0 that command failed on two notices,
both from the detekt Gradle plugin 1.23.8 (`io.gitlab.arturbosch.detekt`), detekt's latest stable
release (the only newer line, `dev.detekt` 2.0, is still a pre-release). detekt now runs from its
command-line tool (CONTRIBUTING.md, "What detekt reads"), and the notices went with the plugin:

| Notice | From | Upstream |
|---|---|---|
| `ReportingExtension.file(String)` is deprecated, removed in Gradle 10 | `DetektPlugin.apply` | https://github.com/detekt/detekt/issues/8452 (closed 2025-08-31; the 1.23.x plugin still makes the call) |
| `Configuration.setVisible(boolean)` is deprecated, removed in Gradle 11 | `DetektPlugin.configurePluginDependencies` | https://github.com/detekt/detekt/issues/9558 (closed 2026-08-07, three days after 2.0.0-alpha.6; the 1.23.x plugin still makes the call) |

When detekt 2.0 is stable, its Gradle plugin is the candidate to replace the command-line task,
once that command passes with it.

Three more lines appear in a build log and are no statement about this code:

| Line | From | Why it stays |
|---|---|---|
| `provider#androidx.startup.InitializationProvider was tagged at AndroidManifest.xml:17 to remove other declarations but no other declaration present` | the manifest merger, building an `androidTest` APK | false: it is the first of the merger's two passes over a test manifest. Built without the element, both test APKs declare the provider (2026-11-29, read with `aapt2 dump xmltree`), and the test process dies loading it. `scripts/check_test_apk_manifest.py` fails a test APK that declares it, in both emulator jobs |
| `This version only understands SDK XML versions up to 3 but an SDK XML file of version 4 was encountered` | `sdkmanager`, run by `reactivecircus/android-emulator-runner` 2.38.0 (its latest release) with the command-line tools it installs | the action picks that version; nothing here does |
| `[DEP0005] DeprecationWarning: Buffer() is deprecated` | Node, inside `actions/download-artifact` 8.0.2 | the action's own code |
