# Handoff for the ESP32/SD team

## PZEM energy profile in SEM 0.11.0

- Use Arduino ESP32 3.3.12 and PZEM004Tv30 **v1.2.1**. Build the same
  `SemSdNode` sketch with `SEM_ENERGY_NODE` and the verified
  `SEM_PZEM_RX` and `SEM_PZEM_TX` flags, plus the four SD flags below.
  RX18/TX17 were used to compile the candidate based on the photos.
  Confirm both pins and UART signal levels on the actual fixture.
- The energy profile polls once per second, uses its own
  `/sem-energy-v1.bin` log, and can replay the original environmental log.
  The SD file contains a 12-byte header and 48-byte records. The ESP32
  sends live values from successful SD readback. An unreadable meter
  produces a fault summary. A damaged tail leaves the verified records
  available for readback and stops new writes.
- The reliability build retries transient mount and write failures at
  five-second intervals once history playback is idle. It preserves damaged
  files for inspection. During replay it reports unreadable sequences as
  `HISTORY_GAP` and continues through the rest of the requested range.
  Verify card removal, reinsertion, and a corrupt record with a spare SD card.
- Keep the relay disconnected during initial metering verification.
  Add `SEM_RELAY_GPIO` and `SEM_RELAY_ACTIVE_LEVEL` only for the verified
  relay fixture. The software initializes the output OFF and turns it OFF
  when the BLE session ends. Verify the physical OFF state at power-up
  and while held in reset. The circuit needs a stable inactive level before
  firmware starts. The photographed assembly failed the mains inspection.
- A relay-enabled build requires an authenticated encrypted BLE link for
  writes. Choose the node in SEM and enter the PIN printed on the USB serial
  console when Android prompts. SEM verifies the encrypted link before
  sending its first command. Previously bonded phones retain access until the node's bond is
  removed. Verify pairing, reconnect and rejection of an unenrolled phone
  on the actual ESP32 and Android handset before demonstration.
- For measured-load classification, supply both `SEM_LOAD_OFF_W` and
  `SEM_LOAD_ON_W` after measuring the actual OFF and ON ranges against a
  reference meter. Require an upper threshold greater than the lower one.
  The app waits for two consistent fresh SD-backed readings. Until
  calibration or when the reading has expired, load status is unknown.

The Android app is prepared for the version 1 contract in [DATA_PROTOCOL.md](DATA_PROTOCOL.md). The [ESP32-S3 SPI microSD firmware](../firmware/SemSdNode/SemSdNode.cpp) compiles against Arduino ESP32 3.3.12 with the DHT and Adafruit Unified Sensor libraries.

For the current LDR module, the energy-node build uses `-DSEM_LIGHT_DARK_LEVEL=HIGH`. GPIO5 reads the module's digital output. A stable HIGH requests relay ON in Auto mode.

For the combined energy and environment build, add `-DSEM_DHT_GPIO=5` to the existing energy-node flags. The default decoder is DHT22. Add `-DSEM_DHT_TYPE=DHT11` if the sensor is labeled DHT11. Use a 3.3 V-compatible sensor or breakout. Connect DATA to GPIO5, VCC to 3V3, and GND to ESP32 GND. A bare sensor needs a DATA pull-up to 3V3. Environment records go to the existing separate environment log and are independent of the relay safety checks.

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
