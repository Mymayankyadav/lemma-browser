// SPDX-License-Identifier: MPL-2.0
// B48 Part E · a page, its own frames and another site's frames, one inside the other, with the real hub and the real
// scripts of every frame. The other site is another port of the fixture host, so the browser keeps the documents apart.
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const source = file => readFile(new URL(file, root), 'utf8');

// Every frame names itself by its position in the tree, which is what the browser's own frame id does for the scripts.
const extension = `
  function frameIdOf(win) {
    const path = [];
    for (let at = win; at !== at.top; at = at.parent) {
      let index = 0;
      while (at.parent.frames[index] !== at) index++;
      path.unshift(index + 1);
    }
    return Number(path.join('') || 0);
  }
  const event = () => { const listeners = []; return { listeners, addListener: listener => listeners.push(listener) }; };
  const hub = { onConnect: event(), onMessage: event() };
  const content = event();
  const relayed = [], heard = [];
  let native, response;
  var browser = { dom: { openOrClosedShadowRoot: node => node.shadowRoot }, runtime: {
    id: 'fixture', getFrameId: node => frameIdOf(node.contentWindow), onMessage: content,
    sendMessage(message) {
      relayed.push(message);
      if (window !== window.top || ['lemma-input-fence', 'lemma-bind-native-editor'].includes(message.type)) return Promise.resolve(true);
      const sender = { id: 'fixture', tab: { id: 1 }, frameId: 0, url: location.href };
      const answers = hub.onMessage.listeners.map(listener => listener(message, sender));
      return Promise.resolve(answers.find(answer => answer !== undefined));
    },
    connectNative: app => ({ onMessage: { addListener(listener) { if (app === 'lemma.page_map') native = listener; } },
      onDisconnect: event(), disconnect() {},
      postMessage(wire) {
        const message = JSON.parse(wire);
        if (message.request) response = message;
      } }),
    connect() {
      const { port1, port2 } = new MessageChannel();
      window.top.postMessage({ fixtureConnect: true }, '*', [port2]);
      return { onMessage: { addListener(listener) { port1.onmessage = ({ data }) => listener(JSON.parse(data)); } },
        onDisconnect: event(), postMessage: message => port1.postMessage(JSON.stringify(message)), disconnect() {} };
    },
  } };
  if (window === window.top) window.addEventListener('message', ({ data, origin, source, ports: [port] }) => {
    if (!data?.fixtureConnect) return;
    for (const listener of hub.onConnect.listeners) listener({ name: 'lemma-frame',
      sender: { id: 'fixture', tab: { id: 1 }, frameId: frameIdOf(source), url: origin + '/' },
      onMessage: { addListener(receive) { port.onmessage = ({ data }) => {
        heard.push([frameIdOf(source), data]);
        receive(JSON.parse(data));
      }; } }, onDisconnect: event(),
      postMessage: message => port.postMessage(JSON.stringify(message)), disconnect() {} });
  });
  async function callAsync(operation, options) {
    response = undefined;
    await native({ request: 1, operation, options });
    return response?.data;
  }
`;
const hub = `if (window === window.top) {
  const api = { runtime: { id: 'fixture', onConnect: hub.onConnect, onMessage: hub.onMessage },
    tabs: { sendMessage: async (tab, message) => content.listeners.map(listener => listener(message, { id: 'fixture' })) } };
  ${(await source('frame-hub.js')).replace(/\nif \(typeof browser[^\n]*\n?$/, '\n')}
  installFrameHub(api);
}`;
const scripts = [await source('input-boundary.js'), extension, hub, ...await Promise.all(['frame-map.js', 'frame-input.js',
  'privacy.js', 'settle.js', 'page-map.js', 'page-capture.js', 'page-input.js', 'bridge.js'].map(source))];

const style = '<!doctype html><style>body{margin:0}button{position:absolute;width:150px;height:30px}iframe{position:absolute;border:0}</style>';
const button = (name, left, top) =>
  `<button type="button" style="left:${left}px;top:${top}px" onclick="window.top.postMessage('${name}', '*')">${name}</button>`;

async function site(t, pages) {
  const server = createServer((request, response) => {
    const body = pages[new URL(request.url, 'http://127.0.0.1').pathname];
    response.writeHead(body ? 200 : 404, { 'Content-Type': 'text/html; charset=utf-8' });
    response.end(body);
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => { server.closeAllConnections(); server.close(); });
  return 'http://127.0.0.1:' + server.address().port;
}

async function open(t, page) {
  const third = page.third && await site(t, page.third);
  const named = (pages, name, origin) => Object.fromEntries(Object.entries(pages).map(([path, body]) => [path, body.replaceAll(name, origin)]));
  const origin = await site(t, named(page.other, 'THIRD', third));
  // The third site holds a frame of the other one, whose address is known only now.
  for (const path of Object.keys(page.third ?? {})) page.third[path] = page.third[path].replaceAll('OTHER', origin);
  const browser = await fixtureBrowser(t, named(page.own, 'OTHER', origin), scripts);
  await browser.load('/');
  await browser.evaluate("window.taps = []; addEventListener('message', ({ data }) => typeof data === 'string' && taps.push(data))");
  const call = (operation, options) => browser.evaluate(
    `callAsync(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true);
  // The frames connect as they load.
  const read = async name => {
    for (let attempt = 0; ; attempt++) {
      const map = await call('read', { scope: 'viewport', screenshotMarks: true });
      if (map?.elements.some(entry => entry.name === name) || attempt === 20) return map;
      await new Promise(resolve => setTimeout(resolve, 100));
    }
  };
  // Prepare, prove and deliver one ordinary click, then say which button it reached.
  const click = async (operation, options, name) => {
    const prepared = await call(operation, options);
    assert.equal(prepared?.eligible, true, `${operation} ${name}: ${JSON.stringify(prepared)}`);
    assert.equal(prepared.name, name);
    assert.equal(prepared.frameOrigin, origin);
    const proof = await call('input-validate', { ticket: prepared.ticket });
    assert.ok(proof?.rect, `${operation} ${name} was not proved`);
    const [left, top, right, bottom] = proof.rect;
    const point = { button: 'left', x: (left + right) / 2, y: (top + bottom) / 2, clickCount: 1 };
    await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
    await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
    assert.deepEqual(await call('input-effect', { ticket: prepared.ticket }), { effective: true });
    await call('input-clear', { ticket: prepared.ticket });
    assert.deepEqual(await browser.evaluate('taps.splice(0)'), [name]);
    return prepared;
  };
  return { browser, origin, call, read, click };
}

const pointOf = async (browser, [left, top, right, bottom]) => {
  const view = await browser.evaluate('({ width: visualViewport.width, height: visualViewport.height })');
  return { kind: 'tap', fx: (left + right) / 2 / view.width, fy: (top + bottom) / 2 / view.height };
};

test('Part E Done 1–3: a control of another site inside a frame of the page itself is mapped and clicked', { timeout: 60_000 }, async t => {
  const { browser, origin, call, read, click } = await open(t, {
    own: {
      '/': `${style}${button('Top action', 10, 10)}<iframe src="/wrapper" style="left:40px;top:60px;width:300px;height:200px"></iframe>`,
      '/wrapper': `${style}${button('Wrapper action', 5, 5)}
        <iframe src="OTHER/booking" style="left:30px;top:50px;width:240px;height:400px"></iframe>`,
    },
    other: { '/booking': `${style}${button('Pick a seat', 12, 20)}${button('Past the wrapper', 12, 300)}` },
  });
  const map = await read('Pick a seat');
  const target = map.elements.find(entry => entry.name === 'Pick a seat');
  assert.ok(target, JSON.stringify(map.elements));
  assert.equal(target.frame, origin);
  assert.equal(target.where, 'in_view');
  assert.deepEqual(target.rect, [82, 130, 232, 160]);
  assert.equal(map.elements.find(entry => entry.name === 'Wrapper action').frame, undefined);
  assert.equal(map.elements.find(entry => entry.name === 'Past the wrapper'), undefined, 'the wrapper does not show it');
  const boxes = map.frames.map(frame => [frame.origin, frame.rect]);
  assert.deepEqual(boxes.find(([at]) => at === origin), [origin, [70, 110, 310, 260]], 'a screenshot must know the inner site');

  await click('input-prepare', { action: 'click', snapshot: map.id, ref: target.ref }, 'Pick a seat');
  await click('input-point-prepare', await pointOf(browser, target.rect), 'Pick a seat');
  // Keys go to the control that holds focus, through both frames.
  const key = await call('input-key-prepare', { key: 'Enter' });
  assert.equal(key?.name, 'Pick a seat');
  assert.equal(key.frameOrigin, origin);
  await call('input-clear', { ticket: key.ticket });
  // The frame is where it was proved, or nothing is delivered.
  const moved = await call('input-prepare', { action: 'click', snapshot: map.id, ref: target.ref });
  assert.equal(moved.eligible, true);
  await browser.evaluate("frames[0].document.querySelector('iframe').style.left = '60px'");
  assert.equal(await call('input-validate', { ticket: moved.ticket }), null);
});

test('Part E Done 1–3: a frame of another site and the frame it holds of itself are each mapped and clicked', { timeout: 60_000 }, async t => {
  const { browser, origin, call, read, click } = await open(t, {
    own: { '/': `${style}${button('Top action', 10, 10)}<iframe src="OTHER/outer" style="left:40px;top:60px;width:400px;height:300px"></iframe>` },
    other: {
      '/outer': `${style}${button('Outer action', 10, 10)}<input type="password" value="FixtureFrameSecret" style="position:absolute;top:50px">
        <iframe src="/inner" style="left:20px;top:90px;width:320px;height:180px"></iframe>`,
      '/inner': `${style}${button('Inner action', 15, 25)}<p style="position:absolute;top:80px">Code FixtureFrameSecret</p>`,
    },
  });
  const map = await read('Inner action');
  const inner = map.elements.filter(entry => entry.name === 'Inner action');
  assert.equal(inner.length, 1, JSON.stringify(map.elements));
  assert.equal(inner[0].frame, origin);
  assert.deepEqual(inner[0].rect, [75, 175, 225, 205]);
  assert.ok(map.elements.some(entry => entry.name === 'Outer action'));
  // The inner frame repeats what a private field of the frame around it holds.
  assert.ok(map.elements.some(entry => entry.role === 'text' && entry.name.includes('••••')), JSON.stringify(map.elements));
  assert.doesNotMatch(JSON.stringify(map), /FixtureFrameSecret/);

  await click('input-prepare', { action: 'click', snapshot: map.id, ref: inner[0].ref }, 'Inner action');
  await click('input-point-prepare', await pointOf(browser, inner[0].rect), 'Inner action');
  const key = await call('input-key-prepare', { key: 'Enter' });
  assert.equal(key?.name, 'Inner action');
  await call('input-clear', { ticket: key.ticket });
  const outer = map.elements.find(entry => entry.name === 'Outer action');
  await click('input-prepare', { action: 'click', snapshot: map.id, ref: outer.ref }, 'Outer action');
});

test('B58 a step refused because the page moved says what moved and how far', { timeout: 60_000 }, async t => {
  const { browser, call, read } = await open(t, {
    own: { '/': `${style}<iframe src="OTHER/" style="left:20px;top:60px;width:300px;height:200px"></iframe><div style="height:3000px"></div>` },
    other: { '/': `${style}${button('Pick a seat', 12, 20)}` },
  });
  for (const [move, detail] of [['scrollBy(0, 3)', 'frame box, moved 3.0 px'], ['0', undefined]]) {
    const map = await read('Pick a seat');
    const target = map.elements.find(entry => entry.name === 'Pick a seat');
    const prepared = await call('input-prepare', { action: 'click', snapshot: map.id, ref: target.ref });
    assert.equal(prepared.eligible, true);
    await browser.evaluate(move);
    const proof = await call('input-validate', { ticket: prepared.ticket });
    assert.equal(Boolean(proof?.rect), !detail);
    assert.deepEqual(await browser.evaluate('[response.frameRefusal, response.frameDetail]', true).then(([stage, words]) => [stage ?? null, words ?? null]),
      detail ? ['geometry', detail] : [null, null]);
    await call('input-clear', { ticket: prepared.ticket });
  }
});

test('B58 a step refused because the page moved can be prepared again, and a changed target shows', { timeout: 60_000 }, async t => {
  const { browser, call, read } = await open(t, {
    own: { '/': `${style}<iframe src="OTHER/" style="left:20px;top:60px;width:300px;height:200px"></iframe><div style="height:3000px"></div>` },
    other: { '/': `${style}${button('Pick a seat', 12, 20)}<script>addEventListener('message', () => {
      document.querySelector('button').textContent = 'Place order'; });</script>` },
  });
  const map = await read('Pick a seat');
  const target = map.elements.find(entry => entry.name === 'Pick a seat');
  const prepare = () => call('input-prepare', { action: 'click', snapshot: map.id, ref: target.ref });
  const place = ({ ticket, rect, view, widget, ...reviewed }) => reviewed;
  const first = await prepare();
  await browser.evaluate('scrollBy(0, 3)');
  assert.equal((await call('input-validate', { ticket: first.ticket }))?.rect, undefined);
  await call('input-clear', { ticket: first.ticket });
  const second = await prepare();
  assert.deepEqual(place(second), place(first));
  assert.notEqual(second.ticket, first.ticket);
  assert.equal(second.rect[1], first.rect[1] - 3);
  assert.equal(await call('input-validate', { ticket: first.ticket }), null);
  assert.deepEqual((await call('input-validate', { ticket: second.ticket })).rect, second.rect);
  await call('input-clear', { ticket: second.ticket });
  await browser.evaluate("frames[0].postMessage('', '*')");
  await browser.evaluate('new Promise(done => setTimeout(done, 100))');
  assert.notEqual((await prepare())?.name, first.name);
});

const secrets = { password: ['<input id="field" type="password">', 'FixtureFrameSecret'],
  'one-time code': ['<input id="field" autocomplete="one-time-code">', '482915'] };
const run = '<script>addEventListener("message", ({ data }) => { if (data?.run) eval(data.run); });</script>';
const echo = value => `${run}<p style="position:absolute;top:0">Code ${value}</p>
  <p style="position:absolute;top:40px;display:flex;gap:12px">${[...value].map(letter => `<span>${letter}</span>`).join('')}</p>
  <a href="/kept/${value}/page" style="position:absolute;top:80px">Receipt</a>
  <button type="button" style="left:10px;top:110px;width:250px">Copy ${value}</button>${button('Echo action', 10, 150)}`;
const frame = (path, width = 340, height = 200) =>
  `<iframe src="${path}" style="left:20px;top:90px;width:${width}px;height:${height}px"></iframe>`;
// The frame answers, and its entries are masked alone and together.
const keeps = (map, value, what) => {
  const elements = JSON.stringify(map.elements);
  assert.ok(map.elements.some(entry => entry.name === 'Echo action'), `${what}: ${elements}`);
  assert.ok(!elements.includes(value), `${what}: ${elements}`);
  const names = map.elements.map(entry => entry.name);
  assert.ok(!names.join('').includes(value), `${what}: ${names}`);
  assert.ok(names.filter(name => name.includes('••••')).length >= 3, `${what}: ${names}`);
  assert.equal(map.elements.find(entry => entry.name === 'Receipt')?.href ?? null, null, what);
};

for (const [kind, [field, value]] of Object.entries(secrets)) {
  const own = { '/': `${style}${button('Top action', 10, 10)}<iframe src="OTHER/outer" style="left:20px;top:60px;width:440px;height:420px"></iframe>` };
  const inFrame = (browser, path, code) => browser.evaluate(`${path}.postMessage({ run: ${JSON.stringify(code)} }, '*')`);
  const next = { '/next': `${style}${echo(value)}`, '/inner': `${style}${run}${button('Inner action', 15, 25)}` };

  test(`B58 a nested frame keeps the page's masking: ${kind}`, { timeout: 120_000 }, async t => {
    const steps = {
      'one frame, first case': ["field.value = ''", "frames[0].location = '/next'"],
      'one frame, second case': ['field.remove()', "frames[0].location = '/next'"],
      'one frame, third case': ["frames[0].location = '/next'"],
    };
    for (const [what, after] of Object.entries(steps)) await t.test(what, async t => {
      const { browser, call, read } = await open(t, { own,
        other: { ...next, '/outer': `${style}${run}${field}${frame('/inner')}` } });
      await read('Inner action');
      await inFrame(browser, 'frames[0]', `field.value = ${JSON.stringify(value)}`);
      assert.ok(!JSON.stringify(await read('Inner action')).includes(value));
      for (const code of after) await inFrame(browser, 'frames[0]', code);
      const map = await read('Echo action');
      keeps(map, value, what);
      // The outer frame names entries, and no text.
      const said = await browser.evaluate('heard.filter(([frame]) => frame === 1).map(([, data]) => data)', true);
      assert.equal(said.some(data => JSON.parse(data).data?.[0]?.repeats?.length >= 3), after.length > 1, what);
      assert.ok(!said.join().includes(value), what);
      // The description of a step names the control as the map does, or the step is not prepared.
      const copy = map.elements.find(entry => entry.role === 'button' && entry.name.includes('••••'));
      const prepared = [await call('input-prepare', { action: 'click', snapshot: map.id, ref: copy.ref }),
        await call('input-point-prepare', await pointOf(browser, copy.rect))];
      await inFrame(browser, 'frames[0].frames[0]', "document.querySelector('button').focus()");
      await browser.evaluate("document.querySelector('iframe').focus()");
      await inFrame(browser, 'frames[0]', "document.querySelector('iframe').focus()");
      await inFrame(browser, 'frames[0].frames[0]', "document.querySelector('button').focus()");
      prepared.push(await call('input-key-prepare', { key: 'Enter' }));
      assert.ok(!JSON.stringify(prepared).includes(value), `${what}: ${JSON.stringify(prepared)}`);
      const other = map.elements.find(entry => entry.name === 'Echo action');
      const step = await call('input-prepare', { action: 'click', snapshot: map.id, ref: other.ref });
      assert.equal(step?.eligible, true, `${what}: ${JSON.stringify(step)}`);
    });

    await t.test('one frame, fourth case', async t => {
      const { browser, read } = await open(t, { own,
        other: { ...next, '/outer': `${style}${run}${field}${frame('/inner')}` } });
      await read('Inner action');
      await inFrame(browser, 'frames[0]', `field.value = ${JSON.stringify(value)}`);
      await read('Inner action');
      await inFrame(browser, 'frames[0]', "field.value = ''");
      await inFrame(browser, 'frames[0].frames[0]', `document.body.innerHTML = ${JSON.stringify(echo(value))}`);
      keeps(await read('Echo action'), value, 'fourth case');
    });

    await t.test('one frame, fifth case', async t => {
      const { browser, read } = await open(t, { own,
        other: { ...next, '/outer': `${style}${run}${frame('/inner')}`, '/inner': next['/inner'] + field } });
      await read('Inner action');
      await inFrame(browser, 'frames[0].frames[0]', `field.value = ${JSON.stringify(value)}`);
      await read('Inner action');
      await inFrame(browser, 'frames[0]', "frames[0].location = '/next'");
      keeps(await read('Echo action'), value, 'fifth case');
    });

    await t.test('two frames', async t => {
      const { browser, read } = await open(t, { own, other: { ...next,
        '/outer': `${style}${run}${field}${frame('/middle', 400, 300)}`, '/middle': `${style}${run}${frame('/inner')}` } });
      await read('Inner action');
      await inFrame(browser, 'frames[0]', `field.value = ${JSON.stringify(value)}`);
      await read('Inner action');
      await inFrame(browser, 'frames[0]', "field.value = ''");
      await inFrame(browser, 'frames[0].frames[0]', "frames[0].location = '/next'");
      keeps(await read('Echo action'), value, 'two frames');
    });

    await t.test('frames of two sites', async t => {
      const { browser, read } = await open(t, { own, other: { ...next, '/outer': `${style}${run}${field}${frame('THIRD/middle', 400, 300)}` },
        third: { '/middle': `${style}${run}${frame('OTHER/inner')}` } });
      await read('Inner action');
      await inFrame(browser, 'frames[0]', `field.value = ${JSON.stringify(value)}`);
      await read('Inner action');
      await inFrame(browser, 'frames[0]', "field.value = ''");
      await inFrame(browser, 'frames[0].frames[0]', "frames[0].location = new URL('/next', document.querySelector('iframe').src).href");
      const map = await read('Echo action');
      const elements = JSON.stringify(map.elements);
      assert.ok(map.elements.some(entry => entry.name === 'Echo action'), elements);
      assert.ok(!elements.includes(value), elements);
    });
  });
}

test('B58 a step in a frame reads every name of its control', { timeout: 120_000 }, async t => {
  const value = 'FixtureFrameSecret';
  const named = name => `<button type="button" style="left:15px;top:25px;width:250px;box-shadow:0 1px 3px #0005">${name}</button>`;
  const inner = name => `${style}${run}${named(name)}${button('Inner action', 15, 80)}`;
  const top = extra => `${style}${extra}<iframe src="OTHER/outer" style="left:20px;top:60px;width:440px;height:420px"></iframe>`;
  const cases = {
    'one frame': [['Place order'], top(''), { '/outer': inner('Place order') }],
    'two frames': [['Place order'], top(''), { '/outer': `${style}${run}${frame('/inner')}`, '/inner': inner('Place order') }],
    'one frame, second case': [[null], top(`<input type="password" value="${value}">`), { '/outer': inner(`Use ${value}`) }],
    'two frames, second case': [[null], top(''),
      { '/outer': `${style}${run}<input type="password" value="${value}">${frame('/inner')}`, '/inner': inner(`Use ${value}`) }],
    'two sites': [[null], top(''), { '/outer': `${style}${run}<input type="password" value="${value}">${frame('THIRD/inner')}` },
      { '/inner': inner(`Use ${value}`) }],
  };
  for (const [what, [unproved, page, other, third]] of Object.entries(cases)) await t.test(what, async t => {
    const { browser, call, read } = await open(t, { own: { '/': page }, other, third });
    const map = await read('Inner action');
    const target = map.elements.find(entry => entry.role === 'button' && entry.name === '');
    assert.ok(target, JSON.stringify(map.elements));
    const inside = what.startsWith('two') ? ['frames[0]', 'frames[0].frames[0]'] : ['frames[0]'];
    for (const operation of ['input-prepare', 'input-point-prepare', 'input-key-prepare']) {
      if (operation === 'input-key-prepare') {
        await browser.evaluate("document.querySelector('iframe').focus()");
        for (const path of inside) await browser.evaluate(
          `${path}.postMessage({ run: "document.querySelector('iframe,button').focus()" }, '*')`);
        await new Promise(resolve => setTimeout(resolve, 100));
      }
      const prepared = await call(operation, operation === 'input-prepare' ? { action: 'click', snapshot: map.id, ref: target.ref } :
        operation === 'input-key-prepare' ? { key: 'Enter' } : await pointOf(browser, target.rect));
      assert.deepEqual([prepared?.name, prepared?.unproved, prepared?.eligible], ['', unproved, true], `${operation} ${JSON.stringify(prepared)}`);
      assert.doesNotMatch(JSON.stringify(prepared), new RegExp(value));
      if (operation !== 'input-key-prepare') {
        const proof = await call('input-validate', { ticket: prepared.ticket });
        assert.ok(proof?.rect, operation);
        assert.equal(proof.unproved, undefined);
      }
      await call('input-clear', { ticket: prepared.ticket });
    }
  });
});
