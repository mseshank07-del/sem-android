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
- Demo data is held in memory and resets after the app process closes. Persistent storage is the next version.

## Code map

- `MainActivity.kt`: minimal Compose screen.
- `ui/SemViewModel.kt`: demo state and start/stop lifecycle.
- `domain/model/SensorRecord.kt`: generic record identity, metrics and origin/storage status.
- `domain/repository/ReadingSource.kt`: boundary shared by future BLE and current simulated sources.
- `data/simulated/SimulatedReadingSource.kt`: deterministic generated samples.
- `src/test/`: record validation, extensibility and identity tests.
- `src/androidTest/`: actual screen start/stop test.

Comments explain significant decisions. Version history and `LOGBOOK.txt` document dated changes rather than adding repeated change-history comments throughout the source.

## Physical phone testing

Connect the Galaxy M31 by USB, enable developer options and USB debugging, and approve the computer on the phone. Select that phone in Android Studio and press Run. Device-specific prompts require the phone owner to respond directly.

## Next stage

After reviewing this skeleton, add Room storage and repository tests. BLE and ESP32 microSD integration follow when hardware is available. The full protocol includes time quality and sensor quality; the initial in-memory model is intentionally smaller until protocol parsing is implemented.
