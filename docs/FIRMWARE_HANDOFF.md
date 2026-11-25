# Handoff for the ESP32/SD team

The Android app is prepared for the version 1 contract in [DATA_PROTOCOL.md](DATA_PROTOCOL.md). The [ESP32-S3 SPI microSD firmware](../firmware/SemSdNode/SemSdNode.cpp) compiles against Arduino ESP32 3.3.12 with the DHT and Adafruit Unified Sensor libraries.

For the hardware build, set `SEM_SD_SCK`, `SEM_SD_MISO`, `SEM_SD_MOSI` and `SEM_SD_CS` as compiler definitions using the verified SPI wiring. The sketch uses GPIO 4 and DHT22 decoding based on the earlier candidate. Confirm those settings on the physical sensor before using its readings. An SDMMC-connected slot needs a different storage setup.

On the current prototype, CS is GPIO 10, MOSI is GPIO 11, SCK is GPIO 12 and MISO is GPIO 13. It mounted the card with 3.3 V power and a common ground.

The sketch appends to `/sem-v1.bin`, closes and reopens the file, validates the stored record, then sends it. It keeps one log per card, preserves its ID across reboot, and paces history replay one record at a time. ACKs leave records on SD. A damaged tail stops logging pending inspection. Log rotation, card-full and power-loss acceptance, clock sync, and latency measurement remain open.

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
