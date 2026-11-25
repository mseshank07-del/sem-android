# Using SEM

The APK is the installer for this Android app. A debug APK is already a working app; preparing a signed release/Play Store package later is a packaging and distribution step.

## Dashboard

Use the **Temperature** and **Humidity** tabs on the dashboard to switch the main reading and its trend. Tap **Show axes** for the chart grid and units. The chart uses measurement time when every displayed sample includes it, and otherwise shows the time each reading was saved on the phone. Recovered records may have phone save times close together. While offline, the dashboard can display the last saved reading with its time.

## Devices

Choose **Devices → Scan for SEM nodes**, grant Bluetooth access if asked, then tap **Connect** for the sensor. Scanning discovers the board. The ESP32 samples the sensor, logs to microSD and reads the saved record back before sending it.

If Bluetooth/permissions are off, use the settings buttons. Android 8–11 also needs phone Location enabled for this scanning method. A phone already using another BLE client may need that client disconnected first.

Start the Bluetooth connection while SEM is open. Collection can continue while you switch apps. If you allow notifications, the SEM collection notification includes **Stop collection**. You can also stop from **Devices → Disconnect**. If Android stops the app or the board goes out of range, reconnect to recover available SD history. An unexpected connection loss gets up to three retry attempts.

The phone can use its own battery. The ESP32 can be powered through its USB port from a suitable USB power adapter or power bank. The laptop is useful for firmware uploads and diagnostics.

## History

Open **History → SD card readings** for the phone's copy. Filter by node, use Previous/Next for 50-record pages, or tap **Export CSV** and choose where to save it. The original binary log is `/sem-v1.bin` on the ESP32's microSD card. Use the CSV export for a spreadsheet.

Do not uninstall or clear app storage if you want to keep records. Installing an updated APK over the existing app preserves data.

## Status

- Request recovery asks the connected node for fresh SD log summaries and retries missing records.
- Events and counters cover the current app session; stored readings persist separately.

The DHT22 firmware takes a fresh reading about every two seconds. Transfer and display take additional time, and end-to-end latency has not been benchmarked. Firmware must match [DATA_PROTOCOL.md](DATA_PROTOCOL.md).
