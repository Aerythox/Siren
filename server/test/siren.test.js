'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('path');
const F = require(path.join(__dirname, '..', '..', '..', 'Agents', 'Tools', 'test-fakes'));
const { fakeDirectus } = require('./fake-directus');
const { client } = require('../src/directus');
const siren = require('../src/siren');
const { start, iotTempActive } = require('../src/server');

const MIN = 60_000;
const P = 'acme_siren_'; // made-up company prefix (siren-company.example.json)
const T0 = Date.parse('2026-12-14T08:41:00Z');

function payload(over = {}) {
    return Object.assign({
        type: 'ubibot.alert', incidentId: 'inc-1', severity: 'CRITICAL', sensor: 'probe2',
        deviceId: 'dev-f2', deviceName: 'Freezer 2', zone: 'Cold room B', value: -3.8, threshold: -5,
        message: 'Probe 2 CRITICAL HIGH', timestamp: new Date(T0).toISOString(),
    }, over);
}

/** Two people with one phone each; Ana first, Ben after 5 min (user decision: 5 min). */
async function setup(t, { fetchActive = null } = {}) {
    const fd = await fakeDirectus({ users: { 'phone-ana-token': 'user-ana', 'phone-ben-token': 'user-ben', 'phone-eve-token': 'user-eve' } });
    let now = T0;
    fd.now = () => now;
    const guard = F.installNetGuard({ map: {} });
    t.after(async () => { guard.restore(); await fd.close(); });
    const ana = fd.seed(P + 'people', { display_name: 'Ana', active: true });
    const ben = fd.seed(P + 'people', { display_name: 'Ben', active: true });
    const eve = fd.seed(P + 'people', { display_name: 'Eve', active: true });
    const anaPhone = fd.seed(P + 'devices', { person_id: ana.id, directus_user: 'user-ana', last_seen_at: new Date(T0).toISOString() });
    const benPhone = fd.seed(P + 'devices', { person_id: ben.id, directus_user: 'user-ben', last_seen_at: new Date(T0 - 60 * MIN).toISOString() });
    fd.seed(P + 'devices', { person_id: eve.id, directus_user: 'user-eve' });
    fd.seed(P + 'routes', { source_id: null, level: 'CRITICAL', person_id: ana.id, channels: ['PUSH'], step: 1, delay_minutes: 5 });
    fd.seed(P + 'routes', { source_id: null, level: 'CRITICAL', person_id: ben.id, channels: ['PUSH'], step: 2, delay_minutes: 5 });
    fd.seed(P + 'routes', { source_id: null, level: 'AMBER', person_id: ana.id, channels: ['PUSH'], step: 1, delay_minutes: 0 });
    const directus = client({ url: fd.url, token: 'test-server-token' });
    const core = siren.create({ directus, tablePrefix: P, fetchActive, log: () => {} });
    return { fd, core, guard, ana, ben, anaPhone, benPhone, setNow: (n) => { now = n; } };
}

const ackAs = (fd, token, alertId) => fetch(fd.url + '/items/' + P + 'acknowledgements', {
    method: 'POST', headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' },
    body: JSON.stringify({ alert_id: alertId, via: 'APP', note: null }),
});

test('table names come from the company prefix', () => {
    assert.equal(siren.tables('acme_siren_').alerts, 'acme_siren_alerts');
    assert.throws(() => siren.tables('Bad-Prefix'));
    assert.throws(() => siren.tables(''));
});

test('Directus times without a zone are UTC, not local time', () => {
    assert.equal(siren.parseUtc('2026-12-14T01:34:15'), Date.parse('2026-12-14T01:34:15Z'));
    assert.equal(siren.parseUtc('2026-12-14 01:34:15'), Date.parse('2026-12-14T01:34:15Z'));
    assert.equal(siren.parseUtc('2026-12-14T09:34:15+08:00'), Date.parse('2026-12-14T01:34:15Z'));
    assert.ok(Number.isNaN(siren.parseUtc(null)));
});

test('uses the existing source by source_key and skips inactive phones', async (t) => {
    const { fd, core, ben } = await setup(t);
    fd.table(P + 'sources').length = 0;
    fd.seed(P + 'sources', { source_key: 'iot-temp', name: 'Cold storage temperatures', kind: 'iot-temp', enabled: true });
    fd.seed(P + 'devices', { person_id: ben.id, directus_user: 'user-ben-old', active: false });
    await core.ingest(payload());
    assert.equal(fd.table(P + 'sources').length, 1);
    assert.equal(fd.table(P + 'alerts')[0].source_id, fd.table(P + 'sources')[0].id);
    await core.escalate(T0 + 5 * MIN);
    assert.equal(fd.table(P + 'deliveries').filter(d => d.step === 2).length, 1); // only Ben's active phone
});

test('pure helpers: plain titles, steps and due times', () => {
    const a = siren.alertFromIotTemp(payload());
    assert.equal(a.title, 'Freezer 2 is too warm');
    assert.equal(a.place, 'Cold room B · probe 2');
    assert.equal(a.level, 'CRITICAL');
    assert.equal(siren.alertFromIotTemp(payload({ severity: 'WARNING', value: -8.6, threshold: -10 })).title, 'Freezer 2 is getting warm');
    assert.equal(siren.alertFromIotTemp(payload({ value: -30, threshold: -25 })).title, 'Freezer 2 is too cold');
    assert.equal(siren.alertFromIotTemp({ type: 'other' }), null);
    const steps = siren.routeSteps([{ step: 2, delay_minutes: 5 }, { step: 1, delay_minutes: 5 }, { step: 1, delay_minutes: 3 }]);
    assert.deepEqual(steps.map(s => [s.step, s.order, s.delayMinutes, s.routes.length]), [[1, 1, 5, 2], [2, 2, 5, 1]]);
    assert.equal(siren.stepsDue(steps, 0, 0), 1);
    assert.equal(siren.stepsDue(steps, 0, 5 * MIN - 1), 1);
    assert.equal(siren.stepsDue(steps, 0, 5 * MIN), 2);
});

test('critical ingest opens one alert and rings step 1 only; repeats never re-ring', async (t) => {
    const { fd, core, guard, anaPhone } = await setup(t);
    const r1 = await core.ingest(payload());
    const r2 = await core.ingest(payload({ value: -3.5 }));
    assert.equal(r1.created, true);
    assert.equal(r2.created, false);
    assert.equal(fd.table(P + 'alerts').length, 1);
    assert.equal(fd.table(P + 'alerts')[0].value, -3.5);
    const d = fd.table(P + 'deliveries');
    assert.equal(d.length, 1);
    assert.deepEqual([d[0].device_id, d[0].channel, d[0].step, d[0].status], [anaPhone.id, 'ALARM', 1, 'SENT']);
    assert.deepEqual(guard.blocked, []);
});

test('amber goes out as PUSH and never escalates', async (t) => {
    const { fd, core, setNow } = await setup(t);
    await core.ingest(payload({ severity: 'WARNING', incidentId: 'inc-2', value: -8.6, threshold: -10 }));
    setNow(T0 + 60 * MIN);
    await core.escalate(T0 + 60 * MIN);
    const d = fd.table(P + 'deliveries');
    assert.equal(d.length, 1);
    assert.equal(d[0].channel, 'PUSH');
});

test('no acknowledgement in 5 min: Ben\'s phone rings too, once', async (t) => {
    const { fd, core, benPhone } = await setup(t);
    await core.ingest(payload());
    assert.equal(await core.escalate(T0 + 4 * MIN), 0);
    assert.equal(await core.escalate(T0 + 5 * MIN), 1);
    assert.equal(await core.escalate(T0 + 6 * MIN), 0);
    const step2 = fd.table(P + 'deliveries').filter(d => d.step === 2);
    assert.equal(step2.length, 1);
    assert.equal(step2[0].device_id, benPhone.id);
    // Directus requires a unique delivery_key on every delivery.
    const keys = fd.table(P + 'deliveries').map(d => d.delivery_key);
    assert.ok(keys.every(Boolean));
    assert.equal(new Set(keys).size, keys.length);
});

test('phone acknowledgement is checked, recorded and stops escalation', async (t) => {
    const { fd, core, ana } = await setup(t);
    const { alertId } = await core.ingest(payload());
    assert.equal((await ackAs(fd, 'phone-ana-token', alertId)).status, 200);
    assert.equal(await core.processAcks(T0 + MIN), 1);
    const alert = fd.table(P + 'alerts')[0];
    assert.equal(alert.status, 'ACKNOWLEDGED');
    assert.ok(alert.acknowledged_at);
    assert.equal(fd.table(P + 'acknowledgements')[0].person_id, ana.id);
    assert.equal(fd.table(P + 'acknowledgements')[0].result, 'ACCEPTED');
    assert.equal(await core.escalate(T0 + 10 * MIN), 0);
    assert.equal(fd.table(P + 'deliveries').length, 1);
});

test('an ack from a phone that was never alerted is rejected', async (t) => {
    const { fd, core } = await setup(t);
    const { alertId } = await core.ingest(payload());
    await ackAs(fd, 'phone-eve-token', alertId);
    assert.equal(await core.processAcks(), 0);
    assert.equal(await core.processAcks(), 0); // not retried every tick
    assert.equal(fd.table(P + 'alerts')[0].status, 'OPEN');
    assert.equal(fd.table(P + 'acknowledgements')[0].person_id, undefined);
    assert.equal(fd.table(P + 'acknowledgements')[0].result, 'REJECTED');
});

test('all clear when iot-temp stops reporting the incident; a failed check clears nothing', async (t) => {
    let active = new Set(['inc-1']);
    let fail = false;
    const { fd, core } = await setup(t, { fetchActive: async () => { if (fail) throw new Error('down'); return active; } });
    await core.ingest(payload());
    assert.equal(await core.clearCheck(), 0);
    fail = true;
    active = new Set();
    assert.equal(await core.clearCheck(), 0);
    fail = false;
    assert.equal(await core.clearCheck(), 1);
    assert.equal(fd.table(P + 'alerts')[0].status, 'CLEARED');
    await core.ingest(payload()); // same incident again later = a new episode
    assert.equal(fd.table(P + 'alerts').length, 2);
});

test('stale phones: no check-in for 15 min', async (t) => {
    const { core } = await setup(t);
    const stale = await core.staleDevices(T0 + MIN, 15);
    assert.deepEqual(stale.map(d => d.directus_user).sort(), ['user-ben', 'user-eve']);
});

test('HTTP: iot-temp webhook needs the key; nothing leaves the machine', async (t) => {
    const fd = await fakeDirectus();
    const guard = F.installNetGuard({ map: {} });
    const srv = await start(
        { tablePrefix: P, port: 0, host: '127.0.0.1', directusUrl: fd.url, directusToken: 'test-server-token', ingestKey: 'test-ingest-key', sourceName: 'iot-temp', tickMs: 0 },
        { log: () => {}, fetchActive: null },
    );
    t.after(async () => { await srv.close(); guard.restore(); await fd.close(); });
    const post = (key) => fetch(`http://127.0.0.1:${srv.port}/ingest/iot-temp?key=${key}`, { method: 'POST', body: JSON.stringify(payload()) });
    assert.equal((await post('wrong')).status, 401);
    const ok = await post('test-ingest-key');
    assert.equal(ok.status, 200);
    assert.equal((await ok.json()).created, true);
    assert.equal((await fetch(`http://127.0.0.1:${srv.port}/health`)).status, 200);
    assert.deepEqual(guard.blocked, []);
});

// ---- review of 17 Dec
test('the same incident after it was cleared opens a new alert (unique dedupe_key)', async (t) => {
    const { fd, core } = await setup(t);
    await core.ingest(payload());
    fd.table(P + 'alerts')[0].status = 'CLEARED';
    const r = await core.ingest(payload(), T0 + MIN);
    assert.equal(r.created, true);
    assert.equal(fd.table(P + 'alerts').length, 2);
    assert.equal(fd.table(P + 'deliveries').length, 2);
});

test('a delivery that fails is retried on the next tick, for AMBER too', async (t) => {
    const { fd, core } = await setup(t);
    fd.failNext = (c) => c === P + 'deliveries';
    await core.ingest(payload({ severity: 'WARNING' }));
    assert.equal(fd.table(P + 'alerts')[0].level, 'AMBER');
    assert.equal(fd.table(P + 'deliveries').length, 0);
    await assert.rejects(core.tick(T0 + 5000));
    fd.failNext = null;
    await core.tick(T0 + 10_000);
    await core.tick(T0 + 15_000);
    assert.equal(fd.table(P + 'deliveries').length, 1);
});

test('one acknowledgement that cannot be saved never stops escalation, and is tried again', async (t) => {
    const { fd, core } = await setup(t);
    await core.ingest(payload());
    await core.ingest(payload({ incidentId: 'inc-2', deviceName: 'Freezer 3' }));
    const [a1, a2] = fd.table(P + 'alerts');
    await ackAs(fd, 'phone-ana-token', a1.id);
    fd.failPatch = (c, id) => c === P + 'alerts' && id === a1.id;
    await assert.rejects(core.tick(T0 + 5 * MIN));
    assert.ok(fd.table(P + 'deliveries').some(d => d.alert_id === a2.id && d.step === 2)); // still escalated
    assert.equal(a1.status, 'OPEN');
    fd.failPatch = null;
    await core.tick(T0 + 6 * MIN);
    assert.equal(a1.status, 'ACKNOWLEDGED');
});

test('HTTP: a malformed address gets a 400 and does not stop the server', async (t) => {
    const fd = await fakeDirectus();
    const guard = F.installNetGuard({ map: {} });
    const srv = await start({ tablePrefix: P, port: 0, host: '127.0.0.1', directusUrl: fd.url, directusToken: 'test-server-token', ingestKey: 'k', sourceName: 'iot-temp', tickMs: 0 },
        { log: () => {}, fetchActive: null });
    t.after(async () => { await srv.close(); guard.restore(); await fd.close(); });
    const raw = await new Promise((resolve, reject) => {
        const s = require('net').connect(srv.port, '127.0.0.1', () => s.write('GET // HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n'));
        let d = ''; s.on('data', c => { d += c; }); s.on('end', () => resolve(d)); s.on('error', reject);
    });
    assert.match(raw, /^HTTP\/1\.1 400/);
    assert.equal((await fetch(`http://127.0.0.1:${srv.port}/health`)).status, 200);
});

test('routes: the step column decides the order; switched-off routes and people are not alerted', async (t) => {
    const { fd, core, ana, ben } = await setup(t);
    assert.deepEqual(siren.routeSteps([{ step: 2, enabled: false }, { step: 1 }]).map(s => s.order), [1]);
    ana.active = false;
    await core.ingest(payload());
    await core.tick(T0 + 5 * MIN);
    assert.deepEqual(fd.table(P + 'deliveries').map(d => d.person_id), [ben.id]);
});

test('an alert that arrives while iot-temp is being asked is not taken for one that ended', async (t) => {
    let core = null;
    const s = await setup(t, { fetchActive: async () => { await core.ingest(payload({ incidentId: 'inc-new' })); return new Set(['inc-1']); } });
    core = s.core;
    await core.ingest(payload());
    assert.equal(await core.clearCheck(), 0);
    assert.deepEqual(s.fd.table(P + 'alerts').map(a => a.status), ['OPEN', 'OPEN']);
    const odd = iotTempActive('http://x', async () => ({ ok: true, json: async () => ({}) }));
    await assert.rejects(odd(), /no alerts list/);
});

test('a temperature alert that could not be saved is kept and rings on the next tick', async (t) => {
    const { fd, core } = await setup(t);
    fd.failNext = (c) => c === P + 'alerts';
    assert.deepEqual(await core.ingestOrKeep(payload()), { ok: true, queued: true });
    fd.failNext = null;
    await core.tick(T0 + 5000);
    await core.tick(T0 + 10_000);
    assert.equal(fd.table(P + 'alerts').length, 1);
    assert.equal(fd.table(P + 'deliveries').length, 1);
});

test('alert text fits its columns, and a missing reading is empty, not 0', () => {
    const a = siren.alertFromIotTemp(payload({ deviceName: 'x'.repeat(300), zone: 'z'.repeat(300), value: null, threshold: null }));
    assert.ok(a.title.length <= 160 && a.place.length <= 100);
    assert.equal(a.value, null);
    assert.equal(a.limit_value, null);
});

test('counts the phones that could ring now', async (t) => {
    const { core } = await setup(t);
    assert.deepEqual(await core.phones(T0 + MIN), { signedIn: 3, reachable: 1 });
});
