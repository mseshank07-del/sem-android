# SEM Android

SEM is an Android-first environmental and energy-monitoring application for the BTech Exploration Project.

The first working system will record a sensor sample to the ESP32's microSD card **before** the saved record is transmitted through Bluetooth Low Energy (BLE) to the Android phone. The phone will validate, store and display that record. The protocol and Android data model are designed so that more nodes and sensor measurements can be added later without rewriting the application.

## Current status

Version: `0.1.0-planning`

- A separate native Android project has been started.
- The architectural plan and first data-contract proposal are documented.
- No ESP32 or microSD hardware is currently available, so hardware behaviour is not claimed as verified.
- Android application code and an APK have not been generated yet.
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
- Room database
- Android BLE APIs behind a replaceable data-source interface
- Minimum supported Android version to be fixed during project generation after confirming the Galaxy M31 Android version

## Project rules

- Never display a sample as SD-confirmed unless the ESP32 says the record was successfully written.
- Preserve raw data and report invalid readings; do not silently correct values.
- Add or update tests when behaviour changes.
- Update `LOGBOOK.txt` with the date, time, files changed, verification and next step for every work session.
- Do not commit passwords, signing keys, local SDK paths, APKs or generated build folders.

