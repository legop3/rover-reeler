# Android appliance

The first development milestone is the root-required setup and monitoring service. It is not a replacement for Key Mapper yet.

## Implemented in this milestone

- Native Kotlin application, foreground service and boot/update receiver.
- Root check using su and a fixed root operation to request overlay permission. Root is mandatory for the MRR connection. Configuration remains accessible for troubleshooting denied root.
- One bundled web configuration interface served on port 8080, displayed locally in a WebView or remotely at the phone's LAN IPv4 address. No application-level authentication; only use a trusted local network or VPN. Host and cross-origin mutation checks are not authentication.
- Atomic local settings storage, validation, live status, bounded in-memory event history and Android input device inventory.
- Floating human settings button when overlay permission is available. Full maintenance/resume lifecycle will be integrated with activity and input ownership; the current button opens configuration only.
- MRR spectator client with acknowledgement handling, reconnect, session snapshot/patch/resync, exact prefix-free help/status/modes commands and battery/charging/temperature alerts.
- Independent Android GitHub Actions build, unit tests and development APK artifacts.

## Not yet implemented

The activity lifecycle, controller learning and interception, actual media actions, inactivity sleep/wake, controller assignment alerts, Photo Booth, upload sharing, full maintenance mode, remote desktop, backup/restore UI and complete release/upgrade signing process remain future implementation work as specified in DESIGN.md. Do not disable your working input mapper yet.

## Development installation

Download the APK artifact from a successful Android app workflow. Install on the rooted phone, open Rover Reeler and grant the root manager request. Configure the MRR server origin, nickname and command name. The Overview shows the phone's LAN addresses. The app and remote browser share the same interface.

The CI development APK uses the runner's debug signing key. Different builds may not be upgrade-compatible; do not rely on preserving settings across CI APK upgrades until persistent release signing is configured. Local Gradle builds using the same debug keystore can be upgraded normally. A production release is not published by this workflow.

Local build with JDK 17, Gradle 8.9 and Android SDK platform 35:

```sh
cd android
gradle :app:testDebugUnitTest :app:assembleDebug
```

Actual root-manager, boot, overlay and Socket.IO behavior need verification on the target device. The unit tests exercise configuration, health transitions and the public command parser, not hardware integration.
