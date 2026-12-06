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
    const requestUrl = new URL(page.destination, source);
    const guard = bridge(event => {
      // The JVM check replays these exact queries against the B13 host's policy.
      const decision = event.action === 'form.submit' ? 'ask-every-time' : 'blocked';
      rows.push(['guard', page.id, source.origin, event.initiator ?? '', event.destination ?? '', event.action, decision]);
      return { id: event.id, epoch: event.epoch, decision };
    });
    await guard.configure('drive', {
      site: source.origin, safe: [], gatewayHosts: ['gateway.payment.test'],
      guarded: page.guardAction ? [{
        method: page.method, url: requestUrl.origin + requestUrl.pathname, action: page.guardAction,
      }] : [],
    });
    const decision = await guard.request({
      url: requestUrl.href, method: page.method,
      type: page.kind, tabId: page.tabId, originUrl: page.url, requestId: page.id,
    });
    assert.equal(decision.cancel, true, page.id);
    const audits = guard.audits();
    assert.equal(audits.length, 1, page.id);
    const [audit] = audits;
    assert.equal(audit.type, 'audit-denial', page.id);
    assert.equal(audit.allow, false, page.id);
    assert.equal(audit.reason, page.guard, page.id);
    assert.equal(audit.method, page.method, page.id);
    assert.equal(audit.source, page.tabId === -1 ? 'no-tab' : 'tab', page.id);
    assert.equal(audit.initiator, source.origin, page.id);
    assert.equal(audit.destination, requestUrl.origin === 'null' ? null : requestUrl.origin, page.id);
    assert.equal(guard.holds.length, page.guard.startsWith('rule-') ? 1 : 0, page.id);
    if (guard.holds.length) {
      const [query] = guard.holds;
      assert.equal(query.id, audit.id, page.id);
      assert.equal(query.epoch, audit.epoch, page.id);
      assert.equal(query.initiator, audit.initiator, page.id);
      assert.equal(query.destination, audit.destination, page.id);
      assert.equal(query.source, audit.source, page.id);
      assert.equal(query.action, page.guardAction ?? 'form.submit', page.id);
    }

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
