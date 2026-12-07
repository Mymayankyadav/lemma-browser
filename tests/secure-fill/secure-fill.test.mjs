// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { fixtureBrowser } from '../browser-fixture.mjs';

const b12 = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const secure = new URL('../../secure-fill/web/', import.meta.url);
const scripts = await Promise.all([
  [b12, 'input-boundary.js'], [secure, 'secure-key-boundary.js'], [b12, 'privacy.js'], [secure, 'fill-fields.js'],
  [b12, 'page-map.js'], [b12, 'page-capture.js'], [b12, 'page-input.js'], [secure, 'secure-input.js'],
].map(([root, file]) => readFile(new URL(file, root), 'utf8')));

const html = await readFile(new URL('./fixtures/fill.html', import.meta.url), 'utf8');
const shadowSupport = 'Object.defineProperty(Element.prototype,"openOrClosedShadowRoot",{get(){return this.shadowRoot;}});';

async function fixture(t, pages = { '/': html }) {
  const browser = await fixtureBrowser(t, pages, [shadowSupport, ...scripts]);
  await browser.load('/');
  const isolated = expression => browser.evaluate(expression, true);
  function read(scope = 'page', enabled = true) {
    return isolated(`lemmaPageMap.read({scope:'${scope}',secureFill:${enabled}})`);
  }
  async function ref(selector) {
    return isolated(`(() => {
      const page = lemmaPageMap.read({scope:'page', secureFill:true});
      const item = page.elements.find(entry => lemmaPageMap.currentTarget(entry.ref, page.id)?.node.matches(${JSON.stringify(selector)}));
      return item && { ref:item.ref, snapshot:page.id, kind:item.name === 'Password field' ? 'password' : 'code' };
    })()`);
  }
  async function op(name, options) {
    return isolated(`lemmaPageInput.handle('input-secure-${name}',${JSON.stringify(options)})`);
  }
  async function key(digit) {
    const key = String(digit);
    const parameters = { key, code: 'Digit' + key, windowsVirtualKeyCode: 48 + digit };
    await browser.command('Input.dispatchKeyEvent', { ...parameters, type: 'keyDown', text: key });
    await browser.command('Input.dispatchKeyEvent', { ...parameters, type: 'keyUp' });
  }
  async function arm(ticket, count = 4) {
    assert.equal(await op('arm', { ticket, count }), true);
    await isolated('new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))');
    assert.equal(await op('keys-ready', { ticket }), true);
  }
  async function fillCode(target, code, split = false) {
    const { ticket } = await op('prepare', await ref(target));
    await arm(ticket, code.length);
    for (const [index, digit] of Array.from(code).entries()) {
      const box = split ? index : 0;
      assert.equal(await op('digit', { ticket, index: box, count: split ? 0 : index }), true);
      await key(Number(digit));
      assert.equal(await op('receipt', { ticket, index: box }), true);
    }
    assert.equal(await op('clear', { ticket, complete: true }), true);
  }
  return { browser, isolated, read, ref, op, key, arm, fillCode };
}

test('the opted-in map identifies exact and English/Hindi numeric fields, and 4–8 split boxes', async t => {
  const { ref, op, read } = await fixture(t);
  const ordinary = await read('page', false);
  const numeric = ordinary.elements.find(entry => entry.name === 'Code' && entry.type === 'number');
  assert.ok(numeric);
  assert.equal(numeric.value, undefined);
  assert.equal(ordinary.elements.filter(entry => entry.name === 'One-time code' && entry.role === 'textbox').length, 0);
  const page = await read();
  assert.equal(page.elements.filter(entry => entry.name === 'One-time code').length, 15);
  assert.equal(page.elements.filter(entry => entry.name === 'Password field').length, 1);
  for (const selector of ['#explicit', '#english', '#hindi']) {
    assert.equal((await op('prepare', await ref(selector))).boxes, 1);
  }
  assert.equal((await op('prepare', await ref('#first'))).boxes, 4);
  assert.equal((await op('prepare', await ref('#eight > :last-child'))).boxes, 8);
  assert.equal((await op('prepare', await ref('#password'))).boxes, 1);
  assert.equal(await op('prepare', await ref('#ordinary')), null);
  assert.equal(await op('prepare', await ref('#postal')), null);
});

test('labelled split codes fill through field wrappers in document order', async t => {
  const labelBoxes = type => Array.from({ length: 6 }, (_, index) =>
    `<label><span>Digit ${index + 1}</span><input maxlength="1" type="${type}"></label>`).join('');
  const { browser, fillCode, op, ref, read } = await fixture(t, {
    '/': `<!doctype html><style>input {width:24px}</style>
      <fieldset id="mobile"><legend>Verification code</legend>${labelBoxes('tel')}</fieldset>
      <fieldset id="message"><legend>एक बार का कोड</legend>${labelBoxes('text')}</fieldset>
      <fieldset id="post"><legend>Postal code</legend>${labelBoxes('tel')}</fieldset>`,
  });
  const page = await read();
  assert.equal(page.elements.filter(entry => entry.name === 'One-time code').length, 12);
  assert.equal(await op('prepare', await ref('#post input')), null);
  for (const group of ['mobile', 'message']) {
    await fillCode(`#${group} label:nth-of-type(3) input`, '593718', true);
    assert.equal(await browser.evaluate(`Array.from(document.querySelectorAll('#${group} input'), input => input.value).join('')`), '593718');
  }
});

test('renames, reparenting, movement and cross-origin frames invalidate the exact field', async t => {
  const { browser, op, ref, read } = await fixture(t, {
    '/': html + '<iframe id="foreign" sandbox="allow-scripts" src="/foreign"></iframe>',
    '/foreign': '<input autocomplete="one-time-code" aria-label="Foreign fixture code">',
  });
  const verifyChange = async (selector, change) => {
    const { ticket } = await op('prepare', await ref(selector));
    assert.equal(await op('current', { ticket }), true);
    await browser.evaluate(change);
    assert.equal(await op('current', { ticket }), null);
    assert.equal(await op('arm', { ticket }), null);
  };
  await verifyChange('#explicit', "document.querySelector('#explicit').name = 'other'");
  await verifyChange('#english', "document.querySelector('#english').style.transform = 'translateX(20px)'");
  await verifyChange('#first', "document.querySelector('#eight').append(document.querySelector('#first'))");
  const page = await read();
  const frame = page.elements.find(entry => entry.opaque);
  assert.ok(frame);
  assert.equal(await op('prepare', { ref: frame.ref, snapshot: page.id, kind: 'code' }), null);
  assert.doesNotMatch(JSON.stringify(page), /Foreign fixture code/);
});

test('trusted keys fill the approved field and split boxes, and the captured pixels are masked', async t => {
  const { browser, isolated, fillCode, read } = await fixture(t);
  const code = '5937';
  await fillCode('#explicit', code);
  assert.equal(await browser.evaluate("document.querySelector('#explicit').value"), code);
  assert.equal(await browser.evaluate("document.querySelector('#receipt').textContent"), 'Entered ' + code);
  const mapped = await read();
  assert.doesNotMatch(JSON.stringify(mapped), new RegExp(code));
  assert.ok(mapped.elements.some(entry => entry.name === 'One-time code' && entry.value === '••••' && entry.states.filled));

  const plan = await isolated('lemmaPageCapture.begin()');
  assert.ok(plan);
  const { data } = await browser.command('Page.captureScreenshot', { format: 'png' });
  assert.equal(await isolated(`(async () => {
    const image = new Image();
    image.src = 'data:image/png;base64,${data}';
    await image.decode();
    const canvas = new OffscreenCanvas(image.width, image.height);
    const ctx = canvas.getContext('2d');
    ctx.drawImage(image, 0, 0);
    const box = document.querySelector('#explicit').getBoundingClientRect();
    const pixel = ctx.getImageData(Math.round((box.left + box.right) / 2), Math.round((box.top + box.bottom) / 2), 1, 1).data;
    return ${JSON.stringify(plan.color)}.every((channel, index) => Math.abs(channel - pixel[index]) <= 2);
  })()`), true);
  assert.equal(await isolated(`lemmaPageCapture.end(${JSON.stringify(plan.id)})`), true);
  await fillCode('#first', code, true);
  assert.equal(await browser.evaluate("Array.from(document.querySelectorAll('#boxes input'), input => input.value).join('')"), code);
  assert.doesNotMatch(JSON.stringify(await read()), new RegExp(code));
});

test('a key redirected after editor validation never reaches another editor', async t => {
  const { browser, op, key, ref, arm } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  await arm(ticket);
  assert.equal(await op('digit', { ticket, index: 0, count: 0 }), true);
  await browser.evaluate(`{
    const alternate = document.querySelector('#ordinary');
    window.keySeen = false;
    alternate.addEventListener('keydown', () => { window.keySeen = true; });
    alternate.focus();
  }`);
  await key(9);
  assert.equal(await op('receipt', { ticket, index: 0 }), false);
  assert.equal(await browser.evaluate("window.keySeen || document.querySelector('#ordinary').value !== ''"), false);
});

test('clearing a revoked ticket after a same-document change frees the owner keyboard', async t => {
  const { browser, op, key, ref, arm, read } = await fixture(t, { '/': html, '/fragment-change': html });
  await browser.load('/fragment-change');
  const { ticket } = await op('prepare', await ref('#explicit'));
  await arm(ticket);
  assert.equal(await op('digit', { ticket, index: 0, count: 0 }), true);
  await key(5);
  assert.equal(await browser.evaluate('location.hash'), '#changed-while-filling');
  assert.equal(await browser.evaluate("document.activeElement.id"), 'ordinary');
  await key(6);
  assert.equal(await browser.evaluate("document.querySelector('#ordinary').value"), '');
  assert.equal(await op('clear', { ticket }), true);
  await key(7);
  assert.equal(await browser.evaluate("document.querySelector('#ordinary').value"), '7');
  const page = await read();
  const ownerField = page.elements.find(entry => entry.role === 'textbox' && entry.name === 'Darkroom code');
  assert.equal(ownerField.states.filled, true);
});

test('an altered or cleared approved field closes every page-data export', async t => {
  const { browser, isolated, read, fillCode } = await fixture(t);
  await fillCode('#explicit', '5937');
  await browser.evaluate("document.querySelector('#explicit').value = '4762'");
  assert.equal(await browser.evaluate("document.querySelector('#receipt').textContent"), 'Entered 5937');
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
  assert.equal(await isolated('lemmaPageMap.redactionSecrets()'), null);
  assert.equal(await isolated('lemmaPageCapture.begin()'), null);
  await browser.evaluate("document.querySelector('#explicit').remove()");
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
});

test('an in-flight digit invalidates previously screened reads and held requests', async t => {
  const { isolated, read, op, arm, ref } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  const snapshot = JSON.stringify((await read()).id);
  assert.ok(await isolated(`lemmaPageMap.validateRead(${snapshot})`));
  assert.ok(await isolated(`lemmaPageMap.heldRedactionSecrets(${snapshot})`));
  await arm(ticket);
  assert.equal(await op('digit', { ticket, index: 0, count: 0 }), true);
  assert.equal(await isolated(`lemmaPageMap.validateRead(${snapshot})`), null);
  assert.equal(await isolated(`lemmaPageMap.heldRedactionSecrets(${snapshot})`), null);
});

test('an opted-in capture still requires the credential state of its read snapshot', async t => {
  const { browser, isolated, read } = await fixture(t);
  const snapshot = JSON.stringify((await read()).id);
  assert.ok(await isolated(`lemmaPageMap.screenshotMask(undefined, ${snapshot})`));
  await browser.evaluate("document.querySelector('#password').value = 'SyntheticFixturePassword'");
  assert.equal(await isolated(`lemmaPageMap.screenshotMask(undefined, ${snapshot})`), null);
  assert.ok(await isolated('lemmaPageMap.screenshotMask()'));
});

test('a changed prefix cannot be continued or accepted as the approved code', async t => {
  const { browser, op, key, ref, arm, read } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  await arm(ticket);
  assert.equal(await op('digit', { ticket, index: 0, count: 0 }), true);
  await key(5);
  assert.equal(await op('receipt', { ticket, index: 0 }), true);
  assert.equal(await op('digit', { ticket, index: 0, count: 1 }), true);
  await browser.evaluate("document.querySelector('#explicit').setSelectionRange(0, 0)");
  await key(9);
  assert.equal(await op('receipt', { ticket, index: 0 }), false);
  assert.equal(await op('digit', { ticket, index: 0, count: 2 }), null);
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
});

test('a digit replaced after its receipt stops the next digit', async t => {
  const { browser, op, key, ref, arm, read } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#explicit'));
  await arm(ticket);
  assert.equal(await op('digit', { ticket, index: 0, count: 0 }), true);
  await key(5);
  assert.equal(await op('receipt', { ticket, index: 0 }), true);
  await browser.evaluate("document.querySelector('#explicit').value = '0'");
  assert.equal(await op('digit', { ticket, index: 0, count: 1 }), null);
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
});

test('a new opaque frame cannot receive a queued key and regains focus eligibility after release', async t => {
  const { browser, isolated, op, key, ref, arm } = await fixture(t, {
    '/': html,
    '/opaque': `<input autofocus><script>
      parent.postMessage('frame-ready', '*');
      window.addEventListener('keydown', () => parent.postMessage('frame-key', '*'));
    </script>`,
  });
  const { ticket } = await op('prepare', await ref('#explicit'));
  await arm(ticket);
  assert.equal(await op('digit', { ticket, index: 0, count: 0 }), true);
  await browser.evaluate(`new Promise(resolve => {
    const frame = document.createElement('iframe');
    frame.id = 'added';
    frame.sandbox = 'allow-scripts';
    frame.src = '/opaque';
    window.frameKeys = 0;
    window.addEventListener('message', event => {
      if (event.data === 'frame-key') window.frameKeys++;
      if (event.data === 'frame-ready') resolve();
    });
    document.body.append(frame);
  })`);
  assert.equal(await browser.evaluate("document.querySelector('#added').inert"), true);
  await browser.evaluate("document.querySelector('#added').inert = false; document.querySelector('#added').focus()");
  await key(5);
  assert.equal(await browser.evaluate('window.frameKeys'), 0);
  // After a denied key, the fence stays active until its paired release drains.
  assert.equal(await isolated(`lemmaPageInput.handle('input-secure-clear', {ticket:${ticket}})`), true);
  const restored = await browser.evaluate(`new Promise(resolve => {
    const frame = document.querySelector('#added');
    if (!frame.inert) return resolve(true);
    const observer = new MutationObserver(() => {
      if (!frame.inert) {
        observer.disconnect();
        resolve(true);
      }
    });
    observer.observe(frame, {attributes:true});
    setTimeout(() => resolve(false), 3000);
  })`);
  assert.equal(restored, true);
});

test('the password callback needs a second live proof after the manager opens', async t => {
  const { browser, isolated, op, ref, read } = await fixture(t);
  const password = await ref('#password');
  const { ticket } = await op('prepare', password);
  assert.ok(await op('password', { ticket }));
  assert.equal(await op('password-dispatch', { ticket }), true);
  await browser.evaluate("document.querySelector('#password').name = 'new-field'");
  assert.equal(await op('password-commit', { ticket }), null);
  assert.equal(await op('clear', { ticket }), true);

  const next = await op('prepare', await ref('#password'));
  assert.ok(await op('password', next));
  assert.equal(await op('password-dispatch', next), true);
  assert.equal(await op('password-commit', next), true);
  await browser.command('Input.insertText', { text: 'SyntheticFixturePassword' });
  assert.equal(await op('password-filled', next), true);
  assert.equal(await op('clear', next), true);
  assert.doesNotMatch(JSON.stringify(await read()), /SyntheticFixturePassword/);
  await browser.evaluate("document.querySelector('#password').value = ''");
  assert.equal(await isolated('lemmaPageCapture.begin()'), null);
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
});

test('a password target invalidated at native input time receives no visible data', async t => {
  const { browser, op, ref, read } = await fixture(t);
  const { ticket } = await op('prepare', await ref('#password'));
  assert.ok(await op('password', { ticket }));
  assert.equal(await op('password-dispatch', { ticket }), true);
  assert.equal(await op('password-commit', { ticket }), true);
  await browser.evaluate(`{
    const password = document.querySelector('#password');
    window.observedPassword = false;
    password.addEventListener('beforeinput', () => { window.observedPassword = true; });
    password.name = 'changed-after-native-commit';
  }`);
  await browser.command('Input.insertText', { text: 'SyntheticLatePassword' });
  assert.equal(await browser.evaluate("window.observedPassword || document.querySelector('#password').value !== ''"), false);
  assert.equal(await op('password-filled', { ticket }), null);
  await assert.rejects(read(), /secure-field-redaction-unavailable/);
});

test('a secure key lease denies new, cross-origin and replaced documents until release', async () => {
  const script = await readFile(new URL('secure-key-registry.js', secure), 'utf8');
  const listeners = {};
  const source = {
    runtime: {
      onConnect: { addListener: listener => { listeners.connect = listener; } },
      onMessage: { addListener: listener => { listeners.message = listener; } },
    },
    webRequest: { onBeforeRequest: { addListener: listener => { listeners.navigate = listener; } } },
  };
  runInNewContext(script + '\ninstallSecureKeyRegistry(api);', { api: source, URL, setTimeout, clearTimeout });
  function connect(frameId, local) {
    let receive;
    const sent = [];
    listeners.connect({
      name: 'lemma-secure-keys', sender: { frameId, tab: { id: 2 } },
      postMessage: msg => sent.push(msg),
      onMessage: { addListener: callback => { receive = callback; } },
      onDisconnect: { addListener() {} },
    });
    receive({ local });
    return { sent, ack: () => receive({ token: 'proof' }) };
  }
  const sender = { frameId: 0, tab: { id: 2 }, url: 'https://fixture.example/login' };
  const top = connect(0, true);
  const crossOrigin = connect(1, false);
  const arm = frames => listeners.message({ type: 'lemma-secure-keys-arm', token: 'proof', frames }, sender);
  assert.equal(listeners.navigate({ tabId: 2 }), undefined);
  assert.equal(await arm([1]), false);
  const granted = arm([]);
  assert.equal(top.sent.at(-1).blocked, false);
  assert.equal(crossOrigin.sent.at(-1).blocked, true);
  assert.equal(crossOrigin.sent.at(-1).leased, true);
  const submit = listeners.navigate({ tabId: 2, url: 'https://fixture.example/confirm' });
  const external = listeners.navigate({ tabId: 2, url: 'https://other.example/collect' });
  assert.equal(typeof submit.then, 'function');
  let submitted = false;
  submit.then(() => { submitted = true; });
  await Promise.resolve();
  assert.equal(submitted, false);
  assert.equal(listeners.navigate({ tabId: 3 }), undefined);
  top.ack();
  crossOrigin.ack();
  assert.equal(await granted, true);
  const replacement = connect(0, true);
  const newcomer = connect(2, true);
  assert.equal(replacement.sent.at(-1).blocked, true);
  assert.equal(newcomer.sent.at(-1).blocked, true);
  await listeners.message({ type: 'lemma-secure-keys-release', token: 'proof', complete: true }, sender);
  assert.equal((await submit).cancel, false);
  assert.equal((await external).cancel, true);
  assert.equal(replacement.sent.at(-1).blocked, false);
  assert.equal(newcomer.sent.at(-1).blocked, false);
  assert.equal(listeners.navigate({ tabId: 2 }), undefined);
  const interrupted = arm([]);
  replacement.ack();
  crossOrigin.ack();
  newcomer.ack();
  assert.equal(await interrupted, true);
  const late = listeners.navigate({ tabId: 2, url: 'https://fixture.example/confirm' });
  await listeners.message({ type: 'lemma-secure-keys-release', token: 'proof' }, sender);
  assert.equal((await late).cancel, true);
});

test('ordinary keys pass before registration and after idle port loss', async t => {
  const script = await readFile(new URL('secure-key-boundary.js', secure), 'utf8');
  const mockedRuntime = `
    let deliver, lose;
    const browser = {runtime:{connect() { return {
      onMessage:{addListener(callback) { deliver = callback; }},
      onDisconnect:{addListener(callback) { lose = callback; }},
      postMessage() {},
    }; }}};
  `;
  const browser = await fixtureBrowser(t, { '/': '<input id="owner">' }, [mockedRuntime, script]);
  await browser.load('/');
  await browser.evaluate("document.querySelector('#owner').focus()");
  const type = async key => browser.command('Input.dispatchKeyEvent', { type:'keyDown', key, text:key });
  await type('a');
  await browser.evaluate('deliver({blocked:false,leased:false}); lose()', true);
  await type('b');
  assert.equal(await browser.evaluate("document.querySelector('#owner').value"), 'ab');
  await browser.evaluate('deliver({blocked:false,leased:true}); lose()', true);
  await type('c');
  assert.equal(await browser.evaluate("document.querySelector('#owner').value"), 'ab');
});
