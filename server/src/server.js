'use strict';
// Siren server: POST /ingest/iot-temp?key=<INGEST_KEY>  (iot-temp's webhook)  and  GET /health.
const http = require('http');
const crypto = require('crypto');
const { load } = require('./config');
const { client } = require('./directus');
const siren = require('./siren');

function safeEqual(a, b) {
    const x = Buffer.from(String(a)); const y = Buffer.from(String(b));
    return x.length === y.length && crypto.timingSafeEqual(x, y);
}

/** iot-temp's currently active alert ids (its GET /api/alerts). */
function iotTempActive(baseUrl, fetchImpl = fetch) {
    return async () => {
        const res = await fetchImpl(baseUrl + '/api/alerts');
        if (!res.ok) throw new Error(`iot-temp /api/alerts -> HTTP ${res.status}`);
        const body = await res.json();
        return new Set((body.alerts || []).map(a => String(a.id)));
    };
}

function start(cfg = load(), deps = {}) {
    if (!cfg.ingestKey) throw new Error('INGEST_KEY is not set (iot-temp must send ?key=...)');
    const log = deps.log || ((m) => console.log(`[siren] ${new Date().toISOString()} ${m}`));
    if (cfg.usingExampleCompany) log('WARNING: siren-company.json not found; using the made-up example settings');
    const directus = deps.directus || client({ url: cfg.directusUrl, token: cfg.directusToken });
    const core = siren.create({
        directus, tablePrefix: cfg.tablePrefix, sourceName: cfg.sourceName, log,
        fetchActive: deps.fetchActive !== undefined ? deps.fetchActive : (cfg.iotTempUrl ? iotTempActive(cfg.iotTempUrl) : null),
    });
    const auth = deps.auth || require('./auth').create({
        directus, tablePrefix: cfg.tablePrefix, settings: cfg.cards, log,
        phoneDevice: require('./auth').phoneDeviceVia(cfg.directusUrl, cfg.tablePrefix),
    });
    let lastTick = null;
    let lastError = null;

    const server = http.createServer(async (req, res) => {
        const url = new URL(req.url, 'http://local');
        const send = (code, obj) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); };
        try {
            if (req.method === 'GET' && url.pathname === '/health') {
                return send(200, { ok: !lastError, lastTick, lastError });
            }
            if (req.method === 'POST' && url.pathname === '/ingest/iot-temp') {
                if (!safeEqual(url.searchParams.get('key') || '', cfg.ingestKey)) return send(401, { error: 'bad key' });
                let raw = '';
                for await (const chunk of req) { raw += chunk; if (raw.length > 64 * 1024) return send(413, { error: 'too large' }); }
                let payload;
                try { payload = JSON.parse(raw); } catch { return send(400, { error: 'bad json' }); }
                const r = await core.ingest(payload);
                return send(r.ok ? 200 : 400, r);
            }
            if (req.method === 'POST' && (url.pathname === '/auth/card' || url.pathname === '/auth/signout')) {
                // The phone's own Directus token says which phone this is (checked with Directus).
                const token = (req.headers.authorization || '').replace(/^Bearer\s+/i, '').trim();
                let raw = '';
                for await (const chunk of req) { raw += chunk; if (raw.length > 4 * 1024) return send(413, { error: 'too large' }); }
                let body = {};
                try { body = raw ? JSON.parse(raw) : {}; } catch { return send(400, { ok: false, reason: 'bad_json' }); }
                const r = url.pathname === '/auth/card' ? await auth.signIn(token, body) : await auth.signOut(token);
                return send(r.code, r.body);
            }
            send(404, { error: 'not found' });
        } catch (e) {
            log(`request failed: ${e.message}`);
            send(502, { error: 'directus unavailable' });
        }
    });

    let timer = null;
    let running = false;
    const loop = async () => {
        if (running) return;
        running = true;
        try { await core.tick(); lastTick = new Date().toISOString(); lastError = null; }
        catch (e) { lastError = e.message; log(`tick failed: ${e.message}`); }
        finally { running = false; }
    };
    return new Promise((resolve) => {
        server.listen(cfg.port, cfg.host, () => {
            if (cfg.tickMs > 0) timer = setInterval(loop, cfg.tickMs);
            log(`listening on ${cfg.host}:${server.address().port}`);
            resolve({ server, core, port: server.address().port, close: () => new Promise(r => { clearInterval(timer); server.close(r); }) });
        });
    });
}

if (require.main === module) start().catch((e) => { console.error(`[siren] ${e.message}`); process.exit(1); });

module.exports = { start, iotTempActive };
