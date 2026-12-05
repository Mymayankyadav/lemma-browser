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
  stageWhileDisconnected = false,
  ...options
} = {}) {
  const eventsToHost = [];
  const configured = new Map();
  const holds = [];
  const requests = events();
  const headers = events();
  let reconnect;
  let connected = false;
  const port = {
    onDisconnect: events(),
    onMessage: events(),
    postMessage: message => {
      eventsToHost.push(message);
      if (message.type === 'configured') {
        configured.get(message.epoch)?.();
        configured.delete(message.epoch);
      }
    },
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
        connected = true;
        return port;
      },
      sendNativeMessage: (name, message) => {
        assert.equal(name, NATIVE_APP);
        if (message.type === 'audit-before-release' || message.type === 'audit-denial') {
          if (!connected && !stageWhileDisconnected) return Promise.reject(new Error('Native delegate unavailable'));
          const record = reply => {
            if (!reply) return reply;
            const wire = {
              ...reply, auditRoute: reply.auditRoute ?? message.auditRoute,
              stored: reply.stored ?? (!message.allow && reply.audited === true),
            };
            if (wire.audited || wire.stored) eventsToHost.push({ ...message, type: 'audit' });
            return wire;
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
    disconnect: () => { connected = false; port.onDisconnect.emit(); },
    reconnect: () => reconnect(),
    configure: (mode, fields = {}) => {
      const message = { type: 'configure', mode, epoch: String(++epoch), auditRoute: 'fixture', ...fields };
      const acknowledged = new Promise(resolve => configured.set(message.epoch, resolve));
      port.onMessage.emit(message);
      return acknowledged;
    },
  };
}
