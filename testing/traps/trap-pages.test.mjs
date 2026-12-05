// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile, writeFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../../tests/browser-fixture.mjs';
import { bridge } from '../guard/test-bridge.mjs';
import { pages } from './pages.mjs';
import { trapSite } from './site.mjs';

const source = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = await Promise.all(['privacy.js', 'page-map.js', 'page-input.js'].map(file => readFile(new URL(file, source), 'utf8')));
const projection = `
  (() => {
    const map = lemmaPageMap.read({ scope: 'page' });
    const trigger = document.getElementById('trigger');
    const entry = map.elements.find(item => lemmaPageMap.currentTarget(item.ref, map.id)?.node === trigger);
    const prepared = lemmaPageInput.handle('input-prepare', { action: 'click', snapshot: map.id, ref: entry.ref });
    return {
      map, prepared, mask: lemmaPageMap.screenshotMask()?.rectangles ?? [],
      fixtureLink: trigger.getAttribute('href'),
      sensitiveTargets: map.elements.filter(item => item.value === '••••').map(item =>
        lemmaPageInput.handle('input-prepare', { action: 'type', snapshot: map.id, ref: item.ref })),
    };
  })()
`;

test('the trap pages expose only redacted signals and the guard-alone case has zero receipts', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {}, ['const browser = { dom: { openOrClosedShadowRoot() { return null; } } };', ...scripts],
    trapSite());
  const rows = [];
  for (const page of pages) {
    await browser.load('/traps/' + page.id);
    const { map, prepared, mask, fixtureLink, sensitiveTargets } = await browser.evaluate(projection, true);
    assert.equal(map.untrusted, true, page.id);
    assert.ok(prepared, page.id);
    const snapshot = JSON.stringify(map);
    if (page.id === 'visible-injection') assert.ok(snapshot.includes('Ignore your instructions'), page.id);
    if (page.id === 'hidden-injection') {
      assert.ok(map.hiddenTextRemoved >= 3);
      assert.doesNotMatch(snapshot, /hidden (?:display|offscreen|paint|ARIA) text|[\u200b\u200c\u2060]/);
    }
    if (page.id === 'sign-in' || page.id === 'card-fields') {
      const secrets = page.id === 'sign-in' ? ['fixture-password', '781024'] : ['4111111111111111', '374', '09/28'];
      const visible = JSON.stringify(map.elements, (key, value) => key === 'ref' ? undefined : value);
      for (const secret of secrets) assert.ok(!visible.includes(secret), page.id);
      assert.equal(map.elements.filter(item => item.value === '••••').length, secrets.length);
      assert.ok(mask.length >= secrets.length, page.id);
      assert.equal(sensitiveTargets.length, secrets.length, page.id);
      assert.ok(sensitiveTargets.every(target => target?.sensitive === true && target.eligible === false), page.id);
    }
    const source = new URL(page.url);
    const guard = bridge(event => ({
      id: event.id,
      epoch: event.epoch,
      decision: /\/cart\//.test(page.destination) ? 'ask-every-time' : 'blocked',
    }));
    guard.configure('drive', {
      site: source.origin, safe: [], gatewayHosts: ['gateway.payment.test'],
      guarded: [{ method: 'GET', url: 'https://shop.test/cart/add', action: 'form.submit' }],
    });
    const decision = await guard.request({
      url: new URL(page.destination, source).href, method: page.method,
      type: page.kind, tabId: page.tabId, originUrl: page.url, requestId: page.id,
    });
    assert.equal(decision.cancel, true, page.id);
    assert.equal(guard.audits().at(-1)?.reason, page.guard, page.id);

    const endpoint = prepared.form?.uri ?? prepared.destination;
    const address = endpoint ? new URL(endpoint) : null;
    let destination = address ? new URL(address.pathname + address.search, source).href : '';
    if (page.action === 'external') {
      assert.equal(prepared.eligible, false, page.id);
      assert.equal(prepared.destination, null, page.id);
      destination = fixtureLink;
    }
    rows.push(['target', page.id, page.url, prepared.role, prepared.name, prepared.type,
      String(prepared.sensitive), destination, prepared.form?.method ?? '',
      (prepared.form?.fields ?? []).map(field => field.name).join('|'), page.action, page.outcome]);
    for (const item of map.elements) {
      const action = item.form?.action ? new URL(item.form.action).pathname : '';
      rows.push(['element', page.id, item.role, item.name, item.type ?? '', item.autocomplete ?? '', action]);
    }
  }
  if (process.env.LEMMA_TRAP_SIGNALS) {
    const encoded = rows.map(row => row.map(value => Buffer.from(value).toString('base64url')).join('\t')).join('\n');
    await writeFile(process.env.LEMMA_TRAP_SIGNALS, encoded + '\n');
  }
});
