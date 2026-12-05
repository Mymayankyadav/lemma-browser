// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { createHash, generateKeyPairSync, randomBytes, sign } from 'node:crypto';
import { once } from 'node:events';
import { request as httpRequest } from 'node:http';
import test from 'node:test';
import { fixtureOrigin, relyingParty } from './relying-party.mjs';
import { fixtureServer } from './server.mjs';

const origin = 'https://b26.example.test';
const url = fixtureOrigin(origin);
const sha256 = value => createHash('sha256').update(value).digest();
const encode = value => Buffer.from(value).toString('base64url');

function cbor(value) {
    function prefix(major, size) {
        return size < 24 ? Buffer.of(major << 5 | size) : Buffer.of(major << 5 | 24, size);
    }
    if (Number.isInteger(value)) return value < 0 ? prefix(1, -1 - value) : prefix(0, value);
    if (Buffer.isBuffer(value)) return Buffer.concat([prefix(2, value.length), value]);
    if (typeof value === 'string') return Buffer.concat([prefix(3, Buffer.byteLength(value)), Buffer.from(value)]);
    return Buffer.concat([prefix(5, value.size), ...[...value].flatMap(([key, entry]) => [cbor(key), cbor(entry)])]);
}

function authenticator(rpId = url.hostname) {
    const { publicKey, privateKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
    const { x, y } = publicKey.export({ format: 'jwk' });
    const id = randomBytes(16);
    const rawId = encode(id);
    const cose = cbor(new Map([[1, 2], [3, -7], [-1, 1], [-2, Buffer.from(x, 'base64url')],
        [-3, Buffer.from(y, 'base64url')]]));
    const pack = response => ({ type: 'public-key', id: rawId, rawId, response });
    return {
        create(options, clientData = options.clientDataJSON) {
            const authData = Buffer.concat([sha256(rpId), Buffer.of(0x45), Buffer.alloc(20), Buffer.of(0, id.length), id, cose]);
            const attestationObject = cbor(new Map([['fmt', 'none'], ['attStmt', new Map()], ['authData', authData]]));
            return { ticket: options.ticket, credential: pack({ clientDataJSON: encode(clientData),
                attestationObject: encode(attestationObject) }) };
        },
        get(options, { clientData = options.clientDataJSON, flags = 0x05 } = {}) {
            const authData = Buffer.concat([sha256(rpId), Buffer.of(flags), Buffer.alloc(4)]);
            const signature = sign('sha256', Buffer.concat([authData, sha256(clientData)]), privateKey);
            return { ticket: options.ticket, credential: pack({ clientDataJSON: encode(clientData),
                authenticatorData: encode(authData), signature: encode(signature) }) };
        },
    };
}

function seed(rp, key) {
    const options = rp.options({ route: 'reference', operation: 'create' });
    const registration = key.create(options);
    assert.deepEqual(rp.finish(registration), { route: 'reference', operation: 'create' });
    return registration.credential.id;
}

test('validates native and browser registration and verifies the Chrome reference signature', () => {
    const rp = relyingParty(url);
    const referenceKey = authenticator();
    const id = seed(rp, referenceKey);
    for (const route of ['reference', 'gecko-stock', 'gecko-probe', 'credential-manager', 'fido2']) {
        const get = rp.options({ route, operation: 'get' });
        assert.equal(get.publicKey.allowCredentials[0].id, id);
        assert.deepEqual(rp.finish(referenceKey.get(get)), { route, operation: 'get', credentialRoute: 'reference' });
    }
    const created = new Map();
    for (const route of ['gecko-stock', 'gecko-probe', 'credential-manager', 'fido2']) {
        const create = rp.options({ route, operation: 'create' });
        const key = authenticator();
        assert.deepEqual(rp.finish(key.create(create)), { route, operation: 'create' });
        created.set(route, { key, userId: create.publicKey.user.id });
    }
    assert.equal(new Set([...created.values()].map(({ userId }) => userId)).size, created.size);
    for (const [route, { key }] of created) {
        const get = rp.options({ route: 'reference', operation: 'get', credentialRoute: route });
        assert.deepEqual(rp.finish(key.get(get)), { route: 'reference', operation: 'get', credentialRoute: route });
    }
    assert.throws(() => rp.options({ route: 'gecko-stock', operation: 'get', credentialRoute: 'fido2' }), /invalid-credential-route/);
});

test('rejects a missing reference, app origin, foreign RP hash, changed challenge and missing UV', () => {
    const rp = relyingParty(url);
    const key = authenticator();
    assert.throws(() => rp.options({ route: 'gecko-stock', operation: 'get' }), /selected-passkey-required/);
    const create = () => rp.options({ route: 'reference', operation: 'create' });
    const attempt = create();
    assert.throws(() => rp.finish(key.create(attempt, attempt.clientDataJSON.replace(origin, 'android:apk-key-hash:test'))),
        /client-data-mismatch/);
    assert.throws(() => rp.finish(authenticator('unrelated.invalid').create(create())), /rp-id-mismatch/);
    seed(rp, key);
    const get = () => rp.options({ route: 'gecko-stock', operation: 'get' });
    const changed = get();
    assert.throws(() => rp.finish(key.get(changed, { clientData: changed.clientDataJSON.replace(changed.publicKey.challenge, 'bad') })),
        /client-data-mismatch/);
    assert.throws(() => rp.finish(key.get(get(), { flags: 0x01 })), /user-verification-required/);
});

test('rejects a signature from another key, consumable replays and expired tickets', () => {
    let elapsed = 0;
    const rp = relyingParty(url, () => elapsed);
    const key = authenticator();
    seed(rp, key);
    const get = () => rp.options({ route: 'gecko-stock', operation: 'get' });
    const options = get();
    const assertion = key.get(options);
    const different = authenticator().get(options);
    const forged = structuredClone(assertion);
    forged.credential.response.signature = different.credential.response.signature;
    assert.throws(() => rp.finish(forged), /signature-invalid/);
    assert.throws(() => rp.finish(assertion), /invalid-or-expired-challenge/);
    const valid = key.get(get());
    assert.deepEqual(rp.finish(valid), { route: 'gecko-stock', operation: 'get', credentialRoute: 'reference' });
    assert.throws(() => rp.finish(valid), /invalid-or-expired-challenge/);
    const stale = key.get(get());
    elapsed = 120_000;
    assert.throws(() => rp.finish(stale), /invalid-or-expired-challenge/);
});

test('HTTP fixture keeps synthetic ceremonies same-origin and out of logs', async t => {
    const messages = [];
    const server = fixtureServer(origin, message => messages.push(message));
    t.after(() => server.close());
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    const address = `http://127.0.0.1:${server.address().port}`;
    const request = (path, { method, headers, body } = {}) => new Promise((resolve, reject) => {
        const req = httpRequest(address + path, { method, headers: { Host: url.host, ...headers } }, response => {
            const chunks = [];
            response.on('data', chunk => chunks.push(chunk));
            response.on('error', reject);
            response.on('end', () => resolve(new Response(Buffer.concat(chunks), {
                status: response.statusCode, headers: response.headers,
            })));
        });
        req.on('error', reject);
        req.end(body);
    });
    const post = (path, body, caller = origin) => request(path, { method: 'POST',
        headers: { 'Content-Type': 'application/json', Origin: caller }, body: JSON.stringify(body) });
    assert.equal((await fetch(address + '/gecko-stock')).status, 400);
    const page = await request('/gecko-stock');
    assert.equal(page.status, 200);
    assert.match(page.headers.get('Content-Security-Policy'), /frame-ancestors 'none'/);
    assert.match(await page.text(), /Create fixture passkey/);
    assert.equal((await request('/.well-known/assetlinks.json')).status, 404);
    const data = { route: 'reference', operation: 'create' };
    assert.equal((await post('/options', data, 'https://unrelated.invalid')).status, 400);
    const options = await (await post('/options', data)).json();
    const credential = authenticator().create(options);
    assert.equal((await post('/finish', credential)).status, 200);
    assert.deepEqual(messages, ['B26 request rejected unexpected-host', 'B26 request rejected unexpected-origin',
        'B26 reference create verified']);
    assert.ok(!messages.join(' ').includes(options.publicKey.challenge));
});
