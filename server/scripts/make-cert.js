'use strict';
// npm run make-cert [-- --force]
// Makes the self-signed certificate the alarm buttons pin (EC P-256, valid 10 years) and prints its
// SHA-256 fingerprint for the buttons' setup page. The private key stays in server/tls (gitignored).
// Renewing it: put the NEW fingerprint on every button as "next" first, then replace (see README).
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { execFileSync } = require('child_process');
const { load } = require('../src/config');

const cfg = load();
const force = process.argv.includes('--force');
if (fs.existsSync(cfg.tlsCert) && !force) {
    const fp = new crypto.X509Certificate(fs.readFileSync(cfg.tlsCert)).fingerprint256;
    console.log(`A button certificate already exists. Fingerprint (SHA-256):\n${fp}\nUse --force only to replace it (every button then needs the new fingerprint).`);
    process.exit(0);
}
const openssl = ['openssl', 'C:\\Program Files\\Git\\usr\\bin\\openssl.exe', 'C:\\Program Files\\Git\\mingw64\\bin\\openssl.exe']
    .find(p => { try { execFileSync(p, ['version'], { stdio: 'ignore' }); return true; } catch { return false; } });
if (!openssl) { console.error('openssl not found (it comes with Git for Windows).'); process.exit(1); }
fs.mkdirSync(path.dirname(cfg.tlsCert), { recursive: true });
fs.mkdirSync(path.dirname(cfg.tlsKey), { recursive: true });
execFileSync(openssl, ['req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-nodes',
    '-keyout', cfg.tlsKey, '-out', cfg.tlsCert, '-days', '3650', '-subj', '/CN=Siren alarm buttons'], { stdio: 'ignore' });
const fp = new crypto.X509Certificate(fs.readFileSync(cfg.tlsCert)).fingerprint256;
console.log(`Button certificate made (valid 10 years). Fingerprint (SHA-256) for the buttons' setup page:\n${fp}\nRestart the Siren server to use it.`);
