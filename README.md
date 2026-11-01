# SEM Android

SEM is an Android-first environmental and energy-monitoring application for the BTech Exploration Project.

The first working system will record a sensor sample to the ESP32's microSD card **before** the saved record is transmitted through Bluetooth Low Energy (BLE) to the Android phone. The phone will validate, store and display that record. The protocol and Android data model are designed so that more nodes and sensor measurements can be added later without rewriting the application.

## Current status

Version: `0.2.1` — simulated message receiver and saved history

- A separate native Android project has been started.
- The architectural plan and first data-contract proposal are documented.
- No ESP32 or microSD hardware is currently available, so hardware behaviour is not claimed as verified.
- The native Kotlin/Compose app builds into a debug APK.
- Start/Stop demo sends clearly labelled temperature/humidity JSON messages every two seconds through a common decoder and receiver.
- Complete records are validated and saved in a phone-local SQLite store. The latest values, total count and latest 20 records reload when SEM opens.
- **Resend last record** (after stopping) tests deduplication; **Test incomplete message** tests rejection without changing saved data.
- Conflicting values under the same record identity are rejected; originals are preserved.
- The Galaxy M31 passed the original skeleton Start/Stop check. This update still needs installation on that phone when USB is detected again.
- BLE transport, packet reassembly, real SD readback, latency measurement and missing-history recovery remain later stages.
- The existing Flask website is a reference only; SEM will not wrap or depend on it.

## Planned data flow

```text
Sensor -> ESP32 validation -> microSD append/flush -> BLE transfer
                                                        |
                                                        v
                                    Android validation -> local database -> screen
```

## Development stages

1. **Skeleton:** create and build the native Android project with a simulated data source.
2. **Organs:** add the generic record model, local database, repositories and BLE connection layer.
3. **Tissues:** integrate the real ESP32 protocol, SD-confirmed records, acknowledgements and history recovery.
4. **Skin:** complete the dashboard design, charts, accessibility and release preparation.

See [docs/PROJECT_PLAN.md](docs/PROJECT_PLAN.md) and [docs/DATA_PROTOCOL.md](docs/DATA_PROTOCOL.md).

## Initial technical choices

- Kotlin
- Jetpack Compose
- Android ViewModel and coroutines
- Android SQLite local database (kept dependency-free for the current built-in Kotlin toolchain)
- Android BLE APIs behind a replaceable data-source interface
- Android 8.0 / API 26 minimum; Android 12 on the Galaxy M31 is within the supported range

## Open and build

Open this folder in Android Studio. See [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) for build, emulator and phone instructions.

The debug package is generated at `app/build/outputs/apk/debug/app-debug.apk` and is excluded from Git. No laptop server or internet connection is needed to run the installed demo.

Try this version using [docs/RECEIVER_PRACTICE.md](docs/RECEIVER_PRACTICE.md). The saved phone timestamp is separate from the sensor measurement timestamp, which remains unknown for generated samples.

## Project rules

- Never display a sample as SD-confirmed unless the ESP32 says the record was successfully written.
- Preserve raw data and report invalid readings; do not silently correct values.
- Add or update tests when behaviour changes.
- Update `LOGBOOK.txt` with the date, time, files changed, verification and next step for every work session.
- Do not commit passwords, signing keys, local SDK paths, APKs or generated build folders.

