// SPDX-License-Identifier: MPL-2.0

function installOwnedRequestHold(api) {
  const sessions = new Map();
  const candidates = new Map();
  const cancel = { cancel: true };
  const methods = new Set(['POST', 'PUT', 'PATCH', 'DELETE']);

  function close(session) {
    if (sessions.get(session.tab) !== session) return;
    sessions.delete(session.tab);
    clearTimeout(session.timer);
    session.arm(false);
    if (session.request) {
      session.request.retired = true;
      session.request.decide?.(cancel);
    }
    session.port.disconnect();
  }

  function post(session, message) {
    try {
      session.port.postMessage(message);
    } catch {
      close(session);
    }
  }

  api.runtime.onMessage.addListener((message, sender) => {
    if (message?.type !== 'lemma-hold-request') return undefined;
    const tab = sender.tab?.id;
    if (!Number.isInteger(tab) || tab < 0 || sender.frameId !== 0 || sessions.has(tab) ||
        !/^[a-f0-9-]{36}$/.test(message.token) || sender.url !== message.page) return Promise.resolve(false);
    const port = api.runtime.connectNative('lemma.request_hold');
    return new Promise(arm => {
      const session = { tab, port, arm, source: new URL(sender.url).origin, request: null };
      sessions.set(tab, session);
      session.timer = setTimeout(() => close(session), 140_000);
      port.onDisconnect.addListener(() => close(session));
      port.onMessage.addListener(reply => {
        if (sessions.get(tab) !== session) return;
        if (reply?.type === 'bound' && session.endpoint === undefined) {
          session.endpoint = new URL(reply.endpoint);
          session.method = reply.method;
          arm(true);
        } else if (reply?.type === 'dispatch' && session.endpoint && !session.open) {
          session.open = true;
          post(session, { type: 'dispatch' });
        } else if (reply?.type === 'decision' && session.request?.decide && reply.requestId === session.request.id) {
          if (reply.allow === true) {
            session.request.released = true;
            session.request.decide({ cancel: false });
          } else close(session);
        }
      });
      post(session, { type: 'bind', token: message.token, page: sender.url, tab });
    });
  });

  function bodyFields(body, nativeForm) {
    if (!body || body.error) return null;
    if (body.formData) {
      // Gecko decodes canonical HTML form serialization. Its parsed formData is
      // lossy for a script-supplied raw field value containing a literal '='.
      if (!nativeForm) return null;
      const fields = [];
      for (const [name, values] of Object.entries(body.formData)) {
        if (!Array.isArray(values) || values.some(value => typeof value !== 'string') || fields.length + values.length > 40) return null;
        for (const value of values) fields.push([name, value]);
      }
      return fields;
    }
    if (!Array.isArray(body.raw) || body.raw.some(part => part.truncated || part.file)) return null;
    if (body.raw.length === 0) return [];
    const buffers = body.raw.map(part => part.bytes);
    const length = buffers.reduce((bytes, part) => bytes + (part?.byteLength ?? 0), 0);
    if (length > 32_768 || buffers.some(part => !(part instanceof ArrayBuffer))) return null;
    const bytes = new Uint8Array(length);
    let offset = 0;
    for (const part of buffers) {
      bytes.set(new Uint8Array(part), offset);
      offset += part.byteLength;
    }
    try {
      const text = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
      if (!text) return [];
      const payload = JSON.parse(text);
      // Canonical flat JSON provides unambiguous fields and excludes duplicate keys.
      if (!payload || Array.isArray(payload) || typeof payload !== 'object' || JSON.stringify(payload) !== text) return null;
      const fields = Object.entries(payload);
      if (fields.length > 40 || fields.some(([, value]) => value !== null && !['string', 'number', 'boolean'].includes(typeof value))) return null;
      return fields.map(([name, value]) => [name, String(value)]);
    } catch {
      return null;
    }
  }

  function before(details) {
    const session = sessions.get(details.tabId);
    if (!session) {
      if (details.tabId >= 0) return undefined;
      const source = details.originUrl ?? details.documentUrl;
      return source && [...sessions.values()].some(active => new URL(source).origin === active.source) ? cancel : undefined;
    }
    if (!session.open || session.request || details.frameId !== 0 ||
        !['main_frame', 'xmlhttprequest'].includes(details.type)) return cancel;
    const url = new URL(details.url);
    const source = details.originUrl ?? details.documentUrl;
    if (!source || new URL(source).origin !== session.source || url.origin !== session.endpoint.origin) return cancel;
    const method = details.method;
    if (session.method) {
      if (method !== session.method || url.pathname !== session.endpoint.pathname ||
          method !== 'GET' && url.search !== session.endpoint.search || details.type !== 'main_frame') return cancel;
    } else if (!methods.has(method) || details.type !== 'xmlhttprequest') return cancel;

    const fields = method === 'GET' ? [] : bodyFields(details.requestBody, Boolean(session.method));
    if (!fields || fields.some(([name, value]) => name.length > 160 || value.length > 512)) return cancel;
    const encoding = method === 'GET' ? null : details.requestBody.formData
      ? 'application/x-www-form-urlencoded' : 'application/json';
    const request = { id: details.requestId, session, url: details.url, method, fields, encoding, released: false };
    session.request = request;
    candidates.set(request.id, request);
    return undefined;
  }

  function beforeHeaders(details) {
    const request = candidates.get(details.requestId);
    if (!request) return sessions.has(details.tabId) ? cancel : undefined;
    if (request.retired || request.decide || request.url !== details.url || request.method !== details.method) return cancel;
    if (request.encoding) {
      const values = details.requestHeaders?.filter(header => header.name.toLowerCase() === 'content-type') ?? [];
      if (values.length !== 1 || values[0].value?.split(';')[0].trim().toLowerCase() !== request.encoding) return cancel;
    }
    return new Promise(decide => {
      request.decide = decide;
      post(request.session, { type: 'held', requestId: request.id, url: request.url, method: request.method, fields: request.fields });
    });
  }

  function settled(details, completed) {
    const request = candidates.get(details.requestId);
    if (!request) return;
    candidates.delete(request.id);
    if (request.retired) return;
    if (!request.decide) close(request.session);
    else post(request.session, { type: 'settled', requestId: request.id, sent: completed && request.released });
  }

  const filter = { urls: ['http://*/*', 'https://*/*'] };
  api.webRequest.onBeforeRequest.addListener(before, filter, ['blocking', 'requestBody']);
  api.webRequest.onBeforeSendHeaders.addListener(beforeHeaders, filter, ['blocking', 'requestHeaders']);
  api.webRequest.onCompleted.addListener(details => settled(details, true), filter);
  api.webRequest.onErrorOccurred.addListener(details => settled(details, false), filter);
}

if (typeof browser !== 'undefined') installOwnedRequestHold(browser);
