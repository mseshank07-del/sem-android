# SEM Android

Version **0.11.1** improves SD fault recovery, electrical charts, history filters, and large exports.
The PZEM dashboard and optional BLE relay use the same Android app.
The energy and relay firmware profiles are bench candidates. Physical commissioning is pending.

SEM is a new native Kotlin/Compose app, independent of the existing website. Its required real-data path is:

**Sensor → ESP32 → SD write/flush → read saved record back → BLE → Android validation/store → dashboard.**

## Included

- Dashboard with generic sensor values, node selection, persistent navigation positions, date-selected full-day trends and metric-specific history.
- Electrical readings for voltage, current, frequency, active power, cumulative energy and power factor. Electrical charts use the recorded acquisition time, and unsynchronized readings retain their original unknown time.
- Optional relay control for an authenticated Bluetooth connection. The dashboard reports relay output and measured load separately. Measured-load detection requires thresholds calibrated on the actual bulb.
- Native BLE service-filtered scan, GATT connection, notification setup, sequential command writes, operation timeouts and up to three reconnect attempts per connection loss.
- Android runtime permission handling, Bluetooth/settings guidance and foreground lifecycle control.
- Bounded, checksummed message reassembly, timeout/corruption rejection and source-provenance safeguards.
- Local SQLite storage, old-database migration, duplicate/conflict handling and restored history.
- Missing-record requests using actual persisted gaps, acknowledgements after persistence, bounded retries and history/live separation.
- Paginated SD history, node filtering, CSV export and Excel export through Android's document picker.
- Session diagnostics for connections, rejected frames, duplicates and history recovery.
- Light theme, accessible text/touch controls and an SEM launcher icon.

## Verification and scope

The ESP32-S3 and Redmi Note 14 Pro+ completed a physical SD readback, Bluetooth and reconnect test. Timing, clock accuracy and sustained throughput still need separate measurement.

- Minimum Android: 8.0/API 26; target/compile SDK: 36.
- One active BLE peripheral at a time; stored records support multiple nodes and logs. A gateway can relay records for several nodes through that connection.
- An active connection uses an Android connected-device service so collection can continue while the dashboard is closed. Stop it from Devices or the collection notification. If the service stops, the ESP32 can keep logging to SD and SEM can recover the missed records on reconnection.
- History and export include hardware records. Older simulation records remain isolated in local storage. SD confirmation is reported by the sensor node.
- No internet/server/cloud account or ML is required. CRC detects accidental corruption and provides no authentication/encryption guarantee.

## Build

Open this folder in Android Studio, or on this Mac:

```sh
export JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home'
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Local builds go under `app/build/outputs/apk/`. The [SEM Android 0.10.0 APK](artifacts/SEM-Android-0.10.0.apk) is the signed preview for sideloading. SDK paths, signing keys, credentials and routine build outputs stay out of Git.

## Plain 1C screenshots

[Dashboard](docs/screenshots/plain-1c/dashboard.png) · [Dashboard with chart axes](docs/screenshots/plain-1c/dashboard-chart.png) · [Devices](docs/screenshots/plain-1c/devices.png) · [History](docs/screenshots/plain-1c/history.png) · [Status](docs/screenshots/plain-1c/status.png)

Captured from SEM 0.8.0 in the Android emulator using temporary test readings. The APK starts with an empty history on a fresh device.

## Start here

- [App guide](docs/APP_GUIDE.md)
- [Protocol and BLE contract](docs/DATA_PROTOCOL.md)
- [Firmware handoff and hardware acceptance](docs/FIRMWARE_HANDOFF.md)
- [Build/code guide](docs/DEVELOPMENT.md)
- [Verification matrix](docs/TESTING.md)
- [Completion plan and decisions](docs/APP_COMPLETION_PLAN.md)
- [Development logbook](LOGBOOK.txt)

Every session records the date/time, plans, code changed, test evidence and unresolved hardware steps in `LOGBOOK.txt` and a separate file under `LOG_FILES/`.
