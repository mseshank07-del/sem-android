# Android app completion plan — 1 November 2026 (IST)

Authorised scope: complete the phone-side app, verify each stage in emulators, maintain the logbook and GitHub; physical-phone installation follows development. Hardware integration remains an acceptance checkpoint when the ESP32/microSD arrive.

Implementation checkpoint: all six phone-side stages below are implemented in version 0.6.0. Final verification evidence is in TESTING.md and the dated session log. Real radio/SD acceptance and Play Store release remain separate steps.

## Required path

Sensor -> ESP32 -> SD append/flush -> read saved bytes back -> BLE -> Android validation -> local store -> dashboard.

## Implementation sequence

1. Bound and checksum complete UTF-8 messages, reassemble fragmented notifications, and reset partial messages on disconnect/timeout.
2. Add a precise SD-log summary/ACK/history-request contract. Compute missing ranges from persisted identities instead of assuming every sequence below the highest arrived.
3. Add native BLE scan, service discovery, notification subscription, sequential command writes, timeouts, bounded reconnect and permission/radio handling. Use the existing Nordic UART UUID family as the firmware contract.
4. Extend the simulator to exercise fragmented messages, corrupt frames, duplicates, gaps and recovery through the same receiver path.
5. Add dashboard/history/node filtering, foreground lifecycle behaviour, diagnostics and export. Preserve old database rows during schema changes.
6. Run domain/protocol/storage/UI tests, build the debug APK, document limits and firmware acceptance steps, and push source/docs/logs to GitHub.

## Decisions and limits

- Kotlin/Compose and the existing SQLite store remain.
- One active BLE device at a time; histories support many node/log identities. More sensor metrics use the existing generic list.
- Foreground live monitoring: going to the background releases the connection. Reopening/reconnecting can recover missing records from SD. No claim of continuous background reception or zero latency.
- BLE permission prompts occur in the app only when the owner chooses a scan/connection operation.
- Message integrity uses CRC32 for accidental corruption; it is not authentication or encryption. No security claim is inferred from it.
- A hardware `sd-confirmed` field is a device report, requiring later SD readback verification. Simulator provenance can never become hardware confirmation.
- Debug APK/source are deliverables for this phase; Play Store signing/publication and firmware are separate hardware/release steps.

## Research consulted

- Android Bluetooth permissions: https://developer.android.com/develop/connectivity/bluetooth/bt-permissions
- Bounded BLE scanning: https://developer.android.com/develop/connectivity/bluetooth/ble/find-ble-devices
- GATT callbacks/connection lifecycle: https://developer.android.com/develop/connectivity/bluetooth/ble/connect-gatt-server
- API-level write/notification methods: https://developer.android.com/reference/android/bluetooth/BluetoothGatt

## Revisit after real hardware tests

Negotiated MTU, transfer timing, SD flush/readback reliability, node clock accuracy, throughput during history replay, BLE authentication and the need for a foreground service if continuous background monitoring is requested.
