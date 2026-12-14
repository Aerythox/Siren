'use strict';
/**
 * Card sign-in (user decision 2026-12-14): no sign-up, no passwords. Like Harbour, a person taps their
 * ID card on the phone or types its number. The server matches it against the access system's active
 * cards (read-only; never pin), checks the cardholder is on the Siren list (people.cardholder_id,
 * active), then links the phone: devices.person_id. Sign-out clears it.
 *
 * Which phone is asking: the phone sends its own Directus token; the server asks Directus, as that
 * phone, for its device row (the phone role sees only its own), so a phone can't claim another's id.
 *
 * Card numbers and tokens are never logged.
 */

const RULES = ['WIEGAND26_LE', 'UID32_LE', 'UID32_BE'];
const LOCK = { perPhone: 5, all: 30, windowMs: 15 * 60_000 };

/** A stored or typed number as compared: digits only, no leading zeros. Null if it isn't a number. */
function normalise(v) {
    const d = String(v == null ? '' : v).trim();
    if (!d || !/^\d+$/.test(d)) return null;
    return d.replace(/^0+/, '') || '0';
}

function cleanHex(uid) {
    const h = String(uid || '').trim().replace(/^0x/i, '').replace(/[: ]/g, '');
    return h.length >= 6 && h.length % 2 === 0 && /^[0-9a-f]+$/i.test(h) ? h.toUpperCase() : null;
}

/** Every number a tapped UID may be stored as, one per rule in order (same as Harbour's DirectSyncApi). */
function candidates(uidHex, rules = RULES) {
    const hex = cleanHex(uidHex);
    if (!hex) return [];
    const bytes = hex.match(/../g).map(b => parseInt(b, 16));
    const out = [];
    for (const r of rules) {
        let n = null;
        if (r === 'WIEGAND26_LE') n = String(bytes[2] * 100000 + bytes[1] * 256 + bytes[0]);
        else if (r === 'UID32_LE' && hex.length === 8) n = String(parseInt(hex.match(/../g).reverse().join(''), 16));
        else if (r === 'UID32_BE' && hex.length === 8) n = String(parseInt(hex, 16));
        if (n != null && !out.includes(n)) out.push(n);
    }
    return out;
}

/** Settings check: which access-system tables/columns to read (siren-company.json "people", "cardRules"). */
function cardSettings(company) {
    const p = company && company.people;
    if (!p || !p.holders || !p.cards) return null;
    const rules = Array.isArray(company.cardRules) && company.cardRules.length ? company.cardRules : RULES;
    for (const r of rules) if (!RULES.includes(r)) throw new Error(`siren-company: unknown card rule ${r}`);
    return { holders: p.holders, cards: p.cards, rules };
}

/**
 * @param directus  server-role client (list/update)
 * @param phoneDevice async (phoneToken) => device id or null (asks Directus as that phone)
 */
function create({ directus, phoneDevice, tablePrefix, settings, log = () => {}, now = () => Date.now() }) {
    const T = { people: tablePrefix + 'people', devices: tablePrefix + 'devices' };
    const fails = new Map(); // deviceId -> [times]
    let allFails = [];

    const recent = (arr) => arr.filter(t => now() - t < LOCK.windowMs);
    function locked(deviceId) {
        allFails = recent(allFails);
        const mine = recent(fails.get(deviceId) || []);
        fails.set(deviceId, mine);
        if (mine.length >= LOCK.perPhone) return Math.ceil((mine[0] + LOCK.windowMs - now()) / 1000);
        if (allFails.length >= LOCK.all) return Math.ceil((allFails[0] + LOCK.windowMs - now()) / 1000);
        return 0;
    }
    function fail(deviceId) {
        fails.set(deviceId, [...(fails.get(deviceId) || []), now()]);
        allFails.push(now());
    }

    /** Active, in-date cards whose number is one of `numbers`; returns their cardholder ids. */
    async function holdersFor(numbers) {
        const c = settings.cards;
        const f = [{ [c.status]: { _eq: c.activeValue } }];
        if (c.deletedAt) f.push({ [c.deletedAt]: { _null: true } });
        const fields = [c.id, c.holderId, c.number, c.validFrom, c.validUntil].filter(Boolean);
        const rows = await directus.list(c.collection, { filter: { _and: f }, fields });
        const t = now();
        const inDate = (r) => (!c.validFrom || !r[c.validFrom] || parseUtc(r[c.validFrom]) <= t)
            && (!c.validUntil || !r[c.validUntil] || parseUtc(r[c.validUntil]) > t);
        const want = new Set(numbers);
        return [...new Set(rows.filter(r => want.has(normalise(r[c.number])) && inDate(r)).map(r => String(r[c.holderId])))];
    }

    async function activeHolder(id) {
        const h = settings.holders;
        const f = [{ [h.id]: { _eq: id } }, { [h.status]: { _eq: h.activeValue } }];
        if (h.deletedAt) f.push({ [h.deletedAt]: { _null: true } });
        return (await directus.list(h.collection, { filter: { _and: f }, fields: [h.id], limit: 1 })).length > 0;
    }

    /**
     * body: { uid: "04A1B2C3" } from a tap, or { number: "12345678" } typed.
     * Returns { code, body } for the HTTP reply.
     */
    async function signIn(phoneToken, body) {
        if (!settings) return { code: 503, body: { ok: false, reason: 'not_set_up' } };
        const deviceId = phoneToken ? await phoneDevice(phoneToken) : null;
        if (!deviceId) return { code: 401, body: { ok: false, reason: 'unknown_phone' } };
        const wait = locked(deviceId);
        if (wait > 0) return { code: 429, body: { ok: false, reason: 'locked', retryAfterSec: wait } };

        const numbers = body && body.uid ? candidates(body.uid, settings.rules)
            : [normalise(body && body.number)].filter(Boolean);
        if (!numbers.length) return { code: 400, body: { ok: false, reason: 'bad_card' } };

        const refuse = (why) => {
            fail(deviceId);
            log(`sign-in refused on phone ${deviceId}: ${why}`); // never the number
            return { code: 403, body: { ok: false, reason: 'not_allowed' } };
        };
        const holders = await holdersFor(numbers);
        if (holders.length !== 1) return refuse(holders.length ? 'card matches more than one person' : 'no active card');
        if (!(await activeHolder(holders[0]))) return refuse('cardholder not active');
        const people = await directus.list(T.people, {
            filter: { _and: [{ cardholder_id: { _eq: holders[0] } }, { active: { _eq: true } }] },
            fields: ['id', 'display_name'], limit: 2,
        });
        if (people.length !== 1) return refuse('not on the Siren list');

        await directus.update(T.devices, deviceId, { person_id: people[0].id });
        fails.delete(deviceId);
        log(`phone ${deviceId} signed in as person ${people[0].id}`);
        return { code: 200, body: { ok: true, person: { name: people[0].display_name } } };
    }

    async function signOut(phoneToken) {
        const deviceId = phoneToken ? await phoneDevice(phoneToken) : null;
        if (!deviceId) return { code: 401, body: { ok: false, reason: 'unknown_phone' } };
        await directus.update(T.devices, deviceId, { person_id: null });
        log(`phone ${deviceId} signed out`);
        return { code: 200, body: { ok: true } };
    }

    return { signIn, signOut };
}

/** Directus dateTime has no zone and is UTC. */
function parseUtc(s) {
    const t = String(s || '').trim().replace(' ', 'T');
    return Date.parse(/[zZ]|[+-]\d\d:?\d\d$/.test(t) ? t : t + 'Z');
}

/** Asks Directus, with the phone's own token, which device row it can see (exactly one). */
function phoneDeviceVia(directusUrl, tablePrefix, fetchImpl = fetch) {
    return async (token) => {
        const res = await fetchImpl(`${directusUrl}/items/${tablePrefix}devices?fields=id&limit=2`, {
            headers: { Authorization: 'Bearer ' + token },
        });
        if (res.status === 401 || res.status === 403) return null;
        if (!res.ok) throw new Error(`Directus phone check -> HTTP ${res.status}`);
        const rows = (await res.json()).data || [];
        return rows.length === 1 ? rows[0].id : null;
    };
}

module.exports = { create, candidates, normalise, cardSettings, phoneDeviceVia, LOCK };
