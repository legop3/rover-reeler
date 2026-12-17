# Reeler BLE protocol v1

One legacy, nonconnectable, nonscannable advertisement at 1M PHY. Service Data - 128-bit UUID 9f1a4b80-7e13-4d6e-a243-3b7e5c9a2101, exactly 13 payload bytes. No advertising flags, name or extra AD structures (31 bytes total).

| Offset | Length | Meaning |
| --- | --- | --- |
| 0 | 1 | Version and message type |
| 1 | 6 | ESP32 factory Bluetooth identity bytes, in displayed order |
| 7 | 4 | Nonzero random boot/session nonce, little endian |
| 11 | 2 | Sequence or diagnostic value, little endian |

Controller messages: 0x10 heartbeat (last issued event sequence); 0x11..0x13 buttons 1..3 (sequence increments per deliberate edge, wrapping at 65536); 0x14 build sequence; 0x15 uptime in minutes modulo 65536. Idle advertising repeats heartbeat and periodically interleaves diagnostics. The phone learns the factory identity by explicit physical mapping, not OS pairing. Only mapped or actively learning controllers can affect the appliance. A new nonce resets the sequence high-water mark; recently retired nonces are rejected. Use wrap-aware comparison, and consume a press once even if the activity is busy, disabled or fails. A newer heartbeat high-water mark prevents replay of an already expired broadcast.

Phone status type 0x20 plus bits: awake=1, maintenance=2, ready=4, receipt acknowledgment=8. Target identity and nonce must match. Without ACK, sequence is a changing phone status counter. With ACK, sequence is the acknowledged event. ACK is receipt only, not a successful action. A controller stops repeating an event on matching ACK or after 250 ms, whichever occurs first; a newer physical edge supersedes it. No stored action backlog. Phone status is refreshed independently of presses; unchanged packets do not refresh the controller's four-second status timeout.

Example button 2, identity 01:02:03:04:05:06, nonce 0x12345678, sequence 0xabcd:
```
12 01 02 03 04 05 06 78 56 34 12 cd ab
```

This is a local broadcast protocol, not cryptographic authentication; registration prevents accidental interference between separate stations, not deliberate radio impersonation. Register a controller on only one phone. No private data or remote commands are carried. Radio delivery and ACK are best effort, and neither device waits for an ACK before accepting another physical press.
