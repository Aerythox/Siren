'use strict';
// The wall map page (public/map.js) run with a tiny stand-in for the browser: what each room says.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const SCRIPT = fs.readFileSync(path.join(__dirname, '..', 'public', 'map.js'), 'utf8');

class FakeElement {
    constructor() {
        this.children = []; this.attrs = {}; this.classes = new Set(); this.own = '';
        this.classList = { add: (...c) => c.forEach(x => this.classes.add(x)), toggle: (c, on) => (on ? this.classes.add(c) : this.classes.delete(c)) };
    }
    set className(v) { this.classes = new Set(v.split(/\s+/).filter(Boolean)); }
    set textContent(v) { this.own = String(v); this.children = []; }
    get textContent() { return this.own + this.children.map(c => (typeof c === 'string' ? c : c.textContent)).join(' '); }
    get firstChild() { return this.children[0]; }
    append(...c) { this.children.push(...c); }
    appendChild(c) { this.children.push(c); return c; }
    prepend(c) { this.children.unshift(c); }
    replaceChildren() { this.children = []; }
    setAttribute(k, v) { this.attrs[k] = String(v); }
    remove() {}
    find(cls) {
        for (const c of this.children) {
            if (typeof c === 'string') continue;
            if (c.classes.has(cls)) return c;
            const inner = c.find(cls);
            if (inner) return inner;
        }
        return null;
    }
    querySelector(s) { return this.find(s.slice(1)); }
}

/** Loads the page with these rooms; returns the room elements and the banners. */
async function show(cells) {
    const byId = {};
    for (const id of ['title', 'live', 'liveText', 'clock', 'banners', 'plan']) byId[id] = new FakeElement();
    let start;
    const document = {
        body: new FakeElement(), title: '',
        createElement: () => new FakeElement(), createElementNS: () => new FakeElement(),
        getElementById: (id) => byId[id] || null,
        addEventListener: (name, fn) => { if (name === 'DOMContentLoaded') start = fn; },
    };
    vm.runInNewContext(SCRIPT, {
        document, location: { search: '?key=test' }, URLSearchParams, setInterval: () => 0, encodeURIComponent,
        fetch: async () => ({ ok: true, status: 200, json: async () => ({ ok: true, title: 'TEST rooms', cells }) }),
    });
    start();
    await new Promise(r => setImmediate(r));
    return { rooms: byId.plan.children, banners: byId.banners.children };
}

const room = (extra) => Object.assign({ id: 'R1', kind: 'Freezer', keeps: 'below -10 °C', doors: [], buttonWall: 'right', temp: null, button: null }, extra);

test('wall map: no button and no temperature = not set up, without a banner', async () => {
    for (const temp of [null, { state: 'stale', at: null }, { state: 'missing' }, { state: 'unknown' }]) {
        const { rooms: [r], banners } = await show([room({ temp })]);
        assert.ok(r.classes.has('st-unset'));
        assert.ok(!r.classes.has('st-amber'), 'never looks like a warning');
        assert.match(r.find('tag').textContent, /NOT SET UP/);
        assert.equal(r.find('msg').textContent, 'No button linked · no temperature data. Check this room in person.');
        assert.match(r.attrs['aria-label'], /not set up/);
        assert.equal(r.find('btn'), null, 'no button is drawn');
        assert.equal(banners.length, 0);
    }
});

test('wall map: a live temperature without a button says so in grey', async () => {
    const { rooms: [r], banners } = await show([room({ temp: { state: 'ok', value: -18.4 } })]);
    assert.ok(r.classes.has('st-grey'));
    assert.match(r.find('tag').textContent, /NO BUTTON LINKED/);
    assert.equal(r.find('msg'), null);
    assert.equal(r.find('btn'), null);
    assert.equal(banners.length, 0);
});

test('wall map: rooms with a button are as before', async () => {
    const { rooms, banners } = await show([
        room({ button: { state: 'ok', key: 'test-1' } }),
        room({ id: 'R2', button: { state: 'offline', key: 'test-2' } }),
        room({ id: 'R3', button: { state: 'alarm', key: 'test-3', pressedAt: '2026-12-17T01:00:00' } }),
    ]);
    assert.match(rooms[0].find('tag').textContent, /NORMAL/);
    assert.ok(rooms[0].find('btn'));
    assert.ok(rooms[1].classes.has('st-amber'));
    assert.ok(rooms[2].classes.has('st-alarm'));
    assert.deepEqual(banners.map(b => b.find('tag').textContent), ['CRITICAL', 'AMBER']);
});
