# Working on SEM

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

Use an emulator or a phone where adding simulated test readings is acceptable. The instrumentation suite targets the debug build.

For local phone performance testing, run `./gradlew assemblePreview` and install `app/build/outputs/apk/preview/app-preview.apk`. This build enables code optimization and uses the local debug signing key, so it can update an app signed with that same key while preserving data. Use normal release signing for distribution.

## Code map

| Path | Responsibility |
|---|---|
| MainActivity.kt | Lifecycle, theme system bars, ViewModel ownership |
| ui/SemScreen.kt | Dashboard, devices, history, diagnostics, document/permission launchers |
| ui/SemSession.kt | Process-scoped receiver state, frame queue, acknowledgements and recovery |
| CollectionService.kt | Android connected-device service, collection notification and stop action |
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

The activity reads the shared session from the application. Connecting starts a foreground service while the app is visible. The service observes the Bluetooth phase and stops after explicit disconnect or exhausted retries. A stopped process requires a fresh connection, after which recovery resumes from the phone’s saved records.

## Sources consulted

- [Android SQLite threading](https://developer.android.com/training/data-storage/sqlite)
- [ViewModel ownership](https://developer.android.com/topic/libraries/architecture/viewmodel/viewmodel-factories)
- [BLE permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)
- [Bounded scans](https://developer.android.com/develop/connectivity/bluetooth/ble/find-ble-devices)
- [GATT lifecycle](https://developer.android.com/develop/connectivity/bluetooth/ble/connect-gatt-server)
- [BluetoothGatt methods and API levels](https://developer.android.com/reference/android/bluetooth/BluetoothGatt)

Add code comments where a decision is subtle. Keep chronological changes in the logbook rather than repeating dated histories inside every source file.
