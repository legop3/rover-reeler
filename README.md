# rover-reeler
Human made FreeCAD model and a slopcoded root-only android app, for making a MultiRoombaRover integrated short-form content consumption device accessible by Roomba Rovers.

See [the project specification and implementation outline](DESIGN.md) for the agreed scope, architecture, behavior and initial release acceptance criteria.

## Repository layout

- [models/](models/): original FreeCAD project and exported 3MF print files.
- [firmware/](firmware/README.md): standalone optional ESP32 three-button controller firmware, wiring, build and flashing instructions. Download binaries from [Releases](https://github.com/legop3/rover-reeler/releases). Existing FreePBX Select keyboards can continue to be used without reflashing.
- [android/](android/README.md): Android appliance implementation and development setup. [Download the latest Android development APK](https://github.com/legop3/rover-reeler/releases/latest) from the release assets.
- [DESIGN.md](DESIGN.md): agreed scope and initial release acceptance criteria.
