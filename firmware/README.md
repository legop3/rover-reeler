# Reeler native wireless controller

A single firmware for the original dual-core ESP32 (WROOM-32/WROVER), using ESP-IDF 5.4.5 and NimBLE. No Bluetooth pairing, connections, HID, or Wi-Fi. The Android app receives button broadcasts directly; ordinary HID/USB devices still work with the app but their firmware is not maintained here.

| GPIO | Wiring |
| --- | --- |
| 25 | Button 1 to GND |
| 26 | Button 2 to GND |
| 27 | Button 3 to GND |
| 23 | ESP32 status LED |
| 22 | Phone status LED |

Use normally open contacts with internal pull-ups. Each LED needs its own 330–470 ohm series resistor, anode toward GPIO, cathode to ground. Both LEDs are active-high PWM. ESP32 LED flashes during startup, is solid when broadcasting, and briefly dims on a press. Phone LED is solid awake, breathes asleep, flashes in maintenance and goes off if status stops changing for four seconds. The ESP32 never waits for phone status to send a press.

Power-bank keep-alive is always built in: the two low-priority CPU load tasks run at 240 MHz for two seconds every five seconds. This cannot prevent a bank from interrupting power on charging and its effectiveness depends on the bank. No connection must be re-established after power returns.

## Installation

1. Download the latest **firmware-** release and verify the chosen binary against SHA256SUMS.
2. Back up existing ESP32 flash if needed. For a first installation of this firmware, flash the merged image at 0x0 using esptool v5, e.g.:

   ```sh
   esptool --chip esp32 --port /dev/ttyUSB0 write-flash 0x0 reeler-controller-1.0.0-dev.N.bin
   ```

   Replace N and the serial port with the actual release/port. The merged image may overwrite NVS; old Bluetooth bonds are no longer used. Remove the old keyboard/gamepad from Android Bluetooth settings if desired.
3. On the phone install a native-controller-capable Rover Reeler APK, enable Bluetooth, grant Nearby devices (Android 12+) or Location on older Android, and open Controller in maintenance. Select the discovered Reeler Controller and learn each button physically. Resume the appliance and test sleep/wake.
4. Later updates with a matching bootloader and partition table may flash the corresponding `-app.bin` at 0x10000. If the partition layout changes use the merged image again. Controller identity is derived from the factory Bluetooth MAC, not bonds or Android's changing radio address.

## Build

```sh
docker buildx build --target firmware-export --output type=local,dest=dist firmware
```

Local builds use sequence 0; CI uses the workflow run number. Firmware releases do not replace the latest Android release. Merged image, app image, bootloader, partition table, flashing guide and checksums are produced by the single build target.

```sh
cd firmware
for test in tests/*_test.c; do
  cc -std=c11 -Wall -Wextra -Werror "$test" -o /tmp/reeler-fw-test && /tmp/reeler-fw-test || exit 1
done
```

Protocol v1 is documented in PROTOCOL.md. Host tests cover wire encoding, debounce, bounded event transmission, acknowledgments and LED timeout. Actual cold-boot time, power-bank load, radio coexistence and phone screen-off reception require target hardware tests.
