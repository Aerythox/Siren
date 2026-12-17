'use strict';
// Siren server: POST /ingest/iot-temp?key=<INGEST_KEY>  (iot-temp's webhook), GET /health,
// POST /auth/card|signout (phones) on HTTP; POST /ingest/button (alarm buttons) on HTTPS;
// GET /map?key=<MAP_KEY> (read-only room map for a wall screen) + GET /map/state (its JSON);
// GET /app/rooms (the same rooms + button health for the Siren app; the phone's own token).
const http = require('http');
const https = require('https');
const fs = require('fs');
const crypto = require('crypto');
const { load } = require('./config');
const { client } = require('./directus');
const path = require('path');
const siren = require('./siren');

// Room map files: a fixed list, so no path from the request ever reaches the file system.
const PUBLIC = path.join(__dirname, '..', 'public');
const MAP_FILES = {
    '/map': ['map.html', 'text/html; charset=utf-8'],
    '/map/map.css': ['map.css', 'text/css; charset=utf-8'],
    '/map/map.js': ['map.js', 'text/javascript; charset=utf-8'],
    '/map/fonts/Inter.woff2': ['fonts/Inter.woff2', 'font/woff2'],
    '/map/fonts/SpaceGrotesk.woff2': ['fonts/SpaceGrotesk.woff2', 'font/woff2'],
};
const MAP_HEADERS = {
    'Content-Security-Policy': "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; connect-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
};

function safeEqual(a, b) {
    const x = Buffer.from(String(a)); const y = Buffer.from(String(b));
    return x.length === y.length && crypto.timingSafeEqual(x, y);
}

/** iot-temp's currently active alert ids (its GET /api/alerts). */
function iotTempActive(baseUrl, fetchImpl = fetch) {
    return async () => {
        const res = await fetchImpl(baseUrl + '/api/alerts', { signal: AbortSignal.timeout(10_000) });
        if (!res.ok) throw new Error(`iot-temp /api/alerts -> HTTP ${res.status}`);
        const body = await res.json();
        if (!body || !Array.isArray(body.alerts)) throw new Error('iot-temp /api/alerts: no alerts list'); // never "all clear"
        return new Set(body.alerts.map(a => String(a.id)));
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
    const buttons = deps.buttons || require('./buttons').create({
        directus, tablePrefix: cfg.tablePrefix, core, log, allowBench: !!cfg.allowBenchButtons, settings: cfg.buttons,
    });
    const roomMap = deps.roomMap || require('./roommap').create({
        directus, tablePrefix: cfg.tablePrefix, layout: cfg.layout || [], log, probeStaleMinutes: cfg.probeStaleMinutes || 15,
        fetchDevices: deps.fetchDevices !== undefined ? deps.fetchDevices
            : (cfg.iotTempUrl ? require('./roommap').iotTempDevices(cfg.iotTempUrl) : null),
    });
    // Phones prove who they are with their own Directus token (checked with Directus, cached 60 s).
    const phoneCheck = deps.phoneCheck || require('./auth').phoneDeviceVia(cfg.directusUrl, cfg.tablePrefix);
    const phoneOk = new Map(); // sha256(token) -> expiry
    const isPhone = async (token) => {
        if (!token) return false;
        const k = crypto.createHash('sha256').update(token).digest('hex');
        const now = Date.now();
        if ((phoneOk.get(k) || 0) > now) return true;
        if (!(await phoneCheck(token))) return false;
        if (phoneOk.size > 500) phoneOk.clear();
        phoneOk.set(k, now + 60_000);
        return true;
    };
    let lastTick = null;
    let lastError = null;
    let phones = null; // { signedIn, reachable }, refreshed every minute
    let phonesAt = 0;
    const startedAt = Date.now();

    const handler = async (req, res) => {
        const send = (code, obj) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); };
        let url;
        try { url = new URL(req.url, 'http://local'); } catch { return send(400, { error: 'bad address' }); } // e.g. "GET //"
        try {
            if (req.method === 'GET' && url.pathname === '/health') {
                const stuck = cfg.tickMs > 0 && Date.now() - (lastTick ? Date.parse(lastTick) : startedAt) > 60_000 + 4 * cfg.tickMs;
                return send(200, { ok: !lastError && !stuck, lastTick, lastError, phones });
            }
            if (req.method === 'GET' && (url.pathname === '/map/state' || MAP_FILES[url.pathname])) {
                // Off until MAP_KEY is set: the map names who is responding to an alarm.
                if (!cfg.mapKey) return send(404, { error: 'not found' });
                if (url.pathname === '/map/state') {
                    if (!safeEqual(url.searchParams.get('key') || '', cfg.mapKey)) return send(401, { error: 'bad key' });
                    const state = await roomMap.snapshot();
                    res.writeHead(200, Object.assign({ 'Content-Type': 'application/json', 'Cache-Control': 'no-store' }, MAP_HEADERS));
                    return res.end(JSON.stringify(Object.assign({ title: cfg.mapTitle }, state)));
                }
                const [file, type] = MAP_FILES[url.pathname];
                let data;
                try { data = await fs.promises.readFile(path.join(PUBLIC, file)); } catch { return send(404, { error: 'not found' }); }
                res.writeHead(200, Object.assign({ 'Content-Type': type, 'Cache-Control': 'no-cache' }, MAP_HEADERS));
                return res.end(data);
            }
            if (req.method === 'GET' && url.pathname === '/app/rooms') {
                const token = (req.headers.authorization || '').replace(/^Bearer\s+/i, '').trim();
                if (!(await isPhone(token))) return send(401, { ok: false, reason: 'not a Siren phone' });
                const state = await roomMap.snapshot();
                res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
                return res.end(JSON.stringify(Object.assign({ title: cfg.mapTitle }, state)));
            }
            if (req.method === 'POST' && url.pathname === '/ingest/iot-temp') {
                if (!safeEqual(url.searchParams.get('key') || '', cfg.ingestKey)) return send(401, { error: 'bad key' });
                let raw = '';
                for await (const chunk of req) { raw += chunk; if (raw.length > 64 * 1024) return send(413, { error: 'too large' }); }
                let payload;
                try { payload = JSON.parse(raw); } catch { return send(400, { error: 'bad json' }); }
                const r = await core.ingestOrKeep(payload);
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
            if (req.method === 'POST' && url.pathname === '/ingest/button') {
                // The button's key travels in a header, so it must be encrypted (bench tests excepted).
                const from = req.socket.remoteAddress;
                if (!req.socket.encrypted && !cfg.allowBenchButtons) {
                    log(`button refused from ${from}: plain HTTP (buttons must use HTTPS port ${cfg.httpsPort})`);
                    return send(403, { ok: false, reason: 'use HTTPS' });
                }
                const key = (req.headers.authorization || '').replace(/^Bearer\s+/i, '').trim();
                let raw = '';
                for await (const chunk of req) { raw += chunk; if (raw.length > 2 * 1024) return send(413, { ok: false, reason: 'too large' }); }
                let body;
                try { body = JSON.parse(raw); } catch { return send(400, { ok: false, reason: 'bad json' }); }
                const r = await buttons.handle(key, body);
                if (r.code >= 400) {
                    const who = /^[A-Za-z0-9_-]{1,64}$/.test(String(body && body.device)) ? body.device : '?';
                    log(`button "${who}" refused from ${from}: ${r.code} ${r.body.reason}`); // never the key
                }
                return send(r.code, r.body);
            }
            send(404, { error: 'not found' });
        } catch (e) {
            log(`request failed: ${e.message}`);
            if (!res.headersSent && !res.destroyed) send(502, { error: 'directus unavailable' });
        }
    };
    const server = http.createServer(handler);
    let tlsServer = null;
    if (cfg.tlsCert && cfg.tlsKey && fs.existsSync(cfg.tlsCert) && fs.existsSync(cfg.tlsKey)) {
        const cert = fs.readFileSync(cfg.tlsCert);
        tlsServer = https.createServer({ cert, key: fs.readFileSync(cfg.tlsKey) }, handler);
        tlsServer.on('tlsClientError', (e, sock) => log(`button TLS handshake failed from ${sock && sock.remoteAddress}: ${e.code || e.message}`));
        // Not secret: buttons are set up with this, so they only ever talk to this server.
        log(`button certificate fingerprint (SHA-256): ${new crypto.X509Certificate(cert).fingerprint256}`);
    } else {
        log('no button certificate (npm run make-cert): buttons can\'t connect until there is one');
    }

    let timer = null;
    let running = false;
    // Buttons can only be called offline for silence while this server was awake and could save check-ins.
    let watchingSince = Date.now();
    let lastLoop = Date.now();
    const loop = async () => {
        const now = Date.now();
        if (now - lastLoop > Math.max(30_000, 4 * cfg.tickMs)) { log('the computer slept or stalled; waiting for buttons to check in again'); watchingSince = now; }
        lastLoop = now;
        if (running) return;
        running = true;
        const errors = [];
        try { await core.tick(); } catch (e) { errors.push(e.message); }
        try { await buttons.sweepOffline(Date.now(), { watchingSince }); }
        catch (e) { errors.push(e.message); watchingSince = Date.now(); }
        if (now - phonesAt >= 60_000) {
            try {
                const p = await core.phones();
                if (!p.reachable && (!phones || phones.reachable)) log(`WARNING: no phone is connected (${p.signedIn} signed in): an alarm would ring nobody`);
                if (p.reachable && phones && !phones.reachable) log('a phone is connected again');
                phones = p; phonesAt = now;
            } catch (e) { errors.push(e.message); }
        }
        running = false;
        if (errors.length) { const m = errors.join('; '); if (m !== lastError) log(`tick failed: ${m}`); lastError = m; }
        else { if (lastError) log('tick OK again'); lastTick = new Date().toISOString(); lastError = null; }
    };
    const listen = (srv, port) => new Promise((resolve, reject) => {
        srv.once('error', reject);
        srv.listen(port, cfg.host, () => resolve(srv.address().port));
    });
    return (async () => {
        const port = await listen(server, cfg.port);
        log(`listening on ${cfg.host}:${port}`);
        const httpsPort = tlsServer ? await listen(tlsServer, cfg.httpsPort) : null;
        if (tlsServer) log(`buttons: https on ${cfg.host}:${httpsPort}`);
        log(cfg.mapKey ? `room map: http://<this computer>:${port}/map?key=<MAP_KEY> (${(cfg.layout || []).filter(c => !c.hall).length} rooms)`
            : 'room map off (set MAP_KEY to turn it on)');
        if (cfg.allowBenchButtons) log('WARNING: ALLOW_BENCH_BUTTONS is on: buttons accepted over plain HTTP. Bench tests only.');
        if (cfg.tickMs > 0) timer = setInterval(loop, cfg.tickMs);
        const closeOne = (srv) => new Promise(r => srv.close(() => r()));
        return {
            server, tlsServer, core, buttons, port, httpsPort,
            close: async () => { clearInterval(timer); await closeOne(server); if (tlsServer) await closeOne(tlsServer); },
        };
    })();
}

if (require.main === module) start().catch((e) => { console.error(`[siren] ${e.message}`); process.exit(1); });

module.exports = { start, iotTempActive };
