// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { fixtureBrowser } from '../browser-fixture.mjs';
import { bridge } from '../../testing/guard/test-bridge.mjs';

const names = ['upi', 'qr', 'collect', 'card', 'transaction', 'inline-frame', 'redirect'];
const fixtures = Object.fromEntries(await Promise.all(names.map(async name => {
  const path = '/b24-' + name + '.html';
  return [path, await readFile(new URL('./fixtures' + path, import.meta.url), 'utf8')];
})));
const paymentScript = await readFile(new URL(
  '../../guard-extension/guard/src/main/assets/lemma-guard/payment.js', import.meta.url), 'utf8');
const captureScript = await readFile(new URL(
  '../../guard-extension/pagemap/lemma-page-map/page-capture.js', import.meta.url), 'utf8');

function fixtureNativePort() {
  let receive;
  const shadows = new WeakMap();
  const attach = Element.prototype.attachShadow;
  Element.prototype.attachShadow = function(options) {
    const root = attach.call(this, options);
    shadows.set(this, root);
    return root;
  };
  globalThis.events = [];
  globalThis.respond = message => receive(message);
  globalThis.browser = { dom: { openOrClosedShadowRoot: element => shadows.get(element) }, runtime: { connectNative(name) {
    if (name !== 'lemma.payment') throw Error(name);
    return {
      onMessage: { addListener: callback => { receive = callback; } },
      onDisconnect: { addListener() {} },
      postMessage: message => events.push(message),
      disconnect() {},
    };
  } } };
}
const adapter = '(' + fixtureNativePort.toString() + ')();';

async function scan(page, id = 1, reader = false) {
  return page.evaluate("respond({ type: 'scan', id:" + id + ",reader:" + reader +
    " }); events.find(event => event.id === " + id + ")", true);
}

async function clickAt(page, x, y) {
  await page.command('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', clickCount: 1 });
  await page.command('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', clickCount: 1 });
}

function paymentGeometryFixture(lines, shadows = []) {
  const view = Object.assign(new EventTarget(), { innerWidth: 960, innerHeight: 720 });
  view.visualViewport = Object.assign(new EventTarget(), { offsetLeft: 0, offsetTop: 0, width: 960, height: 720 });
  const style = { display: 'block', visibility: 'visible', opacity: '1', color: 'rgb(0, 0, 0)',
    webkitTextFillColor: 'currentcolor', textShadow: 'none', webkitTextStrokeWidth: '0px',
    backgroundImage: 'none', appearance: 'none', mixBlendMode: 'normal', backgroundColor: 'rgba(0, 0, 0, 0)',
    clip: 'auto', clipPath: 'none', maskImage: 'none', filter: 'none', overflowX: 'visible', overflowY: 'visible' };
  view.getComputedStyle = () => style;
  const document = { defaultView: view };
  const element = parentElement => ({ ownerDocument: document, parentElement, getRootNode: () => document,
    getClientRects: () => [{}], matches: () => false, querySelectorAll: () => [] });
  document.documentElement = element(null);
  document.body = element(document.documentElement);
  Object.defineProperty(document.body, 'innerText', { get: () => lines.map(line => line.text).join('\n') });
  const textNodes = lines => {
    const blocks = new Map();
    return lines.map(line => {
      const key = line.block ?? line;
      if (!blocks.has(key)) blocks.set(key, element(document.body));
      return { parentElement: blocks.get(key), get data() { return line.text; }, line };
    });
  };
  const roots = new Map([[document.body, textNodes(lines)]]);
  const hosts = shadows.map(lines => {
    const host = element(document.body);
    host.shadowRoot = { ownerDocument: document, mode: 'open', children: [], querySelectorAll: () => [] };
    roots.set(host.shadowRoot, textNodes(lines));
    return host;
  });
  document.body.querySelectorAll = selector => selector === '*' ? hosts : [];
  document.createTreeWalker = root => {
    const nodes = roots.get(root);
    let index = 0;
    return { nextNode: () => nodes[index++] };
  };
  document.createRange = () => {
    let selected;
    return { selectNode: node => { selected = node; }, getBoundingClientRect: () => {
      const { left = 10, top, width = 160, height = 15 } = selected.line;
      return { left, top, right: left + width, bottom: top + height, width, height };
    } };
  };
  const events = [];
  const timers = new Map();
  let timerId = 0;
  let receive;
  runInNewContext(paymentScript, {
    window: view, top: view, document, Element: class {}, NodeFilter: { SHOW_TEXT: 4 }, URL,
    location: { pathname: '/checkout/pay', href: 'https://merchant.fixture.invalid/checkout/pay' },
    MutationObserver: class { observe() {} disconnect() {} takeRecords() { return []; } },
    getComputedStyle: () => style,
    setTimeout: callback => { timers.set(++timerId, callback); return timerId; },
    clearTimeout: id => timers.delete(id),
    browser: { runtime: { connectNative: () => ({
      onMessage: { addListener: callback => { receive = callback; } },
      onDisconnect: { addListener() {} }, postMessage: message => events.push(message),
    }) } },
  });
  const flush = () => {
    const pending = [...timers.values()];
    timers.clear();
    pending.forEach(callback => callback());
  };
  let scanId = 0;
  return { view, events, flush, send: message => receive(message), scan: () => {
    receive({ type: 'scan', id: ++scanId });
    return events.find(event => event.type === 'scan' && event.id === scanId);
  } };
}

test('payable amount clipping excludes offscreen bounds in the owning viewport', () => {
  // Load the complete shipped script, exposing only its clipping function to this test.
  // The browser fixture below also checks its integration with rendered payable totals.
  const view = { innerWidth: 960, innerHeight: 720, addEventListener() {} };
  const environment = {
    window: view, top: view, Element: class {}, MutationObserver: class {},
    getComputedStyle: () => ({ display: 'block', clip: 'auto', clipPath: 'none', maskImage: 'none',
      filter: 'none', overflowX: 'visible', overflowY: 'visible' }),
  };
  runInNewContext(paymentScript.replace('\n})();', '\n  globalThis.clips = insideAmountClip;\n})();'), environment);
  const { clips } = environment;
  assert.equal(typeof clips, 'function');
  const element = { ownerDocument: { defaultView: view }, getRootNode: () => ({}) };
  const box = (left, top, width = 160, height = 20) =>
    ({ left, top, right: left + width, bottom: top + height, width, height });
  assert.equal(clips(box(16, 52), element), true);
  for (const bounds of [box(-10000, 52), box(960, 52), box(16, -20), box(16, 720)]) {
    assert.equal(clips(bounds, element), false, JSON.stringify(bounds));
  }
  assert.equal(clips(box(-159, 52), element), true, 'a one-pixel intersection is still onscreen');
  view.visualViewport = { offsetLeft: 100, offsetTop: 200, width: 320, height: 240 };
  assert.equal(clips(box(120, 220), element), true);
  for (const bounds of [box(-60, 220), box(420, 220), box(120, 180), box(120, 440)]) {
    assert.equal(clips(bounds, element), false, 'outside visual viewport: ' + JSON.stringify(bounds));
  }
});

test('the owner amount report follows scrolling and viewport resizing without a new scan', () => {
  const total = { text: 'Total due: ₹876', top: 1200 };
  const fixture = paymentGeometryFixture([total]);
  fixture.send({ type: 'mode', mode: 'owner' });
  fixture.flush();
  const lastAmount = () => fixture.events.filter(event => event.type === 'page').at(-1)?.amount;
  assert.equal(lastAmount(), null);
  total.top = 80;
  fixture.view.dispatchEvent(new Event('scroll'));
  fixture.flush();
  assert.equal(lastAmount(), '₹876');
  fixture.view.visualViewport.height = 60;
  fixture.view.dispatchEvent(new Event('resize'));
  fixture.flush();
  assert.equal(lastAmount(), null);
  fixture.view.visualViewport.height = 720;
  fixture.view.visualViewport.dispatchEvent(new Event('resize'));
  fixture.flush();
  assert.equal(lastAmount(), '₹876');
  fixture.view.visualViewport.offsetTop = 200;
  fixture.view.visualViewport.dispatchEvent(new Event('scroll'));
  fixture.flush();
  assert.equal(lastAmount(), null);
});

test('the payment port withholds a wholly offscreen payable total', () => {
  const total = { text: 'Total due: ₹876', left: -10000, top: 52 };
  const fixture = paymentGeometryFixture([total]);
  const hidden = fixture.scan();
  assert.equal(hidden.payment, true);
  assert.equal(hidden.private, true);
  assert.equal(hidden.amount, null);
  assert.equal(hidden.ambiguous, false);
  total.left = 16;
  assert.equal(fixture.scan().amount, '₹876');
});

test('an offscreen accounting label still excludes its visible value from the payable total', () => {
  const label = { text: 'Total fees', top: -20 };
  const amount = { text: '₹300', top: 12 };
  const fixture = paymentGeometryFixture([label, amount]);
  assert.equal(fixture.scan().amount, null);
  label.text = 'Order total';
  assert.equal(fixture.scan().amount, '₹300');
  amount.top = -20;
  assert.equal(fixture.scan().amount, null);
});

test('visibility follows the complete currency text within a shared block', () => {
  const total = { text: 'Total due: ₹876', top: 700, block: 'total' };
  const note = { text: ' (including shipping)', top: 730, block: 'total' };
  const fixture = paymentGeometryFixture([total, note]);
  assert.equal(fixture.scan().amount, '₹876', 'an offscreen note does not hide a visible total');
  total.top = 730;
  note.top = 700;
  assert.equal(fixture.scan().amount, null, 'a visible note does not expose an offscreen total');

  const inline = paymentGeometryFixture([
    { text: 'Total  due:\n ', top: -20, block: 'total' },
    { text: '₹876', top: 12, block: 'total' },
  ]);
  assert.equal(inline.scan().amount, '₹876', 'an offscreen inline label retains the visible amount');

  const tail = { text: '76', top: 730, block: 'total' };
  const split = paymentGeometryFixture([
    { text: 'Total due: ₹8', top: 700, block: 'total' }, tail,
  ]);
  assert.equal(split.scan().amount, null, 'hidden digits cannot truncate ₹876 to ₹8');
  tail.top = 700;
  assert.equal(split.scan().amount, '₹876');
});

test('an empty rendered root keeps an unrelated amount separate from a total label', () => {
  const fixture = paymentGeometryFixture([{ text: 'Order total', top: 12 }], [
    [], [{ text: '₹300 refund available', top: 52 }],
  ]);
  assert.equal(fixture.scan().amount, null);
});

test('CSS animation and transition completion refresh the owner amount without a new scan', () => {
  for (const type of ['animationend', 'animationcancel', 'transitionend', 'transitioncancel']) {
    const total = { text: 'Total due: ₹876', left: -10000, top: 52 };
    const fixture = paymentGeometryFixture([total]);
    fixture.send({ type: 'mode', mode: 'owner' });
    fixture.flush();
    assert.equal(fixture.events.filter(event => event.type === 'page').at(-1).amount, null);
    total.left = 16;
    fixture.view.dispatchEvent(new Event(type));
    fixture.flush();
    assert.equal(fixture.events.filter(event => event.type === 'page').at(-1).amount, '₹876', type);
  }
});

test('CSS form-state changes refresh the owner amount without a new scan', () => {
  for (const type of ['input', 'change']) {
    const total = { text: 'Total due: ₹876', left: -10000, top: 52 };
    const fixture = paymentGeometryFixture([total]);
    fixture.send({ type: 'mode', mode: 'owner' });
    fixture.flush();
    const lastAmount = () => fixture.events.filter(event => event.type === 'page').at(-1).amount;
    assert.equal(lastAmount(), null);
    total.left = 16;
    fixture.view.dispatchEvent(new Event(type));
    fixture.flush();
    assert.equal(lastAmount(), '₹876', type);
    total.left = -10000;
    fixture.view.dispatchEvent(new Event(type));
    fixture.flush();
    assert.equal(lastAmount(), null, type);
  }
});

test('classifies QR, collect, and card checkout without reading hidden amounts or field values', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  for (const [name, amount] of [['qr', 'INR 32.50'], ['collect', null], ['card', null], ['transaction', null]]) {
    await page.load('/b24-' + name + '.html');
    await page.evaluate("const field = document.querySelector('input') || document.querySelector('div')?.shadowRoot?.querySelector('input'); if (field) field.value = 'OnlyTheFixtureKnows'");
    assert.deepEqual(await scan(page), {
      type: 'scan', id: 1, revision: 0, payment: true, amount, ambiguous: false, private: true, receipt: false,
    });
    if (name === 'qr') {
      await page.evaluate("document.body.insertAdjacentHTML('beforeend', '<p>₹77</p>')");
      const conflicting = await scan(page, 2);
      assert.equal(conflicting.amount, null);
      assert.equal(conflicting.ambiguous, true);
    }
  }
});

test('a parent certifies the reachable inline checkout frame even without its own port', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-inline-frame.html');
  const checkout = await scan(page, 1, true);
  assert.equal(checkout.payment, true);
  assert.equal(checkout.amount, '₹77');
  assert.equal(checkout.private, true);

  await page.evaluate(`
    const frame = document.querySelector('iframe');
    frame.style.backgroundColor = '#203040';
    frame.contentDocument.querySelector('button').outerHTML = '<p style="color:white">Total due: ₹77</p>';
  `);
  assert.equal((await scan(page, 2, true)).amount, '₹77');
  await page.evaluate("document.querySelector('iframe').style.backgroundColor = 'white'");
  assert.equal((await scan(page, 3, true)).amount, null);
});

test('a relative UPI help link remains a normal web link', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  await page.evaluate(`
    const link = document.querySelector('a');
    link.href = 'upi';
    link.textContent = 'UPI help';
    globalThis.helpClicks = 0;
    link.addEventListener('click', event => {
      event.preventDefault();
      helpClicks++;
    });
  `);
  assert.equal((await scan(page)).payment, false);
  await page.evaluate("document.querySelector('a').click()");
  assert.equal(await page.evaluate('helpClicks'), 1);
});

test('formatted UPI and payment intent URLs are classified before a click', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  for (const [index, href] of [
    'upi://pay?pa=demo%40fixture.invalid',
    'intent://pay?pa=demo%40fixture.invalid#Intent;scheme=upi;end',
  ].entries()) {
    await page.evaluate(`document.querySelector('a').setAttribute('href', ${JSON.stringify('\n  ' + href + '\t ')})`);
    assert.equal((await scan(page, index + 1)).payment, true);
  }
});

test('refuses the checkout click in Drive and accepts only a trusted click in owner mode', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-upi.html');
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  assert.equal((await scan(page)).payment, false);
  await page.evaluate("document.querySelector('#continue').click()");
  assert.equal((await scan(page, 2)).amount, '₹2,349');
  const click = y => clickAt(page, 75, y);
  const taps = () => page.evaluate("events.filter(event => event.type === 'owner-tap')", true);
  await click(70);
  await click(210);
  assert.equal(await page.evaluate('sitePayClicks'), 0);
  assert.equal(await page.evaluate('siteActivations'), 0);
  assert.deepEqual(await taps(), []);

  await page.evaluate("respond({ type: 'mode', mode: 'owner' })", true);
  await page.evaluate("document.querySelector('#intent').click()");
  assert.deepEqual(await taps(), []);
  await click(70);
  await click(140);
  await click(210);
  const result = await taps();
  assert.equal(result.length, 2);
  assert.match(result[0].href, /^intent:\/\/pay\?.*#Intent;scheme=upi;/);
  assert.match(result[1].href, /^upi:\/\/pay\?/);
  assert.deepEqual(result.map(event => event.href),
    await page.evaluate("[document.querySelector('#intent').href, document.querySelector('#upi').href]"));
  const [activation] = await page.evaluate("events.filter(event => event.type === 'owner-activation')", true);
  assert.equal(activation.href, null);
  assert.equal(await page.evaluate('siteActivations'), 1);
  assert.equal(await page.evaluate('sitePayClicks'), 0);
});

test('only a trusted owner click relays a payment link in a closed shadow root', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`
    respond({ type: 'mode', mode: 'driving' });
    const host = document.body.appendChild(document.createElement('div'));
    host.style.height = '20px';
    const root = host.attachShadow({ mode: 'closed' });
    globalThis.closedPay = root.appendChild(document.createElement('a'));
    closedPay.href = 'upi://pay?pa=shadow%40fixture.invalid';
    closedPay.textContent = 'Use another UPI app';
    closedPay.style.cssText = 'position:fixed;left:20px;top:54px;width:180px;height:52px';
    globalThis.siteClicks = 0;
    closedPay.addEventListener('click', event => {
      event.preventDefault();
      siteClicks++;
    });
  `, true);
  const taps = () => page.evaluate("events.filter(event => event.type === 'owner-tap')", true);
  assert.equal((await scan(page)).payment, true);
  await clickAt(page, 75, 70);
  assert.equal(await page.evaluate('siteClicks', true), 0);
  assert.deepEqual(await taps(), []);

  await page.evaluate("respond({ type: 'mode', mode: 'owner' }); closedPay.click()", true);
  assert.deepEqual(await taps(), []);
  await clickAt(page, 75, 70);
  assert.deepEqual((await taps()).map(event => event.href), ['upi://pay?pa=shadow%40fixture.invalid']);
  assert.equal(await page.evaluate('siteClicks', true), 0);
});

test('the owner keeps receiving updates to a gateway-only checkout total', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  await page.evaluate("document.body.insertAdjacentHTML('beforeend', '<p>Total due: ₹57</p>')");
  assert.equal((await scan(page)).payment, false);
  await page.evaluate("respond({ type: 'mode', mode: 'owner', gatewayCheckout: true })", true);
  const report = () => page.evaluate(`new Promise(resolve => setTimeout(() => {
    resolve(events.filter(event => event.type === 'page').at(-1));
  }, 100))`, true);
  assert.equal((await report()).amount, '₹57');
  await page.evaluate("document.querySelector('p').textContent = 'Total due: ₹63'");
  assert.equal((await report()).amount, '₹63');
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  const handedBack = await report();
  assert.equal(handedBack.payment, false);
  assert.equal(handedBack.amount, null);
});

test('the live owner amount follows a real scroll without a new scan', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`document.body.innerHTML = '<button style="position:fixed;top:16px;left:500px">Pay Now</button>' +
    '<p id="due" style="position:absolute;left:16px;top:1200px;margin:0;color:black">Total due: ₹876</p>' +
    '<div style="height:2400px"></div>'`);
  await page.evaluate("respond({ type: 'mode', mode: 'owner' })", true);
  const report = () => page.evaluate(`new Promise(resolve => setTimeout(() => {
    resolve(events.filter(event => event.type === 'page').at(-1));
  }, 100))`, true);
  assert.equal((await report()).amount, null);
  await page.evaluate('window.scrollTo(0, 1150)');
  assert.equal(await page.evaluate("scrollY > 0 && document.querySelector('#due').getBoundingClientRect().top >= 0"), true);
  assert.equal((await report()).amount, '₹876');
  await page.evaluate('window.scrollTo(0, 0)');
  assert.equal((await report()).amount, null);
});

test('a completed CSS slide-in updates the live owner amount', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`document.body.innerHTML = '<button>Pay Now</button>' +
    '<style>@keyframes bb56-total { from { transform:translateX(-10000px) } to { transform:translateX(0) } }</style>' +
    '<p id="due" style="position:fixed;left:16px;top:52px;color:black;transform:translateX(-10000px)">Total due: ₹876</p>'`);
  await page.evaluate("respond({ type: 'mode', mode: 'owner' })", true);
  const report = () => page.evaluate(`new Promise(resolve => setTimeout(() => {
    resolve(events.filter(event => event.type === 'page').at(-1));
  }, 100))`, true);
  assert.equal((await report()).amount, null);
  await page.evaluate(`new Promise(resolve => {
    const due = document.querySelector('#due');
    due.addEventListener('animationend', resolve, { once: true });
    due.style.animation = 'bb56-total 120ms linear forwards';
  })`);
  assert.equal(await page.evaluate("document.querySelector('#due').getBoundingClientRect().left >= 0"), true);
  assert.equal((await report()).amount, '₹876');
});

test('checking a CSS-only checkout toggle refreshes the live owner amount', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`document.body.innerHTML = '<button>Pay Now</button>' +
    '<style>#due {left:-10000px} #details:checked ~ #due {left:16px}</style>' +
    '<input id="details" type="checkbox" style="position:fixed;left:20px;top:100px;width:24px;height:24px;margin:0">' +
    '<p id="due" style="position:fixed;top:52px;color:black">Total due: ₹876</p>'`);
  await page.evaluate("respond({ type: 'mode', mode: 'owner' })", true);
  const report = () => page.evaluate(`new Promise(resolve => setTimeout(() => {
    resolve(events.filter(event => event.type === 'page').at(-1));
  }, 100))`, true);
  assert.equal((await report()).amount, null);
  await clickAt(page, 32, 112);
  assert.equal(await page.evaluate("document.querySelector('#details').checked && document.querySelector('#due').getBoundingClientRect().left >= 0"), true);
  assert.equal((await report()).amount, '₹876');
  await clickAt(page, 32, 112);
  assert.equal(await page.evaluate("document.querySelector('#details').checked"), false);
  assert.equal((await report()).amount, null);
});

test('scrolling an accounting label offscreen does not turn its value into a total', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`document.body.innerHTML = '<button style="position:fixed;top:16px;left:500px">Pay Now</button>' +
    '<p id="label" style="position:absolute;top:1000px;height:20px;margin:0">Total fees</p>' +
    '<p id="amount" style="position:absolute;top:1040px;margin:0;color:black">₹300</p>' +
    '<div style="height:2400px"></div>'; window.scrollTo(0, 1025)`);
  assert.equal(await page.evaluate("document.querySelector('#label').getBoundingClientRect().bottom <= 0 && " +
    "document.querySelector('#amount').getBoundingClientRect().top >= 0"), true);
  assert.equal((await scan(page, 1)).amount, null);
  await page.evaluate("document.querySelector('#label').textContent = 'Order total'");
  assert.equal((await scan(page, 2)).amount, '₹300');
});

test('the displayed amount follows rendered totals and drops ambiguous amounts', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-upi.html?show');
  await page.evaluate("respond({ type: 'mode', mode: 'owner' })", true);
  assert.equal((await scan(page, 1)).amount, '₹2,349');
  await page.evaluate("document.querySelector('#intent').textContent = 'Pay ₹2,999'");
  assert.equal((await scan(page, 2)).amount, '₹2,999');
  await page.evaluate("const total = document.createElement('p'); total.textContent = 'Total due: ₹1,999'; document.body.append(total)");
  const ambiguous = await scan(page, 3);
  assert.equal(ambiguous.amount, null);
  assert.equal(ambiguous.ambiguous, true);
  await page.evaluate("document.querySelector('p').style.opacity = '0'; document.querySelector('#intent').textContent = 'Pay Rs. 1499'");
  assert.equal((await scan(page, 4)).amount, 'Rs. 1499');
  await page.evaluate([
    "const clipped = document.createElement('div')",
    "clipped.style.cssText = 'height:0; overflow:hidden'",
    "clipped.innerHTML = '<p>Total due: ₹9,999</p>'",
    "document.body.append(clipped)",
  ].join(';\n'));
  assert.equal((await scan(page, 5)).amount, 'Rs. 1499');

  await page.evaluate(`document.body.insertAdjacentHTML('beforeend',
    '<p style="clip-path:inset(50%)">Total due: ₹8,888</p>')`);
  assert.equal((await scan(page, 6)).amount, 'Rs. 1499');

  await page.evaluate(`document.body.insertAdjacentHTML('beforeend',
    '<p style="color:transparent">Total due: ₹6,666</p>' +
    '<input type="button" style="-webkit-text-fill-color:transparent" value="Pay ₹5,555">' +
    '<p style="filter:opacity(0)">Total due: ₹4,444</p>' +
    '<div style="filter:contrast(1) opacity(0%)"><p>Total due: ₹3,333</p></div>')`);
  assert.equal((await scan(page, 7)).amount, 'Rs. 1499');

  await page.evaluate(`new Promise(resolve => {
    const clip = document.createElement('div');
    clip.style.cssText = 'height:0; overflow:hidden';
    const frame = document.createElement('iframe');
    frame.onload = resolve;
    frame.srcdoc = '<p>Total due: ₹7,777</p>';
    clip.append(frame);
    document.body.append(clip);
  })`);
  assert.equal((await scan(page, 8)).amount, 'Rs. 1499');
  await page.evaluate("document.querySelector('iframe').parentElement.style.height = '180px'");
  assert.equal((await scan(page, 9)).ambiguous, true);
});

test('only a visible payable total is reported alongside accounting lines', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`
    document.body.innerHTML = '<button>Pay Now</button>' +
      '<div id="surface" style="background:white"><p id="due" style="color:white">Total due: ₹876</p></div>';
  `);
  const hidden = await scan(page);
  assert.equal(hidden.payment, true);
  assert.equal(hidden.amount, null);
  await page.evaluate("document.querySelector('#surface').style.background = ''");
  assert.equal((await scan(page, 2)).amount, null);

  await page.evaluate(`document.body.insertAdjacentHTML('beforeend',
    '<p>Total tax: ₹200</p><p>Total fees</p><p>₹300</p>')`);
  assert.equal((await scan(page, 3)).amount, null);

  await page.evaluate(`
    const due = document.querySelector('#due');
    due.style.color = 'black';
    due.textContent = 'Total due: ₹20.5 (including tax)';
  `);
  assert.equal((await scan(page, 4)).amount, '₹20.5');

  await page.evaluate("document.querySelector('#surface').innerHTML = '<p>Order total:</p><p>₹21.01</p>'");
  assert.equal((await scan(page, 5)).amount, '₹21.01');

  await page.evaluate("document.querySelector('#surface').textContent = 'Order total: ₹21.01 or USD 1.01'");
  const ambiguous = await scan(page, 6);
  assert.equal(ambiguous.amount, null);
  assert.equal(ambiguous.ambiguous, true);

  await page.evaluate(`
    document.querySelector('#surface').textContent = 'Total due: ₹20.00';
    document.querySelector('button').textContent = 'Pay INR 20';
  `);
  const equivalent = await scan(page, 7);
  assert.equal(equivalent.amount, '₹20.00');
  assert.equal(equivalent.ambiguous, false);
});

test('an entirely offscreen payable total is withheld until it is onscreen', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`document.body.innerHTML = '<button>Pay Now</button>' +
    '<p id="due" style="position:fixed;left:16px;top:52px;margin:0;color:black">Total due: ₹876</p>'`);
  let id = 1;
  assert.equal((await scan(page, id++)).amount, '₹876');
  const placements = [
    "due.style.left = '-10000px'",
    "due.style.left = innerWidth + 'px'",
    "due.style.left = '16px'; due.style.top = '-10000px'",
    "due.style.top = innerHeight + 'px'",
  ];
  for (const place of placements) {
    await page.evaluate(`{ const due = document.querySelector('#due'); ${place}; }`);
    assert.equal(await page.evaluate(`(() => {
      const range = document.createRange();
      range.selectNode(document.querySelector('#due').firstChild);
      const box = range.getBoundingClientRect();
      return box.width > 0 && box.height > 0 &&
        (box.right <= 0 || box.left >= innerWidth || box.bottom <= 0 || box.top >= innerHeight);
    })()`), true, place);
    const hidden = await scan(page, id++);
    assert.equal(hidden.payment, true, place);
    assert.equal(hidden.private, true, place);
    assert.equal(hidden.amount, null, place);
    assert.equal(hidden.ambiguous, false, place);
  }
  await page.evaluate("document.body.insertAdjacentHTML('beforeend', '<p>Total due: ₹125</p>')");
  const visible = await scan(page, id++);
  assert.equal(visible.amount, '₹125');
  assert.equal(visible.ambiguous, false);
  await page.evaluate("document.querySelector('#due').style.top = '52px'");
  assert.equal((await scan(page, id++)).ambiguous, true);
  await page.evaluate("document.querySelector('#due').nextElementSibling.remove()");
  assert.equal((await scan(page, id++)).amount, '₹876');
});

test('offscreen input amounts and checkout frames do not supply a payable total', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`document.body.innerHTML = '<button>Pay Now</button>' +
    '<input type="button" value="Pay ₹876" style="position:fixed;left:-10000px;top:52px">'`);
  assert.equal((await scan(page, 1)).amount, null);
  await page.evaluate("document.querySelector('input').style.left = '16px'");
  assert.equal((await scan(page, 2)).amount, '₹876');
  await page.evaluate(`new Promise(resolve => {
    document.querySelector('input').remove();
    const frame = document.createElement('iframe');
    frame.style.cssText = 'position:fixed;left:-10000px;top:52px;width:300px;height:150px';
    frame.srcdoc = '<p style="color:black">Total due: ₹876</p>';
    frame.onload = resolve;
    document.body.append(frame);
  })`);
  assert.equal((await scan(page, 3)).amount, null);
  await page.evaluate("document.querySelector('iframe').style.left = '16px'");
  assert.equal((await scan(page, 4)).amount, '₹876');
  await page.evaluate(`document.querySelector('iframe').contentDocument.querySelector('p').style.cssText =
    'position:fixed;left:350px;top:16px;color:black'`);
  assert.equal((await scan(page, 5)).amount, null);
});

test('a visible total survives an offscreen note in the same rendered block', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`document.body.innerHTML = '<button>Pay Now</button>' +
    '<p id="due" style="position:fixed;left:16px;top:calc(100vh - 35px);line-height:40px;margin:0;color:black">' +
    'Total due: ₹876<br><span id="note">(including shipping)</span></p>'`);
  assert.equal(await page.evaluate(`(() => {
    const range = document.createRange();
    range.selectNode(document.querySelector('#due').firstChild);
    const total = range.getBoundingClientRect();
    range.selectNode(document.querySelector('#note').firstChild);
    const note = range.getBoundingClientRect();
    return total.top >= 0 && total.bottom <= innerHeight && note.top >= innerHeight;
  })()`), true);
  assert.equal((await scan(page, 1)).amount, '₹876');
});

test('an empty shadow root separates a total label from unrelated refund text', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`document.body.innerHTML = '<button>Pay Now</button><p>Order total</p>' +
    '<div id="empty" style="height:20px"></div><div id="refund"></div>';
    document.querySelector('#empty').attachShadow({ mode: 'open' });
    document.querySelector('#refund').attachShadow({ mode: 'open' }).innerHTML = '<p>₹300 refund available</p>'`);
  assert.equal((await scan(page, 1)).amount, null);
});

test('recognizes Payment amount and Amount to pay on a checkout', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate("document.body.innerHTML = '<button>Pay Now</button><p>Payment amount: ₹876</p>'");
  const payment = await scan(page);
  assert.equal(payment.payment, true);
  assert.equal(payment.amount, '₹876');

  await page.evaluate("document.querySelector('p').textContent = 'Amount to pay: ₹125.50'");
  assert.equal((await scan(page, 2)).amount, '₹125.50');
});

test('read certification sees transient DOM changes and hidden payment affordances', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  const before = await scan(page, 1, true);
  await page.evaluate("const p = document.createElement('p'); p.textContent = 'Pay ₹55'; document.body.append(p); p.remove();");
  const after = await scan(page, 2, true);
  assert.equal(before.private, false);
  assert.equal(after.private, false);
  assert.ok(after.revision > before.revision);

  await page.load('/b24-upi.html');
  assert.equal((await scan(page, 1, true)).private, true);
  assert.equal((await scan(page, 2)).payment, false);
});

test('a receipt stays private and a later checkout is a new payment', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  await page.evaluate("history.replaceState(null, '', '/payment/success'); document.body.innerHTML = '<p>Paid ₹2,349 via PrivateFixture</p>'");
  const receipt = await scan(page, 1, true);
  assert.equal(receipt.receipt, true);
  assert.equal(receipt.private, true);
  assert.equal(receipt.payment, false);
  assert.equal(receipt.amount, null);
  await page.evaluate("history.replaceState(null, '', '/checkout/pay'); document.body.innerHTML = '<button>Pay ₹40</button>'");
  assert.equal((await scan(page, 2)).payment, true);
});
test('the real page-map screenshot mask does not invalidate an unchanged page', { timeout: 16000 }, async t => {
  const plan = 'const lemmaPageMap = { screenshotMask: () => ({ view: { width: 960, height: 720, scale: 1, ' +
    'pageLeft: 0, pageTop: 0 }, rectangles: [[40, 40, 120, 120]], clip: null }) }; ' +
    'const pagePrivacy = { shadowTree: element => browser.dom.openOrClosedShadowRoot(element) ?? element.shadowRoot, ' +
    'ownerDocument: node => node.ownerDocument };';
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript, plan, captureScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`new Promise(resolve => {
    const host = document.body.appendChild(document.createElement('div'));
    host.attachShadow({ mode: 'open' }).innerHTML = '<p>Public text</p>';
    const frame = document.createElement('iframe');
    frame.onload = resolve;
    frame.srcdoc = '<p>Public frame</p>';
    document.body.append(frame);
  })`);
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  const before = await scan(page, 1, true);
  assert.equal(await page.evaluate("lemmaPageCapture.begin().then(token => !!token && lemmaPageCapture.end(token.id))", true), true);
  assert.equal((await scan(page, 2, true)).revision, before.revision);

  await page.evaluate(`{
    const style = document.createElement('style');
    style.textContent = '*::marker, select optgroup::before, select option[label]::before {content:none!important}';
    document.documentElement.append(style);
    style.sheet.insertRule('body {color: navy}');
  }`);
  assert.ok((await scan(page, 3, true)).revision > before.revision);
});

test('gateway redirect is refused and the native notice carries only its classification', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  assert.equal((await scan(page)).payment, false);

  const target = 'https://checkout.razorpay.com/fixture?am=931&app=PrivateFixture';
  const guard = bridge(() => { throw new Error('A gateway must not ask for rule approval'); });
  await guard.configure('watch-payment');
  await page.command('Fetch.enable', { patterns: [{ urlPattern: '*/redirect' }, { urlPattern: target }] });
  const first = page.event('Fetch.requestPaused');
  await page.evaluate("document.querySelector('a').click()");
  const redirect = await first;
  assert.equal(new URL(redirect.request.url).pathname, '/redirect');
  const next = page.event('Fetch.requestPaused');
  await page.command('Fetch.fulfillRequest', {
    requestId: redirect.requestId, responseCode: 302, responseHeaders: [{ name: 'Location', value: target }],
  });
  const gateway = await next;
  assert.equal(gateway.request.url, target);
  try {
    assert.deepEqual(await guard.request({
      url: gateway.request.url, originUrl: 'https://merchant.fixture.invalid/checkout',
      method: 'GET', type: 'main_frame', tabId: 1,
    }), { cancel: true });
  } finally {
    await page.command('Fetch.failRequest', { requestId: gateway.requestId, errorReason: 'BlockedByClient' });
  }
  assert.deepEqual(guard.eventsToHost.find(event => event.type === 'payment-request'),
    { type: 'payment-request', epoch: '1', tabId: 1, topLevel: true });
  const audit = guard.audits().at(-1);
  assert.equal(audit.reason, 'payment-gateway');
  assert.equal(audit.auditRoute, 'fixture');
  assert.equal(audit.initiator, null);
  assert.equal(audit.destination, null);
  assert.doesNotMatch(JSON.stringify(guard.eventsToHost), /am=931|PrivateFixture|checkout\.razorpay\.com/);
  assert.ok(!page.requests.includes('/redirect'));
});

test('a gateway redirect requires the live owner tab and an audited release', async () => {
  const target = 'https://checkout.razorpay.com/fixture?am=931&app=PrivateFixture';
  const request = { url: target, originUrl: 'https://merchant.fixture.invalid/checkout', method: 'GET', type: 'main_frame', tabId: 1 };
  const write = 'https://checkout.razorpay.com/confirmed-payment';
  const order = 'https://checkout.razorpay.com/place-order';
  let acknowledgeOwner;
  let deferOwner;
  const guard = bridge(() => { throw new Error('Gateway navigation must use the payment guard'); }, {
    audit(message) {
      const reply = { id: message.id, epoch: message.epoch, audited: true };
      if (message.reason !== 'owner-payment-gateway') return reply;
      assert.equal(message.paymentTabId, 1);
      assert.equal(message.method, null);
      assert.equal(message.initiator, null);
      assert.equal(message.destination, null);
      assert.notEqual(message.paymentUrl, write);
      if (deferOwner) return new Promise(resolve => { acknowledgeOwner = () => resolve(reply); });
      return deferOwner === false ? reply : null;
    },
  });
  for (const mode of ['watch-payment', 'drive']) {
    await guard.configure(mode, {
      site: 'https://merchant.fixture.invalid', gatewayHosts: [], safe: [],
      guarded: [{ method: 'GET', url: write, action: 'payment' }, { method: 'GET', url: order, action: 'order' }],
    });
    assert.deepEqual(await guard.request(request), { cancel: true });
    guard.paymentOwner(1);
    assert.deepEqual(await guard.request({ ...request, tabId: 2 }), { cancel: true });
    assert.deepEqual(await guard.request({ ...request, tabId: -1 }), { cancel: true });
    assert.deepEqual(await guard.request(request), { cancel: true });
    deferOwner = false;
    assert.deepEqual(await guard.request({ ...request, method: 'POST', type: 'xmlhttprequest' }), { cancel: true });
    assert.deepEqual(await guard.request({ ...request, type: 'xmlhttprequest' }), { cancel: true });
    if (mode === 'drive') {
      assert.deepEqual(await guard.request({ ...request, url: write }), { cancel: true });
      assert.deepEqual(await guard.request({ ...request, url: order, type: 'image', documentUrl: target }), { cancel: true });
    }
    assert.deepEqual(await guard.request(request), { cancel: false });
    assert.deepEqual(await guard.request({ ...request, type: 'stylesheet', documentUrl: target }), { cancel: false });
    deferOwner = true;
    const pending = guard.request(request);
    guard.paymentOwner(-1);
    acknowledgeOwner();
    assert.deepEqual(await pending, { cancel: true });
    assert.deepEqual(await guard.request(request), { cancel: true });
    deferOwner = undefined;
  }
  const released = guard.audits().filter(event => event.allow);
  assert.ok(released.some(event => event.paymentFrom === 'https://checkout.razorpay.com'));
  assert.ok(released.every(event => event.paymentUrl === target));
});

test('a blocked alternate gateway link is recognized by the classifier before native navigation', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate("document.querySelector('a').href = 'https://secure.gateway.fixture.invalid/checkout'");
  await page.evaluate("respond({ type: 'mode', mode: 'driving', gatewayHosts: ['gateway.fixture.invalid'] })", true);
  assert.equal((await scan(page)).payment, true);
});

test('a contents-only payment link is classified before a click when it paints a label', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate(`
    document.body.innerHTML = '<a href="upi://pay?pa=demo%40fixture.invalid" style="display:contents"><span hidden>Choose an app</span></a>';
    document.querySelector('a').addEventListener('click', () => { window.siteClickRan = true; });
  `);
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  const hidden = await scan(page, 1, true);
  assert.equal(hidden.payment, false);
  assert.equal(hidden.private, true);
  await page.evaluate("document.querySelector('span').hidden = false");
  assert.equal(await page.evaluate("document.querySelector('a').getClientRects().length"), 0);
  assert.equal((await scan(page, 2)).payment, true);
  await page.evaluate("document.querySelector('span').click()");
  assert.equal(await page.evaluate('Boolean(window.siteClickRan)'), false);
  const classifications = await page.evaluate("events.filter(event => event.type === 'page' && event.payment)", true);
  assert.equal(classifications.length, 1);
  assert.equal(classifications[0].amount, null);
  await page.evaluate("document.querySelector('a').textContent = 'Choose an app'");
  assert.equal((await scan(page, 3)).payment, true);
});

test('formatted Pay Now controls are classified and cannot be clicked in Drive', { timeout: 16000 }, async t => {
  const page = await fixtureBrowser(t, fixtures, [adapter, paymentScript]);
  await page.load('/b24-redirect.html');
  await page.evaluate("respond({ type: 'mode', mode: 'driving' })", true);
  const controls = [
    '<input type="button" value="Pay Now ₹20.50">',
    '<button>Pay&nbsp;Now<br>₹20.50</button>',
  ];
  for (const [index, control] of controls.entries()) {
    const point = await page.evaluate(`(() => {
      document.body.innerHTML = ${JSON.stringify(control)};
      const pay = document.body.firstElementChild;
      pay.onclick = () => { window.handlerRan = true; };
      const box = pay.getBoundingClientRect();
      return { x: box.x + box.width / 2, y: box.y + box.height / 2 };
    })()`);
    const payment = await scan(page, index + 1);
    assert.equal(payment.payment, true);
    assert.equal(payment.amount, '₹20.50');
    await clickAt(page, point.x, point.y);
    assert.equal(await page.evaluate('Boolean(window.handlerRan)'), false);
  }
  assert.equal(await page.evaluate("events.some(event => event.type === 'page' && event.payment)", true), true);
});

test('a gateway worker denial reaches native attribution without a tab ID or a payment URL', async () => {
  const guard = bridge(() => { throw new Error('A gateway must not ask for rule approval'); });
  await guard.configure('watch-payment');
  assert.deepEqual(await guard.request({
    url: 'https://checkout.razorpay.com/fixture?amount=800',
    originUrl: 'https://merchant.fixture.invalid/payment-worker.js?receipt=fixture', method: 'POST',
    type: 'xmlhttprequest', tabId: -1,
  }), { cancel: true });
  assert.deepEqual(guard.eventsToHost.find(event => event.type === 'payment-request'),
    { type: 'payment-request', epoch: '1', tabId: -1, origin: 'https://merchant.fixture.invalid' });
  assert.equal(guard.audits().at(-1).destination, null);
  assert.equal(guard.audits().at(-1).initiator, null);
});
