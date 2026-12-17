'use strict';
// Minimal Directus REST client (items API). Uses the server role's token.
function client({ url, token, fetchImpl = fetch, timeoutMs = 10_000 }) {
    if (!url) throw new Error('DIRECTUS_URL is not set');
    async function call(method, p, body) {
        const res = await fetchImpl(url + p, {
            method,
            headers: Object.assign({ 'Content-Type': 'application/json' }, token ? { Authorization: 'Bearer ' + token } : {}),
            body: body === undefined ? undefined : JSON.stringify(body),
            signal: AbortSignal.timeout(timeoutMs), // a hung Directus must not freeze escalation
        });
        const text = await res.text();
        if (!res.ok) {
            // Directus's own error text (e.g. which field failed validation); never the request body.
            let why = '';
            try { why = (JSON.parse(text).errors || []).map(e => e.message).join('; ').slice(0, 300); } catch { /* not JSON */ }
            throw new Error(`Directus ${method} ${p.split('?')[0]} -> HTTP ${res.status}${why ? ': ' + why : ''}`);
        }
        return text ? JSON.parse(text).data : null;
    }
    const q = (query = {}) => {
        const parts = [];
        if (query.filter) parts.push('filter=' + encodeURIComponent(JSON.stringify(query.filter)));
        if (query.fields) parts.push('fields=' + encodeURIComponent(query.fields.join(',')));
        if (query.sort) parts.push('sort=' + encodeURIComponent(query.sort.join(',')));
        parts.push('limit=' + (query.limit || -1));
        return '?' + parts.join('&');
    };
    return {
        list: (c, query) => call('GET', `/items/${c}${q(query)}`),
        create: (c, item) => call('POST', `/items/${c}`, item),
        update: (c, id, patch) => call('PATCH', `/items/${c}/${encodeURIComponent(id)}`, patch),
    };
}

module.exports = { client };
