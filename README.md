# Siren

Vertex's own alert app: CRITICAL alerts ring through silent mode and Do Not Disturb on a full-screen alarm until someone acknowledges. AMBER warnings are a normal notification. No paid services.

## Status: step 2 (live alerts, built and unit-tested; not yet connected to a real Directus)
- **Phone app** (Android, Kotlin + Compose, sideloaded): always-on connection to Directus real-time (no Firebase; LAN-only is accepted). Rings the full-screen alarm for CRITICAL, posts a notification for AMBER, stops when the alert is acknowledged anywhere or clears, re-rings after a crash if nobody acknowledged, queues acknowledgements while offline, checks in every 5 min, starts at boot, and shows "Siren is on / offline".
- **Server** (`server/`, Node 22, zero dependencies): takes iot-temp's webhook, writes alerts and deliveries, escalates CRITICAL to the next person after the route's delay (5 min), accepts phone acknowledgements, and clears alerts when iot-temp stops reporting them.
- Step 1 test buttons still work (Setup › Send a test alert).

## Company settings (company-neutral)
One `siren-company.json` per company (gitignored); `siren-company.example.json` shows the shape with made-up values. It holds the company name, table prefix, source label and Wi-Fi hint, never keys or addresses. The app build (`siren.companyFile` in local.properties) and the server both read it; without it they use the example and warn.

## Secrets and addresses (never committed)
- Phone: a connection file named by `siren.connectionFile` in local.properties with `DIRECTUS_URL` and `DIRECTUS_TOKEN` (this phone's Directus user).
- Server: `server/siren-server.json` (see `server/siren-server.example.json`).

## Build
```
gradlew.bat assembleDebug testDebugUnitTest
```
APK: `app/build/outputs/apk/debug/app-debug.apk`. `local.properties` (sdk.dir) is machine-specific and gitignored.


Server: `cd server && npm test` (fake Directus; nothing leaves the machine), `npm start` to run.
