# rover-reeler
Human made FreeCAD model and a slopcoded root-only android app, for making a MultiRoombaRover integrated short-form content consumption device accessible by Roomba Rovers.

See [the project specification and implementation outline](DESIGN.md) for the agreed scope, architecture, behavior and initial release acceptance criteria.

## Repository layout

- [models/](models/): original FreeCAD project and exported 3MF print files.
- [firmware/](firmware/README.md): native connectionless BLE ESP32 controller firmware with built-in power-bank keep-alive, two LEDs, wiring and flashing instructions. Download binaries from [Releases](https://github.com/legop3/rover-reeler/releases). Ordinary USB and Bluetooth input devices remain supported by the Android app.
- [android/](android/README.md): Android appliance implementation and development setup. [Download the latest Android development APK](https://github.com/legop3/rover-reeler/releases/latest) from the release assets.
- [DESIGN.md](DESIGN.md): agreed scope and initial release acceptance criteria.
