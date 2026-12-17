'use strict';
// In-memory stand-in for the Directus items API (enough for Siren). Never a real server.
const http = require('http');

function matches(item, f) {
    if (!f) return true;
    if (f._and) return f._and.every(x => matches(item, x));
    if (f._or) return f._or.some(x => matches(item, x));
    return Object.entries(f).every(([field, cond]) => {
        const v = item[field];
        if (cond && typeof cond === 'object' && !Object.keys(cond).some(k => k.startsWith('_'))) {
            return v && typeof v === 'object' && matches(v, cond); // nested relation (pre-expanded)
        }
        return Object.entries(cond).every(([op, want]) => {
            if (op === '_eq') return v === want || (v != null && String(v) === String(want));
            if (op === '_neq') return v !== want;
            if (op === '_in') return want.includes(v);
            if (op === '_ends_with') return String(v || '').endsWith(want);
            if (op === '_null') return want ? v == null : v != null;
            throw new Error('fake directus: unsupported op ' + op);
        });
    });
}

/**
 * rowScopes: { collection: (row, user) => bool } limits what a non-server user (a phone) can read,
 * like the phone role's permissions (e.g. a phone sees only its own device row).
 */
async function fakeDirectus({ token = 'test-server-token', users = {}, rowScopes = {} } = {}) {
    const db = {};
    let seq = 0;
    const calls = [];
    const table = (c) => (db[c] = db[c] || []);
    const userFor = (auth) => {
        const t = (auth || '').replace(/^Bearer /, '');
        if (t === token) return 'server-user';
        return users[t] || null;
    };
    const server = http.createServer(async (req, res) => {
        const url = new URL(req.url, 'http://x');
        const send = (code, body) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(body)); };
        const user = userFor(req.headers.authorization);
        calls.push({ method: req.method, path: url.pathname, user });
        if (!user) return send(401, { errors: [{ message: 'Invalid user credentials.' }] });
        const m = url.pathname.match(/^\/items\/([a-z_]+)(?:\/([^/]+))?$/);
        if (!m) return send(404, { errors: [{ message: 'Route not found' }] });
        const [, c, id] = m;
        let raw = '';
        for await (const ch of req) raw += ch;
        const body = raw ? JSON.parse(raw) : null;
        if (req.method === 'GET') {
            const f = url.searchParams.get('filter');
            let rows = table(c).filter(r => matches(r, f ? JSON.parse(f) : null));
            if (user !== 'server-user' && rowScopes[c]) rows = rows.filter(r => rowScopes[c](r, user));
            const lim = Number(url.searchParams.get('limit') || -1);
            if (lim > 0) rows = rows.slice(0, lim);
            return send(200, { data: rows });
        }
        if (req.method === 'POST' && !id) {
            // Auto fields as Moe set them up: created_at (date-created), user_created; acks also get acknowledged_at.
            const stamp = new Date(api.now()).toISOString().replace(/\.\d+Z$/, ''); // Directus dateTime: UTC, no zone
            const auto = { id: String(++seq), created_at: stamp, user_created: user };
            if (c.endsWith('acknowledgements')) auto.acknowledged_at = stamp;
            for (const u of ['dedupe_key', 'delivery_key']) { // unique columns, as in Directus
                if (body && body[u] != null && table(c).some(r => r[u] === body[u])) return send(400, { errors: [{ message: `Value for field "${u}" in collection "${c}" has to be unique.` }] });
            }
            const fail = api.failNext && api.failNext(c, body);
            if (fail) return send(503, { errors: [{ message: 'Under pressure' }] });
            const row = Object.assign(auto, body);
            table(c).push(row);
            return send(200, { data: row });
        }
        if (req.method === 'PATCH' && id) {
            if (api.failPatch && api.failPatch(c, id, body)) return send(503, { errors: [{ message: 'Under pressure' }] });
            const row = table(c).find(r => String(r.id) === id);
            if (!row) return send(404, { errors: [{ message: 'not found' }] });
            Object.assign(row, body);
            return send(200, { data: row });
        }
        send(405, { errors: [{ message: 'method' }] });
    });
    await new Promise(r => server.listen(0, '127.0.0.1', r));
    const api = {
        url: `http://127.0.0.1:${server.address().port}`,
        db, calls, table,
        now: () => Date.now(),
        seed(c, row) { const r = Object.assign({ id: String(++seq) }, row); table(c).push(r); return r; },
        close: () => new Promise(r => server.close(r)),
    };
    return api;
}

module.exports = { fakeDirectus, matches };
