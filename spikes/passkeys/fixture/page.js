// SPDX-License-Identifier: MPL-2.0
const route = location.pathname.slice(1);
const createButton = document.getElementById('create');
const getButton = document.getElementById('get');
const selection = document.getElementById('credential');
const result = document.getElementById('result');

function report(message) {
    result.textContent = message;
    document.title = `B26 ${message}`;
}

function webAuthnOptions(options) {
    const decode = value => Uint8Array.from(atob(value.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0));
    const publicKey = { ...options, challenge: decode(options.challenge) };
    if (options.user) publicKey.user = { ...options.user, id: decode(options.user.id) };
    if (options.allowCredentials) {
        publicKey.allowCredentials = options.allowCredentials.map(entry => ({ ...entry, id: decode(entry.id) }));
    }
    return publicKey;
}

function responseJSON(credential, operation) {
    const encode = bytes => btoa(String.fromCharCode(...new Uint8Array(bytes)))
        .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    const response = { clientDataJSON: encode(credential.response.clientDataJSON) };
    if (operation === 'create') {
        response.attestationObject = encode(credential.response.attestationObject);
    } else {
        response.authenticatorData = encode(credential.response.authenticatorData);
        response.signature = encode(credential.response.signature);
    }
    return { type: credential.type, id: credential.id, rawId: encode(credential.rawId), response };
}

async function post(path, body) {
    const response = await fetch(path, { method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body), redirect: 'error' });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error);
    return data;
}

async function run(operation) {
    createButton.disabled = getButton.disabled = selection.disabled = true;
    report(`${operation} started`);
    try {
        const credentialRoute = route === 'reference' && operation === 'get' ? selection.value : 'reference';
        const { ticket, publicKey } = await post('/options', { route, operation, credentialRoute });
        const credential = await navigator.credentials[operation]({ publicKey: webAuthnOptions(publicKey) });
        await post('/finish', { ticket, credential: responseJSON(credential, operation) });
        report(`${operation} verified`);
    } catch (error) {
        // DOMException.name is an API result. Provider messages can contain account details.
        const reason = error instanceof DOMException ? error.name : 'fixture-request-failed';
        report(`${operation} failed ${reason}`);
    } finally {
        createButton.disabled = getButton.disabled = selection.disabled = false;
    }
}

async function foreignRpCheck() {
    const challenge = crypto.getRandomValues(new Uint8Array(32));
    const rpId = 'unrelated.invalid';
    const failedWith = async (operation, publicKey) => {
        try { await navigator.credentials[operation]({ publicKey }); return 'resolved'; }
        catch (error) { return error instanceof DOMException ? error.name : 'unexpected-error'; }
    };
    const create = await failedWith('create', { challenge, rp: { id: rpId, name: 'B26 invalid RP' },
        user: { id: challenge, name: 'b26-invalid', displayName: 'B26 invalid' },
        pubKeyCredParams: [{ type: 'public-key', alg: -7 }], timeout: 5000 });
    const get = await failedWith('get', { challenge, rpId, timeout: 5000 });
    report(`foreign RP create ${create} get ${get}`);
}

if (!window.isSecureContext || !window.PublicKeyCredential || !navigator.credentials) {
    report('WebAuthn unavailable');
} else if (route === 'instrumentation') {
    void foreignRpCheck();
} else {
    if (route === 'reference') {
        document.getElementById('select-label').hidden = false;
        getButton.textContent = 'Sign in with selected passkey';
    }
    document.getElementById('instructions').textContent = route === 'reference'
        ? 'Create the reference in Google Password Manager, then sign in with it here.'
        : 'Sign in with the reference made in Chrome, then try creating a GeckoView passkey.';
    createButton.disabled = getButton.disabled = false;
    createButton.onclick = () => void run('create');
    getButton.onclick = () => void run('get');
    report('ready');
}
