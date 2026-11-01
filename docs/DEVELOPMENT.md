# Working on SEM 0.6.0

## Build and tests

Open the repository in Android Studio. Java runtime on this Mac:

```sh
export JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home'
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Start an emulator, select only that emulator for instrumentation, then run:

```sh
export ANDROID_SERIAL=emulator-5554
./gradlew connectedDebugAndroidTest
```

The automated Android test suite installs and removes test packages; use an emulator with test data. Physical-phone installation is deferred by the owner's current plan. When ready, install the debug APK over the old app without clearing data.

## Code map

| Path | Responsibility |
|---|---|
| MainActivity.kt | Lifecycle, theme system bars, ViewModel ownership |
| ui/SemScreen.kt | Dashboard, devices, history, diagnostics, document/permission launchers |
| ui/SemViewModel.kt | Receive queue, state, generation guards, ACK/recovery scheduling, lifecycle |
| data/ble/BleTransport.kt | Service-filtered native BLE scan/GATT, writes, timeouts/reconnect |
| data/simulated/SimulatedPeripheral.kt | Virtual logs, fragmented notifications and recovery responses |
| data/simulated/SimulatedReadingSource.kt | Deterministic generated sample values |
| data/local/LocalReadingRepository.kt | SQLite, migration, filtering, gaps, streaming export |
| domain/model/SensorRecord.kt | Generic identity, metrics, provenance and time quality |
| domain/repository/RecordReceiver.kt | Validate/store result; never ACK an invalid/unsaved record |
| protocol/RecordMessageCodec.kt | Versioned record JSON fields |
| protocol/WireFrame.kt | CRC/Base64 framing and bounded byte-stream reassembly |
| protocol/RecoveryProtocol.kt | Summary/commands and bounded missing-range calculation |
| src/test | Model, framing and range-planner tests |
| src/androidTest | Real Android JSON/SQLite/permission boundary and screen/simulator tests |

The old direct in-memory ReadingSource and complete-message wrapper were removed when the fragmented peripheral simulator replaced them. Git preserves those stages.

## Design details

Native GATT callbacks and transport state run on the main handler; persistence/export run on IO. The complete-message channel is bounded at 128 messages. If overwhelmed, the app reports it and leaves the dropped record unacknowledged for recovery.

Source/disconnect generations prevent a completed asynchronous save from being acknowledged on a different connection. Schema version 2 preserves version 1 records and adds time quality. No destructive migration is used.

History loads 50 records per page. The dashboard's last live sample is retained separately so SD replay cannot replace it with an older historical value. After process restart it labels the stored fallback explicitly. Charts use up to 20 samples from the same node/log/sensor/unit, ordered by record sequence.

Bluetooth is foreground-only. Leaving the app stops simulator/radio/timer work; rotation retains the ViewModel. Recovery resumes after the owner reconnects. There is no foreground service in this version.

## Sources consulted

- [Android SQLite threading](https://developer.android.com/training/data-storage/sqlite)
- [ViewModel ownership](https://developer.android.com/topic/libraries/architecture/viewmodel/viewmodel-factories)
- [BLE permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)
- [Bounded scans](https://developer.android.com/develop/connectivity/bluetooth/ble/find-ble-devices)
- [GATT lifecycle](https://developer.android.com/develop/connectivity/bluetooth/ble/connect-gatt-server)
- [BluetoothGatt methods and API levels](https://developer.android.com/reference/android/bluetooth/BluetoothGatt)

Add code comments where a decision is subtle. Keep chronological changes in the logbook rather than repeating dated histories inside every source file.
