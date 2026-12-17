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

## Room map (wall screen, read only)
`http://<server>:8090/map?key=<MAP_KEY>` shows each room on a floor plan: its temperature, its emergency button, and doors. A pressed button turns the room red (darker red once acknowledged, with "<name> is going"). It stays red until someone has acknowledged it and the button is reset; nobody can clear it in the app. An offline or faulty button gets an amber ring. If the screen gets no fresh data for 60 s it greys out and says "Map offline: check phones". The map only shows; alarms are acknowledged in the Siren app.
- **Off until `MAP_KEY` is set** in `server/siren-server.json`, because the map shows who is responding. The page itself has no secrets; its data (`/map/state`) needs the key.
- **Floor plan:** `"layout"` in `siren-company.json`, cells left to right. A room is `{ id, kind, button, probe, keeps, doors, buttonWall }`. `button` is the button id, `probe` is the iot-temp device id, `doors` is `"right"` and/or `"bottom"` (walls of that cell), and `buttonWall` is `left`/`right`/`bottom`. A hallway is `{ "hall": true, "doors": [...] }`. Optional `"mapTitle"` (default "Cold rooms"). See the example file.
- **Temperatures** come from iot-temp's `GET /api/devices` (`IOT_TEMP_URL`), read only. A reading older than `PROBE_STALE_MINUTES` (default 15) shows "— °C, No reading since hh:mm", never the old number. The map reads the external probe (`probe1`). A room with no external probe can set `"sensor": "temperature"` to show the device's own air temperature. A reading iot-temp marks invalid shows as "no reading".
- **Fonts:** no internet needed. `server/public/fonts/` holds `Inter.woff2` and `SpaceGrotesk.woff2` (free, OFL; keep their licence files beside them). Without them the system font is used.
