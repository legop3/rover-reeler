# ESP32 controller firmware

The controller is optional: Rover Reeler will support ordinary compatible input devices. If your existing FreePBX Select keyboard is already working, **do not reflash it just because the project moved**.

The firmware source and build configuration are copied unchanged from [FreePBX Select at 201614345a05](https://github.com/legop3/freepbxselect/tree/201614345a051aa5f124963ecc1acc35fc3ba4d9/firmware), using ESP-IDF 5.4.5. Bluetooth names, HID descriptors, GPIO assignments, debounce, pulse timing, reconnect policy and keep-alive behavior are intentionally preserved. The source follows Espressif's public-domain HID example, as noted in main.c. FreePBX Select itself is not required and is not modified.

## Hardware

Use an original ESP32 with Classic Bluetooth (WROOM-32/WROVER), not an ESP32-S3, C3 or C6. Connect normally open switches between the selected GPIO and GND. The firmware enables internal pull-ups.

| GPIO | Keyboard | Gamepad |
| --- | --- | --- |
| 25 | A | Button 1 / D-pad left |
| 26 | B | Button 2 / D-pad up |
| 27 | C | Button 3 / D-pad right |

The Android app will learn the physical controls; it will not assume which GPIO is next, like or previous.

Optional status LED: GPIO 23 through a 330–470 ohm resistor to the LED anode, cathode to GND. Flashes twice per second when HID is disconnected, solid when connected.

## Variants

| Variant | Bluetooth name | Merged image | Application image |
| --- | --- | --- | --- |
| Keyboard (recommended for new Reeler controllers) | FreePBX Select Keyboard | freepbxselect-keyboard.bin | freepbxselect_keyboard.bin |
| Keyboard with power-bank keep-alive | FreePBX Select Keyboard | freepbxselect-keyboard-keepalive.bin | freepbxselect_keyboard_keepalive.bin |
| Gamepad | FreePBX Select Gamepad | freepbxselect-gamepad.bin | freepbxselect_gamepad.bin |

The keyboard sends one key pulse per deliberate press, including when held. The keep-alive variant deliberately loads both CPU cores at 240 MHz for two seconds every five seconds, below the priority of button handling and Bluetooth. Its effectiveness depends on the power bank; it consumes extra battery and cannot bridge a power interruption. The regular and keep-alive keyboard share the same HID identity.

The controller reconnects immediately to the saved host on startup or established-link loss, with fixed 500 ms retries after failed attempts. ESP-IDF retries HCI 0x0B collisions at one-second intervals (up to ten retries). A stalled connection is restarted after ten seconds; initialization retains its 60-second timeout.

## Releases

Download the selected variant from [GitHub Releases](https://github.com/legop3/rover-reeler/releases). Firmware releases have tags beginning with `firmware-` followed by the source commit SHA. They are separate from future Android app releases and do not take over the repository's latest-release designation. Each contains all three merged images, their individual flash components, this guide and SHA256SUMS. Actions builds and tests firmware changes on main and pull requests; successful main builds publish automatically. Manual builds on main also publish if a release for that commit does not already exist.

Check downloads with `sha256sum -c SHA256SUMS` after downloading all binary assets, or compare the checksum of the selected file against the list.

## Flashing

Install esptool (for example with pipx) and connect the ESP32 over USB. Replace /dev/ttyUSB0 with your actual serial device. Commands use esptool v5 syntax; esptool v4 uses `write_flash` instead of `write-flash`.

**Fresh installation only:** the merged image includes padding covering the NVS area and can overwrite pairing data. Use the desired merged image at offset 0x0.

```sh
esptool --chip esp32 --port /dev/ttyUSB0 write-flash 0x0 freepbxselect-keyboard.bin
```

Pair the device as FreePBX Select Keyboard in Android Bluetooth settings. For switching HID types or resetting stale pairing, forget the old device on the host and erase the ESP32 before flashing the new merged image.

**Updating an existing paired keyboard without erasing:** use the corresponding application-only image at 0x10000, provided the existing bootloader and partition table match this build. This is appropriate for the copied FreePBX Select ESP-IDF 5.4.5 build and switching between the matching keyboard variants. Do not use the merged image or erase-flash for routine updates.

```sh
esptool --chip esp32 --port /dev/ttyUSB0 write-flash 0x10000 freepbxselect_keyboard.bin
```

For an update requiring the matching bootloader/partition table, use the three individual components at the original offsets, without a full erase. Example for the standard keyboard:

```sh
esptool --chip esp32 --port /dev/ttyUSB0 write-flash \
  0x1000 keyboard-bootloader.bin \
  0x8000 keyboard-partition-table.bin \
  0x10000 freepbxselect_keyboard.bin
```

For keep-alive, substitute keepalive-bootloader.bin, keepalive-partition-table.bin and freepbxselect_keyboard_keepalive.bin. For gamepad, use bootloader.bin, partition-table.bin and freepbxselect_gamepad.bin. These offsets match the copied build; do not use them for unrelated partition layouts. Back up flash if uncertain about an existing installation. No web flasher is needed.

## Build locally

From the repository root (Docker with Buildx):

```sh
docker buildx build --target firmware-export --output type=local,dest=dist firmware
```

The Dockerfile uses ESP-IDF v5.4.5 and the original three build configurations. No FreePBX server, Node.js runtime, web flasher or Android build is needed.

Host tests:

```sh
cd firmware
for test in tests/*_test.c; do
  cc -std=c11 -Wall -Wextra -Werror "$test" -o /tmp/reeler-fw-test &&
    /tmp/reeler-fw-test || exit 1
done
```

The tests cover reconnect delay and LED timing. Firmware compilation and these tests do not establish physical-device compatibility or Bluetooth reliability; verify changes on real hardware when needed.
