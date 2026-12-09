// SPDX-License-Identifier: MPL-2.0
import { createHash, createPublicKey, randomBytes, verify } from 'node:crypto';

const routes = new Set(['reference', 'gecko-stock', 'gecko-probe', 'credential-manager', 'fido2']);
const sha256 = value => createHash('sha256').update(value).digest();
const nonce = () => randomBytes(32).toString('base64url');
const verifiedUser = 0x01 | 0x04;

export function requireFixture(condition, reason) {
    if (!condition) throw new FixtureError(reason);
}

export class FixtureError extends Error {}

function binary(value) {
    requireFixture(typeof value === 'string' && /^[A-Za-z0-9_-]+$/.test(value), 'invalid-encoding');
    const bytes = Buffer.from(value, 'base64url');
    requireFixture(bytes.toString('base64url') === value, 'invalid-encoding');
    return bytes;
}

// WebAuthn none attestation and an ES256 COSE key need only definite CBOR maps,
// integer labels, text and byte strings. This reader is scoped to those values.
function cbor(bytes) {
    let offset = 0;
    function take(length) {
        requireFixture(length <= bytes.length - offset, 'invalid-attestation');
        const value = bytes.subarray(offset, offset + length);
        offset += length;
        return value;
    }
    function read(depth) {
        requireFixture(depth < 6, 'invalid-attestation');
        const initial = take(1)[0];
        const major = initial >> 5;
        const additional = initial & 31;
        let length = additional;
        if (additional === 24) length = take(1)[0];
        if (additional === 25) length = take(2).readUInt16BE();
        requireFixture(additional <= 25, 'invalid-attestation');
        switch (major) {
            case 0: return length;
            case 1: return -1 - length;
            case 2: return take(length);
            case 3: return take(length).toString('utf8');
            case 5: {
                requireFixture(length <= 16, 'invalid-attestation');
                const entries = new Map();
                for (let i = 0; i < length; i++) {
                    const key = read(depth + 1);
                    requireFixture(typeof key === 'number' || typeof key === 'string', 'invalid-attestation');
                    requireFixture(!entries.has(key), 'invalid-attestation');
                    entries.set(key, read(depth + 1));
                }
                return entries;
            }
            default: throw new FixtureError('invalid-attestation');
        }
    }
    return { value: read(0), get remaining() { return bytes.length - offset; } };
}

function authenticatorData(data, rpId) {
    requireFixture(Buffer.isBuffer(data) && data.length >= 37, 'invalid-authenticator-data');
    requireFixture(data.subarray(0, 32).equals(sha256(rpId)), 'rp-id-mismatch');
    requireFixture((data[32] & verifiedUser) === verifiedUser, 'user-verification-required');
    return data;
}

function registration(response, rpId, id) {
    const attestation = cbor(binary(response.attestationObject));
    const object = attestation.value;
    requireFixture(object instanceof Map && attestation.remaining === 0 &&
        object.get('fmt') === 'none' && object.get('attStmt') instanceof Map &&
        object.get('attStmt').size === 0, 'expected-none-attestation');
    const data = authenticatorData(object.get('authData'), rpId);
    requireFixture((data[32] & 0x40) !== 0 && data.length >= 55, 'invalid-attestation');
    const end = 55 + data.readUInt16BE(53);
    requireFixture(end < data.length && data.subarray(55, end).equals(id), 'credential-id-mismatch');
    const cose = cbor(data.subarray(end));
    const key = cose.value;
    requireFixture(key instanceof Map && key.get(1) === 2 && key.get(3) === -7 && key.get(-1) === 1,
        'expected-es256');
    const x = key.get(-2);
    const y = key.get(-3);
    requireFixture(Buffer.isBuffer(x) && x.length === 32 && Buffer.isBuffer(y) && y.length === 32,
        'invalid-public-key');
    try {
        return createPublicKey({ key: { kty: 'EC', crv: 'P-256', x: x.toString('base64url'),
            y: y.toString('base64url') }, format: 'jwk' });
    } catch {
        throw new FixtureError('invalid-public-key');
    }
}

export function fixtureOrigin(value) {
    const url = new URL(value);
    requireFixture(value === url.origin && (value === 'http://localhost:8876' ||
        /^https:\/\/[a-z0-9-]+(?:\.[a-z0-9-]+)+$/.test(value)), 'invalid-fixture-origin');
    return url;
}

export function relyingParty(url, now = Date.now) {
    const { origin, hostname: rpId } = url;
    const tickets = new Map();
    const credentials = new Map();
    const users = new Map([...routes].map(route => [route, nonce()]));
    return {
        options({ route, operation, credentialRoute = 'reference' }) {
            requireFixture(routes.has(route) && (operation === 'create' || operation === 'get'), 'invalid-operation');
            const create = operation === 'create';
            requireFixture(credentialRoute === 'reference' || (!create && route === 'reference' && routes.has(credentialRoute)),
                'invalid-credential-route');
            const expected = credentials.get(credentialRoute);
            requireFixture(create || expected, 'selected-passkey-required');
            const challenge = nonce();
            const publicKey = { challenge, timeout: 60_000 };
            if (create) {
                Object.assign(publicKey, {
                    rp: { id: rpId, name: 'Lemma B26 fixture' },
                    user: { id: users.get(route), name: `b26-${route}`, displayName: `B26 ${route}` },
                    pubKeyCredParams: [{ type: 'public-key', alg: -7 }],
                    authenticatorSelection: { authenticatorAttachment: 'platform', residentKey: 'required',
                        requireResidentKey: true, userVerification: 'required' },
                    attestation: 'none',
                });
            } else {
                Object.assign(publicKey, { rpId, userVerification: 'required',
                    allowCredentials: [{ type: 'public-key', id: expected.id, transports: ['internal'] }] });
            }
            for (const [id, entry] of tickets) if (entry.expires <= now()) tickets.delete(id);
            requireFixture(tickets.size < 32, 'too-many-pending-challenges');
            const ticket = nonce();
            const type = `webauthn.${operation}`;
            tickets.set(ticket, { route, type, challenge, expected, credentialRoute, expires: now() + 120_000 });
            return { ticket, publicKey, clientDataJSON: JSON.stringify({ type, challenge, origin, crossOrigin: false }) };
        },
        finish({ ticket, credential }) {
            const pending = tickets.get(ticket);
            tickets.delete(ticket);
            requireFixture(pending && pending.expires > now(), 'invalid-or-expired-challenge');
            requireFixture(credential?.type === 'public-key' && credential.response, 'invalid-credential');
            const id = binary(credential.id);
            requireFixture(id.equals(binary(credential.rawId)), 'credential-id-mismatch');
            const { response } = credential;
            const clientBytes = binary(response.clientDataJSON);
            let client;
            try { client = JSON.parse(clientBytes.toString('utf8')); }
            catch { throw new FixtureError('invalid-client-data'); }
            requireFixture(client?.type === pending.type && client.challenge === pending.challenge &&
                client.origin === origin && (client.crossOrigin === false || client.crossOrigin === undefined),
                'client-data-mismatch');
            if (pending.type === 'webauthn.create') {
                const key = registration(response, rpId, id);
                credentials.set(pending.route, { id: credential.id, key });
                return { route: pending.route, operation: 'create' };
            }
            requireFixture(credential.id === pending.expected.id, 'selected-credential-mismatch');
            const data = authenticatorData(binary(response.authenticatorData), rpId);
            const signed = Buffer.concat([data, sha256(clientBytes)]);
            requireFixture(verify('sha256', signed, pending.expected.key, binary(response.signature)), 'signature-invalid');
            return { route: pending.route, operation: 'get', credentialRoute: pending.credentialRoute };
        },
    };
}
