'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('path');
const F = require(path.join(__dirname, '..', '..', '..', 'Agents', 'Tools', 'test-fakes'));
const { fakeDirectus } = require('./fake-directus');
const { client } = require('../src/directus');
const roommap = require('../src/roommap');
const { layoutSettings } = require('../src/config');
const { start } = require('../src/server');

const P = 'acme_siren_'; // made-up company (siren-company.example.json)
const T0 = Date.parse('2026-12-15T08:00:00Z');
const MIN = 60_000;
const LAYOUT = layoutSettings([
    { id: 'R1', kind: 'Chiller', button: 'test-btn-1', probe: 'TEST-P1', keeps: '0 to 5 °C', doors: ['right'], buttonWall: 'right' },
    { hall: true, doors: ['right', 'bottom'] },
    { id: 'R2', kind: 'Freezer', button: 'test-btn-2', probe: 'TEST-P2', keeps: 'below -15 °C', buttonWall: 'left' },
    { id: 'R3', kind: 'Freezer', button: 'test-btn-3', doors: ['bottom'] },
]);

async function setup(t, devices = new Map()) {
    const fd = await fakeDirectus();
    const guard = F.installNetGuard({ map: {} });
    t.after(async () => { guard.restore(); await fd.close(); });
    const src = fd.seed(P + 'sources', { source_key: 'alarm-button', name: 'Alarm button', kind: 'button', enabled: true });
    const ana = fd.seed(P + 'people', { display_name: 'TEST Ana', active: true });
    const btn = (key, over = {}) => fd.seed(P + 'source_devices', Object.assign({
        source_id: src.id, device_key: key, place: 'TEST room', status: 'ONLINE', enabled: true, last_seen_at: '2026-12-15T07:59:00',
    }, over));
    btn('test-btn-1');
    btn('test-btn-2');
    btn('test-btn-3', { status: 'OFFLINE', last_seen_at: '2026-12-15T07:40:00' });
    const directus = client({ url: fd.url, token: 'test-server-token' });
    const map = roommap.create({ directus, tablePrefix: P, layout: LAYOUT, fetchDevices: async () => devices, cacheMs: 0 });
    return { fd, src, ana, map };
}

test('layout settings: checked, doors and walls limited, rooms unique', () => {
    assert.equal(LAYOUT.length, 4);
    assert.deepEqual(LAYOUT[1], { hall: true, label: 'Hallway', doors: ['right', 'bottom'] });
    assert.equal(LAYOUT[3].buttonWall, 'bottom');
    assert.deepEqual(layoutSettings(undefined), []);
    assert.throws(() => layoutSettings([{ id: 'R1', doors: ['top'] }]), /doors/);
    assert.throws(() => layoutSettings([{ id: 'R1' }, { id: 'R1' }]), /twice/);
    assert.throws(() => layoutSettings([{ id: '<b>' }]), /id/);
    assert.throws(() => layoutSettings([{ id: 'R1', button: 'a b' }]), /button/);
    assert.throws(() => layoutSettings([{ id: 'R1', buttonWall: 'top' }]), /buttonWall/);
});

test('readings (iot-temp latest): probe1 by default, never the air temperature instead; invalid = no reading', () => {
    assert.equal(roommap.readingOf({ probe1: -18.64, temperature: 24 }), -18.64);
    assert.equal(roommap.readingOf({ probe1: null, temperature: 24 }), null, 'no fallback to the device air');
    assert.equal(roommap.readingOf({ probe1: 3.2, temperature: 24 }, 'temperature'), 24);
    assert.equal(roommap.readingOf({ probe1: -18, metrics: { probe1Temp: { value: -18, invalid: true } } }), null);
    assert.equal(roommap.readingOf({ probe1: -18, metrics: { probe1Temp: { value: -18, invalid: false } } }), -18);
    assert.equal(roommap.readingOf({ temperature: 24, metrics: { internalTemp: { value: 24, invalid: true } } }, 'temperature'), null);
    assert.equal(roommap.readingOf(undefined), null);
    assert.equal(roommap.readingOf(-18.64), null, 'latest is always an object');
    assert.throws(() => layoutSettings([{ id: 'R1', sensor: 'humidity' }]), /sensor/);
    const room = { probe: 'P' };
    const dev = (lastSeen, latest = { probe1: -18.64 }) => new Map([['P', { id: 'P', latest, lastSeen }]]);
    assert.deepEqual(roommap.tempOf(room, dev('2026-12-15T07:58:00Z'), T0, 15 * MIN), { state: 'ok', value: -18.6, at: '2026-12-15T07:58:00.000Z' });
    assert.deepEqual(roommap.tempOf(room, dev('2026-12-15T07:30:00Z'), T0, 15 * MIN), { state: 'stale', at: '2026-12-15T07:30:00.000Z' });
    assert.equal(roommap.tempOf(room, dev(Math.floor((T0 - MIN) / 1000)), T0, 15 * MIN).state, 'ok'); // epoch seconds
    assert.equal(roommap.tempOf(room, dev(null), T0, 15 * MIN).state, 'stale');
    assert.equal(roommap.tempOf(room, null, T0, 15 * MIN).state, 'unknown');
    assert.equal(roommap.tempOf({ probe: 'other' }, dev('2026-12-15T07:58:00Z'), T0, 15 * MIN).state, 'missing');
    assert.equal(roommap.tempOf({ probe: null }, dev(null), T0, 15 * MIN), null);
});

test('room states: alarm, then acknowledged with who is going; offline; fault; hallways pass through', async (t) => {
    const devices = new Map([['TEST-P1', { id: 'TEST-P1', latest: { probe1: 3.2, temperature: 21 }, lastSeen: new Date(Date.now()).toISOString() }]]);
    const { fd, src, ana, map } = await setup(t, devices);
    let s = await map.snapshot();
    assert.equal(s.ok, true);
    assert.equal(s.temps, 'ok');
    assert.deepEqual(s.cells.map(c => c.hall ? 'hall' : c.button.state), ['ok', 'hall', 'ok', 'offline']);
    assert.equal(s.cells[0].temp.value, 3.2);
    assert.equal(s.cells[2].temp.state, 'missing');
    assert.equal(s.cells[3].temp, null);

    const alert = fd.seed(P + 'alerts', { source_id: src.id, source_ref: 'test-btn-2', level: 'CRITICAL', status: 'OPEN', started_at: '2026-12-15T08:00:00' });
    // Another source's alert with the same ref must not colour the room.
    fd.seed(P + 'alerts', { source_id: 'other', source_ref: 'test-btn-1', level: 'CRITICAL', status: 'OPEN', started_at: '2026-12-15T08:00:00' });
    s = await map.snapshot();
    assert.equal(s.cells[2].button.state, 'alarm');
    assert.equal(s.cells[2].button.pressedAt, '2026-12-15T08:00:00');
    assert.equal(s.cells[0].button.state, 'ok');

    alert.status = 'ACKNOWLEDGED';
    alert.acknowledged_at = '2026-12-15T08:01:00';
    fd.seed(P + 'acknowledgements', { alert_id: alert.id, person_id: 'nobody', result: 'REJECTED', acknowledged_at: '2026-12-15T08:00:30' });
    fd.seed(P + 'acknowledgements', { alert_id: alert.id, person_id: ana.id, result: 'ACCEPTED', acknowledged_at: '2026-12-15T08:01:00' });
    s = await map.snapshot();
    assert.equal(s.cells[2].button.state, 'acked');
    assert.equal(s.cells[2].button.ackedBy, 'TEST Ana');

    alert.status = 'CLEARED';
    fd.seed(P + 'alerts', { source_id: src.id, source_ref: 'test-btn-1:fault', level: 'AMBER', status: 'OPEN', started_at: '2026-12-15T07:50:00' });
    s = await map.snapshot();
    assert.equal(s.cells[2].button.state, 'ok');
    assert.equal(s.cells[0].button.state, 'fault');
    assert.equal(s.cells[0].button.since, '2026-12-15T07:50:00');
    assert.ok(!fd.calls.some(c => c.method !== 'GET'), 'the room map never writes');
});

test('a button id Siren does not know shows as not found; iot-temp down still gives button states', async (t) => {
    const fd = await fakeDirectus();
    const guard = F.installNetGuard({ map: {} });
    t.after(async () => { guard.restore(); await fd.close(); });
    const directus = client({ url: fd.url, token: 'test-server-token' });
    const logs = [];
    const map = roommap.create({
        directus, tablePrefix: P, layout: LAYOUT, cacheMs: 0, log: (m) => logs.push(m),
        fetchDevices: async () => { throw new Error('iot-temp /api/devices -> HTTP 503'); },
    });
    const s = await map.snapshot();
    assert.equal(s.temps, 'unavailable');
    assert.equal(s.cells[0].button.state, 'unknown');
    assert.equal(s.cells[0].temp.state, 'unknown');
    await map.snapshot();
    assert.equal(logs.filter(m => m.includes('no iot-temp readings')).length, 1, 'logged once, not every poll');
});

test('snapshots are shared between screens for cacheMs', async (t) => {
    const { fd } = await setup(t);
    const directus = client({ url: fd.url, token: 'test-server-token' });
    const map = roommap.create({ directus, tablePrefix: P, layout: LAYOUT, cacheMs: 4000 });
    const before = fd.calls.length;
    await Promise.all([map.snapshot(T0), map.snapshot(T0), map.snapshot(T0 + 1000)]);
    const one = fd.calls.length - before;
    await map.snapshot(T0 + 5000);
    assert.equal(fd.calls.length - before, one * 2);
});

test('GET /map: off without MAP_KEY; with it the page is public but its data needs the key', async (t) => {
    const fd = await fakeDirectus();
    const guard = F.installNetGuard({ map: {} });
    const base = { tablePrefix: P, port: 0, host: '127.0.0.1', directusUrl: fd.url, directusToken: 'test-server-token', ingestKey: 'test-ingest-key', sourceName: 'iot-temp', tickMs: 0, layout: LAYOUT, mapTitle: 'TEST rooms' };
    const off = await start(base, { log: () => {}, fetchActive: null, fetchDevices: null });
    const on = await start(Object.assign({}, base, { mapKey: 'TEST-map-key' }), { log: () => {}, fetchActive: null, fetchDevices: null });
    t.after(async () => { await off.close(); await on.close(); guard.restore(); await fd.close(); });

    assert.equal((await fetch(`http://127.0.0.1:${off.port}/map`)).status, 404);
    assert.equal((await fetch(`http://127.0.0.1:${off.port}/map/state?key=x`)).status, 404);

    const page = await fetch(`http://127.0.0.1:${on.port}/map`);
    assert.equal(page.status, 200);
    assert.match(page.headers.get('content-security-policy'), /default-src 'none'/);
    assert.match(await page.text(), /\/map\/map\.js/);
    assert.equal((await fetch(`http://127.0.0.1:${on.port}/map/map.js`)).status, 200);
    assert.equal((await fetch(`http://127.0.0.1:${on.port}/map/../package.json`)).status, 404);
    assert.equal((await fetch(`http://127.0.0.1:${on.port}/map/state`)).status, 401);
    assert.equal((await fetch(`http://127.0.0.1:${on.port}/map/state?key=wrong`)).status, 401);
    const res = await fetch(`http://127.0.0.1:${on.port}/map/state?key=TEST-map-key`);
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('cache-control'), 'no-store');
    const s = await res.json();
    assert.equal(s.title, 'TEST rooms');
    assert.equal(s.temps, 'off');
    assert.equal(s.cells.length, 4);
});

test('battery: percent curve; on-battery room state with health for the app card', async (t) => {
    assert.equal(roommap.batteryPercent(null), null);
    assert.equal(roommap.batteryPercent(4200), 100);
    assert.equal(roommap.batteryPercent(2900), 0);
    assert.equal(roommap.batteryPercent(3820), 62);
    const { fd, src, map } = await setup(t);
    const row = fd.table(P + 'source_devices').find(r => r.device_key === 'test-btn-1');
    Object.assign(row, { rssi: -63, battery_mv: 3820, on_battery: true, firmware_version: '0.2.2', key_hash: 'secret' });
    fd.seed(P + 'alerts', { source_id: src.id, source_ref: 'test-btn-1:battery', level: 'AMBER', status: 'OPEN', started_at: '2026-12-15T07:55:00' });
    const s = await map.snapshot();
    const b = s.cells[0].button;
    assert.equal(b.state, 'battery');
    assert.equal(b.batterySince, '2026-12-15T07:55:00');
    assert.equal(b.rssi, -63);
    assert.equal(b.batteryPct, 62);
    assert.equal(b.firmware, '0.2.2');
    assert.ok(!JSON.stringify(s).includes('secret'), 'key_hash never leaves the server');
});

test('GET /app/rooms: only for a Siren phone token', async (t) => {
    const fd = await fakeDirectus();
    const guard = F.installNetGuard({ map: {} });
    let checks = 0;
    const srv = await start({ tablePrefix: P, port: 0, host: '127.0.0.1', directusUrl: fd.url, directusToken: 'test-server-token', ingestKey: 'k', sourceName: 'iot-temp', tickMs: 0, layout: LAYOUT, mapTitle: 'TEST rooms' },
        { log: () => {}, fetchActive: null, fetchDevices: null, phoneCheck: async (tok) => { checks++; return tok === 'TEST-phone-token' ? 'dev-1' : null; } });
    t.after(async () => { await srv.close(); guard.restore(); await fd.close(); });
    const get = (tok) => fetch(`http://127.0.0.1:${srv.port}/app/rooms`, { headers: tok ? { Authorization: 'Bearer ' + tok } : {} });
    assert.equal((await get()).status, 401);
    assert.equal((await get('wrong')).status, 401);
    const ok = await get('TEST-phone-token');
    assert.equal(ok.status, 200);
    assert.equal((await ok.json()).cells.length, 4);
    await get('TEST-phone-token');
    assert.equal(checks, 2, 'a good token is checked once per minute, not per request');
});

test('stuck button shows as needs checking; a box battery warning shows on its rooms', async (t) => {
    const { fd, src, map } = await setup(t);
    const row = fd.table(P + 'source_devices').find(r => r.device_key === 'test-btn-1');
    Object.assign(row, { on_battery: true });
    fd.seed(P + 'alerts', { source_id: src.id, source_ref: 'test-btn-1:box-battery', level: 'AMBER', status: 'OPEN', started_at: '2026-12-15T07:50:00' });
    assert.equal((await map.snapshot(1e12)).cells[0].button.state, 'battery');
    fd.seed(P + 'alerts', { source_id: src.id, source_ref: 'test-btn-1:stuck', level: 'AMBER', status: 'OPEN', started_at: '2026-12-15T07:55:00' });
    const b = (await map.snapshot(1e12 + 60_000)).cells[0].button;
    assert.equal(b.state, 'fault');
    assert.equal(b.stuck, true);
    assert.equal(b.since, '2026-12-15T07:55:00');
});

test('a board warning named after a button that is not on the map still shows', async (t) => {
    const { fd, src, map } = await setup(t, null);
    fd.table(P + 'source_devices').find(r => r.device_key === 'test-btn-1').on_battery = true;
    fd.seed(P + 'alerts', { source_id: src.id, source_ref: 'not-on-map:box-battery', level: 'AMBER', status: 'OPEN', started_at: '2026-12-15T07:50:00' });
    const s = await map.snapshot();
    assert.equal(s.cells[0].button.state, 'battery');
});
