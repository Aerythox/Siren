'use strict';
// npm run register-button -- <button-id> "<place>" [--new-key]
// Adds an alarm button to Siren (one row in <prefix>source_devices) with a new random key, or gives an
// existing button a new key (--new-key). Run it in your own terminal: the key is printed ONCE here and
// stored only as a SHA-256 hash. Type it into the button's setup page together with the values shown.
const crypto = require('crypto');
const fs = require('fs');
const os = require('os');
const { load } = require('../src/config');
const { client } = require('../src/directus');
const { sha256 } = require('../src/buttons');


(async () => {
    const args = process.argv.slice(2).filter(a => !a.startsWith('--'));
    const newKey = process.argv.includes('--new-key');
    const [deviceKey, placeRaw] = args;
    if (!deviceKey || !/^[A-Za-z0-9_-]{3,64}$/.test(deviceKey)) {
        console.error('Usage: npm run register-button -- <button-id> "<place>" [--new-key]\n  button-id: 3-64 letters, digits, - or _ (e.g. freezer-btn-1)');
        process.exit(2);
    }
    const cfg = load();
    const d = client({ url: cfg.directusUrl, token: cfg.directusToken });
    const T = cfg.tablePrefix + 'source_devices';
    const sourceKey = cfg.buttons.sourceKey; // siren-company.json "buttons"
    const source = (await d.list(cfg.tablePrefix + 'sources', { filter: { source_key: { _eq: sourceKey } }, limit: 1 }))[0];
    if (!source) throw new Error(`No Siren source "${sourceKey}" (the database setup adds it).`);
    const existing = (await d.list(T, { filter: { device_key: { _eq: deviceKey } }, limit: 1 }))[0];
    if (existing && !newKey) throw new Error(`${deviceKey} is already registered. Use --new-key to give it a new key.`);
    const place = (placeRaw || '').trim();
    if (!existing && !place) throw new Error('Give the place too, e.g. "Cold room A".');
    if (place.length > 100) throw new Error('Place: 100 characters at most.');

    const key = crypto.randomBytes(24).toString('base64url');
    if (existing) await d.update(T, existing.id, Object.assign({ key_hash: sha256(key) }, place ? { place } : {}));
    else await d.create(T, { source_id: source.id, device_key: deviceKey, place, key_hash: sha256(key), offline_after_seconds: 180, status: 'OFFLINE', enabled: true });

    const ips = Object.values(os.networkInterfaces()).flat().filter(i => i && i.family === 'IPv4' && !i.internal).map(i => i.address);
    const fp = fs.existsSync(cfg.tlsCert) ? new crypto.X509Certificate(fs.readFileSync(cfg.tlsCert)).fingerprint256 : '(none yet: run npm run make-cert)';
    console.log(`\n${existing ? 'New key for' : 'Registered'} ${deviceKey}${place ? ` (${place})` : ''}. On the button's setup page enter:\n`);
    console.log(`  Address:          ${ips.join('  or  ') || "this PC's address"}`);
    console.log(`  Port:             ${cfg.httpsPort}`);
    console.log(`  Fingerprint:      ${fp}`);
    console.log(`  Button id:        ${deviceKey}`);
    console.log(`  Button key:       ${key}    <- shown once, not stored anywhere`);
    console.log(existing ? '\nThe old key stops working now.' : '');
})().catch(e => { console.error(e.message); process.exit(1); });
