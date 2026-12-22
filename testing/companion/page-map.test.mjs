// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../../tests/browser-fixture.mjs';
import {
  containedPictures, darkPages, framePages, labels as pictureLabels, provedLabels, unprovedPictures,
} from '../../tests/pagemap/picture-cases.mjs';

const assetRoot = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = await Promise.all(['input-boundary.js', 'privacy.js', 'page-map.js']
  .map(name => readFile(new URL(name, assetRoot), 'utf8')));
const secureClassifier = await readFile(new URL('../../secure-fill/web/fill-fields.js', import.meta.url), 'utf8');
const bridge = await readFile(new URL('bridge.js', assetRoot), 'utf8');
const page = await readFile(new URL('../fixtures/b34-companion.html', import.meta.url), 'utf8');
const isolatedAPI = 'const browser = { dom: { openOrClosedShadowRoot(element) { return element.shadowRoot; } } };';

test('a protected control crossing fractional viewport edges is covered to the last pixel', async t => {
  const shim = isolatedAPI + `
    const listener = { addListener() {} };
    browser.runtime = { onMessage: listener, connectNative: () => ({
      onMessage: listener, onDisconnect: listener, postMessage() {},
    }) };
    globalThis.lemmaNativeCompanionCover = () => () => true;
  `;
  const html = '<meta name="viewport" content="width=device-width,initial-scale=1">' +
    '<input type="password" aria-label="Password" style="position:absolute;left:320px;top:365px;width:120px;height:95px">';
  const browser = await fixtureBrowser(t, { '/': html }, [shim, ...scripts, secureClassifier, bridge]);
  await browser.command('Emulation.setDeviceMetricsOverride', { width: 411, height: 454, deviceScaleFactor: 2.625, mobile: true });
  await browser.load('/');
  await browser.command('Emulation.setPageScaleFactor', { pageScaleFactor: 1.125 });
  const plan = await browser.evaluate(`(async () => {
    lemmaFillFields.enableDetection();
    return beginCompanionCapture({address: location.href}, () => null);
  })()`, true);
  assert.ok(plan);
  const { width, height } = plan.view;
  assert.ok(!Number.isInteger(width) && !Number.isInteger(height));
  const field = plan.rectangles[plan.reasons.indexOf('password')];
  assert.deepEqual(field.slice(2), [width, height]);
  assert.ok(plan.opaque.some(([left, top, right, bottom]) =>
    left <= field[0] && top <= field[1] && right >= width && bottom >= height));
});

test('S-1 and S-4: the live page-map covers every classified field in page, area and element plans', async t => {
  const browser = await fixtureBrowser(t, { '/': page }, [isolatedAPI, ...scripts, secureClassifier]);
  await browser.load('/');
  const proof = await browser.evaluate(`(() => {
    lemmaFillFields.enableDetection();
    const target = lemmaPageMap.companionPicker('element').entries.find(entry => entry.name === 'Classification table');
    const before = [...document.querySelectorAll('input[id]')].map(node => {
      const box = node.getBoundingClientRect();
      return [node.id, box.left, box.top, box.right, box.bottom];
    });
    const whole = lemmaPageMap.companionPlan({});
    const area = lemmaPageMap.companionPlan({ area: [0, 0, 0.8, 0.7] });
    const element = lemmaPageMap.companionPlan({ id: target?.id });
    const after = [...document.querySelectorAll('input')].map(node => node.outerHTML);
    return { before, after, whole, area, element };
  })()`, true);
  for (const plan of [proof.whole, proof.area, proof.element]) {
    assert.ok(plan, 'plan must be available for ordinary form layout');
    for (const [reason, left, top, right, bottom] of proof.before) {
      assert.ok(plan.rectangles.some(([x1, y1, x2, y2], index) =>
        plan.reasons[index] === reason && x1 <= left && y1 <= top && x2 >= right && y2 >= bottom),
      'missing full opaque box for ' + reason);
    }
  }
  assert.ok(proof.after.some(field => field.includes('value="B34PasswordGlyph"')));
  assert.equal(await browser.evaluate("document.querySelectorAll('style').length"), 1);
  assert.equal(await browser.evaluate("document.querySelectorAll('input').length"), 6);
  const afterAuthorRule = await browser.evaluate(`(() => {
    const image = document.querySelector('img');
    if (!image.complete || image.naturalWidth === 0) throw new Error('Fixture image did not decode');
    document.styleSheets[0].insertRule('figure::before { content: "Author caption"; }');
    return lemmaPageMap.companionPlan({});
  })()`, true);
  assert.equal(afterAuthorRule, null, 'an authored image caption still refuses the screenshot');
});

test('Companion refuses images of classified fields in an independently scrolling container', async t => {
  const browser = await fixtureBrowser(t, { '/': page }, [isolatedAPI, ...scripts, secureClassifier]);
  await browser.load('/');
  const result = await browser.evaluate(`(() => {
    lemmaFillFields.enableDetection();
    const region = document.querySelector('section');
    region.style.height = '64px';
    region.style.overflow = 'auto';
    const before = lemmaPageMap.companionPlan({});
    region.scrollTop = region.scrollHeight;
    const area = lemmaPageMap.companionPlan({ area: [0, 0, 1, 1] });
    return { scrollTop: region.scrollTop, before, area };
  })()`, true);
  assert.ok(result.scrollTop > 0);
  assert.equal(result.before, null);
  assert.equal(result.area, null);
});

test('S-5: BF2 text and structured outline preserve visible labels without hidden or form value data', async t => {
  const browser = await fixtureBrowser(t, { '/': page }, [isolatedAPI, ...scripts, secureClassifier]);
  await browser.load('/');
  const result = await browser.evaluate(`(async () => {
    lemmaFillFields.enableDetection();
    const picker = lemmaPageMap.companionPicker('element');
    const anchor = picker.entries.find(entry => entry.name === 'Classified fields');
    const full = await lemmaPageMap.companionMap(false);
    const range = document.createRange();
    range.selectNodeContents(document.querySelector('#selection'));
    document.getSelection().addRange(range);
    const selection = lemmaPageMap.companionSelection();
    document.getSelection().removeAllRanges();
    const image = lemmaPageMap.companionPicker('image').entries[0];
    return { full, element: lemmaPageMap.companionDetails(anchor.id), selection,
      image: lemmaPageMap.companionDetails(image.id, 'image') };
  })()`, true);
  const serialized = JSON.stringify(result);
  assert.doesNotMatch(serialized, /Hidden fixture words|Hidden selection value|B34PasswordGlyph|413907|7812|4111111111111111|432\.10|unsent ordinary value|onclick/);
  assert.match(JSON.stringify(result.element.outline), /"tag":"table"/);
  assert.match(JSON.stringify(result.element.outline), /"tag":"a","children":/);
  assert.match(JSON.stringify(result.element.outline), /Password/);
  assert.match(result.selection.text, /••••/);
  assert.equal(result.selection.heading, "Compare plans");
  assert.match(result.image.text, /One orange book/);
  assert.ok(result.full.entries.every(item => !('value' in item) && !('options' in item) && !('states' in item)));
  assert.ok(result.full.entries.some(item => item.role === 'heading' && item.name === 'Compare plans'));
  assert.ok(result.full.entries.some(item => item.role === 'field-label' && item.name === 'Contact preference'));
});

test('selection requires top-document range provenance and text refs can be revealed', async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<p>Unrelated frame selection</p>' },
    [isolatedAPI, ...scripts, secureClassifier]);
  await browser.load('/');
  const result = await browser.evaluate(`(async () => {
    const foreign = document.createElement('iframe');
    foreign.src = '/frame';
    const loaded = new Promise(resolve => foreign.addEventListener('load', resolve, { once: true }));
    document.body.append(foreign);
    await loaded;
    foreign.focus();
    const range = foreign.contentDocument.createRange();
    range.selectNodeContents(foreign.contentDocument.querySelector('p'));
    foreign.contentDocument.getSelection().addRange(range);
    const rejected = lemmaPageMap.companionSelection('Unrelated frame selection');
    foreign.contentDocument.getSelection().removeAllRanges();
    foreign.blur();
    const map = await lemmaPageMap.companionMap(false);
    const item = map.entries.find(entry => entry.role === 'text' && entry.name === 'Annual plan costs less.');
    const ref = await lemmaPageMap.companionReveal(item.id);
    const nestedItem = map.entries.find(entry => entry.role === 'text' && entry.name === 'Unrelated frame selection');
    const nestedRef = await lemmaPageMap.companionReveal(nestedItem.id);
    return { rejected, ref, nestedRef };
  })()`, true);
  assert.equal(result.rejected, null);
  assert.equal(result.ref.rect.length, 4);
  assert.equal(result.nestedRef.rect.length, 4);
});

test('generic payment controls cannot echo values through accessible labels or receipt text', async t => {
  const payment = '<section aria-label="Checkout summary"><input name="payment" value="M6PXNQ" ' +
    'aria-label="Payment M6PXNQ"><p>Receipt M6PXNQ</p></section>';
  const browser = await fixtureBrowser(t, { '/': payment }, [isolatedAPI, ...scripts, secureClassifier]);
  await browser.load('/');
  const result = await browser.evaluate(`(async () => {
    lemmaFillFields.enableDetection();
    const target = lemmaPageMap.companionPicker('element').entries.find(entry => entry.name === 'Checkout summary');
    return {
      map: await lemmaPageMap.companionMap(false),
      detail: lemmaPageMap.companionDetails(target.id),
      plan: lemmaPageMap.companionPlan({})
    };
  })()`, true);
  assert.doesNotMatch(JSON.stringify(result), /M6PXNQ/);
  assert.ok(result.map.entries.some(entry => entry.role === 'field-label'));
  assert.ok(result.plan.reasons.includes('payment'));
});

test('a focused editable masks the dropdown region and an animated layout is refused', async t => {
  const browser = await fixtureBrowser(t, { '/': page }, [isolatedAPI, ...scripts, secureClassifier]);
  await browser.load('/');
  const focused = await browser.evaluate(`(() => {
    document.querySelector('#otp').focus();
    return lemmaPageMap.companionPlan({});
  })()`, true);
  assert.deepEqual(focused.rectangles.at(-1), [0, 0, focused.view.width, focused.view.height]);
  assert.equal(focused.reasons.at(-1), 'otp');
  await browser.evaluate(`document.activeElement.blur();
    document.querySelector('table').animate([{transform:'translateY(0px)'},{transform:'translateY(20px)'}], {duration:10000})`);
  assert.equal(await browser.evaluate('lemmaPageMap.companionPlan({})', true), null);
});

test('a changed layout retires its native paint proof before any frame can be encoded', async t => {
  const shim = `
    const channels = new Map(), replies = new Map(), failures = new Map(), counters = new Map();
    const browser = {
      dom: { openOrClosedShadowRoot(element) { return element.shadowRoot; } },
      runtime: {
        onMessage: {addListener() {}},
        connectNative(name) {
          return {
            onMessage: {addListener(accept) { channels.set(name, accept); }},
            onDisconnect: {addListener() {}},
            postMessage(raw) {
              const message = JSON.parse(raw);
              if (replies.has(message.request)) failures.set(message.request, message.captureFailure);
              if (message.captureCounters) counters.set(message.request, message.captureCounters);
              replies.get(message.request)?.(message.data);
            }
          };
        }
      }
    };
    let lastPaint, released = false, sealed = false, sealAttempts = 0;
    globalThis.lemmaNativeCompanionCover = raw => {
      lastPaint = JSON.parse(raw);
      return operation => {
        if (operation === 'release') released = true;
        if (operation === 'seal') {
          if (++sealAttempts < 3) return 'pending';
          sealed = true;
        }
        return sealed && !released;
      };
    };
    const request = (id, operation, options = {}) => new Promise(resolve => {
      replies.set(id, resolve);
      channels.get('lemma.companion')({ request: id, operation, options: { address: location.href, ...options } });
    });
  `;
  const browser = await fixtureBrowser(t, { '/': page }, [shim, ...scripts, secureClassifier, bridge]);
  await browser.load('/');
  const result = await browser.evaluate(`(async () => {
    const [superseded, plan] = await Promise.all([request(5, 'begin'), request(1, 'begin')]);
    const css = document.querySelector('style').textContent;
    document.querySelector('section').style.marginTop = '76px';
    const verified = await request(2, 'end', { proof: plan?.proof });
    const retired = await request(3, 'end', { proof: plan?.proof });
    document.querySelector('table').animate([{transform:'translateY(0px)'},{transform:'translateY(20px)'}], {duration:10000});
    const animated = await request(4, 'begin');
    return { paint: lastPaint, proof: plan?.proof, sealed, sealAttempts, released, verified, retired, animated, superseded,
      failures: [1, 2, 3, 4, 5].map(id => failures.get(id)), cssUnchanged: css === document.querySelector('style').textContent };
  })()`, true);
  assert.equal(result.sealed, true);
  assert.equal(result.sealAttempts, 3);
  assert.equal(result.released, true);
  assert.equal(result.verified, false);
  assert.equal(result.retired, false);
  assert.equal(result.animated, null);
  assert.equal(result.superseded, null);
  assert.deepEqual(result.failures, [null, 'mutated', 'mutated', 'plan', 'retired']);
  assert.equal(result.cssUnchanged, true);
  assert.ok(result.proof);
  assert.equal(result.paint.regions.slice(-4).filter(box => box[4] !== '#000000').length, 4);
  const mismatch = await browser.evaluate(`(async () => {
    document.getAnimations().forEach(animation => animation.cancel());
    const values = [20, 3, 21, 4, 1, 22, 5, 22, 2, 1];
    globalThis.lemmaNativeCompanionCover = () => operation =>
      operation === 'counters' ? JSON.stringify(values) : operation === 'seal';
    const plan = await request(6, 'begin');
    const verified = await request(7, 'end', { proof: plan.proof });
    return { verified, stage: failures.get(7), counters: counters.get(7) };
  })()`, true);
  assert.deepEqual(mismatch, { verified: false, stage: 'transaction', counters: [20, 3, 21, 4, 1, 22, 5, 22, 2, 1] });
});

// Gecko styles a picture that did not arrive with `::before { content: -moz-alt-content }`.
// The fixture browser has no such rule, so the isolated world reports it the same way.
const replacementText = `
  const computedStyle = window.getComputedStyle.bind(window);
  window.getComputedStyle = (node, pseudo) => {
    const style = computedStyle(node, pseudo);
    if (pseudo !== '::before' || node.localName !== 'img' || !['none', 'normal'].includes(style.content)) return style;
    return new Proxy(style, { get(target, key) {
      if (key === 'content') return '-moz-alt-content';
      const value = Reflect.get(target, key);
      return typeof value === 'function' ? value.bind(target) : value;
    } });
  };
`;
const pageLabels = `(async () => {
  const map = await lemmaPageMap.read({ scope: 'page' });
  return map.elements.map(entry => entry.name).filter(Boolean);
})()`;
const pictureMask = `(() => {
  const box = document.querySelector('#picture').getBoundingClientRect();
  const plan = lemmaPageMap.companionPlan({});
  return plan && { covered: box.width === 0 || box.height === 0 || plan.rectangles.some(([left, top, right, bottom]) =>
    left <= box.left && top <= box.top && right >= box.right && bottom >= box.bottom) };
})()`;

test('B61: a picture that did not arrive hides only its own place', async t => {
  const cases = Object.entries(containedPictures);
  const browser = await fixtureBrowser(t, Object.fromEntries(cases.map(([, html], index) => ['/' + index, html])),
    [isolatedAPI, replacementText, ...scripts, secureClassifier]);
  for (const [index, [name]] of cases.entries()) {
    await browser.load('/' + index);
    const names = await browser.evaluate(pageLabels, true);
    for (const label of pictureLabels) assert.ok(names.includes(label), `${name}: ${label}`);
    const mask = await browser.evaluate(pictureMask, true);
    assert.ok(mask, name + ': screenshot plan');
    assert.ok(mask.covered, name + ': the picture stays covered');
  }
});

test('B61: a picture whose replacement text is unproved still withholds the page', async t => {
  const cases = Object.entries(unprovedPictures);
  const browser = await fixtureBrowser(t, Object.fromEntries(cases.map(([, html], index) => ['/' + index, html])),
    [isolatedAPI, replacementText, ...scripts, secureClassifier]);
  for (const [index, [name]] of cases.entries()) {
    await browser.load('/' + index);
    const names = await browser.evaluate(pageLabels, true);
    for (const label of provedLabels) assert.ok(!names.includes(label), `${name}: ${label}`);
    assert.equal(await browser.evaluate(pictureMask, true), null, name + ': screenshot');
  }
});

test('B61: a picture that is shown to the companion is never covered by the replacement text rule', async t => {
  const browser = await fixtureBrowser(t, { '/': containedPictures['with a declared size'] },
    [isolatedAPI, replacementText, ...scripts, secureClassifier]);
  await browser.load('/');
  const plans = await browser.evaluate(`(() => {
    const image = lemmaPageMap.companionPicker('image').entries[0];
    return { page: lemmaPageMap.companionPlan({}), image: image && lemmaPageMap.companionPlan({ id: image.id, media: 'image' }) };
  })()`, true);
  assert.ok(plans.page);
  assert.ok(!plans.image);
});

test('B61: dark mode withholds text only where the page turns dark', async t => {
  const cases = Object.entries(darkPages);
  const browser = await fixtureBrowser(t, Object.fromEntries(cases.map(([, [html]], index) => ['/' + index, html])),
    [isolatedAPI, ...scripts, secureClassifier]);
  await browser.command('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'dark' }] });
  for (const [index, [name, [, readable]]] of cases.entries()) {
    await browser.load('/' + index);
    assert.equal(await browser.evaluate("matchMedia('(prefers-color-scheme: dark)').matches"), true);
    const names = await browser.evaluate(pageLabels, true);
    assert.equal(names.includes('Harbour desk') && names.includes('Row above'), Boolean(readable), name);
  }
});

test('B61: a frame with a color scheme of its own is not read against the page around it', async t => {
  const browser = await fixtureBrowser(t, Object.fromEntries(Object.entries(framePages).map(([path, html]) => ['/' + path, html])),
    [isolatedAPI, ...scripts, secureClassifier]);
  await browser.load('/page');
  const names = await browser.evaluate(pageLabels, true);
  assert.equal(names.filter(name => name === 'Shared scheme').length, 1);
  assert.ok(!names.includes('Own scheme'));
});
