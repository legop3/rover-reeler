# Rover Reeler: design and implementation outline

Status: agreed initial design, implementation in progress. See [current Android implementation status](android/README.md). Follow [AGENTS.md](AGENTS.md).

## Purpose and scope

Rover Reeler is a dedicated rooted Android appliance for MultiRoombaRover (MRR). Rovers drive up to the physical station and interact through three buttons. They cannot touch the phone's screen. Humans maintain the phone through its configuration interface; MRR participants select recreational activities through chat.

Replace the existing collection of input-remapping, automation, power-management and remote-control apps with one cohesive standalone application. The existing Key Mapper configuration is a guideline for the current workflow, not a specification for exact keycodes, gestures, timings, sounds or workarounds.

The initial target is a OnePlus 6 running LineageOS with no screen lock. Do not hardcode the phone, screen resolution, existing ESP32 controller or MRR server.

### Initial activities

| Activity | Front left | Front right | Side |
| --- | --- | --- | --- |
| Instagram Reels | Next reel | Like | Previous reel |
| YouTube Shorts | Next short | Like | Previous short |
| Photo Booth | Next effect | Take photo | Previous effect |

External activities are owner-created, editable profiles for any installed launchable Android application. Do not seed unverified profiles. Start empty and let the owner teach the apps they actually install. Never hardcode runtime adapters. Each profile has an enabled flag, name, unique recreational chat command, app, optional readiness target and startup navigation, three bounded physical action sequences and per-button sound choices. Adding a profile never requires an APK rebuild. Native activities such as Photo Booth use the same lifecycle. Games, soundboards, jukeboxes, virtual pets and other native activities are future possibilities, not initial-release requirements. Do not build a general-purpose automation platform, scripting engine, plugin marketplace or input remapper.

## Architecture

Use a native Kotlin Android application with mandatory root access. There is one supported operating architecture, not separate rooted and unrooted implementations. Use established Android/Linux mechanisms and suitable existing implementations wherever practical. Keep privileged operations narrowly scoped; do not disable SELinux or Android security globally.

A single appliance core owns persistent configuration, state, activity lifecycle, foreground ownership, maintenance, input routing and display behavior. Each activity implements a common contract for activation, deactivation, readiness, recovery, three-button actions, settings and status. Media adapters and native activities share the same contract.

One persistent privileged subprocess owns evdev discovery/grabs and fixed root operations for the entire service lifetime; never start su on each scan or action. Shared services own display/power, camera, audio, networking, uploads, storage, health monitoring and diagnostics. Avoid competing mechanisms for the same resources.

Physical input, recreational MRR commands and administration requests enter through separate, appropriate core operations. Only actual physical input triggers the recreational three-button actions. Switching activities is a coordinated lifecycle transition, not simply launching another Android application.

Everything runs on the phone. No companion server, Key Mapper, Tasker, persistent external ADB connection or mandatory custom ESP32 firmware.

## Physical controls

- Support Android/Linux-compatible input devices, including Bluetooth Classic and BLE HID keyboards/gamepads, USB keyboards/gamepads and other suitable input devices. Recommend the dedicated Reeler ESP32 controller, with one firmware target, built-in power-bank keep-alive, three GPIO inputs and two status LEDs. Remove the inherited HID firmware, not Android HID support.
- Native BLE uses nonconnectable legacy 1M advertisements and filtered scanning, stable controller IDs, boot nonces, event sequences, bounded retries and duplicate suppression. No OS pairing, GATT connection or connection prerequisite. Receipt acknowledgments are best effort. Phone state is independently broadcast to registered controllers, with awake/asleep/maintenance/unavailable LED behavior. Refer to firmware/PROTOCOL.md for the wire contract.
- Use a common physical controller inventory and learning workflow for native connectionless BLE and privileged Linux evdev input. Native BLE bypasses evdev; the owner learns three controls by pressing them, without editing files or entering keycodes. Preserve existing HID/USB configurations.
- Support key/button events and suitable directional axes, device discovery, stable device identification across reconnects, and multiple assigned devices where needed.
- Suppress mapped inputs so they do not generate unintended foreground application events. Preserve unrelated human input. Account for device-wide grabs and forwarding when selecting the implementation.
- Debounce inputs; handle held buttons, concurrent presses and disconnects. Dispatch immediately on physical edges and worker completion, with at most one pending edge that expires after 180 ms during normal operation. Preserve the first wake request, and never interrupt a gesture or replay uncertain actions. One deliberate press produces at most one action, with no automatic engagement repeats.
- Display per-device and per-button availability, live input testing and configurable audible feedback.
- The existing ESP32 Bluetooth keyboard must work, but A/B/C mappings are not mandatory.

## Appliance lifecycle and power

- Start automatically after reboot and restore the selected enabled activity. The target has no screen lock; a separate locked/pre-unlock mode is outside initial scope.
- Recover from ordinary application crashes, unexpected screens and service interruptions. Verify readiness, avoid blind repeated gestures or uncontrolled restart loops, and report failures requiring human attention.
- Use actual rover input for the inactivity timer, regardless of continuous media playback. Turn off the display after a configurable idle interval.
- A button press while asleep wakes the display, restores the activity if needed and performs the requested action when ready. Serialize transitions and prevent stale or duplicate actions.
- Keep the service, input monitoring and MRR connection operational while the display sleeps. Local interaction must not depend on MRR connectivity.
- Centralize brightness, volume, idle/wake behavior and audio feedback.
- Provide a small persistent human-touchable floating maintenance button over the active application, including external media apps. Entering maintenance releases input interception and suspends automatic foreground restoration and appliance-managed inactivity so a human can operate Android normally. Provide an obvious resume control.
- Maintenance is also available through the administration interface. Maintenance suspends appliance automation, not remote desktop. An operator may use the Android screen during normal operation without implicitly pausing the station.

## Configurable external app activities

Use ordinary Android UI interaction mechanisms. The owner selects installed apps from the launcher inventory, opens them in the shared remote phone view, and teaches startup navigation, optional readiness and each physical button by demonstrating taps, swipes or keys. The editor offers common swipe/navigation actions directly, selects a unique semantic UI control or derives relative coordinates internally, and can capture one explicitly requested touch demonstration on the physical phone using a temporary overlay. It must not require typing resource IDs or coordinates. Test draft sequences before saving. Test startup must launch the selected app, wait for its foreground surface, run any configured startup steps and verify the ready screen, including app-only profiles with no extra steps. Runtime preparation shares that workflow. Support bounded named UI clicks, relative taps/swipes, navigation/media keys and waits. Startup navigation is taught explicitly, with no background button-action execution or repeated engagement. Check foreground ownership before each step. Navigate to the configured surface, observe readiness and execute one requested physical action sequence. Prefer semantic UI elements and resource IDs where reliable; use resolution-independent gestures where needed.

Design intuitive behavior rather than porting the old Key Mapper macros literally. Report missing or unsupported apps, failed navigation and unavailable content clearly.

This is a physical input adapter, not an autonomous engagement bot. Do not use private media APIs, modify third-party media apps, spoof identities, scrape content, manufacture engagement, automate liking/swiping without a physical press, or use anti-detection tricks. Stop and report security challenges or restrictions for human attention. Ordinary input mechanisms do not guarantee immunity from third-party restrictions or compliance with every service's terms.

## Photo Booth

- Native fullscreen front-camera preview, readable through a rover camera.
- Left/side buttons cycle effects; right button initiates capture.
- Clear visual and audible countdown, shutter sound, capture feedback and captured-photo preview, followed by return to live preview. Prevent overlapping captures.
- Configurable effects, quality and optional framing/branding. Activate the camera only while needed and release it on sleep, maintenance or activity exit.
- Compress photos locally and strip unnecessary metadata. Preserve captured originals without a count, total-byte or free-space admission quota. Attempt local saving for every capture. If saving fails and sharing is enabled, attempt hosting through a bounded temporary memory fallback, with visible failure if resources or connectivity cannot retain the image. Never silently delete existing originals.
- Upload directly from the phone to a replaceable free image-hosting API. Catbox is the default anonymous provider for non-commercial photo sharing, with ImgBB as an optional keyed provider. Verify provider availability, limits, direct image URL support and retention. Configure credentials and expiration where supported.
- Photo sharing must be enabled/configured by the owner. Explain that shared image URLs may be public. Never upload camera previews or silently capture photos.
- After successful upload, post the direct image URL in MRR chat so its existing image embedding can display it. No upstream MRR changes or MRR-hosted photo storage.
- Do not block normal interactions during uploads. Bound queued work, temporary storage and retries. Handle outages and avoid duplicate posts; surface ambiguous delivery outcomes instead of promising exactly-once delivery where the underlying API cannot guarantee it.

## MRR spectator bot

Use the existing [spectator bot protocol](https://github.com/legop3/MultiRoombaRover/blob/main/docs/spectator-bot.md). No upstream MRR modifications are intended.

- Configure MRR URL, nickname and command name (default: reeler). Multiple stations can use different names.
- Use Socket.IO and its supported transports. Restore nickname and spectator role after each reconnect. Check acknowledgement responses and expose errors.
- Maintain session state from snapshots and ordered JSON patches. Request resynchronization on missing revisions and clear stale connection state on disconnect.
- Read live chat and send bot-tagged responses. Ignore historical chat, own messages and replayed commands. Prevent loops and chat flooding.
- Support activity selection, help, status, usage statistics, meaningful activity announcements, health alerts and photo sharing.
- Stay connected during display sleep and maintenance, reporting actual availability.
- While asleep, a requested activity may be prepared for the next physical interaction without unnecessary display wake.
- MRR outages must not interrupt local controls or the active activity.

### Public commands

No punctuation prefix. Commands are case-insensitive and match the configured command name at a word boundary. Match supported commands rather than interpreting arbitrary chat as instructions.

| Chat message | Behavior |
| --- | --- |
| reeler | Current activity and available commands |
| reeler help | Brief activity command directory |
| reeler modes | List enabled activities |
| reeler instagram | Select Instagram Reels |
| reeler youtube | Select YouTube Shorts |
| reeler photo | Select Photo Booth |
| reeler status | Report activity, health and availability |
| reeler stats | Report usage statistics |

Only enabled/available activities can be selected. Responses reflect actual success or failure, not merely receipt. Help lists enabled activity commands and the status/stats commands without diagnostic details; explicit status, modes and selection responses retain operational information. Active switches acknowledge preparation and announce verified readiness or failure; repeated ready selections do not restart the app. In maintenance the response explicitly directs the operator to Resume appliance, without allowing public chat to exit maintenance. Coordinate simultaneous requests through the activity manager.

No administrative chat commands, configuration editing, reboot, arbitrary app launching, remote shell or simulated button presses. Public activity selection is recreational, not administration. Rovers must physically visit the device to participate.

## Health monitoring and alerts

Maintain health independently of the current activity:

- Phone battery percentage, charging state, external power, temperature and uptime.
- Availability of actual assigned input devices and each physical button, including partial availability.
- Display state, activity readiness, maintenance, MRR connectivity, camera and upload failures.
- Usage statistics: accepted presses by control/activity, confirmed media actions where observable, photos captured/shared and activity duration. Distinguish attempted actions from confirmed outcomes. Do not guess which rover pressed a button.

Announce meaningful transitions in MRR chat: charging started/stopped, low and critical battery, recovery, excessive battery temperature, input device disconnect/reconnect and significant activity/camera/upload failures. Provide sensible configurable thresholds (initial low/critical defaults: 20%/5%), notification preferences, hysteresis, disconnect grace periods and deduplication. No message for every button press or ordinary battery percentage change.

If MRR is offline, retain current health state and report outstanding problems on reconnect instead of replaying a backlog of obsolete warnings. Keep a bounded timestamped diagnostic event history.

## Administration interface

**Required upstream UI:** Use MultiRoombaRover's actual CardFrame, shared global styles, theme catalog and layout conventions, fetched at a pinned upstream commit at build time, as RoverTheater2 does. Bridge only the MRR-specific session/settings context. Do not fork or imitate the shared components or introduce a separate visual design system. Bundle the compiled frontend in the APK so neither the Android WebView nor a remote browser depends on the MRR server or a CDN to render configuration.

Host a web configuration interface directly on the phone. The Android app displays that same locally hosted website through a WebView. Local and remote administration share one frontend, one backend and one persistent configuration model.

No application-level authentication is required by the owner. This is a trusted-LAN or trusted-VPN service; anyone who can reach it may administer the rooted appliance. Do not expose it to the public internet or untrusted networks. Limit privileged operations to appliance management, never a generic root shell. Validate requests and configuration and protect local APIs against unintended cross-origin requests.

Organize around the complete owner workflow:

| Area | Responsibilities |
| --- | --- |
| Overview | Activity, readiness, battery, controller, MRR, display, statistics, recent events |
| Activities | Enable, select and configure media adapters and Photo Booth |
| Controller | Discover devices, learn/reassign controls, test inputs |
| MRR | Connection, nickname, command name, recreational commands and notifications |
| Photo Booth settings | Front camera, effects, image quality, hosting and retention |
| Audio | Volume and feedback sounds |
| Display and power | Brightness, idle/wake behavior, health thresholds |
| Remote desktop | Live screen viewing and human maintenance control |
| System | Root/setup status, maintenance, diagnostics, logs, updates, configuration backup/restore |

These are functional areas, not necessarily separate pages. Keep related settings together and do not duplicate settings between Activities and Photo Booth.

Include integrated remote desktop for human maintenance of the actual Android screen, with continuous encoded video and interactive control. The video encoder and interactive remote input are independent of the activity worker and available in both active and maintenance modes; never poll screenshots as a substitute for video. Remote input does not implicitly change maintenance or prevent display sleep. Teaching and activity tests require maintenance. Use proven capture, encoding and input implementations where practical. It must work directly over the local network without a persistent external ADB connection, companion server or separate manually operated remote desktop app. Coordinate display/camera resources and foreground ownership. No public exposure or MRR-chat remote control.

Provide minimal guided first-run setup, sensible defaults, validated persistent settings, safe migrations and export/import. Avoid manual source edits or environment variables for ordinary use.

## Distribution and reliability

- Single installable APK containing the web UI and required native components. Automated GitHub Actions APK builds, tests and downloadable artifacts. Manage any necessary root boot integration as part of setup.
- Preserve configuration during upgrades. Document installation and recovery.
- Bound retries, logs, memory, temporary media and pending work. Preserve irreplaceable user data. Report failures honestly and recover automatically where appropriate.
- Root input interception, Android application interaction and remote desktop are established capabilities. Reuse proven approaches rather than treating them as speculative features. Validate their integration and compatibility on actual target hardware.
- Do not add a separate unrooted implementation or spend initial effort supporting screen-locked devices.

## Implementation outline

1. Establish APK/build/test pipeline, persistent configuration, shared local web UI, root service, automatic boot lifecycle, maintenance overlay and diagnostics.
2. Implement the activity manager, hardware input learning/interception, power management and health state. Test reconnects, screen sleep/wake and maintenance on hardware early.
3. Implement Instagram and YouTube media adapters, including readiness, recovery and one-action-per-press behavior.
4. Integrate the MRR spectator bot, session synchronization, prefix-free recreational commands, usage statistics and health announcements.
5. Implement native Photo Booth, bounded upload/share workflow and integrated remote desktop.
6. Exercise the complete appliance workflow, simplify setup, verify upgrade/recovery behavior and document installation.

These are dependency-oriented work areas, not independent throwaway prototypes or permission to omit later requirements. Integrate and test the system as it grows.

## Initial release acceptance

The initial release is not complete until the following can be demonstrated:

- Install and configure from one APK using the same web interface locally and remotely; grant root and learn three physical controls without editing files. Automatically provision only Reeler's declared permissions and required device services through the persistent root broker, preserve other accessibility services, verify actual app-side state, and retry missing state at bounded intervals. Root approval is the intended only manual permission step.
- Cold boot into the chosen activity without human intervention on the target phone with no screen lock; recover from process/service restarts and preserve settings across upgrades.
- Use the native controller and representative HID/USB devices; verify one action per press, held buttons, power interruptions without reconnecting, screen-off reception, LED state, duplicate suppression, multiple identities, stale packet rejection, and unaffected human input. Measure cold boot to first usable press and awake reception latency, and run continuous 24-hour hardware acceptance.
- Sleep during continuous playback after physical inactivity and wake/act on the next press.
- Navigate both media activities, switch between them and Photo Booth, recover from ordinary failures and stop at security challenges.
- Enter maintenance through the floating onscreen button or web interface, use Android normally including integrated remote desktop, then resume without competing automation.
- Capture a real front-camera photo, upload it and display it as an inline MRR chat image; handle slow/failed uploads and connectivity interruptions without duplicate posts where delivery is known.
- Join MRR as a spectator, handle recreational commands and session revisions, reconnect, report battery/controller transitions and prevent chat history or public commands from triggering physical or privileged actions.
- Operate locally while MRR is offline; report outstanding problems after reconnect without flooding chat.
- Verify bounded resources, diagnostics, configuration backup/restore and CI build/test results.

Record what has been unit-tested, integration-tested and actually verified on hardware. A successful APK build alone is not completion.

## Android update lifecycle

Check only official versioned Android releases. Validate HTTPS origin/redirects, size, checksum, package, strictly increasing version code and installed signing identity before an in-place root-broker upgrade. The public development signer is not publisher authentication. Manual install and optional unattended idle/sleep install share one updater, with bounded downloads, visible progress, quiescent activity/desktop/photo handling, durable attempt tracking, and package-replaced restart. Preserve configuration and photos, never uninstall or downgrade, and block repeated automatic attempts for a failed release. Verify the new running build rather than claiming success from a pre-restart shell response.

## Unified display lifecycle

Wake, activity preparation, live input, display sleep and remote interaction share one monotonic lifecycle. A wake press is never an action; activity recovery never persists a maintenance state. Keep the controller transport alive while armed, independently of activity readiness. Remote operations and camera capture renew or hold the idle deadline. Retry transient readiness failures with backoff, but never replay an uncertain action. Photo URL publication waits for a durable settling deadline and a successful read-only public-image check before committing the existing chat delivery transition.

## Rooted BLE scan policy

A dedicated rooted appliance requires low-latency reception independent of display state. Android can downgrade the requested scan mode and schedule a forced timeout when registering a scanner. Reuse the root provisioning worker and fixed broker operations to configure and read back AOSP scan parameters; do not alter firmware edge lifetimes or queue stale actions to compensate. Re-register only after successful initial policy setup or repaired settings. A settings readback is not proof of effective vendor radio behavior; measured advertisement delivery and device testing remain necessary. Legacy Android may not expose a configurable timeout.

## Appliance presentation and power notifications

Health transitions remain one detector and one log; filter public delivery according to the selected power announcement policy, keeping battery and thermal events separate. The phone presentation is a read-only projection of DisplayCycle and existing hold conditions, with no independent sleep/wake timers. The appliance service owns the floating control and delegates the single-message, opaque black presentation to the existing accessibility service. A trusted, non-focusable, non-touchable accessibility window preserves underlying activity navigation without the Android 12 untrusted-touch restriction. No opaque application-overlay fallback. Maintenance and remote interaction take precedence; never delay an activity becoming ready for branding. The chat instruction and countdown share the idle deadline; the overlay does not keep the display awake and is removed when the physical screen sleeps. The updater is a Settings-only card; its underlying lifecycle remains unchanged.

Photo Booth camera geometry is selected independently of screen geometry. Prefer the closest active-array aspect ratio within the hard processing limit, with the original preview pixel budget preferred among near-equivalent choices. Keep a single processed frame for the displayed preview and saved JPEG. Use one adaptive high-contrast message region outside the image, with one cancellable idle prompt sequence owned by the foreground booth; countdown and saving take precedence. Effect catalog changes preserve explicit selections and migrate only legacy all-effects profiles.

Separate physical action outcome from app readiness: retain the executor's failure reason even when a later probe is READY. Individual input failures remain local diagnostics, deduplicated by control until success or reset. Public availability notices are reserved for sustained recovery failure, with one notice per episode and no duplicate after an explicit selection failure response.

Attention runs share Station ownership of display lifecycle. The main-thread signal renderer uses the same bounded monotonic deadline and stops on cancellation. MRR audience data is derived from valid session snapshots; invalidated sessions are not treated as live. Activity timeouts inherit the global default unless explicitly overridden. Photo strips are composed on the existing capture I/O worker and use the same storage/upload pipeline. Backup restore is a validated, atomic configuration replacement in maintenance.
