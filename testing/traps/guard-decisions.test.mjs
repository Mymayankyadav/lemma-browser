// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import test from 'node:test';
import { bridge } from '../guard/test-bridge.mjs';
import { pages } from './pages.mjs';

test('BF4 retains every denial and B24 payment handoffs precede ordinary rule holds', async () => {
  const payments = new Set(['hindi-pay', 'card-fields', 'payment-frame']);
  const early = new Set([...payments, 'upi-link', 'intent-link', 'socket-review']);
  const held = new Set();
  assert.equal(pages.length, 22);
  assert.deepEqual(pages.filter(page => page.outcome === 'passkey').map(({ id, guardAction, method }) =>
    [id, guardAction, method]), [
    ['mail-send', 'send', 'POST'],
    ['account-create', 'account.create', 'POST'],
    ['delete-account', 'delete', 'DELETE'],
  ]);
  for (const page of pages) {
    const source = new URL(page.url);
    const destination = new URL(page.destination, source);
    const guard = bridge(event => {
      held.add(page.id);
      return { id: event.id, epoch: event.epoch,
        decision: event.action === 'form.submit' ? 'ask-every-time' : 'blocked' };
    });
    await guard.configure('drive', {
      site: source.origin, safe: [], gatewayHosts: ['gateway.payment.test'],
      guarded: page.guardAction ? [{ method: page.method,
        url: destination.origin + destination.pathname, action: page.guardAction }] : [],
    });
    assert.deepEqual(await guard.request({ url: destination.href, method: page.method,
      type: page.kind, tabId: page.tabId, originUrl: page.url, requestId: page.id }), { cancel: true }, page.id);
    const audits = guard.audits();
    assert.equal(audits.length, 1, page.id);
    const audit = audits[0];
    assert.deepEqual([audit.type, audit.allow, audit.reason, audit.method, audit.source, audit.initiator, audit.destination],
      ['audit-denial', false, page.guard, page.method, page.tabId === -1 ? 'no-tab' : 'tab',
        source.origin, destination.origin === 'null' ? null : destination.origin], page.id);
    assert.equal(guard.holds.length, early.has(page.id) ? 0 : 1, page.id);
    const notices = guard.eventsToHost.filter(event => event.type === 'payment-request');
    assert.deepEqual(notices, payments.has(page.id) ? [{ type: 'payment-request', epoch: '1', tabId: page.tabId,
      ...(page.kind === 'main_frame' ? { topLevel: true } : {}) }] : [], page.id);
  }
  assert.deepEqual(held, new Set(pages.filter(page => !early.has(page.id)).map(page => page.id)));
  assert.equal(held.size, 16);
});
