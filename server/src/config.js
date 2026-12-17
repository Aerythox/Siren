'use strict';
// Settings come from environment variables or a gitignored siren-server.json next to package.json.
// Nothing secret is ever written to the repo, notes or logs.
const fs = require('fs');
const path = require('path');

/**
 * Company settings (same file the phone app is built with): siren-company.json, one per company,
 * gitignored; siren-company.example.json has made-up values. No keys or addresses in it.
 */
function loadCompany(file) {
    const f = file && fs.existsSync(file) ? file : path.join(__dirname, '..', '..', 'siren-company.example.json');
    const c = JSON.parse(fs.readFileSync(f, 'utf8'));
    if (!/^[a-z][a-z0-9_]*_$/.test(c.tablePrefix || '')) throw new Error('siren-company: tablePrefix must look like "name_siren_"');
    return {
        tablePrefix: c.tablePrefix, sourceName: (c.source && c.source.name) || 'iot-temp', usingExample: f !== file,
        cards: require('./auth').cardSettings(c), // access-system tables for card sign-in; null = not set up
        buttons: buttonSettings(c.buttons),
        layout: layoutSettings(c.layout),
        mapTitle: String(c.mapTitle || 'Cold rooms').slice(0, 60),
    };
}

/**
 * Room map floor plan (siren-company.json "layout"), cells left to right:
 *   room:    { id, kind, button (alarm button device_key), probe (iot-temp device id),
 *              sensor ("probe1" default | "temperature" = the device's own air), keeps,
 *              doors: ["right"|"bottom"], buttonWall: "left"|"right"|"bottom" }
 *   hallway: { hall: true, doors }
 * Doors are drawn on that cell's own right or bottom wall. No layout = room map shows "not set up".
 */
function layoutSettings(layout) {
    if (layout === undefined || layout === null) return [];
    if (!Array.isArray(layout) || layout.length > 12) throw new Error('siren-company: layout must be a list of up to 12 cells');
    const text = (v, max) => String(v == null ? '' : v).trim().slice(0, max);
    const doors = (d, where) => {
        const list = d == null ? [] : d;
        if (!Array.isArray(list) || list.some(x => x !== 'right' && x !== 'bottom')) throw new Error(`siren-company: ${where} doors must be "right" and/or "bottom"`);
        return [...new Set(list)];
    };
    const seen = new Set();
    return layout.map((c, i) => {
        if (!c || typeof c !== 'object') throw new Error(`siren-company: layout cell ${i + 1} must be an object`);
        if (c.hall) return { hall: true, label: text(c.label || 'Hallway', 24), doors: doors(c.doors, `layout cell ${i + 1}`) };
        const id = text(c.id, 12);
        if (!/^[A-Za-z0-9][A-Za-z0-9 _-]{0,11}$/.test(id)) throw new Error(`siren-company: layout cell ${i + 1} needs an id like "R1"`);
        if (seen.has(id)) throw new Error(`siren-company: layout room "${id}" is listed twice`);
        seen.add(id);
        const button = c.button == null || c.button === '' ? null : text(c.button, 64);
        if (button && !/^[A-Za-z0-9_-]{3,64}$/.test(button)) throw new Error(`siren-company: room ${id} button must be a button id like "freezer-btn-1"`);
        const sensor = c.sensor || 'probe1';
        if (!['probe1', 'temperature'].includes(sensor)) throw new Error(`siren-company: room ${id} sensor must be "probe1" or "temperature"`);
        const wall = c.buttonWall || 'bottom';
        if (!['left', 'right', 'bottom'].includes(wall)) throw new Error(`siren-company: room ${id} buttonWall must be left, right or bottom`);
        return {
            id, kind: text(c.kind, 24), button, buttonWall: wall,
            probe: c.probe == null || c.probe === '' ? null : text(c.probe, 64),
            sensor,
            keeps: text(c.keeps, 40), doors: doors(c.doors, `room ${id}`),
        };
    });
}

/**
 * Alarm buttons, per company: which Siren source they belong to and what the press alarm says.
 * {place} in the message is replaced by the button's place. Neutral defaults if not set.
 */
function buttonSettings(b = {}) {
    const sourceKey = String(b.sourceKey || 'alarm-button');
    if (!/^[a-z0-9][a-z0-9_-]{1,63}$/.test(sourceKey)) throw new Error('siren-company: buttons.sourceKey must look like "alarm-button"');
    return {
        sourceKey,
        pressTitle: String(b.pressTitle || 'Emergency button pressed').slice(0, 160),
        pressMessage: String(b.pressMessage || 'The emergency button at {place} was pressed. Go and check now.'),
        stuckTitle: String(b.stuckTitle || 'Emergency button needs checking').slice(0, 160),
    };
}

/** KEY=VALUE file (e.g. the Directus token file Moe keeps outside the repo). Values are never logged. */
function readEnvFile(p) {
    const out = {};
    for (const line of fs.readFileSync(p, 'utf8').split(/\r?\n/)) {
        const m = line.match(/^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)\s*$/);
        if (m && !line.trim().startsWith('#')) out[m[1]] = m[2].replace(/^"(.*)"$/, '$1');
    }
    return out;
}

function load(env = process.env, file = path.join(__dirname, '..', 'siren-server.json')) {
    let fromFile = {};
    if (fs.existsSync(file)) fromFile = JSON.parse(fs.readFileSync(file, 'utf8'));
    // SIREN_ENV_FILE (or ENV_FILE in siren-server.json) points at a KEY=VALUE file with
    // DIRECTUS_URL / DIRECTUS_TOKEN, so the token is read in place, never copied.
    const envFile = env.SIREN_ENV_FILE || fromFile.ENV_FILE;
    if (envFile) fromFile = Object.assign(readEnvFile(envFile), fromFile);
    const get = (k, d) => (env[k] !== undefined && env[k] !== '' ? env[k] : (fromFile[k] !== undefined ? fromFile[k] : d));
    const company = loadCompany(get('SIREN_COMPANY_FILE', path.join(__dirname, '..', '..', 'siren-company.json')));
    return {
        tablePrefix: company.tablePrefix,
        usingExampleCompany: company.usingExample,
        cards: company.cards,
        buttons: company.buttons,
        layout: company.layout,
        mapTitle: company.mapTitle,
        // Room map (GET /map?key=...): off until MAP_KEY is set, because it shows who is responding.
        mapKey: get('MAP_KEY', ''),
        probeStaleMinutes: Number(get('PROBE_STALE_MINUTES', 15)),
        port: Number(get('PORT', 8090)),
        host: get('HOST', '127.0.0.1'),
        directusUrl: String(get('DIRECTUS_URL', '')).replace(/\/+$/, ''),
        directusToken: get('DIRECTUS_TOKEN', ''),
        ingestKey: get('INGEST_KEY', ''),            // iot-temp's webhook URL carries ?key=<this>
        iotTempUrl: String(get('IOT_TEMP_URL', '')).replace(/\/+$/, ''), // for the all-clear check
        sourceName: get('SOURCE_NAME', company.sourceName),
        tickMs: Number(get('TICK_MS', 5000)),
        staleMinutes: Number(get('STALE_MINUTES', 15)),
        // Alarm buttons: HTTPS only, with a self-signed certificate the buttons pin (npm run make-cert).
        httpsPort: Number(get('HTTPS_PORT', 8443)),
        tlsCert: get('TLS_CERT', path.join(__dirname, '..', 'tls', 'siren-buttons.crt')),
        tlsKey: get('TLS_KEY', path.join(__dirname, '..', 'tls', 'siren-buttons.key')),
        // Bench tests only: accept buttons over plain HTTP and "-BENCH" firmware. Never on a real install.
        allowBenchButtons: ['1', 'true', 'yes'].includes(String(get('ALLOW_BENCH_BUTTONS', '')).toLowerCase()),
    };
}

module.exports = { load, loadCompany, readEnvFile, buttonSettings, layoutSettings };
