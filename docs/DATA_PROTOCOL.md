# SEM record and BLE protocol proposal

Status: design proposal; not hardware-verified.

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

## Time handling

`measuredAtMs` is the acquisition time, not the phone receipt time. `timeQuality` states whether that time is trusted, phone-synchronised, estimated or unknown. Until a reliable ESP32 clock source is selected, `uptimeMs` and `bootId` preserve ordering without inventing a wall-clock timestamp. The phone separately stores `receivedAtMs`.

