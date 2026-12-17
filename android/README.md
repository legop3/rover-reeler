# Android appliance

The development build includes the physical controller, configurable app profiles, maintenance and idle/wake runtime. Device-specific behavior is not yet verified; keep the existing Key Mapper configuration available as a fallback.

## Implemented in this milestone

- Native Kotlin application, foreground service and boot/update receiver.
- Root check using su and a fixed root operation to request overlay permission. Root is mandatory for the MRR connection. Configuration remains accessible for troubleshooting denied root.
- One bundled React web configuration interface using the actual pinned upstream MRR CardFrame, shared styles and themes, served on port 8080, displayed locally in a WebView or remotely at the phone's LAN IPv4 address. No application-level authentication; only use a trusted local network or VPN. Host and cross-origin mutation checks are not authentication.
- Atomic local settings storage, validation, live status, bounded in-memory event history and Android input device inventory.
- Floating maintenance / resume button, also controlled by the shared web interface.
- Native USB/Bluetooth evdev discovery, explicit per-device button learning and bounded test sessions, key/hat press edge handling, exclusive interception of selected dedicated controller nodes, and controller disconnect/reconnect announcements.
- Shared serialized lifecycle for owner-created external app profiles, installed-app picker, screen-based teaching, ready-screen checks, startup navigation, bounded per-button action sequences and sound choices. New installs start with no activity profiles. Upgrade migration removes only exact untouched factory examples; owner-created and edited profiles are preserved. One persistent root broker owns controller discovery/grabs and fixed privileged operations; no per-scan su invocation.
- A shared interactive H.264 phone video stream in Activities and Phone screen, using the persistent root broker and the bundled scrcpy encoder, with Android screenrecord as a compatibility fallback. Common actions can be added directly, custom taps/swipes can be demonstrated on the video or with an explicit one-shot teaching overlay on the physical phone, and unsaved action sequences can be tested. Protected Android surfaces are not bypassed. No coordinate or resource-ID typing required.
- Prefix-free recreational selection of enabled activities by their configured command, and session usage counts; no administrative or simulated-button chat commands.
- MRR spectator client with acknowledgement handling, reconnect, session snapshot/patch/resync, exact prefix-free help/status/modes/stats and configured activity commands and battery/charging/temperature alerts.
- Independent Android GitHub Actions build, unit tests, development APK artifacts and automatic GitHub Releases publication after successful main-branch builds.

## Not yet implemented

Complete backup/restore UI, richer audio/brightness settings, broader directional-axis support and persistent per-activity usage statistics remain future implementation work as specified in DESIGN.md. Current native capture is for dedicated USB/Bluetooth keyboard or gamepad event nodes; it consumes the whole selected node while active, including unused inputs. Unselected nodes remain untouched. General-purpose forwarding of unrelated events from a selected shared keyboard is not implemented. Use the visual activity editor from another device on the trusted LAN, or use Record on the physical phone in the local editor to open the app, prepare its screen, record one tap/swipe and return to the same editor. Ordinary Android screenshot restrictions, unsupported accessibility controls, changed app layouts and actual root-manager/device compatibility still matter. The video uses the bundled scrcpy hardware encoder where supported, with Android screenrecord as an automatic compatibility fallback, and browser Media Source Extensions (H.264 playback required). A single viewer is supported in active or maintenance mode; the encoder reconnects on disconnect or a fallback recorder time limit. Remote touch/navigation is independent of the activity worker. Configuration/teaching still requires maintenance. The idle policy remains active during viewing. Actual latency, orientation changes, accessibility and one-shot gesture capture need verification on target devices. Arbitrary scripting, auto engagement, custom uploaded sounds and native Photo Booth are not implemented.

## Development installation

Download the versioned `rover-reeler-<versionName>.apk` (for example, `rover-reeler-0.5.0-dev.33.apk`) from the [latest Android development release](https://github.com/legop3/rover-reeler/releases/latest). CI uses an increasing Android version code (1000 + workflow run number), a version name containing the run number and a full commit revision displayed in the web interface. Local builds use version code 5 and are not intended as replacements for newer CI builds. A successful main-branch Android build publishes the versioned APK, SHA256SUMS (referencing its exact filename) and SIGNER-SHA256 under an immutable `android-<commit SHA>` tag. Pull requests build and test without publishing. Firmware releases use separate tags. Install on the rooted phone, open Rover Reeler and grant the root manager request. Configure the MRR server origin, nickname and command name. The Overview shows the phone's LAN addresses. The app and remote browser share the same interface.

Published APKs use the fixed public RSA-2048 signing test fixture from Android's apksig test suite, pinned to commit `fabf6f4ef793eb25c057cfb94542db136cb41872`. No repository secrets or manual key setup are needed. The signing job retrieves the fixture from the Android Open Source Project, verifies the signed APK against the pinned certificate, and publishes `SIGNER-SHA256`. This is an APK test fixture, not an Android OS platform signing key. Do not change the fixture or revision in routine development.

**Development trust limitation:** this is a shared public test identity, not a private project-specific key or publisher authentication. Anyone using the fixture could sign a compatible APK; install only trusted repository releases, especially because Reeler requests root. PR debug artifacts and ordinary local debug builds are not upgrade-compatible with published APKs. To build locally with the same development identity, assemble the unsigned release and run `bash android/scripts/sign-apk.sh android/app/build/outputs/apk/release/app-release-unsigned.apk dist/rover-reeler.apk` from the repository root with the Android SDK, curl and OpenSSL available.

### Migrating the earlier debug APK

Android cannot replace an installed APK signed by a different key. Before uninstalling an earlier CI debug build, use the running phone's web interface to record settings, or export them from a trusted LAN computer (replace PHONE_IP with the phone's actual address):

```sh
curl -fsS http://PHONE_IP:8080/api/state | jq -e '.config' > reeler-config.json
```

After installing the first persistently signed APK, open the app, grant root again, then restore the exported settings:

```sh
curl -fsS http://PHONE_IP:8080/api/config \
  -H 'Content-Type: application/json' -H 'X-Reeler-Request: 1' \
  --data-binary @reeler-config.json
```

The backup covers the existing appliance configuration, not event history or browser-local theme preferences. Future updates signed with the same certificate can be installed over the existing app without losing settings.

Local build with JDK 17, Gradle 8.9, Node.js 22.13+, npm, Git, Android SDK platform 35 and NDK 27.2.12479018. Gradle builds the frontend automatically, fetching only the pinned upstream MRR web UI source and bundling the generated assets into the APK:

```sh
cd android
gradle :app:testDebugUnitTest :app:assembleDebug
```

### Test the physical appliance

1. Install the updated APK over the persistently signed previous build. Open Rover Reeler, check root and media accessibility status. Install/sign into the apps you want to use normally. Make sure the phone has no screen lock.
2. In Controller, enter maintenance, choose the dedicated rover keyboard/gamepad, then learn front left, front right and side by pressing the physical controls. Learn each distinct input. Use Test learned buttons to check assignments without media actions. Learning/test automatically end after 30 seconds.
3. Open Activities from a LAN browser in maintenance. Add activity, choose an installed app, open it on the phone, and use the screen preview to navigate normally. Choose Teach startup, Teach ready screen or a physical button. Add common actions directly, click an actual UI element on the live video, and choose the detected element from the outlined candidates. The saved selector uses the element identity and hierarchy context, never a screen coordinate. Position taps and swipes are an explicit separate recording mode; no silent fallback. Repeated selectors require the matching group size to remain unchanged. The default selector preserves action descriptions such as Like versus Unlike; an unambiguous resource-ID-only match is an explicit alternative for controls whose labels should be allowed to change. Local physical teaching remains optional. Test startup launches the selected app, waits for its foreground screen, executes any configured startup navigation, and verifies the ready screen. It works even with no startup steps and uses the same preparation path as runtime. Test each draft action in maintenance before saving. Enable the activity after teaching at least one button, save, select it, disable the old Key Mapper mappings and Resume appliance. Test with actual physical controls.
4. Verify one press per action, holding a button, disconnect/reconnect, maintenance allowing normal Android input, switching activities, and sleep after configured physical inactivity. Press a mapped button while asleep: wake, restore the selected short-video surface and attempt the intended action once. Test with MRR disconnected and after reboot. The overlay is a gear in active mode and resume triangle in maintenance; opening the Android configuration app also enters maintenance.
5. Try `reeler` to see the actual current activity, button mappings, available activity commands and station status. Use `reeler status`, `reeler modes`, the activity's configured command or `reeler stats`. An active selection announces verified readiness or failure, and repeating an already-ready selection does not restart it. While asleep, selection does not wake the display. While paused, selection explains that the operator must use Resume appliance in Reeler; public chat cannot leave maintenance or simulate physical buttons.

CI checks host native compilation, native Android ABI packaging, Kotlin unit tests and browser configuration interactions against a fixture. Actual evdev grabs, Bluetooth identity across reconnects, root-manager behavior, Android app launch, H.264 capture, physical teaching overlay, screen input, sleep/wake, media UI recognition and gestures need target-device validation. Counts record accepted presses and dispatched action requests, not confirmed video navigation or likes.

## Web UI

The source lives in `android/web/`. It follows RoverTheater2's pinned upstream integration: `scripts/upstream.mjs` checks out the exact commit recorded in `upstream-revision.txt`, Vite imports upstream CardFrame and theme helpers, and Tailwind compiles the upstream styles. The context bridge supplies neutral spectator-independent UI state; it is not a second configuration backend. Theme preferences are local to each browser/WebView, while appliance settings remain in the existing phone API. No runtime CDN or MRR web server is needed. An up-to-date Android System WebView is required (Chromium 111 or newer for upstream Tailwind 4 styling).

CI runs the browser integration test against the compiled frontend and a fixture of the phone API, in addition to the Kotlin unit tests. Actual phone behavior still requires device testing. The browser test uses a pre-generated synthetic H.264 stream, not a mocked image element, and requires decoded video frames before testing remote touch teaching. It uses Google Chrome via Playwright's `chrome` channel because the bundled Chromium build may lack H.264 support. To run it locally after the Gradle build: `cd android/web && npx playwright install chrome && npm test` from the repository root. Direct dependency versions and the upstream revision are pinned; npm transitive versions are not yet locked.

### Interactive screen capture

The APK bundles the official pinned scrcpy v3.3.4 Android server (Apache-2.0, source: https://github.com/Genymobile/scrcpy/tree/v3.3.4). Gradle verifies its SHA-256 before packaging. Reeler launches it through the existing privileged broker and connects over a private local Android socket; ADB, a desktop installation of scrcpy, and additional root prompts are not required. Only video is enabled. The preview uses complete H.264 access units with source presentation times, a 30 FPS ceiling, one-second keyframes, and repeated frames for idle screens. If the interactive encoder cannot start or repeatedly produces no playable video, the previous Android screen recorder is used automatically for compatibility. Actual capture and input latency still require target-device validation.

### Native Photo Booth

Use Activities → Add Photo Booth. Choose front or rear camera, effects, countdown, countdown sounds, JPEG quality, optional branding and shutter sound. Save, choose Enable camera & preview (this grants the declared Android camera permission through the existing root broker), then select the profile and Resume appliance. No accessibility mapping is required for the native activity. The left and side buttons cycle effects; front right starts the countdown. Only a physical press can capture a photo; the setup preview cannot capture. The camera is released on sleep, maintenance and activity changes. The preview and JPEG share the same filtered frame (bounded to a roughly 720p-class camera mode where available). Captures are retained in the Activities photo gallery, which provides local download/delete and explicit share/retry. The library refuses new photos at 100 images or 128 MiB, and never automatically deletes originals.

Photo sharing is opt-in per profile. Catbox is the default: anonymous uploads need no account or API key. Anonymous images are retained until two years of inactivity and cannot be routinely deleted remotely. Catbox is for non-commercial use unless approved by the host. ImgBB remains available with an API key and configurable expiration; existing keyed profiles retain their provider. Uploads run directly from the phone. Catbox's FAQ reports DNS filtering on some Spectrum configurations; check the phone network if name resolution fails. Only direct HTTPS image URLs are sent to the currently configured MRR instance; the saved photo is never sent to a different instance automatically. The persistent queue waits for MRR connectivity and configured sharing. Upload and chat acknowledgments are tracked separately; interrupted or ambiguous deliveries require an explicit retry after checking the host/chat. Disabling sharing pauses pending work. Hosted images may be public and local deletion does not delete hosted copies. No MRR changes or companion server are required.

The native activity runtime and external app runtime share Station's power, controller, chat selection, cancellation and readiness machinery. Camera hardware, actual photo upload and MRR embedding still require a device and configured hosting account for verification.

Physical input is event-driven. Distinct presses are queued in order (up to four waiting), with a short debounce and three-second ordinary request lifetime. The first press during wake/preparation can wait up to 60 seconds. Android gestures and configured multi-step actions execute sequentially because overlapping gestures cancel each other. Overview reports queued requests, and the last action's queue and execution times; stats report rejected/expired inputs.
