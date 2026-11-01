# Verification matrix — SEM 0.6.0

## Automated coverage

| Layer | Checks |
|---|---|
| Domain/model | Identity, generic sensors, finite values and simulation cannot claim SD confirmation |
| Wire framing | Every split boundary with UTF-8 data, multiple frames, corruption, oversize input, inactivity timeout and reset |
| Missing ranges | Interior holes, request budget and Long.MAX_VALUE boundaries |
| Android JSON/storage | 15 invalid variants, duplicate/conflict preservation, reopen restoration, multiple nodes/logs, time round-trip, old-schema migration |
| Export/recovery store | Persisted gap queries, source/node filter, CSV escaping and streaming path |
| Save failures | Injected SQLite failure returns StorageFailed and creates no row |
| Permission boundary | Denied permission prevents radio operations; safe send/disconnect while unconnected |
| Emulator UI + virtual peripheral | Start/stop, duplicate, incomplete/corrupt input, 3-record recovery, live value preserved during replay, history filter/export control, Bluetooth mode/navigation |

Current suite contains 8 JVM tests and 9 Android tests. Android tests run on the API 37 emulator. Test reports and APKs are generated under `app/build/` and are excluded from Git.

## Final checks

- Build: `testDebugUnitTest lintDebug assembleDebug connectedDebugAndroidTest`.
- Inspect final emulator screens and process-restart persistence.
- Verify APK signature and record its SHA-256 in the session log.
- Check the working tree for accidental credentials or generated files before pushing.

Final outcomes and any UI/debug fixes are recorded in LOGBOOK.txt and the session file, rather than assuming this matrix itself proves a test ran.

## Pending physical acceptance

Native GATT/radio callbacks, actual permissions on Android 12, SD write/readback, sensor accuracy, history/live throughput, battery use and latency require the real Galaxy M31 + ESP32 + microSD. Emulator verification does not establish those results. Installation on the owner's phone is deferred as requested; no app from this development session is installed there.
