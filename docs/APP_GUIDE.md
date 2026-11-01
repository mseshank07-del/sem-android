# Using SEM 0.6.0

The APK is the installer for this Android app. A debug APK is already a working app; preparing a signed release/Play Store package later is a packaging and distribution step.

## Dashboard

Start demo to receive generated temperature/humidity from two virtual nodes. Stop demo to pause generation. Choose a node to focus on one source, or keep All nodes. The screen shows readings, phone save time, sensor time quality, trends and recovery status.

Generated data always says Simulation. The virtual SD status is a demonstration; there is no physical SD card involved. After reopening the app, saved values return and generation stays stopped.

## Devices

Choose Simulation or Bluetooth. Each source's saved records are filtered separately. In Bluetooth mode, Scan requests the Android permission, scans for compatible SEM nodes for 10 seconds, and lists discovered devices. Select Connect. Only a compatible service with notify/write characteristics can become ready.

If Bluetooth/permissions are off, use the settings buttons. Android 8–11 also needs phone Location enabled for this scanning method. A phone already using another BLE client may need that client disconnected first.

Stay in SEM for live reception. Leaving it releases the radio. When you return, reconnect and SD history recovery is automatic after the node sends its summaries. An unexpected connection loss gets three retry attempts; you can manually scan/connect again afterwards.

## History

History is stored locally and survives restarting SEM. Filter by source/node, use Previous/Next for 50-record pages, and export all matching records with Export CSV. Android asks where to save the document. The export includes identities, origin, SD status, boot/uptime, acquisition/phone time and every metric. Spreadsheet-sensitive text is quoted/neutralised without changing the values in the database.

Do not uninstall or clear app storage if you want to keep records. Installing an updated APK over the existing app preserves data.

## Status

- Request recovery asks the current node/virtual log for fresh summaries and retries any still-missing ranges.
- Resend last record, after stopping the demo, should increase duplicates without increasing saved count.
- Test incomplete message and Test corrupted frame should increase rejected count without creating rows.
- Test missing-record recovery creates three virtual records that were not sent live. They should be recovered and saved, without replacing the dashboard's last live sample.
- Events and counters cover the current app session; stored readings persist separately.

Phone installation of this version and real ESP32/SD radio testing follow the development phase. Firmware must match [DATA_PROTOCOL.md](DATA_PROTOCOL.md).
