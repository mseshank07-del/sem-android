# SEM Android project plan

Prepared: 30 October 2026 (IST)

Current checkpoint (1 November 2026): Version 0.6.0 phone-side implementation includes framing, native BLE client, persisted-gap recovery, two-node simulation, dashboard/trends/history/filters, diagnostics and CSV export. The app completion plan and current protocol supersede the initial proposals below where noted. Phone installation is deferred by the owner until development is reviewed. Hardware SD readback, radio/throughput and latency verification remain pending.

## Goal

Build a new native Android application named **SEM**. It will not convert or wrap the current Flask website. The website can be used as a visual and requirements reference only.

The first hardware workflow is:

```text
temperature/humidity sensor
        -> ESP32
        -> save record to microSD
        -> confirm the save
        -> transmit that saved record through BLE
        -> Android phone stores and displays it
```

## Important engineering decision

The interface will be developed last. Early versions use a small functional screen so effort goes first into correct storage, transfer, recovery and extensibility.

“Without delay” will be treated as **low, measured latency**. An SD write/flush and BLE notification take non-zero time. We will measure acquisition-to-screen latency and set an acceptance target after testing real hardware.

## Extensible structure

Start with one Gradle application module and clear packages instead of many modules. This keeps the student project understandable while preserving clean boundaries.

```text
app/
  ui/                 minimal Compose screens and ViewModels
  domain/model/       Node, SensorRecord, Metric and connection state
  domain/repository/  interfaces used by the UI
  data/simulated/     fake records used before hardware is available
  data/ble/           Android BLE discovery, connection and messages
  data/local/         SQLite records, queries and migrations
  protocol/           payload parsing, validation and version handling
```

Adding a sensor should normally mean adding a metric type/decoder and display configuration, not creating another Bluetooth system or database.

## Version plan

### Version 0.1 — Skeleton

- Create an Empty Activity project using Kotlin and Jetpack Compose.
- Use the working name `SEM` and application ID `com.mseshank.sem`.
- Add a minimal screen: app name, data-source state and most recent simulated record.
- Add a simulated repository so the application can be built and demonstrated without hardware.
- Add basic unit tests.
- Build a debug APK and, when possible, install it on the Samsung Galaxy M31.

Acceptance: clean build, automated tests pass, APK opens without a network or laptop server.

### Version 0.2 — Data organs

- Implement generic node, record and metric models.
- Identify records by `(nodeId, logId, sequence)` and preserve boot/time-quality information.
- Add phone-local SQLite storage using Android's built-in database API.
- Save simulated records and restore them after app restart.
- Add duplicate prevention using record identity.
- Keep UI deliberately simple.

Acceptance: records survive restart and duplicate input does not create duplicate rows.

### Version 0.3 — BLE organs

- Add Android BLE permissions and user explanations.
- Scan for an ESP32 using service UUID rather than only a device name.
- Connect, subscribe and parse protocol-versioned messages.
- Handle disconnect, reconnect, malformed data and permission denial.
- Continue using a fake transport in tests.

Acceptance: the BLE layer is testable without hardware; real-device acceptance waits for the ESP32.

### Version 0.4 — SD-confirmed live path

- Implement matching ESP32 firmware after the board, sensor and SD module are available.
- Write each record to SD, flush according to the tested policy, and transmit only the saved record.
- Include sequence, boot/session identity and measurement time.
- Add phone acknowledgement and bounded retry.
- Measure SD-save-to-phone-screen latency.

Acceptance: every displayed SD-confirmed record matches a record read from the card; failed saves are clearly reported.

### Version 0.5 — Offline history recovery

- Keep recording while the phone is absent.
- Request missing sequence ranges on reconnect.
- Transfer history in batches while prioritising current records.
- Deduplicate recovered history on the phone.

Acceptance: a planned disconnection creates recoverable history without duplicate records or a frozen live view.

### Version 0.6 — Skin

- Complete navigation, dashboard, charts and history filters.
- Add accessibility and responsive layouts.
- Add export and user-friendly diagnostics.
- Prepare release signing and an Android App Bundle only after behaviour is stable.

## Research checkpoints

Research will be performed only when the result changes an engineering decision:

1. Before BLE implementation: official Android permission and connection guidance for the chosen SDK versions.
2. Local storage: Android SQLite threading and migration guidance checked; retain the existing small SQLite store for this increment.
3. Before ESP32 work (pending hardware): exact board pinout, SD module voltage/interface and Espressif SD reliability guidance.
4. Before protocol finalisation: measured BLE MTU/throughput and failure recovery on the real Galaxy M31.
5. Current app uses foreground reception and SD recovery on reconnect. Continuous background monitoring would require a separate foreground-service decision and tests.
6. Before Play Store distribution: signing, privacy and current target-SDK requirements.

ML is intentionally excluded from these versions. Recording, storage, transfer and display do not require ML.

## Hardware-dependent questions kept open

- Exact ESP32 development-board model and usable SD pins.
- Sensor model and the reason for the previously inaccurate readings.
- microSD breakout/module type and power requirements.
- Desired sample interval and acceptable measured latency.
- Whether wall-clock time must remain correct when the ESP32 is fully powered off.

