// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { installGuard, NATIVE_APP } from '../../guard-extension/guard/src/main/assets/lemma-guard/guard.mjs';

const events = () => {
  let handler;
  return {
    addListener: listener => { handler = listener; },
    emit: (...args) => handler(...args),
  };
};

export function auditStorage() {
  const records = new Map();
  return {
    get: async () => Object.fromEntries(records),
    set: async changes => { for (const [key, value] of Object.entries(changes)) records.set(key, structuredClone(value)); },
    remove: async key => { records.delete(key); },
  };
}

export function bridge(decide, {
  audit = message => ({ id: message.id, epoch: message.epoch, audited: true }),
  storage = auditStorage(),
  ...options
} = {}) {
  const eventsToHost = [];
  const holds = [];
  const requests = events();
  const headers = events();
  let reconnect;
  const port = {
    onDisconnect: events(),
    onMessage: events(),
    postMessage: message => eventsToHost.push(message),
  };
  const api = {
    storage: { local: storage },
    webRequest: {
      onHeadersReceived: headers,
      onCompleted: events(),
      onErrorOccurred: events(),
      onBeforeRequest: {
        addListener: (handler, filter, flags) => {
          assert.deepEqual(filter, { urls: ['<all_urls>'] });
          assert.deepEqual(flags, ['blocking']);
          requests.addListener(handler);
        },
      },
    },
    runtime: {
      connectNative: name => {
        assert.equal(name, NATIVE_APP);
        return port;
      },
      sendNativeMessage: (name, message) => {
        assert.equal(name, NATIVE_APP);
        if (message.type === 'audit-before-release' || message.type === 'audit-denial') {
          const record = reply => {
            if (reply?.audited) eventsToHost.push({ ...message, type: 'audit' });
            return reply;
          };
          const result = audit(message);
          return result instanceof Promise ? result.then(record) : record(result);
        }
        holds.push(message);
        return decide(message);
      },
    },
  };
  installGuard(api, { retry: callback => { reconnect = callback; }, ...options });
  let epoch = 0;
  return {
    eventsToHost, holds,
    audits: () => eventsToHost.filter(event => event.type === 'audit'),
    request: requests.emit,
    headers: headers.emit,
    disconnect: () => port.onDisconnect.emit(),
    reconnect: () => reconnect(),
    configure: (mode, fields = {}) => port.onMessage.emit({
      type: 'configure', mode, epoch: String(++epoch), ...fields,
    }),
  };
}
