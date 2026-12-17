'use strict';
// Siren room map: polls /map/state every 10 s. After 60 s without fresh data the whole map greys out
// ("Map offline"), so an old picture is never mistaken for a live one. Read only; no data is written.
(() => {
    const POLL_MS = 10000;
    const STALE_MS = 60000;
    const key = new URLSearchParams(location.search).get('key') || '';
    const $ = (id) => document.getElementById(id);
    let lastOkAt = 0;
    let last = null;
    let problem = '';

    const pad = (n) => String(n).padStart(2, '0');
    const hm = (t) => { const d = new Date(t); return `${pad(d.getHours())}:${pad(d.getMinutes())}`; };
    const hms = (t) => { const d = new Date(t); return `${hm(t)}:${pad(d.getSeconds())}`; };
    // Directus dateTime has no zone and is UTC.
    const ms = (s) => { if (!s) return NaN; const x = String(s).trim().replace(' ', 'T'); return Date.parse(/(Z|[+-]\d{2}:?\d{2})$/.test(x) ? x : x + 'Z'); };
    const ago = (t) => { const m = Math.max(0, Math.floor((Date.now() - t) / 60000)); return m === 0 ? 'just now' : m === 1 ? '1 min ago' : m < 120 ? `${m} min ago` : `${Math.floor(m / 60)} h ago`; };
    const at = (s, word) => { const t = ms(s); return Number.isFinite(t) ? `${word} ${hm(t)}` : ''; };

    function el(tag, cls, text) {
        const e = document.createElement(tag);
        if (cls) e.className = cls;
        if (text !== undefined && text !== null) e.textContent = text; // text only: no HTML from data
        return e;
    }
    const octagon = () => {
        const ns = 'http://www.w3.org/2000/svg';
        const svg = document.createElementNS(ns, 'svg');
        for (const [k, v] of Object.entries({ width: 20, height: 20, viewBox: '0 0 24 24', fill: 'none', stroke: '#7F1D1D', 'stroke-width': 2.4, 'stroke-linejoin': 'round', 'aria-hidden': 'true' })) svg.setAttribute(k, v);
        const add = (name, attrs) => { const n = document.createElementNS(ns, name); for (const [k, v] of Object.entries(attrs)) n.setAttribute(k, v); svg.appendChild(n); };
        add('polygon', { points: '7.9 2 16.1 2 22 7.9 22 16.1 16.1 22 7.9 22 2 16.1 2 7.9' });
        add('line', { x1: 12, y1: 7, x2: 12, y2: 13 });
        add('circle', { cx: 12, cy: 16.5, r: 0.6, fill: '#7F1D1D' });
        return svg;
    };

    /** What a room says, from its button and temperature. */
    function roomView(c) {
        const b = c.button;
        const tempLive = c.temp && c.temp.state === 'ok';
        // No button linked: without a temperature either, nobody is watching this room (same rule as the app).
        // No banner: nothing has happened.
        if (!b) return tempLive ? { st: 'st-grey', tag: 'NO BUTTON LINKED' }
            : { st: 'st-unset', tag: 'NOT SET UP', msg: 'No button linked · no temperature data. Check this room in person.' };
        const by = b.ackedBy || 'Someone';
        switch (b.state) {
            case 'alarm': return {
                st: 'st-alarm', red: true, pulse: true, tag: 'EMERGENCY BUTTON PRESSED', msg: `Someone may be trapped. Go to ${c.id} now.`,
                meta: [at(b.pressedAt, 'Pressed'), Number.isFinite(ms(b.pressedAt)) ? ago(ms(b.pressedAt)) : '', 'no one has responded yet'].filter(Boolean).join(' · '),
                banner: { cls: 'b-alarm', tag: 'CRITICAL', text: `${c.id} · Emergency button pressed: someone may be trapped`, hint: 'Respond in the Siren app' },
            };
            case 'acked': return {
                st: 'st-acked', red: true, tag: 'EMERGENCY BUTTON PRESSED', msg: `${by} is going`,
                meta: [at(b.pressedAt, 'Pressed'), at(b.ackedAt, 'acknowledged'), 'red until the button is reset'].filter(Boolean).join(' · '),
                banner: { cls: 'b-acked', tag: 'CRITICAL', text: `${c.id} · ${by} is going`, hint: 'Reset the button once everyone is safe' },
            };
            case 'fault': return {
                st: 'st-amber', tag: 'BUTTON NEEDS CHECKING', msg: b.stuck ? "Still reads as pressed. A new press won't ring phones until it's fixed." : 'Reports a broken or shorted wire. A press here may not get through.', meta: at(b.since, 'Since'),
                banner: { cls: 'b-amber', tag: 'AMBER', text: `${c.id} · Emergency button needs checking`, hint: 'Check the button and its wire' },
            };
            case 'offline': return {
                st: 'st-amber', tag: 'BUTTON OFFLINE', msg: 'A press here may not get through.',
                meta: [at(b.lastSeen, 'Last heard'), tempLive ? 'temperature still live' : ''].filter(Boolean).join(' · '),
                banner: { cls: 'b-amber', tag: 'AMBER', text: `${c.id} · Emergency button offline`, hint: 'Check its power and Wi-Fi' },
            };
            case 'battery': return {
                st: 'st-amber', tag: 'ON BATTERY', msg: 'Mains power lost. The button still works until the battery runs out.',
                meta: [at(b.batterySince, 'Since'), b.batteryPct !== null && b.batteryPct !== undefined ? `battery ${b.batteryPct}%` : 'battery not measured'].filter(Boolean).join(' · '),
                banner: { cls: 'b-amber', tag: 'AMBER', text: `${c.id} · Emergency button on battery`, hint: "Check the button's plug and power supply" },
            };
            case 'unknown': return {
                st: 'st-amber', tag: 'BUTTON NOT FOUND', msg: 'Siren has no button with this id. Check the room map settings.', meta: '',
                banner: { cls: 'b-amber', tag: 'AMBER', text: `${c.id} · Emergency button not found in Siren`, hint: 'Check the room map settings' },
            };
            case 'disabled': return { st: 'st-grey', tag: 'BUTTON TURNED OFF', msg: 'Presses here are not sent to Siren.', meta: '' };
            default: return { st: '', tag: 'NORMAL', msg: 'Emergency button ready', meta: at(b.lastSeen, 'Button checked in') };
        }
    }

    function tempBlock(c) {
        if (!c.temp) return null;
        const t = c.temp;
        const box = el('div', 'temp' + (t.state === 'ok' ? '' : ' nodata'));
        const v = el('span', 'v', t.state === 'ok' ? t.value.toFixed(1) : '—');
        v.appendChild(el('small', null, '°C'));
        box.appendChild(v);
        let sub = c.keeps ? `Keeps ${c.keeps}` : '';
        if (t.state === 'stale') sub = t.at ? `No reading since ${hm(ms(t.at))}` : 'No reading';
        if (t.state === 'missing') sub = 'Probe not found in the temperature monitor';
        if (t.state === 'unknown') sub = 'Temperature monitor not reachable';
        if (sub) box.appendChild(el('span', 'sub', sub));
        return box;
    }

    function render(state) {
        const plan = $('plan');
        const banners = $('banners');
        plan.replaceChildren();
        banners.replaceChildren();
        if (state.title) { $('title').textContent = state.title; document.title = `${state.title} · Siren`; }
        const cells = state.cells || [];
        if (!cells.length) {
            plan.appendChild(el('div', 'empty', 'No rooms set up yet. Add a "layout" to siren-company.json.'));
            return;
        }
        const alerts = [];
        for (const c of cells) {
            const s = el('section', 'cell');
            if (c.hall) {
                s.classList.add('hall');
                s.setAttribute('aria-label', c.label || 'Hallway');
                s.appendChild(el('span', 'label', c.label || 'Hallway'));
            } else {
                const v = roomView(c);
                if (v.st) s.classList.add(v.st);
                const tempWord = c.temp && c.temp.state === 'ok' ? `, ${c.temp.value} degrees` : '';
                s.setAttribute('aria-label', `${c.id}${tempWord}${v.tag ? ', ' + v.tag.toLowerCase() : ''}`);
                const head = el('div', 'head');
                head.append(el('span', 'rid', c.id), el('span', 'kind', c.kind));
                s.appendChild(head);
                const t = tempBlock(c);
                if (t) s.appendChild(t);
                else if (c.keeps) s.appendChild(el('span', 'sub', `Keeps ${c.keeps}`));
                if (v.tag) {
                    const st = el('div', 'status');
                    if (v.red) {
                        const badge = el('span', 'badge' + (v.pulse ? ' pulse' : ''));
                        badge.append(octagon(), 'ALARM');
                        st.appendChild(badge);
                    }
                    const tag = el('span', 'tag');
                    tag.append(el('span', 'dot'), v.tag);
                    st.appendChild(tag);
                    if (v.msg) st.appendChild(el('span', 'msg', v.msg));
                    if (v.meta) st.appendChild(el('span', 'meta', v.meta));
                    s.appendChild(st);
                }
                if (c.button) {
                    const btn = el('span', `btn w-${c.buttonWall || 'bottom'}`);
                    btn.title = 'Emergency button';
                    btn.setAttribute('aria-hidden', 'true');
                    s.appendChild(btn);
                }
                if (v.banner) alerts.push(v.banner);
            }
            for (const d of c.doors || []) {
                const door = el('span', `door d-${d}`);
                door.title = 'Door';
                door.setAttribute('aria-hidden', 'true');
                s.appendChild(door);
            }
            plan.appendChild(s);
        }
        const order = { 'b-alarm': 0, 'b-acked': 1, 'b-amber': 2 };
        alerts.sort((a, b) => order[a.cls] - order[b.cls]);
        for (const a of alerts) banners.appendChild(bannerEl(a));
    }

    function bannerEl(a) {
        const b = el('div', `banner ${a.cls}`);
        b.setAttribute('role', 'alert');
        b.append(el('span', 'tag', a.tag), el('span', 'text', a.text), el('span', 'hint', a.hint));
        return b;
    }

    /** Live / stale header and the "Map offline" banner. */
    function freshness() {
        const now = Date.now();
        const stale = !lastOkAt || now - lastOkAt > STALE_MS;
        document.body.classList.toggle('stale', stale);
        $('clock').textContent = hm(now);
        const since = lastOkAt ? hms(lastOkAt) : null;
        $('liveText').textContent = problem && !lastOkAt ? problem
            : stale ? `Not live · last update ${since || 'never'}` : `Live · last update ${since}`;
        let off = document.getElementById('offline');
        if (stale && (lastOkAt || problem)) {
            if (!off) { off = bannerEl({ cls: 'b-off', tag: 'MAP OFFLINE', text: '', hint: 'Alarms still ring in the Siren app' }); off.id = 'offline'; }
            off.querySelector('.text').textContent = problem && !lastOkAt ? problem
                : `Map offline: check phones. No fresh data since ${since}.`;
            const banners = $('banners');
            if (banners.firstChild !== off) banners.prepend(off);
        } else if (off) off.remove();
    }

    async function poll() {
        try {
            const res = await fetch(`/map/state?key=${encodeURIComponent(key)}`, { cache: 'no-store' });
            if (res.status === 401 || res.status === 404) { problem = 'This map link is missing its key or the key is wrong.'; return; }
            if (!res.ok) throw new Error('HTTP ' + res.status);
            const state = await res.json();
            if (!state.ok) throw new Error('not ok');
            last = state;
            lastOkAt = Date.now();
            problem = '';
            render(last);
        } catch {
            // keep the last picture; freshness() greys it out after STALE_MS
        } finally {
            freshness();
        }
    }

    document.addEventListener('DOMContentLoaded', () => {
        freshness();
        poll();
        setInterval(poll, POLL_MS);
        setInterval(() => { freshness(); }, 1000);
    });
})();
