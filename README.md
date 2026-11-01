# SEM Android

Version **0.6.0** — Android app prepared for ESP32/SD hardware integration.

SEM is a new native Kotlin/Compose app, independent of the existing website. Its required real-data path is:

**Sensor → ESP32 → SD write/flush → read saved record back → BLE → Android validation/store → dashboard.**

## Included

- Dashboard with generic sensor values, node selection, timestamps, source labels and trends.
- Native BLE service-filtered scan, GATT connection, notification setup, sequential command writes, operation timeouts and up to three reconnect attempts per connection loss.
- Android runtime permission handling, Bluetooth/settings guidance and foreground lifecycle control.
- Bounded, checksummed message reassembly, timeout/corruption rejection and source-provenance safeguards.
- Local SQLite storage, old-database migration, duplicate/conflict handling and restored history.
- Missing-record requests using actual persisted gaps, acknowledgements after persistence, bounded retries and history/live separation.
- Paginated history, source/node filtering, streamed CSV export through Android's document picker.
- Session diagnostics and a two-node simulator with duplicate, invalid-message, corrupted-frame and missing-record checks.
- Light/dark theme, accessible text/touch controls and an SEM launcher icon.

## Verification and scope

The app is developed and tested using simulation/emulator checks while ESP32/microSD hardware is unavailable. Native radio callbacks, SD-readback claims, actual clock accuracy, throughput and end-to-end latency require later hardware acceptance. The physical-phone installation of this version is intentionally deferred until development review.

- Minimum Android: 8.0/API 26; target/compile SDK: 36.
- Automated Android tests currently run on Android 17/API 37. This release has not been runtime-tested on Android 8–16.
- One active BLE peripheral at a time; stored records support multiple nodes and logs. A gateway can relay records for several nodes through that connection.
- Live reception requires SEM to remain foreground. Leaving the app releases the connection; reconnect and recover available SD history later.
- Generated records always remain labelled SIMULATION. SD status on hardware records is a device report, not independent physical proof.
- No internet/server/cloud account or ML is required. CRC detects accidental corruption and provides no authentication/encryption guarantee.

## Build

Open this folder in Android Studio, or on this Mac:

```sh
export JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home'
./gradlew testDebugUnitTest lintDebug assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`. Build outputs, SDK paths, signing keys and credentials are excluded from Git. Source, tests, documentation and dated logs are tracked.

## Start here

- [App guide](docs/APP_GUIDE.md)
- [Protocol and BLE contract](docs/DATA_PROTOCOL.md)
- [Firmware handoff and hardware acceptance](docs/FIRMWARE_HANDOFF.md)
- [Build/code guide](docs/DEVELOPMENT.md)
- [Verification matrix](docs/TESTING.md)
- [Completion plan and decisions](docs/APP_COMPLETION_PLAN.md)
- [Development logbook](LOGBOOK.txt)

Every session records the date/time, plans, code changed, test evidence and unresolved hardware steps in `LOGBOOK.txt` and a separate file under `LOG_FILES/`.
