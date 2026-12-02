# SEM version 1 wire contract

Implemented on the Android/simulator side in app 0.6.0. Matching firmware and physical SD/BLE acceptance remain pending.

## BLE service

Nordic UART UUID family, matching the earlier ESP32 service screenshots:

| Role | UUID | Required properties |
|---|---|---|
| Service | `6e400001-b5a3-f393-e0a9-e50e24dcca9e` | Advertised in scan data |
| ESP32 RX / phone writes | `6e400002-b5a3-f393-e0a9-e50e24dcca9e` | WRITE with response |
| ESP32 TX / phone receives | `6e400003-b5a3-f393-e0a9-e50e24dcca9e` | NOTIFY and CCC descriptor `0x2902` |

The old human-readable `Temperature: ...` firmware is not this protocol. Reusing UUIDs does not make that old text compatible; firmware must implement the contract below.

## Frame

Every command/record/summary uses:

```text
SEM1|<eight hexadecimal CRC32 digits>|<standard padded Base64 of UTF-8 JSON><LF>
```

CRC32 covers the decoded UTF-8 JSON bytes. Newline is one byte `0x0A`; no CR is emitted. Headers/encoding are ASCII. This permits arbitrary UTF-8 units/node names without splitting character decoding across notifications.

Split the frame over notifications/writes according to the ATT payload. App writes use 20 bytes until MTU negotiation, then at most `min(MTU-3, 180)`. Multiple frames may arrive in one notification. Send one complete frame before another; never interleave frame bytes. GATT writes are queued and acknowledged individually by the Bluetooth stack.

Bounds: JSON at most 16,384 bytes; encoded line at most 22,000 bytes. A partial frame expires after 5 seconds without bytes. Overlong lines are discarded up to LF. Invalid headers, Base64, checksums and UTF-8 produce a rejection; the next complete frame can recover. Disconnect/source change resets partial bytes. CRC is integrity checking, not authentication.

## Record JSON

```json
{
  "protocolVersion": 1,
  "type": "LIVE_RECORD",
  "nodeId": "pump-node-01",
  "logId": "sd-log-001",
  "bootId": "boot-001",
  "sequence": 42,
  "measuredAtMs": null,
  "uptimeMs": 82000,
  "timeQuality": "unknown",
  "storageStatus": "sd-confirmed",
  "metrics": [
    {"sensorId": "environment-01", "key": "temperature", "value": 25.4, "unit": "C", "quality": "valid"},
    {"sensorId": "environment-01", "key": "humidity", "value": 61.2, "unit": "%", "quality": "valid"}
  ]
}
```

`HISTORY_RECORD` uses the same fields. An omitted type is treated as `LIVE_RECORD` for complete-record compatibility. The acquisition record stored on SD can omit delivery type; firmware adds LIVE/HISTORY as the delivery envelope without changing sensor values or identity.

- `(nodeId, logId, sequence)` is unique and immutable. Sequence/uptime/time fields are nonnegative integers, not numeric strings or fractions. Start a new log ID when sequence would reset; boot ID alone does not change uniqueness.
- Text fields must be nonblank and at most 128 characters. There must be 1–32 metrics, each with a unique `(sensorId, key)`, finite numeric value and `quality: valid`.
- Other metric quality labels are rejected with a diagnostic in this increment; send sensor failure through SUMMARY. Values are never silently calibrated or clamped.
- Measurement time field is required, with JSON null for unknown. Time quality is `unknown`, `phone-synchronised`, `trusted`, or `estimated`; non-unknown quality requires a measurement timestamp.
- A hardware record must report `sd-confirmed` only after SD append, tested flush policy and successful readback. Android validates the device report; it cannot independently prove a physical write.
- Virtual records use `simulated`. Transport code sets origin; a simulated source never gains hardware confirmation by changing JSON.
- The phone separately stores its save timestamp. Replays preserve the original stored values/time. Equal repeats return Duplicate; different content under the same identity is rejected, without overwriting the original.

## Commands, summaries and recovery

All objects below are framed as above.

```json
{"protocolVersion":1,"type":"HELLO"}
```

After HELLO, send one SUMMARY for every available SD log, including old logs needed for recovery. Prefer oldest logs first. Send updated summaries after SD/sensor status changes. The app also advances a known log's latest sequence when live records arrive, detecting gaps during reception.

```json
{"protocolVersion":1,"type":"SUMMARY","nodeId":"pump-node-01","logId":"sd-log-001","firstSequence":1,"lastSequence":42,"sdStatus":"ready","sensorStatus":"ok"}
```

`firstSequence` is the earliest still available on SD. `lastSequence: null` means an empty log. Otherwise last must be at least first. SD status is `ready`, `missing` or `error`; sensor status is `ok`, `error` or `unknown`. Recovery of a non-ready SD log pauses. Multiple logs for the same node remain separate.

The phone computes missing ranges from persisted records, filtering by source, node and log. It requests one inclusive range at a time, with at most 50 missing records per planning pass:

```json
{"protocolVersion":1,"type":"HISTORY_REQUEST","nodeId":"pump-node-01","logId":"sd-log-001","fromSequence":20,"toSequence":30}
```

Reply with each available HISTORY_RECORD in that range, then:

```json
{"protocolVersion":1,"type":"HISTORY_END","nodeId":"pump-node-01","logId":"sd-log-001","fromSequence":20,"toSequence":30}
```

End identifiers and range must match the request, avoiding a late response completing another range. Phone recovery recomputes holes after END and retries at most three times for the same missing range. There is a 12-second inactivity timeout, refreshed by saved/duplicate history progress. An exhausted log remains marked incomplete until an explicit Request recovery or reconnection. Do not let replay starve live records; alternate complete frames as needed.

After a complete record is durably accepted or confirmed as an existing identical record, the phone sends:

```json
{"protocolVersion":1,"type":"ACK","nodeId":"pump-node-01","logId":"sd-log-001","sequence":42}
```

No ACK is sent for malformed/corrupt/conflicting data or a failed save. Missing ACKs must leave the SD record available for retry. ACK does not instruct SD deletion. SD retention/deletion policy remains a firmware/hardware decision.

## Foreground and hardware acceptance

### Energy and relay extension

An electrical log ID starts with `sd-energy-`. Its `SUMMARY` includes
`profile: "energy"`. `historyReadable` is an optional boolean stating that
the advertised committed range can still be read after an SD write fault.
Old summaries without it retain their existing ready-state behavior.

The electrical record uses sensor ID `pzem-01` and metric keys
`voltage` (V), `current` (A), `frequency` (Hz), `active_power` (W),
`energy_total` (kWh), and `power_factor` (unit `1`).
`HELLO` optionally carries `phoneTimeMs`. The ESP32 latches a time
reference once per boot and persists it in each subsequent measurement.
Readings made before synchronization keep an unknown measurement time.
SEM 0.11.1 can plot records from up to 24 hours before an observed clock
anchor from the same node, log and boot. The graph labels those times as
estimated. An unanchored boot keeps its readings in History and exports
with an unknown measurement date.

If the firmware cannot read a requested sequence, it sends `HISTORY_GAP`
with the same `nodeId` and `logId` and the failed `sequence`. It continues
to the next sequence and sends the normal `HISTORY_END`. SEM 0.11.1
remembers those gaps for the current recovery session and reports the
missing count. A new connection or manual recovery retries those positions.

Relay-capable firmware replies to `HELLO` and `GET_RELAY_STATE` with
`RELAY_STATE`. The reply includes `nodeId`, `logId`, the link's
`session` token, `commandId` (zero for state queries), `applied` and
`afterSequence`. `SET_RELAY` contains `nodeId`, `session`,
`commandId` (sequential positive integer), and `desired` (boolean).
The ESP32 replies with the command ID after applying its output. SEM starts
the reply timer after the final GATT write completes. A query or timeout
never repeats a switch command. The connection must authenticate
before its relay-enabled write characteristic accepts messages.
The relay-enabled RX characteristic advertises the pairing descriptor
`a002c33d-1912-4484-8c6c-1a6d7a2485da`. Clients pair first and read the
descriptor over the authenticated encrypted link. Its value is one byte (`01`).
Optional `loadOffWatts` and `loadOnWatts` indicate calibrated thresholds.
Relay firmware also reports `safeMinVoltage`, `safeMaxVoltage`,
`safeMinFrequency`, `safeMaxFrequency`, `safeMaxCurrent` and
`safeMaxPower`. A rejected ON command or automatic OFF includes a
`safetyTrip` reason. The relay must default OFF, refuse ON without a recent
valid meter sample confirmed by SD readback, and switch OFF if metering or
SD verification fails, an electrical limit is crossed, or the BLE session ends.
The app can request OFF when the output is unknown within a known session.
Only later live samples from that same log can verify electrical draw.

An active Android collection service can continue saving over Bluetooth when the app screen is closed. If the phone disconnects, the ESP32 keeps logging to SD. Reconnect -> HELLO -> summaries -> persisted-gap recovery. End-to-end latency and sustained throughput need separate measurement.
