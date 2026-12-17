'use strict';
/**
 * Alarm buttons (firmware: Vertex/Arduino/freezer-button). Company-neutral: the press wording comes
 * from siren-company.json "buttons" (config.buttonSettings).
 *
 * POST /ingest/button, HTTPS only (Authorization: Bearer <button key>):
 *   press   -> CRITICAL alert, rings step 1 of the source's routes. Retries of the same event reuse
 *              the alert; a new press while one is OPEN (phones still ringing) folds into it. Once someone
 *              has acknowledged, a new press is a new emergency: the old alert ends and phones ring again.
 *   test    -> recorded, shown as an already-cleared TEST alert; nobody is alerted.
 *   checkin -> last_seen_at / status. FAULT (cut cable) -> AMBER alert; back to NORMAL clears the
 *              fault and an acknowledged press alert (the button was reset after someone responded).
 * sweepOffline(): no check-in for offline_after_seconds -> status OFFLINE + AMBER "button offline".
 *
 * Check-ins also carry rssi, battery_mv and on_battery; stored in source_devices when those columns
 * exist (for the app's "Freezer button" card). on_battery true -> AMBER "on battery" until mains is back.
 *   stuck   -> a check-in that still says PRESSED after its alarm was cleared: AMBER "needs checking"
 *              until the first NORMAL. A board restart meanwhile (press with held_at_boot) doesn't ring again;
 *              a real new press (released, then pressed) always does.
 * One ESP32 can carry several buttons ("box": their ids, in every message). They share its power and
 * Wi-Fi, so offline and on-battery are raised once for the box (source_ref "<first id>:box-offline" /
 * ":box-battery"), naming every room. Presses and cable faults are always per button.
 * Buttons live in <prefix>source_devices (Moe): device_key, place, key_hash = SHA-256 hex of the
 * button's key. The key itself is only on the button; it is never logged.
 */
const crypto = require('crypto');
const { parseUtc } = require('./siren');
const { buttonSettings } = require('./config');

const DEVICE_RE = /^[A-Za-z0-9_-]{3,64}$/;
const EVENT_RE = /^\d{1,10}-\d{1,10}$/;
const TYPES = new Set(['press', 'test', 'checkin']);
const CONTACTS = new Set(['NORMAL', 'PRESSED', 'FAULT']);
const OPEN = ['OPEN', 'ACKNOWLEDGED'];
const BOX_QUIET_MS = 100_000;
const SAME_PRESS_MS = 10 * 60_000;

const sha256 = (s) => crypto.createHash('sha256').update(String(s)).digest('hex');
function sameText(a, b) {
    const x = Buffer.from(String(a)); const y = Buffer.from(String(b));
    return x.length === y.length && crypto.timingSafeEqual(x, y);
}

/** Pure: what's wrong with a button message, or null. */
function problemWith(body) {
    if (!body || typeof body !== 'object' || Array.isArray(body)) return 'bad body';
    if (!DEVICE_RE.test(String(body.device || ''))) return 'bad device';
    if (!TYPES.has(body.type)) return 'bad type';
    if (!EVENT_RE.test(String(body.event || ''))) return 'bad event';
    if (!CONTACTS.has(body.contact)) return 'bad contact';
    return null;
}

/** Pure: the ids of all buttons on the sender's board, or null when it has one button (or the list is odd). */
function boxOf(body) {
    const ids = body.box;
    if (!Array.isArray(ids) || ids.length < 2 || ids.length > 8) return null;
    if (!ids.every(k => typeof k === 'string' && DEVICE_RE.test(k)) || new Set(ids).size !== ids.length) return null;
    return ids.includes(body.device) ? ids : null;
}

/** Pure: "R1, R2 and R3". */
const andList = (names) => names.length < 2 ? names.join('') : `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`;

/** Pure: signal and battery from a check-in, only when plausible. An explicit null = not measured, stored as null. */
function healthOf(body) {
    const out = {};
    const rssi = Number(body.rssi);
    if (body.rssi !== null && body.rssi !== undefined && Number.isInteger(rssi) && rssi >= -127 && rssi <= 0) out.rssi = rssi;
    const mv = Number(body.battery_mv);
    if (body.battery_mv !== null && body.battery_mv !== undefined && Number.isInteger(mv) && mv >= 0 && mv <= 20000) out.battery_mv = mv;
    if (body.battery_mv === null) out.battery_mv = null;
    if (typeof body.on_battery === 'boolean') out.on_battery = body.on_battery;
    if (body.on_battery === null) out.on_battery = null;
    return out;
}

function create({ directus, tablePrefix, core, log = () => {}, allowBench = false, settings = buttonSettings() }) {
    const busy = new Map(); // device_key -> its last message still being handled
    const boxes = new Map(); // device_key -> ids on its board, from its last message (refilled after a restart)
    let healthColumns = null; // null = not tried yet, false = columns missing (until restart)
    const T = { devices: tablePrefix + 'source_devices', alerts: tablePrefix + 'alerts' };
    const iso = (ms) => new Date(ms).toISOString();

    const openAlerts = (srcId, ref) => directus.list(T.alerts, {
        filter: { _and: [{ source_id: { _eq: srcId } }, { source_ref: { _eq: ref } }, { status: { _in: OPEN } }] },
    });

    async function clear(srcId, ref, now, { onlyAcknowledged = false, why } = {}) {
        let n = 0;
        for (const a of await openAlerts(srcId, ref)) {
            if (onlyAcknowledged && a.status !== 'ACKNOWLEDGED') continue;
            await directus.update(T.alerts, a.id, { status: 'CLEARED', cleared_at: iso(now) });
            log(`alert ${a.id} cleared: ${why}`);
            n++;
        }
        return n;
    }

    /** AMBER alert for a button problem (fault/offline), once while one is open. */
    async function problemAlert(row, kind, title, message, now) {
        const ref = `${row.device_key}:${kind}`;
        if ((await openAlerts(row.source_id, ref)).length) return null;
        return core.raise(row.source_id, {
            level: 'AMBER', title, message, place: row.place, source_ref: ref, value: null, limit_value: null, unit: null,
        }, `${row.source_id}:${ref}:${now}:AMBER`, now);
    }

    /** Enabled buttons on one board, in the board's order. Same source only. */
    async function boxRows(ids, sourceId) {
        const rows = await directus.list(T.devices, { filter: { device_key: { _in: ids } } });
        return ids.map(k => rows.find(r => r.device_key === k)).filter(r => r && r.enabled !== false && r.source_id === sourceId);
    }

    /** One AMBER for a whole board, naming every room. Once while one is open. */
    async function boxAlert(ids, rows, kind, title, message, now) {
        const src = rows[0].source_id;
        const ref = `${ids[0]}:box-${kind}`;
        if ((await openAlerts(src, ref)).length) return;
        const places = rows.map(r => r.place);
        await core.raise(src, {
            level: 'AMBER', title, message: message.split('{places}').join(andList(places)), place: places.join(', ').slice(0, 100), // column length
            source_ref: ref, value: null, limit_value: null, unit: null,
        }, `${src}:${ref}:${now}:AMBER`, now);
    }

    async function press(row, event, now, heldAtBoot) {
        const dedupe_key = `${row.source_id}:${row.device_key}:${event}:CRITICAL`;
        const same = await directus.list(T.alerts, { filter: { dedupe_key: { _eq: dedupe_key } }, limit: 1 });
        // The button retried a press we already have. But a replaced or wiped board counts its events from
        // the start again, so an old finished alert with the same event is NOT this press: ring.
        if (same.length && (OPEN.includes(same[0].status) || now - parseUtc(same[0].started_at) < SAME_PRESS_MS)) return same[0].id;
        const open = (await openAlerts(row.source_id, row.device_key)).filter(a => a.level === 'CRITICAL');
        const ringing = open.find(a => a.status === 'OPEN');
        if (ringing || (open.length && heldAtBoot)) {
            const a = ringing || open[0];
            log(`alert ${a.id}: button ${row.device_key} pressed again (${a.status === 'OPEN' ? 'still ringing' : 'restarted while held'})`);
            return a.id;
        }
        const stuckRef = `${row.device_key}:stuck`;
        if (heldAtBoot) {
            // The board restarted with the button still held, and that press was already dealt with.
            const stuck = await openAlerts(row.source_id, stuckRef);
            if (stuck.length) {
                log(`button ${row.device_key}: restarted while still pressed; alert ${stuck[0].id} stays, nobody rung again`);
                return stuck[0].id;
            }
        }
        const alert = await core.raise(row.source_id, {
            level: 'CRITICAL',
            title: settings.pressTitle,
            message: settings.pressMessage.split('{place}').join(row.place),
            place: row.place, source_ref: row.device_key, value: null, limit_value: null, unit: null,
        }, await core.freeKey(dedupe_key, now), now);
        for (const a of open) { // acknowledged, then released and pressed again before a NORMAL got through
            await directus.update(T.alerts, a.id, { status: 'CLEARED', cleared_at: iso(now) });
            log(`alert ${a.id} ended: button ${row.device_key} pressed again, see alert ${alert.id}`);
        }
        await clear(row.source_id, stuckRef, now, { why: `button ${row.device_key} pressed again` });
        return alert.id;
    }

    async function testPress(row, event, now) {
        const dedupe_key = `${row.source_id}:${row.device_key}:${event}:TEST`;
        if ((await directus.list(T.alerts, { filter: { dedupe_key: { _eq: dedupe_key } }, limit: 1 })).length) return;
        // Recorded for the history only: created already cleared, so no phone rings.
        await directus.create(T.alerts, {
            source_id: row.source_id, source_ref: `${row.device_key}:test`, level: 'AMBER',
            title: 'TEST: emergency button test press', message: `Monthly test of the emergency button at ${row.place}. Nobody was alerted.`,
            place: row.place, status: 'CLEARED', started_at: iso(now), cleared_at: iso(now), dedupe_key,
        });
        log(`button ${row.device_key}: test press recorded`);
    }

    /**
     * One message from a button. Returns { code, body } for the HTTP reply. One at a time per button:
     * a retry that arrives while the first is still being saved must find its alert, not open another.
     */
    async function handle(key, body, now = Date.now()) {
        const problem = problemWith(body);
        if (problem) return { code: 400, body: { ok: false, reason: problem } };
        const before = busy.get(body.device);
        const mine = (async () => { if (before) await before.catch(() => {}); return handleOne(key, body, now); })();
        busy.set(body.device, mine);
        try { return await mine; } finally { if (busy.get(body.device) === mine) busy.delete(body.device); }
    }

    async function handleOne(key, body, now) {
        const row = (await directus.list(T.devices, { filter: { device_key: { _eq: body.device } }, limit: 1 }))[0];
        // Same answer for an unknown button and a wrong key.
        if (!row || !key || !row.key_hash || !sameText(sha256(key), String(row.key_hash).toLowerCase())) {
            return { code: 401, body: { ok: false, reason: 'unknown button or wrong key' } };
        }
        if (row.enabled === false) return { code: 403, body: { ok: false, reason: 'button disabled' } };
        const box = boxOf(body);
        if (box) boxes.set(row.device_key, box); else boxes.delete(row.device_key);
        const fw = String(body.fw || '').slice(0, 32);
        if (/-BENCH$/i.test(fw) && !allowBench) return { code: 403, body: { ok: false, reason: 'bench firmware refused' } };

        // The alarm comes first. Nothing else may fail or delay a press: its bookkeeping errors are only logged.
        const reply = { ok: true };
        if (body.type === 'press') {
            reply.alertId = await press(row, body.event, now, body.held_at_boot === true);
            try { await bookkeeping(row, body, box, fw, now); } catch (e) { log(`button ${row.device_key}: press handled, but its status was not saved (${e.message})`); }
        } else {
            await bookkeeping(row, body, box, fw, now);
        }
        return { code: 200, body: reply };
    }

    /** Status, health and warnings after a message. Safe to repeat. */
    async function bookkeeping(row, body, box, fw, now) {
        // Checked on every message, not only when the status says OFFLINE: a warning left open by a failed
        // save would otherwise hide the next outage. The box warning stays until every button on it is back.
        await clear(row.source_id, `${row.device_key}:offline`, now, { why: `button ${row.device_key} is back online` });
        if (box && (await openAlerts(row.source_id, `${box[0]}:box-offline`)).length
            && !(await boxRows(box, row.source_id)).some(r => r.id !== row.id && r.status === 'OFFLINE')) {
            await clear(row.source_id, `${box[0]}:box-offline`, now, { why: `all buttons on the board of ${row.device_key} are back online` });
        }

        const patch = { last_seen_at: iso(now), status: body.contact === 'FAULT' ? 'FAULT' : 'ONLINE' };
        if (fw) patch.firmware_version = fw;
        const up = Number(body.uptime_s);
        if (Number.isFinite(up) && up >= 0) patch.last_boot_at = iso(now - up * 1000);
        if (body.type === 'press') patch.last_press_at = iso(now);
        if (body.type === 'test') patch.last_test_at = iso(now);
        // Health for the app's "Freezer button" card. If Moe hasn't added these columns yet, the
        // check-in must still count: retry without them (logged once), never fail the button.
        const health = healthOf(body);
        if (Object.keys(health).length && healthColumns !== false) {
            try {
                await directus.update(T.devices, row.id, Object.assign({}, patch, health));
                healthColumns = true;
            } catch (e) {
                if (!/HTTP (400|403)\b/.test(e.message)) throw e; // Directus down etc.: same as before
                if (healthColumns !== false) log(`button health not stored (${e.message}); check-ins still recorded`);
                healthColumns = false;
                await directus.update(T.devices, row.id, patch);
            }
        } else {
            await directus.update(T.devices, row.id, patch);
        }
        if (row.status !== patch.status) log(`button ${row.device_key} is ${patch.status} (firmware ${fw || '?'})`);

        if (body.type === 'test') await testPress(row, body.event, now);
        if (body.contact === 'FAULT') {
            await problemAlert(row, 'fault', 'Emergency button fault: check its cable',
                `The emergency button at ${row.place} reports a broken or shorted cable, so a press may not get through. Check it now.`, now);
        }
        // Its alarm was cleared but it still reads pressed. (Firmware 0.3.0+ never sends a PRESSED check-in before the press itself.)
        if (body.type === 'checkin' && body.contact === 'PRESSED'
            && !(await openAlerts(row.source_id, row.device_key)).some(a => a.level === 'CRITICAL')) {
            await problemAlert(row, 'stuck', settings.stuckTitle,
                `Still reads as pressed. Check on the person first, then the button and its wire at ${row.place}. A new press won't ring phones until it's fixed.`, now);
        }
        if (body.on_battery === true && box) {
            await boxAlert(box, await boxRows(box, row.source_id), 'battery', 'Emergency buttons on battery: check their power',
                'The box for the emergency buttons at {places} lost mains power and is running on its battery. The buttons still work, but stop when the battery runs out. Check its plug and power supply.', now);
        } else if (body.on_battery === true) {
            await problemAlert(row, 'battery', 'Emergency button on battery: check its power',
                `The emergency button at ${row.place} lost mains power and is running on its battery. It still works, but stops when the battery runs out. Check its plug and power supply.`, now);
        } else if (body.on_battery === false) {
            await clear(row.source_id, `${row.device_key}:battery`, now, { why: `button ${row.device_key} back on mains` });
            if (box) await clear(row.source_id, `${box[0]}:box-battery`, now, { why: `the board of ${row.device_key} is back on mains` });
        }
        if (body.contact === 'NORMAL') {
            await clear(row.source_id, `${row.device_key}:fault`, now, { why: `button ${row.device_key} cable OK again` });
            await clear(row.source_id, `${row.device_key}:stuck`, now, { why: `button ${row.device_key} back to normal` });
            // Someone responded (acknowledged) and the button is reset: the episode is over.
            await clear(row.source_id, row.device_key, now, { onlyAcknowledged: true, why: `button ${row.device_key} reset after the response` });
        }
    }

    /**
     * Buttons that stopped checking in. Never-seen buttons (just registered) are left alone.
     * watchingSince: when the server last started (or woke up, or got Directus back). Silence before
     * that was the server's, not the button's.
     */
    async function sweepOffline(now = Date.now(), { watchingSince = 0 } = {}) {
        let n = 0;
        const silentMs = (r) => now - Math.max(parseUtc(r.last_seen_at), watchingSince);
        const all = await directus.list(T.devices, { filter: { enabled: { _eq: true } } });
        const handled = new Set();
        for (const row of all) {
            if (!row.last_seen_at || row.status === 'OFFLINE' || handled.has(row.id)) continue;
            const limitMs = (Number(row.offline_after_seconds) || 180) * 1000;
            if (silentMs(row) <= limitMs) continue;

            // Whole board silent? Its buttons check in every 60 s, up to 60 s apart, so when the first one
            // hits its limit the others have missed a check-in too (over BOX_QUIET_MS) if the board is down.
            const ids = boxes.get(row.device_key);
            const box = ids ? ids.map(k => all.find(r => r.device_key === k)).filter(r => r && r.source_id === row.source_id) : [];
            if (box.length > 1 && box.every(r => r.last_seen_at && silentMs(r) > Math.min(BOX_QUIET_MS, limitMs))) {
                for (const r of box) handled.add(r.id);
                log(`buttons ${box.map(r => r.device_key).join(', ')} offline (same board, no check-in)`);
                await boxAlert(ids, box, 'offline', 'Emergency buttons offline: a press may not get through',
                    "The emergency buttons at {places} stopped checking in. They share one box, so Siren won't hear a press in any of these rooms. Check the box's power and Wi-Fi now.", now);
                // Status last: if the warning couldn't be saved, the next sweep tries again.
                for (const r of box) if (r.status !== 'OFFLINE') { await directus.update(T.devices, r.id, { status: 'OFFLINE' }); n++; }
                continue;
            }
            log(`button ${row.device_key} offline (no check-in for ${Math.round(limitMs / 1000)} s)`);
            await problemAlert(row, 'offline', 'Emergency button offline: a press may not get through',
                `The emergency button at ${row.place} stopped checking in. Its buzzer still works locally, but Siren won't hear a press. Check its power and Wi-Fi.`, now);
            await directus.update(T.devices, row.id, { status: 'OFFLINE' });
            n++;
        }
        return n;
    }

    return { handle, sweepOffline };
}

module.exports = { create, problemWith, sha256, healthOf, boxOf };
