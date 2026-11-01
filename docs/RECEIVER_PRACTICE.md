# SEM 0.2.1 receiver practice

Historical checkpoint: retained for the earlier stage. For the current 0.6.0 screens and framing/recovery behaviour, use APP_GUIDE.md and DATA_PROTOCOL.md.

This stage prepares the phone side while ESP32/microSD hardware is unavailable.

Required final path:

Sensor -> ESP32 -> SD append/flush -> read saved record back -> BLE -> Android receiver -> phone store -> screen.

Current practice path:

Generated sample -> complete JSON message -> Android receiver -> phone store -> screen.

## Try on the phone

1. Install the updated APK over the previous version; do not uninstall or clear app data, since that would remove saved readings.
2. Open SEM. It should show `Version 0.2.1`, stopped, and the saved history if any exists.
3. Tap **Start demo**. Every two seconds a generated message is decoded, validated and saved.
4. Tap **Stop demo**. Note the saved count.
5. Tap **Resend last record**. The duplicate counter increases by one and the saved count stays unchanged.
6. Tap **Test incomplete message**. The rejection counter increases by one and the saved count stays unchanged.
7. Close SEM fully and reopen it. Saved count, latest values and recent history should return. Generation remains stopped; session counters reset when the process restarts.

All generated records remain labelled SIMULATION. “Saved on phone” is the phone database time. “Measurement time: unknown” is correct because there was no sensor acquisition clock.

## What this stage proves

The app can decode the proposed complete-record format, reject missing/bad fields, handle repeated/conflicting identities, preserve sensor values, migrate old stored records and reload history. More sensors use the same metrics list and nodes use their own IDs.

## What comes next

BLE framing/reassembly and transport tests, followed by BLE scanning/connection/permission handling. When hardware arrives, implement matching firmware and verify actual SD write/readback, disconnection recovery and measured display latency. The present simulator does not measure those operations.
