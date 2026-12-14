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
        port: Number(get('PORT', 8090)),
        host: get('HOST', '127.0.0.1'),
        directusUrl: String(get('DIRECTUS_URL', '')).replace(/\/+$/, ''),
        directusToken: get('DIRECTUS_TOKEN', ''),
        ingestKey: get('INGEST_KEY', ''),            // iot-temp's webhook URL carries ?key=<this>
        iotTempUrl: String(get('IOT_TEMP_URL', '')).replace(/\/+$/, ''), // for the all-clear check
        sourceName: get('SOURCE_NAME', company.sourceName),
        tickMs: Number(get('TICK_MS', 5000)),
        staleMinutes: Number(get('STALE_MINUTES', 15)),
    };
}

module.exports = { load, loadCompany, readEnvFile };
