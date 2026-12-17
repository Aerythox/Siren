'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const https = require('https');
const { execFileSync } = require('child_process');
const F = require(path.join(__dirname, '..', '..', '..', 'Agents', 'Tools', 'test-fakes'));
const { fakeDirectus } = require('./fake-directus');
const { client } = require('../src/directus');
const siren = require('../src/siren');
const buttons = require('../src/buttons');
const { buttonSettings } = require('../src/config');
const { start } = require('../src/server');

const P = 'acme_siren_'; // made-up company (siren-company.example.json)
const T0 = Date.parse('2026-12-15T08:00:00Z');
const KEY = 'TEST-button-key-0123456789';
const MIN = 60_000;

async function setup(t, { allowBench = false, settings } = {}) {
    const fd = await fakeDirectus();
    let now = T0;
    fd.now = () => now;
    const guard = F.installNetGuard({ map: {} });
    t.after(async () => { guard.restore(); await fd.close(); });
    const src = fd.seed(P + 'sources', { source_key: 'alarm-button', name: 'Alarm button', kind: 'button', enabled: true });
    const ana = fd.seed(P + 'people', { display_name: 'Ana', active: true });
    fd.seed(P + 'devices', { person_id: ana.id, directus_user: 'user-ana' });
    fd.seed(P + 'routes', { source_id: src.id, level: 'CRITICAL', person_id: ana.id, channels: ['ALARM'], step: 1, delay_minutes: 5 });
    fd.seed(P + 'routes', { source_id: src.id, level: 'AMBER', person_id: ana.id, channels: ['PUSH'], step: 1, delay_minutes: 0 });
    const btn = fd.seed(P + 'source_devices', {
        source_id: src.id, device_key: 'test-btn-1', place: 'TEST cold room', key_hash: buttons.sha256(KEY),
        offline_after_seconds: 180, status: 'OFFLINE', enabled: true, last_seen_at: null,
    });
    const directus = client({ url: fd.url, token: 'test-server-token' });
    const core = siren.create({ directus, tablePrefix: P, log: () => {} });
    const b = buttons.create({ directus, tablePrefix: P, core, allowBench, settings: settings || buttonSettings() });
    const msg = (over = {}) => Object.assign({ device: 'test-btn-1', type: 'checkin', event: '1-1', contact: 'NORMAL', fw: '0.1.1', uptime_s: 60 }, over);
    return { fd, b, btn, src, msg, setNow: (n) => { now = n; } };
}

const alerts = (fd) => fd.table(P + 'alerts');
const deliveries = (fd) => fd.table(P + 'deliveries');

test('checks messages before anything else', () => {
    assert.equal(buttons.problemWith({ device: 'test-btn-1', type: 'press', event: '3-7', contact: 'PRESSED' }), null);
    assert.equal(buttons.problemWith({ device: 'x', type: 'press', event: '3-7', contact: 'PRESSED' }), 'bad device');
    assert.equal(buttons.problemWith({ device: 'test-btn-1', type: 'reboot', event: '3-7', contact: 'PRESSED' }), 'bad type');
    assert.equal(buttons.problemWith({ device: 'test-btn-1', type: 'press', event: 'abc', contact: 'PRESSED' }), 'bad event');
    assert.equal(buttons.problemWith({ device: 'test-btn-1', type: 'press', event: '3-7', contact: 'MAYBE' }), 'bad contact');
    assert.equal(buttons.problemWith([]), 'bad body');
});

test('only a registered, enabled button with the right key gets in; bench firmware is refused', async (t) => {
    const { fd, b, btn, msg } = await setup(t);
    const wrong = await b.handle('wrong-key', msg(), T0);
    const unknown = await b.handle(KEY, msg({ device: 'nobody-here' }), T0);
    assert.equal(wrong.code, 401);
    assert.deepEqual(unknown, wrong); // same answer: doesn't tell which buttons exist
    assert.equal((await b.handle(KEY, msg({ fw: '0.1.1-BENCH' }), T0)).code, 403);
    btn.enabled = false;
    assert.equal((await b.handle(KEY, msg(), T0)).code, 403);
    assert.equal(alerts(fd).length, 0);
});

test('a press opens one CRITICAL alert and rings once; retries and repeat presses never re-ring', async (t) => {
    const { fd, b, btn, msg } = await setup(t);
    const r = await b.handle(KEY, msg({ type: 'press', event: '4-1', contact: 'PRESSED', uptime_s: 120 }), T0);
    assert.equal(r.code, 200);
    const [a] = alerts(fd);
    assert.equal(r.body.alertId, a.id);
    assert.equal(a.level, 'CRITICAL');
    assert.equal(a.status, 'OPEN');
    assert.equal(a.source_ref, 'test-btn-1');
    assert.equal(a.title, 'Emergency button pressed');
    assert.match(a.message, /at TEST cold room was pressed/);
    assert.equal(deliveries(fd).length, 1);
    assert.equal(deliveries(fd)[0].channel, 'ALARM');
    assert.equal(btn.status, 'ONLINE');
    assert.equal(btn.last_boot_at, new Date(T0 - 120_000).toISOString());
    assert.equal(btn.last_press_at, new Date(T0).toISOString());

    assert.equal((await b.handle(KEY, msg({ type: 'press', event: '4-1', contact: 'PRESSED' }), T0 + 5000)).body.alertId, a.id);
    assert.equal((await b.handle(KEY, msg({ type: 'press', event: '4-2', contact: 'PRESSED' }), T0 + 9000)).body.alertId, a.id);
    assert.equal(alerts(fd).length, 1);
    assert.equal(deliveries(fd).length, 1);
});

test('the press wording comes from the company settings', async (t) => {
    const settings = buttonSettings({ sourceKey: 'freezer-button', pressTitle: 'TEST someone may be trapped', pressMessage: 'Check {place} now ({place}).' });
    const { fd, b, msg } = await setup(t, { settings });
    await b.handle(KEY, msg({ type: 'press', event: '1-2', contact: 'PRESSED' }), T0);
    assert.equal(alerts(fd)[0].title, 'TEST someone may be trapped');
    assert.equal(alerts(fd)[0].message, 'Check TEST cold room now (TEST cold room).');
    assert.throws(() => buttonSettings({ sourceKey: 'Bad Key' }));
});

test('released button: the alarm stays open until someone acknowledges, then clears', async (t) => {
    const { fd, b, msg } = await setup(t);
    await b.handle(KEY, msg({ type: 'press', event: '1-2', contact: 'PRESSED' }), T0);
    await b.handle(KEY, msg({ event: '1-3', contact: 'NORMAL' }), T0 + MIN);
    assert.equal(alerts(fd)[0].status, 'OPEN'); // nobody has responded yet
    alerts(fd)[0].status = 'ACKNOWLEDGED';
    await b.handle(KEY, msg({ event: '1-4', contact: 'NORMAL' }), T0 + 2 * MIN);
    assert.equal(alerts(fd)[0].status, 'CLEARED');
    // A new press after that is a new alarm.
    await b.handle(KEY, msg({ type: 'press', event: '1-5', contact: 'PRESSED' }), T0 + 3 * MIN);
    assert.equal(alerts(fd).filter(a => a.level === 'CRITICAL').length, 2);
    assert.equal(deliveries(fd).length, 2);
});

test('a TEST press is recorded but alerts nobody', async (t) => {
    const { fd, b, btn, msg } = await setup(t);
    await b.handle(KEY, msg({ type: 'test', event: '1-6' }), T0);
    await b.handle(KEY, msg({ type: 'test', event: '1-6' }), T0 + 5000);
    assert.equal(alerts(fd).length, 1);
    assert.equal(alerts(fd)[0].status, 'CLEARED');
    assert.match(alerts(fd)[0].title, /^TEST/);
    assert.equal(deliveries(fd).length, 0);
    assert.equal(btn.last_test_at, new Date(T0 + 5000).toISOString());
});

test('a cut cable raises one AMBER fault, cleared when the cable is fixed', async (t) => {
    const { fd, b, btn, msg } = await setup(t);
    await b.handle(KEY, msg({ event: '1-7', contact: 'FAULT' }), T0);
    await b.handle(KEY, msg({ event: '1-8', contact: 'FAULT' }), T0 + MIN);
    assert.equal(btn.status, 'FAULT');
    const faults = alerts(fd).filter(a => a.source_ref === 'test-btn-1:fault');
    assert.equal(faults.length, 1);
    assert.equal(faults[0].level, 'AMBER');
    assert.equal(deliveries(fd)[0].channel, 'PUSH');
    await b.handle(KEY, msg({ event: '1-9', contact: 'NORMAL' }), T0 + 2 * MIN);
    assert.equal(faults[0].status, 'CLEARED');
    assert.equal(btn.status, 'ONLINE');
});

test('a button that stops checking in goes OFFLINE with one AMBER alert, cleared when it is back', async (t) => {
    const { fd, b, btn, msg } = await setup(t);
    assert.equal(await b.sweepOffline(T0 + 60 * MIN), 0); // never seen yet: left alone
    await b.handle(KEY, msg(), T0);
    assert.equal(await b.sweepOffline(T0 + 170_000), 0);
    assert.equal(await b.sweepOffline(T0 + 181_000), 1);
    assert.equal(await b.sweepOffline(T0 + 300_000), 0);
    assert.equal(btn.status, 'OFFLINE');
    const off = alerts(fd).filter(a => a.source_ref === 'test-btn-1:offline');
    assert.equal(off.length, 1);
    assert.equal(off[0].level, 'AMBER');
    await b.handle(KEY, msg({ event: '2-1' }), T0 + 400_000);
    assert.equal(btn.status, 'ONLINE');
    assert.equal(off[0].status, 'CLEARED');
});

test('HTTP: buttons must use HTTPS; with the certificate they get through', async (t) => {
    let openssl;
    for (const p of ['openssl', 'C:\\Program Files\\Git\\usr\\bin\\openssl.exe']) {
        try { execFileSync(p, ['version'], { stdio: 'ignore' }); openssl = p; break; } catch { /* next */ }
    }
    if (!openssl) return t.skip('openssl not available');
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'siren-tls-'));
    const crt = path.join(dir, 'b.crt'); const key = path.join(dir, 'b.key');
    execFileSync(openssl, ['req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-nodes',
        '-keyout', key, '-out', crt, '-days', '2', '-subj', '/CN=TEST'], { stdio: 'ignore' });

    const fd = await fakeDirectus();
    const guard = F.installNetGuard({ map: {} });
    const src = fd.seed(P + 'sources', { source_key: 'alarm-button', name: 'Alarm button', kind: 'button', enabled: true });
    fd.seed(P + 'source_devices', { source_id: src.id, device_key: 'test-btn-1', place: 'TEST cold room', key_hash: buttons.sha256(KEY), offline_after_seconds: 180, status: 'OFFLINE', enabled: true });
    const logs = [];
    const srv = await start(
        { tablePrefix: P, port: 0, httpsPort: 0, host: '127.0.0.1', directusUrl: fd.url, directusToken: 'test-server-token', ingestKey: 'test-ingest-key', sourceName: 'iot-temp', tickMs: 0, tlsCert: crt, tlsKey: key, allowBenchButtons: false, buttons: buttonSettings() },
        { log: (m) => logs.push(m), fetchActive: null },
    );
    t.after(async () => { await srv.close(); guard.restore(); await fd.close(); fs.rmSync(dir, { recursive: true, force: true }); });
    const body = JSON.stringify({ device: 'test-btn-1', type: 'checkin', event: '1-1', contact: 'NORMAL', fw: '0.1.1', uptime_s: 5 });

    const plain = await fetch(`http://127.0.0.1:${srv.port}/ingest/button`, { method: 'POST', headers: { Authorization: 'Bearer ' + KEY }, body });
    assert.equal(plain.status, 403);

    const viaTls = (auth) => new Promise((resolve, reject) => {
        const req = https.request({ host: '127.0.0.1', port: srv.httpsPort, path: '/ingest/button', method: 'POST', ca: fs.readFileSync(crt), checkServerIdentity: () => undefined, headers: { Authorization: 'Bearer ' + auth, 'Content-Type': 'application/json' } }, (res) => {
            let raw = ''; res.on('data', c => { raw += c; }); res.on('end', () => resolve({ status: res.statusCode, body: JSON.parse(raw) }));
        });
        req.on('error', reject);
        req.end(body);
    });
    assert.equal((await viaTls('wrong')).status, 401);
    const ok = await viaTls(KEY);
    assert.equal(ok.status, 200);
    assert.equal(fd.table(P + 'source_devices')[0].status, 'ONLINE');
    assert.ok(logs.some(l => /fingerprint \(SHA-256\): ([0-9A-F]{2}:){31}[0-9A-F]{2}/.test(l)));
    assert.ok(!logs.some(l => l.includes(KEY)));
    assert.deepEqual(guard.blocked, []);
});

test('check-in health: rssi and battery_mv stored; missing columns never fail the check-in', async (t) => {
    assert.deepEqual(buttons.healthOf({ rssi: -61, battery_mv: 3920 }), { rssi: -61, battery_mv: 3920 });
    assert.deepEqual(buttons.healthOf({ rssi: 5, battery_mv: null, on_battery: null }), { battery_mv: null, on_battery: null }); // not measured: the old value must go
    assert.deepEqual(buttons.healthOf({ rssi: '-70', battery_mv: -1 }), { rssi: -70 });
    const { fd, b, btn, msg } = await setup(t);
    assert.equal((await b.handle(KEY, msg({ rssi: -61, battery_mv: 3920 }))).code, 200);
    assert.equal(btn.rssi, -61);
    assert.equal(btn.battery_mv, 3920);

    // Directus without the columns (400 on unknown fields): retried without them, logged once.
    const logs = [];
    const directus = client({ url: fd.url, token: 'test-server-token' });
    const strict = Object.assign({}, directus, {
        update: async (c, id, patch) => {
            if ('rssi' in patch || 'battery_mv' in patch) throw new Error(`Directus PATCH /items/${c} -> HTTP 400: field does not exist`);
            return directus.update(c, id, patch);
        },
    });
    const core = siren.create({ directus: strict, tablePrefix: P, log: () => {} });
    const b2 = buttons.create({ directus: strict, tablePrefix: P, core, log: (m) => logs.push(m) });
    delete btn.rssi;
    assert.equal((await b2.handle(KEY, msg({ event: '1-2', rssi: -50 }))).code, 200);
    assert.equal((await b2.handle(KEY, msg({ event: '1-3', rssi: -50 }))).code, 200);
    assert.equal(btn.rssi, undefined);
    assert.equal(logs.filter(m => m.includes('health not stored')).length, 1);
});

test('on battery: AMBER once while on battery, cleared when mains is back; on_battery stored', async (t) => {
    const { fd, b, btn, msg } = await setup(t);
    assert.equal((await b.handle(KEY, msg({ event: '2-1', on_battery: true, battery_mv: 3820 }))).code, 200);
    assert.equal((await b.handle(KEY, msg({ event: '2-2', on_battery: true, battery_mv: 3810 }))).code, 200);
    const amber = alerts(fd).filter(a => a.source_ref === 'test-btn-1:battery');
    assert.equal(amber.length, 1);
    assert.equal(amber[0].level, 'AMBER');
    assert.equal(amber[0].status, 'OPEN');
    assert.equal(btn.on_battery, true);
    await b.handle(KEY, msg({ event: '2-3', on_battery: false }));
    assert.equal(amber[0].status, 'CLEARED');
    assert.equal(btn.on_battery, false);
    await b.handle(KEY, msg({ event: '2-4', on_battery: null })); // no mains sense wired: nothing raised
    assert.equal(alerts(fd).filter(a => a.source_ref === 'test-btn-1:battery').length, 1);
});

/** Three buttons on one board (one ESP32 for R1, R2, R3), all checked in, 20 s apart. */
async function boxSetup(t) {
    const s = await setup(t);
    const ids = ['test-btn-1', 'test-btn-2', 'test-btn-3'];
    s.btn.place = 'R1';
    const rows = [s.btn, ...[2, 3].map(i => s.fd.seed(P + 'source_devices', {
        source_id: s.src.id, device_key: ids[i - 1], place: `R${i}`, key_hash: buttons.sha256(KEY + i),
        offline_after_seconds: 180, status: 'OFFLINE', enabled: true, last_seen_at: null,
    }))];
    let seq = 0;
    const send = (i, now, over = {}) => s.b.handle(i === 1 ? KEY : KEY + i, s.msg(Object.assign({ device: ids[i - 1], event: `9-${++seq}`, box: ids }, over)), now);
    const all = async (now, over) => { for (const i of [1, 2, 3]) assert.equal((await send(i, now + (i - 1) * 20_000, over)).code, 200); };
    const open = (ref) => alerts(s.fd).filter(a => a.source_ref === ref && a.status === 'OPEN');
    return { ...s, rows, send, all, open };
}

test('one board, three buttons: a dead board raises one offline alert naming every room, cleared when all are back', async (t) => {
    const { fd, b, rows, send, all, open } = await boxSetup(t);
    await all(T0);
    assert.equal(await b.sweepOffline(T0 + 3 * MIN), 0);
    assert.equal(await b.sweepOffline(T0 + 3 * MIN + 5000), 3);
    await b.sweepOffline(T0 + 5 * MIN);
    assert.equal(alerts(fd).length, 1);
    const [a] = open('test-btn-1:box-offline');
    assert.equal(a.place, 'R1, R2, R3');
    assert.match(a.message, /at R1, R2 and R3 stopped/);
    assert.deepEqual(rows.map(r => r.status), ['OFFLINE', 'OFFLINE', 'OFFLINE']);
    await send(2, T0 + 6 * MIN);
    assert.equal(a.status, 'OPEN'); // R1 and R3 aren't back yet
    await send(1, T0 + 6 * MIN); await send(3, T0 + 6 * MIN);
    assert.equal(a.status, 'CLEARED');
});

test('one board, three buttons: one silent button is reported alone; a press and a cable fault name only their room', async (t) => {
    const { fd, b, send, all, open } = await boxSetup(t);
    await all(T0);
    for (const m of [1, 2, 3]) { await send(1, T0 + m * MIN); await send(3, T0 + m * MIN); }
    assert.equal(await b.sweepOffline(T0 + 3 * MIN + 30_000), 1);
    assert.equal(open('test-btn-2:offline')[0].place, 'R2');
    await send(3, T0 + 4 * MIN, { type: 'press', contact: 'PRESSED' });
    await send(1, T0 + 4 * MIN, { contact: 'FAULT' });
    assert.equal(open('test-btn-3')[0].level, 'CRITICAL');
    assert.equal(open('test-btn-3')[0].place, 'R3');
    assert.equal(open('test-btn-1:fault')[0].place, 'R1');
    assert.equal(alerts(fd).length, 3);
});

test('one board, three buttons: on battery is one AMBER for the box, also after a server restart', async (t) => {
    const { fd, all, open, rows, msg } = await boxSetup(t);
    await all(T0, { on_battery: true });
    const [a] = open('test-btn-1:box-battery');
    assert.equal(alerts(fd).length, 1);
    assert.equal(a.place, 'R1, R2, R3');
    const directus = client({ url: fd.url, token: 'test-server-token' });
    const fresh = buttons.create({ directus, tablePrefix: P, core: siren.create({ directus, tablePrefix: P, log: () => {} }) });
    const box = rows.map(r => r.device_key);
    await fresh.handle(KEY + 3, msg({ device: 'test-btn-3', event: '10-1', box, on_battery: true }), T0 + 5 * MIN);
    assert.equal(alerts(fd).length, 1);
    await fresh.handle(KEY + 3, msg({ device: 'test-btn-3', event: '10-2', box, on_battery: false }), T0 + 6 * MIN);
    assert.equal(a.status, 'CLEARED');
});

test('box list: only a sane list that includes the sender counts', () => {
    const d = { device: 'btn-1' };
    assert.deepEqual(buttons.boxOf({ ...d, box: ['btn-1', 'btn-2'] }), ['btn-1', 'btn-2']);
    for (const box of [undefined, 'btn-1', ['btn-1'], ['btn-2', 'btn-3'], ['btn-1', 'btn-1'], ['btn-1', { a: 1 }]]) assert.equal(buttons.boxOf({ ...d, box }), null);
});

test('stuck button: AMBER after its alarm is cleared, no re-ring on a restart, cleared on NORMAL; a real press rings', async (t) => {
    const { fd, b, msg } = await setup(t);
    const send = (m, over) => b.handle(KEY, msg(over), T0 + m * MIN);
    const stuck = () => alerts(fd).filter(a => a.source_ref === 'test-btn-1:stuck');
    const rings = () => deliveries(fd).filter(d => d.channel === 'ALARM').length;
    await send(0, { type: 'press', event: '1-1', contact: 'PRESSED' });
    await send(1, { event: '1-2', contact: 'PRESSED' });
    assert.equal(stuck().length, 0); // its alarm is still open
    alerts(fd)[0].status = 'CLEARED';
    await send(2, { event: '1-3', contact: 'PRESSED' });
    await send(3, { event: '1-4', contact: 'PRESSED' });
    assert.equal(stuck().length, 1);
    assert.equal(stuck()[0].level, 'AMBER');
    assert.equal(stuck()[0].title, 'Emergency button needs checking');

    const r = await send(4, { type: 'press', event: '2-1', contact: 'PRESSED', held_at_boot: true });
    assert.equal(r.body.alertId, stuck()[0].id);
    assert.equal(rings(), 1); // the restart rang nobody

    stuck()[0].status = 'CLEARED'; // cleared by hand while still pressed: comes back
    await send(5, { event: '2-2', contact: 'PRESSED' });
    assert.equal(stuck().filter(a => a.status === 'OPEN').length, 1);

    await send(6, { type: 'press', event: '2-3', contact: 'PRESSED' }); // released and pressed between check-ins
    assert.equal(rings(), 2);
    assert.equal(stuck().filter(a => a.status === 'OPEN').length, 0);

    alerts(fd).filter(a => a.level === 'CRITICAL').forEach(a => { a.status = 'CLEARED'; });
    await send(7, { event: '2-4', contact: 'PRESSED' });
    await send(8, { event: '2-5', contact: 'NORMAL' });
    assert.equal(stuck().filter(a => a.status === 'OPEN').length, 0);
    await send(9, { type: 'press', event: '3-1', contact: 'PRESSED', held_at_boot: true });
    assert.equal(rings(), 3); // held at start, but nothing known about it: ring, to be safe
});

// ---- review of 17 Dec: cases where a real press could ring nobody, or a warning could be wrong
const criticals = (fd) => alerts(fd).filter(a => a.level === 'CRITICAL');
const alarms = (fd) => deliveries(fd).filter(d => d.channel === 'ALARM').length;

test('a wiped or replaced board reuses old event numbers: its press still rings', async (t) => {
    const { fd, b, msg } = await setup(t);
    const press = (now) => b.handle(KEY, msg({ type: 'press', event: '1-1', contact: 'PRESSED' }), now);
    await press(T0);
    criticals(fd)[0].status = 'CLEARED';
    assert.equal((await press(T0 + 5000)).body.alertId, criticals(fd)[0].id); // a late retry of the same press
    assert.equal(alarms(fd), 1);
    const r = await press(T0 + 30 * 24 * 60 * MIN); // a month later, new board, same number
    assert.equal(criticals(fd).length, 2);
    assert.equal(r.body.alertId, criticals(fd)[1].id);
    assert.equal(alarms(fd), 2);
});

test('pressed again after someone acknowledged (the reset never got through): rings again', async (t) => {
    const { fd, b, msg } = await setup(t);
    await b.handle(KEY, msg({ type: 'press', event: '1-1', contact: 'PRESSED' }), T0);
    criticals(fd)[0].status = 'ACKNOWLEDGED';
    await b.handle(KEY, msg({ type: 'press', event: '2-1', contact: 'PRESSED', held_at_boot: true }), T0 + MIN);
    assert.equal(alarms(fd), 1); // only a restart while still held
    await b.handle(KEY, msg({ type: 'press', event: '2-2', contact: 'PRESSED' }), T0 + 20 * MIN);
    assert.equal(alarms(fd), 2);
    assert.deepEqual(criticals(fd).map(a => a.status), ['CLEARED', 'OPEN']);
});

test('a press rings even when the button status cannot be saved', async (t) => {
    const { fd, b, msg } = await setup(t);
    fd.failPatch = (c) => c === P + 'source_devices';
    const r = await b.handle(KEY, msg({ type: 'press', event: '1-1', contact: 'PRESSED' }), T0);
    assert.equal(r.code, 200);
    assert.equal(alarms(fd), 1);
});

test('silence while the server was off is not the button\'s: no false offline warning', async (t) => {
    const { fd, b, msg } = await setup(t);
    await b.handle(KEY, msg(), T0);
    const started = T0 + 600 * MIN;
    assert.equal(await b.sweepOffline(started + 5000, { watchingSince: started }), 0);
    assert.equal(await b.sweepOffline(started + 179_000, { watchingSince: started }), 0);
    assert.equal(await b.sweepOffline(started + 181_000, { watchingSince: started }), 1); // still silent: now it counts
    assert.equal(alerts(fd).length, 1);
});

test('an offline warning that could not be saved is raised at the next sweep', async (t) => {
    const { fd, b, btn, msg } = await setup(t);
    await b.handle(KEY, msg(), T0);
    fd.failNext = (c) => c === P + 'alerts';
    await assert.rejects(b.sweepOffline(T0 + 4 * MIN));
    assert.notEqual(btn.status, 'OFFLINE');
    fd.failNext = null;
    assert.equal(await b.sweepOffline(T0 + 4 * MIN + 5000), 1);
    assert.equal(alerts(fd).length, 1);
});

test('a retry that arrives while the first press is still being saved opens one alert, not two', async (t) => {
    const { fd, b, msg } = await setup(t);
    const m = msg({ type: 'press', event: '9-1', contact: 'PRESSED' });
    const [x, y] = await Promise.all([b.handle(KEY, m, T0), b.handle(KEY, m, T0 + 1)]);
    assert.equal(x.body.alertId, y.body.alertId);
    assert.equal(alerts(fd).length, 1);
});

test('an offline warning left open by a failed save is cleared at the next check-in', async (t) => {
    const { fd, b, btn, msg } = await setup(t);
    await b.handle(KEY, msg(), T0);
    fd.failPatch = (c, id, body) => body.status === 'OFFLINE';
    await assert.rejects(b.sweepOffline(T0 + 4 * MIN));
    fd.failPatch = null;
    assert.equal(alerts(fd)[0].status, 'OPEN');
    assert.equal(btn.status, 'ONLINE');
    await b.handle(KEY, msg({ event: '1-2' }), T0 + 5 * MIN);
    assert.equal(alerts(fd)[0].status, 'CLEARED');
});
