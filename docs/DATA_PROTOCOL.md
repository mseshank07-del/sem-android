# SEM record and BLE protocol proposal

Status: Version 1 complete-record decoder implemented in Android 0.2.1; BLE framing and hardware behaviour remain proposals awaiting verification.

## Why a protocol is needed

The first prototype has temperature and humidity, but future versions may add voltage, current, pump state, soil moisture or other nodes. A versioned record avoids hard-coding the app for one sensor.

## Record envelope

The initial human-readable SD format will be one JSON object per line (JSON Lines). It is simple to inspect, recover and extend during the prototype stage.

```json
{
  "protocolVersion": 1,
  "nodeId": "pump-node-01",
  "logId": "sdlog-2026-001",
  "bootId": "a1b2c3d4",
  "sequence": 42,
  "measuredAtMs": 1793370000000,
  "uptimeMs": 127500,
  "timeQuality": "phone-synchronised",
  "storageStatus": "sd-confirmed",
  "metrics": [
    {"sensorId": "environment-01", "key": "temperature", "value": 25.4, "unit": "C", "quality": "valid"},
    {"sensorId": "environment-01", "key": "humidity", "value": 61.2, "unit": "percent", "quality": "valid"}
  ]
}
```

## Required identity

The combination `(nodeId, logId, sequence)` identifies one SD record. The Android database uses it as a uniqueness rule so replayed history does not create duplicates. `bootId` separately shows which ESP32 startup produced the measurement.

## Firmware order of operations

1. Read the sensor.
2. Validate the reading and create the record.
3. Append the complete record to the SD log.
4. Apply the chosen flush policy.
5. Read the exact successfully saved record back from the SD log, as required for this project.
6. Send it through BLE with an SD-confirmed status.
7. Keep it available for later history recovery until the phone acknowledges it.

If step 3 or 4 fails, the record must not be labelled SD-confirmed.

## BLE framing

A JSON line may be larger than one BLE notification. The final protocol will therefore use a small frame header containing protocol version, message type, record identity, part number and total parts. The phone reassembles and validates all parts before storing the record.

The first message types are planned as:

- `LIVE_RECORD`: newly saved SD record.
- `HISTORY_REQUEST`: phone asks for a missing range.
- `HISTORY_RECORD`: record returned from SD history.
- `ACK`: phone confirms a complete record.
- `STATUS`: sensor, SD-card and storage status.
- `ERROR`: explicit sensor, card or protocol failure.

The exact byte representation and checksum will be finalised only after measuring the real ESP32 and Galaxy M31 BLE connection.

## Current Android receiver contract

The simulator encodes each sample into one complete JSON message, then calls the shared receiver. This is an in-app message simulation: no Bluetooth radio, real SD file, frame assembly, transfer ACK or replay-request mechanism is exercised yet.

- Version must be integer `1`. Identity, boot ID, uptime, measurement time field, time quality, storage state and metrics are required.
- Numeric strings and fractional/negative sequence or uptime values are rejected. Metric values must be finite numbers. IDs/keys/units are nonblank strings of at most 128 characters.
- A message is limited to 16,384 UTF-8 bytes, with 1–32 metrics. Each `(sensorId, key)` occurs once.
- Time quality is `unknown`, `phone-synchronised`, `trusted` or `estimated`. Non-unknown quality requires a nonnegative `measuredAtMs`; unknown simulation time is JSON `null`.
- Only metrics labelled `quality: valid` enter the readings store in this increment. Other quality labels produce a rejection result; raw-payload diagnostic logging is a later feature.
- Incoming hardware must report `storageStatus: sd-confirmed`. Firmware must set that only after append, chosen flush policy, and successful readback. The app can validate the claim, but cannot independently prove a physical SD write.
- Simulation uses `storageStatus: simulated`. Origin is supplied by the trusted transport code, not by a JSON `origin` field. A simulated transport always produces `SIMULATION/SIMULATED`, even when its message claims SD confirmation.
- Incomplete/malformed messages never reach storage. Repeated identical identities return `Duplicate`. The same identity with different content returns a conflict rejection and preserves the original.
- Successful persistence returns `Saved`; a storage error returns `StorageFailed`. These results are intended for the future BLE ACK/retry logic, which is not implemented yet.
- The database retains all records; the screen loads the latest 20 in phone insertion order. “Most recently saved” means receipt order, not necessarily the most recent sensor acquisition after future history recovery.
- Schema version 2 adds time quality without deleting version 1 records. Phone save time is stored separately from sensor time.

The 16 KB/32-metric limits are provisional application bounds, not BLE packet-size or throughput claims. The same field names can be used for SD JSON Lines; BLE must reassemble a complete bounded message before decoding it.

## Time handling

`measuredAtMs` is the acquisition time, not the phone receipt time. `timeQuality` states whether that time is trusted, phone-synchronised, estimated or unknown. Until a reliable ESP32 clock source is selected, `uptimeMs` and `bootId` preserve ordering without inventing a wall-clock timestamp. The phone separately stores `receivedAtMs`.

