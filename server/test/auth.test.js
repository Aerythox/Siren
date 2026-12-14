'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('path');
const F = require(path.join(__dirname, '..', '..', '..', 'Agents', 'Tools', 'test-fakes'));
const { fakeDirectus } = require('./fake-directus');
const { client } = require('../src/directus');
const auth = require('../src/auth');
const { start } = require('../src/server');

const P = 'acme_siren_'; // made-up company (siren-company.example.json)
const SETTINGS = auth.cardSettings(require('../../siren-company.example.json'));

/** Made-up access system: Ana (on the Siren list), Zed (active card, not on the list), Old (expired card). */
async function setup(t) {
    const fd = await fakeDirectus({
        users: { 'phone-1-token': 'user-p1', 'phone-2-token': 'user-p2' },
        rowScopes: { [P + 'devices']: (r, u) => r.directus_user === u }, // a phone sees only its own device
    });
    const guard = F.installNetGuard({ map: {} });
    t.after(async () => { guard.restore(); await fd.close(); });
    const H = SETTINGS.holders.collection, C = SETTINGS.cards.collection;
    const ana = fd.seed(H, { first_name: 'Ana', last_name: 'Test', status: 'Active', deleted_at: null });
    const zed = fd.seed(H, { first_name: 'Zed', last_name: 'Test', status: 'Active', deleted_at: null });
    const gone = fd.seed(H, { first_name: 'Gone', last_name: 'Test', status: 'Inactive', deleted_at: null });
    fd.seed(C, { cardholder_id: ana.id, card_number: '0017841220', status: 'Active', deleted_at: null }); // tap 04A1B2C3 (Wiegand)
    fd.seed(C, { cardholder_id: zed.id, card_number: '555', status: 'Active', deleted_at: null });
    fd.seed(C, { cardholder_id: ana.id, card_number: '777', status: 'Active', deleted_at: null, valid_until: '2020-01-01T00:00:00' });
    fd.seed(C, { cardholder_id: gone.id, card_number: '888', status: 'Active', deleted_at: null });
    const anaP = fd.seed(P + 'people', { display_name: 'Ana T.', cardholder_id: ana.id, active: true });
    fd.seed(P + 'people', { display_name: 'Gone', cardholder_id: gone.id, active: true });
    const phone1 = fd.seed(P + 'devices', { directus_user: 'user-p1', person_id: null, active: true });
    const phone2 = fd.seed(P + 'devices', { directus_user: 'user-p2', person_id: null, active: true });
    const logs = [];
    let now = Date.parse('2026-12-14T08:00:00Z');
    const core = auth.create({
        directus: client({ url: fd.url, token: 'test-server-token' }), tablePrefix: P, settings: SETTINGS,
        phoneDevice: auth.phoneDeviceVia(fd.url, P), log: (m) => logs.push(m), now: () => now,
    });
    return { fd, core, logs, anaP, phone1, phone2, tick: (ms) => { now += ms; } };
}

test('card rules match Harbour (Wiegand-26, then 4-byte UID both ways)', () => {
    assert.deepEqual(auth.candidates('04A1B2C3'), ['17841220', '3283263748', '77705923']);
    assert.deepEqual(auth.candidates('04:a1:b2:c3:d4:e5:f6'), ['17841220']); // 7-byte UID: Wiegand only
    assert.deepEqual(auth.candidates('zz'), []);
    assert.equal(auth.normalise('0012'), '12');
    assert.equal(auth.normalise('12a'), null);
});

test('tapping an allowed card links the phone to that person; typing the number works too', async (t) => {
    const { fd, core, anaP, phone1, logs } = await setup(t);
    const r = await core.signIn('phone-1-token', { uid: '04A1B2C3' });
    assert.equal(r.code, 200);
    assert.deepEqual(r.body, { ok: true, person: { name: 'Ana T.' } });
    assert.equal(fd.table(P + 'devices').find(d => d.id === phone1.id).person_id, anaP.id);
    await core.signOut('phone-1-token');
    assert.equal(fd.table(P + 'devices').find(d => d.id === phone1.id).person_id, null);
    assert.equal((await core.signIn('phone-1-token', { number: '17841220' })).code, 200);
    assert.ok(!logs.join(' ').includes('17841220'), 'card numbers are never logged');
});

test('refused: not on the Siren list, expired card, inactive cardholder, unknown card', async (t) => {
    const { fd, core, phone1 } = await setup(t);
    for (const number of ['555', '777', '888', '123456']) {
        const r = await core.signIn('phone-1-token', { number });
        assert.equal(r.code, 403, number);
        assert.deepEqual(r.body, { ok: false, reason: 'not_allowed' });
    }
    assert.equal(fd.table(P + 'devices').find(d => d.id === phone1.id).person_id, null);
});

test('a phone is identified by its own token, never by what it claims', async (t) => {
    const { fd, core, phone2 } = await setup(t);
    assert.equal((await core.signIn('stolen-or-wrong', { number: '17841220' })).code, 401);
    assert.equal((await core.signIn('', { number: '17841220' })).code, 401);
    // phone 2 signs in: only phone 2 is linked, whatever the body says
    assert.equal((await core.signIn('phone-2-token', { number: '17841220', deviceId: '1' })).code, 200);
    assert.equal(fd.table(P + 'devices').filter(d => d.person_id != null).map(d => d.id).join(), phone2.id);
});

test('5 refused tries lock that phone for 15 minutes; other phones still work', async (t) => {
    const { core, tick } = await setup(t);
    for (let i = 0; i < 5; i++) assert.equal((await core.signIn('phone-1-token', { number: String(900 + i) })).code, 403);
    const locked = await core.signIn('phone-1-token', { number: '17841220' });
    assert.equal(locked.code, 429);
    assert.ok(locked.body.retryAfterSec > 0 && locked.body.retryAfterSec <= 900);
    assert.equal((await core.signIn('phone-2-token', { number: '17841220' })).code, 200);
    tick(15 * 60_000 + 1000);
    assert.equal((await core.signIn('phone-1-token', { number: '17841220' })).code, 200);
});

test('HTTP: /auth/card and /auth/signout use the Bearer token; bad input is refused', async (t) => {
    const { fd } = await setup(t);
    const srv = await start({
        port: 0, host: '127.0.0.1', ingestKey: 'k', tickMs: 0, tablePrefix: P, cards: SETTINGS,
        directusUrl: fd.url, directusToken: 'test-server-token', iotTempUrl: '', sourceName: 'iot-temp',
    }, { log: () => {}, fetchActive: null });
    t.after(() => srv.close());
    const post = (p, token, body) => fetch(`http://127.0.0.1:${srv.port}${p}`, {
        method: 'POST', headers: Object.assign({ 'Content-Type': 'application/json' }, token ? { Authorization: 'Bearer ' + token } : {}),
        body: typeof body === 'string' ? body : JSON.stringify(body),
    });
    assert.equal((await post('/auth/card', 'phone-1-token', { uid: '04A1B2C3' })).status, 200);
    assert.equal((await post('/auth/card', null, { uid: '04A1B2C3' })).status, 401);
    assert.equal((await post('/auth/card', 'phone-1-token', '{bad')).status, 400);
    assert.equal((await post('/auth/card', 'phone-1-token', { number: 'abc' })).status, 400);
    assert.equal((await post('/auth/card', 'phone-1-token', 'x'.repeat(5000))).status, 413);
    assert.equal((await post('/auth/signout', 'phone-1-token', {})).status, 200);
});
