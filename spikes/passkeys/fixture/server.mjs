// SPDX-License-Identifier: MPL-2.0
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { pathToFileURL } from 'node:url';
import { FixtureError, fixtureOrigin, relyingParty, requireFixture } from './relying-party.mjs';

const page = readFileSync(new URL('index.html', import.meta.url));
const script = readFileSync(new URL('page.js', import.meta.url));
const pages = new Set(['/reference', '/gecko-stock', '/gecko-probe', '/instrumentation']);
const headers = {
    'Cache-Control': 'no-store',
    'Content-Security-Policy': "default-src 'none'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
    'X-Content-Type-Options': 'nosniff',
};

function send(response, code, type, body) {
    response.writeHead(code, { ...headers, 'Content-Type': type });
    response.end(body);
}

async function json(request) {
    requireFixture(request.headers['content-type'] === 'application/json', 'expected-json');
    const chunks = [];
    let size = 0;
    for await (const chunk of request) {
        size += chunk.length;
        requireFixture(size <= 24 * 1024, 'body-too-large');
        chunks.push(chunk);
    }
    let value;
    try { value = JSON.parse(Buffer.concat(chunks).toString('utf8')); }
    catch { throw new FixtureError('invalid-json'); }
    requireFixture(value && typeof value === 'object' && !Array.isArray(value), 'expected-json-object');
    return value;
}

export function fixtureServer(origin, log = console.log) {
    const url = fixtureOrigin(origin);
    const rp = relyingParty(url);
    return createServer(async (request, response) => {
        try {
            requireFixture(request.headers.host === url.host, 'unexpected-host');
            if (request.method === 'GET' && pages.has(request.url)) {
                return send(response, 200, 'text/html; charset=utf-8', page);
            }
            if (request.method === 'GET' && request.url === '/page.js') {
                return send(response, 200, 'text/javascript; charset=utf-8', script);
            }
            if (request.method !== 'POST' || !['/options', '/finish'].includes(request.url)) {
                return send(response, 404, 'text/plain', 'fixture route not found');
            }
            requireFixture(request.headers.origin === origin, 'unexpected-origin');
            const data = await json(request);
            const result = request.url === '/options' ? rp.options(data) : rp.finish(data);
            if (request.url === '/finish') {
                const selected = result.credentialRoute && result.credentialRoute !== 'reference'
                    ? ` using ${result.credentialRoute}` : '';
                log(`B26 ${result.route} ${result.operation} verified${selected}`);
            }
            return send(response, 200, 'application/json', JSON.stringify(result));
        } catch (error) {
            const expected = error instanceof FixtureError;
            const reason = expected ? error.message : 'fixture-error';
            log(`B26 request rejected ${reason}`);
            return send(response, expected ? 400 : 500, 'application/json', JSON.stringify({ error: reason }));
        }
    });
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
    const origin = process.env.B26_ORIGIN ?? 'http://localhost:8876';
    const port = Number(process.env.B26_PORT ?? 8876);
    const server = fixtureServer(origin);
    server.listen(port, '127.0.0.1', () => console.log(`B26 fixture ready for ${origin}`));
}
