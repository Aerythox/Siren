'use strict';
/**
 * Siren core. Directus is the only store; every step is idempotent so a restart or a repeated
 * tick never doubles a delivery. Tables follow Siren/Docs/database/SCHEMA.md (<tablePrefix>*).
 *
 *  ingest(payload)  iot-temp webhook -> open alert (deduped) + step-1 deliveries
 *  escalate(now)    CRITICAL, still OPEN: when a step's delay has passed, deliver the next step
 *  processAcks(now) phone acks: check the phone had a delivery, set person_id, flip alert to ACKNOWLEDGED
 *  clearCheck(now)  alerts iot-temp no longer reports as active -> CLEARED (phones show all clear)
 *  staleDevices(now) phones with no check-in for N minutes (for the dashboard/Home)
 */
/** Table names from the company's prefix (Vertex: "iot_siren_"; naming rule iot_<project>_*). Never hardcoded. */
function tables(prefix) {
    if (!/^[a-z][a-z0-9_]*_$/.test(prefix || '')) throw new Error('tablePrefix must look like "name_siren_"');
    const t = (n) => prefix + n;
    return {
        sources: t('sources'), alerts: t('alerts'), people: t('people'), devices: t('devices'),
        routes: t('routes'), deliveries: t('deliveries'), acks: t('acknowledgements'),
    };
}

const SENSOR_LABELS = { probe1: 'probe 1', probe2: 'probe 2', temperature: 'ambient', humidity: 'humidity' };

/** Pure: iot-temp webhook payload -> alert fields (without ids). Returns null if it isn't an alert. */
function alertFromIotTemp(p) {
    if (!p || p.type !== 'ubibot.alert') return null;
    const level = String(p.severity || '').toUpperCase() === 'CRITICAL' ? 'CRITICAL' : 'AMBER';
    const name = p.deviceName || p.deviceId || 'Sensor';
    const value = Number(p.value);
    const limit = Number(p.threshold);
    const humidity = p.sensor === 'humidity';
    let title = `${name} needs a check`;
    if (Number.isFinite(value) && Number.isFinite(limit)) {
        const high = value >= limit;
        title = humidity ? `${name} humidity is too ${high ? 'high' : 'low'}`
            : level === 'CRITICAL' ? `${name} is too ${high ? 'warm' : 'cold'}`
                : `${name} is getting ${high ? 'warm' : 'cold'}`;
    }
    const sensor = SENSOR_LABELS[p.sensor] || p.sensor || '';
    return {
        level,
        title,
        message: String(p.message || '').slice(0, 500),
        place: [p.zone, sensor].filter(Boolean).join(' · ') || null,
        value: Number.isFinite(value) ? value : null,
        limit_value: Number.isFinite(limit) ? limit : null,
        unit: humidity ? '%' : '°C',
        source_ref: String(p.incidentId || `${p.deviceId || 'unknown'}:${p.sensor || 'sensor'}`),
        started_at: p.timestamp && !Number.isNaN(Date.parse(p.timestamp)) ? new Date(p.timestamp).toISOString() : null,
    };
}

/**
 * Pure: Directus dateTime values come back without a zone ("2026-12-14T01:34:15") and are UTC.
 * Date.parse would read those as LOCAL time, so add the Z. Values with a zone are left alone.
 */
function parseUtc(s) {
    if (!s) return NaN;
    const str = String(s).trim().replace(' ', 'T');
    return Date.parse(/(Z|[+-]\d{2}:?\d{2})$/.test(str) ? str : str + 'Z');
}

/** Pure: group active routes by order -> [{order, delayMinutes, routes}], sorted. */
function routeSteps(routes) {
    const byOrder = new Map();
    for (const r of routes) {
        const o = Number(r.order) || 1;
        if (!byOrder.has(o)) byOrder.set(o, []);
        byOrder.get(o).push(r);
    }
    return [...byOrder.keys()].sort((a, b) => a - b).map((order, i) => ({
        step: i + 1,
        order,
        delayMinutes: Math.max(0, ...byOrder.get(order).map(r => Number(r.delay_minutes) || 0)),
        routes: byOrder.get(order),
    }));
}

/** Pure: how many steps are due at `now` (step 1 at start; step k after the delays of steps before it). */
function stepsDue(steps, startedAtMs, nowMs) {
    let due = 0;
    let at = startedAtMs;
    for (const s of steps) {
        if (nowMs < at) break;
        due = s.step;
        at += s.delayMinutes * 60_000;
    }
    return due;
}

function create({ directus, tablePrefix, sourceName = 'iot-temp', log = () => {}, fetchActive = null }) {
    const T = tables(tablePrefix);
    let sourceId = null;
    const rejectedAcks = new Set();

    async function getSourceId() {
        if (sourceId) return sourceId;
        // Sources are keyed by source_key (e.g. "iot-temp"); name is the human label.
        const found = await directus.list(T.sources, { filter: { source_key: { _eq: sourceName } }, limit: 1 });
        sourceId = found && found.length ? found[0].id
            : (await directus.create(T.sources, { source_key: sourceName, name: sourceName, kind: sourceName, enabled: true })).id;
        return sourceId;
    }

    async function routesFor(level, srcId) {
        const all = await directus.list(T.routes, { filter: { level: { _eq: level } } });
        return all.filter(r => r.source_id == null || r.source_id === srcId);
    }

    /** Deliveries for one step, one per (person, phone). Skips any that already exist. */
    async function deliverStep(alert, step, now) {
        const existing = await directus.list(T.deliveries, { filter: { alert_id: { _eq: alert.id }, step: { _eq: step.step } } });
        const have = new Set(existing.map(d => `${d.person_id}|${d.device_id}`));
        const channel = alert.level === 'CRITICAL' ? 'ALARM' : 'PUSH';
        let made = 0;
        for (const r of step.routes) {
            const chans = Array.isArray(r.channels) ? r.channels : [];
            if (chans.length && !chans.includes('PUSH') && !chans.includes('ALARM')) continue; // email-only route: later
            const phones = (await directus.list(T.devices, { filter: { person_id: { _eq: r.person_id } } }))
                .filter(ph => ph.active !== false);
            for (const ph of phones) {
                const key = `${r.person_id}|${ph.id}`;
                if (have.has(key)) continue;
                have.add(key);
                await directus.create(T.deliveries, {
                    alert_id: alert.id, person_id: r.person_id, device_id: ph.id, channel,
                    step: step.step, status: 'SENT', attempted_at: new Date(now).toISOString(),
                    // Unique in Directus: a retried tick can never send the same delivery twice.
                    delivery_key: `${alert.id}:${step.step}:${r.person_id}:${ph.id}:${channel}`,
                });
                made++;
            }
        }
        if (made) log(`alert ${alert.id}: step ${step.step} delivered to ${made} phone(s)`);
        else if (!existing.length) log(`alert ${alert.id}: step ${step.step} reached NO phone (its people have no signed-in phone)`);
        return made;
    }

    async function ingest(payload, now = Date.now()) {
        const fields = alertFromIotTemp(payload);
        if (!fields) return { ok: false, reason: 'not an alert' };
        const srcId = await getSourceId();
        const dedupe_key = `${srcId}:${fields.source_ref}:${fields.level}`;
        const open = await directus.list(T.alerts, {
            filter: { _and: [{ dedupe_key: { _eq: dedupe_key } }, { status: { _in: ['OPEN', 'ACKNOWLEDGED'] } }] }, limit: 1,
        });
        if (open.length) {
            // Same episode still open: refresh the reading only; never re-ring.
            await directus.update(T.alerts, open[0].id, { value: fields.value, limit_value: fields.limit_value, message: fields.message });
            return { ok: true, alertId: open[0].id, created: false };
        }
        const alert = await raise(srcId, fields, dedupe_key, now);
        return { ok: true, alertId: alert.id, created: true };
    }

    /** Opens an alert for any source and rings step 1 of its routes. Callers dedupe first. */
    async function raise(srcId, fields, dedupe_key, now = Date.now()) {
        const startedAt = fields.started_at || new Date(now).toISOString();
        const alert = await directus.create(T.alerts, Object.assign({}, fields, {
            source_id: srcId, status: 'OPEN', started_at: startedAt, dedupe_key,
        }));
        log(`alert ${alert.id} opened: ${fields.level} ${fields.title}`);
        const steps = routeSteps(await routesFor(fields.level, srcId));
        if (steps.length) await deliverStep(alert, steps[0], now);
        else log(`alert ${alert.id}: no route for ${fields.level}; nobody alerted`);
        return alert;
    }

    async function escalate(now = Date.now()) {
        const open = await directus.list(T.alerts, { filter: { _and: [{ level: { _eq: 'CRITICAL' } }, { status: { _eq: 'OPEN' } }] } });
        let made = 0;
        for (const a of open) {
            const steps = routeSteps(await routesFor('CRITICAL', a.source_id));
            // Escalation runs from when Siren opened the alert (created_at, Directus auto), not the sensor's time.
            const due = stepsDue(steps, parseUtc(a.created_at || a.started_at), now);
            for (const s of steps) if (s.step <= due) made += await deliverStep(a, s, now);
        }
        return made;
    }

    async function processAcks(now = Date.now()) {
        // result defaults to PENDING in Directus; the server sets ACCEPTED or REJECTED.
        const pending = await directus.list(T.acks, { filter: { _or: [{ result: { _eq: 'PENDING' } }, { result: { _null: true } }] } });
        let accepted = 0;
        for (const ack of pending) {
            if (rejectedAcks.has(ack.id)) continue;
            const phone = (await directus.list(T.devices, { filter: { directus_user: { _eq: ack.user_created } }, limit: 1 }))[0];
            const had = phone && (await directus.list(T.deliveries, {
                filter: { _and: [{ alert_id: { _eq: ack.alert_id } }, { device_id: { _eq: phone.id } }] }, limit: 1,
            })).length > 0;
            if (!had) {
                rejectedAcks.add(ack.id);
                await directus.update(T.acks, ack.id, { result: 'REJECTED' });
                log(`ack ${ack.id} rejected: that phone had no delivery for alert ${ack.alert_id}`);
                continue;
            }
            await directus.update(T.acks, ack.id, { person_id: phone.person_id, result: 'ACCEPTED' });
            const alert = (await directus.list(T.alerts, { filter: { id: { _eq: ack.alert_id } }, limit: 1 }))[0];
            if (alert && alert.status === 'OPEN') {
                await directus.update(T.alerts, alert.id, {
                    status: 'ACKNOWLEDGED',
                    acknowledged_at: ack.acknowledged_at || new Date(now).toISOString(), // ack's auto server time
                });
                log(`alert ${alert.id} acknowledged; escalation stopped`);
            }
            accepted++;
        }
        return accepted;
    }

    async function clearCheck(now = Date.now()) {
        if (!fetchActive) return 0;
        let active;
        try { active = await fetchActive(); } catch (e) { log(`all-clear check skipped: ${e.message}`); return 0; }
        const srcId = await getSourceId();
        const open = await directus.list(T.alerts, { filter: { _and: [{ source_id: { _eq: srcId } }, { status: { _in: ['OPEN', 'ACKNOWLEDGED'] } }] } });
        let cleared = 0;
        for (const a of open) {
            if (active.has(a.source_ref)) continue;
            await directus.update(T.alerts, a.id, { status: 'CLEARED', cleared_at: new Date(now).toISOString() });
            log(`alert ${a.id} cleared: back in range`);
            cleared++;
        }
        return cleared;
    }

    async function staleDevices(now = Date.now(), minutes = 15) {
        const all = await directus.list(T.devices, {});
        return all.filter(d => d.active !== false && (!d.last_seen_at || now - parseUtc(d.last_seen_at) > minutes * 60_000));
    }

    async function tick(now = Date.now()) {
        const acks = await processAcks(now);
        const escalated = await escalate(now);
        const cleared = await clearCheck(now);
        return { acks, escalated, cleared };
    }

    return { ingest, raise, escalate, processAcks, clearCheck, staleDevices, tick };
}

module.exports = { create, alertFromIotTemp, routeSteps, stepsDue, tables, parseUtc };
