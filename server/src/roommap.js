'use strict';
/**
 * Room map (read only): one snapshot of every room in siren-company.json "layout" for the wall screen.
 * Alarms are acknowledged in the Siren app; nothing here writes.
 *
 * Per room:
 *   temp    from iot-temp's GET /api/devices (room "probe" = iot-temp device id). A reading older than
 *           probeStaleMinutes is sent as stale, without the number, so the screen never shows an old value.
 *   button  from <prefix>source_devices (device_key = room "button") and its open alerts:
 *           alarm (CRITICAL OPEN) > acked (CRITICAL ACKNOWLEDGED, with who is going) > fault > offline
 *           > battery (open "on battery" AMBER) > ok, plus its health (signal, battery, firmware, last times).
 * Snapshots are cached for cacheMs, so several screens cost one set of reads.
 */
const { parseUtc } = require('./siren');

const OPEN = ['OPEN', 'ACKNOWLEDGED'];

/** iot-temp GET /api/devices -> Map(id -> device). Accepts a bare list or { devices: [...] }. */
function iotTempDevices(baseUrl, fetchImpl = fetch) {
    return async () => {
        const res = await fetchImpl(baseUrl + '/api/devices', { signal: AbortSignal.timeout(5000) });
        if (!res.ok) throw new Error(`iot-temp /api/devices -> HTTP ${res.status}`);
        const body = await res.json();
        const list = Array.isArray(body) ? body : (body.devices || body.data || []);
        return new Map(list.filter(d => d && d.id != null).map(d => [String(d.id), d]));
    };
}

/**
 * Pure: a room's reading from iot-temp's "latest" (lib/store.js, per Moe):
 *   probe1       external probe in °C, calibrated (default; what freezer probes use)
 *   temperature  the device's own air temperature in °C (only when the room says "sensor": "temperature")
 *   metrics.probe1Temp / metrics.internalTemp = { value, invalid }: invalid === true means no reading.
 * No fallback from probe1 to temperature: the device's air temperature isn't the room's, and a wrong
 * number is worse than "no reading".
 */
function readingOf(latest, sensor = 'probe1') {
    if (!latest || typeof latest !== 'object') return null;
    const metric = sensor === 'temperature' ? 'internalTemp' : 'probe1Temp';
    const m = latest.metrics && latest.metrics[metric];
    if (m && m.invalid === true) return null;
    const v = sensor === 'temperature' ? latest.temperature : latest.probe1;
    if (v === null || v === undefined || v === '') return null;
    const n = Number(v);
    return Number.isFinite(n) ? n : null;
}

/** Pure: temperature part of a room. */
function tempOf(room, devices, now, staleMs) {
    if (!room.probe) return null;
    if (!devices) return { state: 'unknown' };
    const d = devices.get(room.probe);
    if (!d) return { state: 'missing' };
    const ls = d.lastSeen;
    const seen = typeof ls === 'number' ? (ls < 1e12 ? ls * 1000 : ls) : ls ? parseUtc(ls) : NaN; // ISO text or epoch s/ms
    const value = readingOf(d.latest, room.sensor || 'probe1');
    const at = Number.isFinite(seen) ? new Date(seen).toISOString() : null;
    if (value === null || !Number.isFinite(seen) || now - seen > staleMs) return { state: 'stale', at };
    return { state: 'ok', value: Math.round(value * 10) / 10, at };
}

/** Pure: rough charge of one Li-ion cell (18650) from its voltage; null when not measured. */
function batteryPercent(mv) {
    if (mv === null || mv === undefined || !Number.isFinite(Number(mv))) return null;
    const v = Number(mv) / 1000;
    const curve = [[3.0, 0], [3.3, 3], [3.4, 8], [3.5, 15], [3.6, 30], [3.7, 45], [3.8, 60], [3.9, 70], [4.0, 80], [4.1, 90], [4.2, 100]];
    if (v <= curve[0][0]) return 0;
    for (let i = 1; i < curve.length; i++) {
        const [v1, p1] = curve[i]; const [v0, p0] = curve[i - 1];
        if (v <= v1) return Math.round(p0 + (p1 - p0) * (v - v0) / (v1 - v0));
    }
    return 100;
}

/** Pure: the button's health for the app card (never key_hash). */
function healthOfRow(row) {
    const mv = row.battery_mv === null || row.battery_mv === undefined ? null : Number(row.battery_mv);
    return {
        place: row.place || null, status: row.status || null, firmware: row.firmware_version || null,
        rssi: row.rssi === null || row.rssi === undefined ? null : Number(row.rssi),
        batteryMv: mv, batteryPct: batteryPercent(mv),
        onBattery: typeof row.on_battery === 'boolean' ? row.on_battery : null,
        lastPressAt: row.last_press_at || null, lastTestAt: row.last_test_at || null, lastBootAt: row.last_boot_at || null,
    };
}

/** Pure: button part of a room from its device row, its open alerts and who acknowledged. */
function buttonOf(room, row, alerts, ackNames) {
    if (!room.button) return null;
    if (!row) return { state: 'unknown', key: room.button };
    const mine = alerts.filter(a => a.source_id === row.source_id);
    const press = mine.filter(a => a.source_ref === room.button && a.level === 'CRITICAL')
        .sort((a, b) => parseUtc(b.started_at) - parseUtc(a.started_at))[0];
    const base = Object.assign({ key: room.button, lastSeen: row.last_seen_at || null }, healthOfRow(row));
    // Buttons sharing one board get one warning for the box ("<first id>:box-battery").
    const battery = mine.find(a => a.source_ref === `${room.button}:battery`)
        || (row.on_battery === true ? mine.find(a => a.source_ref.endsWith(':box-battery')) : undefined);
    if (battery) { base.onBattery = true; base.batterySince = battery.started_at || null; }
    if (press) {
        const acked = press.status === 'ACKNOWLEDGED';
        return Object.assign(base, {
            state: acked ? 'acked' : 'alarm', alertId: press.id, pressedAt: press.started_at || null,
            ackedAt: acked ? press.acknowledged_at || null : null, ackedBy: acked ? ackNames.get(String(press.id)) || null : null,
        });
    }
    const fault = mine.find(a => a.source_ref === `${room.button}:fault`);
    if (fault || row.status === 'FAULT') return Object.assign(base, { state: 'fault', since: fault ? fault.started_at : null });
    const stuck = mine.find(a => a.source_ref === `${room.button}:stuck`);
    if (stuck) return Object.assign(base, { state: 'fault', stuck: true, since: stuck.started_at || null });
    if (row.status === 'OFFLINE') return Object.assign(base, { state: 'offline' });
    if (battery) return Object.assign(base, { state: 'battery' });
    if (row.enabled === false) return Object.assign(base, { state: 'disabled' });
    return Object.assign(base, { state: 'ok' });
}

function create({ directus, tablePrefix, layout, fetchDevices = null, probeStaleMinutes = 15, cacheMs = 4000, log = () => {} }) {
    const T = {
        devices: tablePrefix + 'source_devices', alerts: tablePrefix + 'alerts',
        acks: tablePrefix + 'acknowledgements', people: tablePrefix + 'people',
    };
    const rooms = layout.filter(c => !c.hall);
    const keys = rooms.map(r => r.button).filter(Boolean);
    let cached = null;
    let pending = null;
    let lastTempError = null;

    async function buttonData() {
        if (!keys.length) return { rows: new Map(), alerts: [], ackNames: new Map() };
        const rows = await directus.list(T.devices, { filter: { device_key: { _in: keys } } });
        const refs = keys.flatMap(k => [k, `${k}:fault`, `${k}:stuck`, `${k}:battery`]);
        const sources = [...new Set(rows.map(r => r.source_id))];
        const alerts = sources.length ? await directus.list(T.alerts, {
            filter: { _and: [{ source_id: { _in: sources } }, 
                // A board's warning is named after its first button, which may not be on this map.
                { _or: [{ source_ref: { _in: refs } }, { source_ref: { _ends_with: ':box-battery' } }] }, { status: { _in: OPEN } }] },
        }) : [];
        const ackNames = new Map();
        const ackedIds = alerts.filter(a => a.status === 'ACKNOWLEDGED').map(a => a.id);
        if (ackedIds.length) {
            const acks = (await directus.list(T.acks, { filter: { _and: [{ alert_id: { _in: ackedIds } }, { result: { _eq: 'ACCEPTED' } }] } }))
                .sort((a, b) => parseUtc(a.acknowledged_at) - parseUtc(b.acknowledged_at)); // first responder wins
            const personIds = [...new Set(acks.map(a => a.person_id).filter(v => v != null))];
            const people = personIds.length
                ? await directus.list(T.people, { filter: { id: { _in: personIds } }, fields: ['id', 'display_name'] }) : [];
            const names = new Map(people.map(p => [String(p.id), p.display_name]));
            for (const a of acks) {
                const k = String(a.alert_id);
                if (!ackNames.has(k) && names.get(String(a.person_id))) ackNames.set(k, names.get(String(a.person_id)));
            }
        }
        return { rows: new Map(rows.map(r => [r.device_key, r])), alerts, ackNames };
    }

    async function tempData() {
        if (!fetchDevices || !rooms.some(r => r.probe)) return null;
        try {
            const d = await fetchDevices();
            if (lastTempError) log('room map: iot-temp readings are back');
            lastTempError = null;
            return d;
        } catch (e) {
            if (lastTempError !== e.message) log(`room map: no iot-temp readings (${e.message})`);
            lastTempError = e.message;
            return null;
        }
    }

    /** Throws if Directus can't be read: the screen then greys out instead of showing an old state. */
    async function build(now) {
        const [b, devices] = await Promise.all([buttonData(), tempData()]);
        const staleMs = probeStaleMinutes * 60 * 1000;
        const cells = layout.map(c => c.hall ? { hall: true, label: c.label, doors: c.doors } : {
            id: c.id, kind: c.kind, keeps: c.keeps, doors: c.doors, buttonWall: c.buttonWall,
            temp: tempOf(c, devices, now, staleMs),
            button: buttonOf(c, c.button ? b.rows.get(c.button) : null, b.alerts, b.ackNames),
        });
        return { ok: true, at: new Date(now).toISOString(), temps: devices ? 'ok' : (fetchDevices ? 'unavailable' : 'off'), cells };
    }

    async function snapshot(now = Date.now()) {
        if (cached && now - cached.t < cacheMs) return cached.v;
        if (!pending) {
            pending = build(now).then(v => { cached = { t: now, v }; return v; }).finally(() => { pending = null; });
        }
        return pending;
    }

    return { snapshot };
}

module.exports = { create, iotTempDevices, readingOf, tempOf, buttonOf, batteryPercent, healthOfRow };
