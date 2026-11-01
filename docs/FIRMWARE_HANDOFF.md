# Handoff for the ESP32/SD team

The Android app is prepared for the version 1 contract in [DATA_PROTOCOL.md](DATA_PROTOCOL.md). No firmware flash or SD operation was performed while hardware was unavailable.

## Implement in firmware

1. Identify the exact board, sensor and SD module and verify their electrical/pin requirements.
2. Read/validate the sensor. Keep actual values; investigate inaccurate readings rather than applying an unexplained multiplier.
3. Assign node/log/boot identities and a monotonically increasing sequence within the log. Preserve those identities when replaying.
4. Append the record to SD, apply the tested flush policy, then read the saved record back. Only successful readback may be sent as SD-confirmed.
5. Advertise the service and implement notify/write properties from DATA_PROTOCOL.md. Enable notifications through the CCC descriptor.
6. Frame readback records with SEM1, CRC32, Base64 and LF, splitting over the negotiated ATT payload. Never interleave bytes of two frames.
7. Process HELLO, emit all available log summaries, answer inclusive HISTORY_REQUEST ranges, and send matching HISTORY_END.
8. Process idempotent ACKs only as delivery confirmations. Keep unacknowledged data available. Log while the phone is absent.
9. Report SD/sensor errors with updated SUMMARY status. Keep live frames responsive while replaying history.

## Acceptance when hardware arrives

Compare a physical SD file to exported phone records by node/log/sequence and values. Power off/disconnect during logging and transfer, check card-full/write failures, then reconnect and verify every available missing sequence is restored exactly once. Verify old logs across reboot and SD rotation. Confirm malformed frames and failed storage never receive application ACKs.

Measure sensor acquisition -> SD save -> successful readback -> BLE receive -> phone save/display timings. Set the acceptable latency target from those measurements. Test Android 12 permissions, radio off/on, distance/interference, phone background/return and the firmware's sustained history/live throughput.

The old firmware's plain temperature strings need a protocol update. App-side CRC and storage status are not evidence of sensor calibration, encryption or physical SD durability.
