# Working on SEM

## Open the project

In Android Studio choose **Open**, then select this repository's `SEM-Android` folder. Allow Gradle sync to finish. The project uses Android Studio's bundled Java runtime and a Gradle wrapper, so no system Java installation needs to be changed.

The initial app supports Android 8.0 (API 26) and above. This includes the Galaxy M31's Android 12. Minimum Android version and the version used to compile are separate settings: compiling with SDK 36 does not require Android 16 on the phone.

## Build and check

From the repository folder on this Mac:

```sh
export JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home'
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

For screen tests, start an Android emulator, then run:

```sh
./gradlew :app:connectedDebugAndroidTest
```

## Skeleton behaviour

- On first launch, the app says no hardware is connected.
- Press **Start demo** to generate a temperature and humidity sample every two seconds.
- Press **Stop demo** to stop generation and leave the latest sample visible.
- Simulation is labelled throughout; none of these records claim SD confirmation.
- Demo records pass through JSON decoding and validation before being saved to the phone database.
- The saved count, most recently saved record and latest 20 records reload after the app process closes. Demo generation stays stopped on restart.
- After stopping, **Resend last record** should increase only the session duplicate counter. **Test incomplete message** should increase only the rejected counter.

## Code map

- `MainActivity.kt`: minimal Compose screen.
- `ui/SemViewModel.kt`: demo state and start/stop lifecycle.
- `domain/model/SensorRecord.kt`: generic record identity, metrics and origin/storage status.
- `domain/repository/ReadingSource.kt`: boundary shared by future BLE and current simulated sources.
- `data/simulated/SimulatedReadingSource.kt`: deterministic generated samples.
- `data/simulated/SimulatedMessageSource.kt`: converts generated samples into protocol messages.
- `protocol/RecordMessageCodec.kt`: complete-message field validation and JSON encoding/decoding.
- `domain/repository/RecordReceiver.kt`: validation -> save -> duplicate/conflict/error result.
- `data/local/LocalReadingRepository.kt`: off-thread SQLite storage, schema upgrade and reload.
- `src/test/`: record validation, extensibility and identity tests.
- `src/androidTest/`: real JSON/SQLite integration tests and screen controls.

Comments explain significant decisions. Version history and `LOGBOOK.txt` document dated changes rather than adding repeated change-history comments throughout the source.

## Physical phone testing

Connect the Galaxy M31 by USB, enable developer options and USB debugging, and approve the computer on the phone. Select that phone in Android Studio and press Run. Device-specific prompts require the phone owner to respond directly.

## Next stage

After the simulated receiver stage, implement BLE message framing and connection handling behind the receiver boundary. ESP32 microSD integration follows when hardware is available. Real latency and SD write/readback claims require hardware tests.

SQLite work stays on the IO dispatcher, following [Android database guidance](https://developer.android.com/training/data-storage/sqlite). The existing SQLite choice is retained in this small increment; no new build dependency is added. AndroidViewModel owns the repository across Activity recreation and releases it when cleared; Compose no longer opens a separate database during recomposition.
