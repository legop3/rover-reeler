# Android appliance

The first development milestone is the root-required setup and monitoring service. It is not a replacement for Key Mapper yet.

## Implemented in this milestone

- Native Kotlin application, foreground service and boot/update receiver.
- Root check using su and a fixed root operation to request overlay permission. Root is mandatory for the MRR connection. Configuration remains accessible for troubleshooting denied root.
- One bundled React web configuration interface using the actual pinned upstream MRR CardFrame, shared styles and themes, served on port 8080, displayed locally in a WebView or remotely at the phone's LAN IPv4 address. No application-level authentication; only use a trusted local network or VPN. Host and cross-origin mutation checks are not authentication.
- Atomic local settings storage, validation, live status, bounded in-memory event history and Android input device inventory.
- Floating human settings button when overlay permission is available. Full maintenance/resume lifecycle will be integrated with activity and input ownership; the current button opens configuration only.
- MRR spectator client with acknowledgement handling, reconnect, session snapshot/patch/resync, exact prefix-free help/status/modes commands and battery/charging/temperature alerts.
- Independent Android GitHub Actions build, unit tests, development APK artifacts and automatic GitHub Releases publication after successful main-branch builds.

## Not yet implemented

The activity lifecycle, controller learning and interception, actual media actions, inactivity sleep/wake, controller assignment alerts, Photo Booth, upload sharing, full maintenance mode, remote desktop, backup/restore UI remain future implementation work as specified in DESIGN.md. Do not disable your working input mapper yet.

## Development installation

Download `rover-reeler.apk` from the [latest Android development release](https://github.com/legop3/rover-reeler/releases/latest). A successful main-branch Android build publishes the APK, SHA256SUMS and SIGNER-SHA256 under an immutable `android-<commit SHA>` tag. Pull requests build and test without publishing. Firmware releases use separate tags. Install on the rooted phone, open Rover Reeler and grant the root manager request. Configure the MRR server origin, nickname and command name. The Overview shows the phone's LAN addresses. The app and remote browser share the same interface.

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

Local build with JDK 17, Gradle 8.9, Node.js 22.13+, npm, Git and Android SDK platform 35. Gradle builds the frontend automatically, fetching only the pinned upstream MRR web UI source and bundling the generated assets into the APK:

```sh
cd android
gradle :app:testDebugUnitTest :app:assembleDebug
```

Actual root-manager, boot, overlay and Socket.IO behavior need verification on the target device. The unit tests exercise configuration, health transitions and the public command parser, not hardware integration.

## Web UI

The source lives in `android/web/`. It follows RoverTheater2's pinned upstream integration: `scripts/upstream.mjs` checks out the exact commit recorded in `upstream-revision.txt`, Vite imports upstream CardFrame and theme helpers, and Tailwind compiles the upstream styles. The context bridge supplies neutral spectator-independent UI state; it is not a second configuration backend. Theme preferences are local to each browser/WebView, while appliance settings remain in the existing phone API. No runtime CDN or MRR web server is needed. An up-to-date Android System WebView is required (Chromium 111 or newer for upstream Tailwind 4 styling).

CI runs the browser integration test against the compiled frontend and a fixture of the phone API, in addition to the Kotlin unit tests. Actual phone behavior still requires device testing. To run the browser test locally after the Gradle build: `cd android/web && npx playwright install chromium && npm test` from the repository root. Direct dependency versions and the upstream revision are pinned; npm transitive versions are not yet locked.
