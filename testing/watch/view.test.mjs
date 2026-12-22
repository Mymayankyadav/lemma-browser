// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../../tests/browser-fixture.mjs';

const viewRoot = new URL('../../guard-extension/view/lemma-view/', import.meta.url);
const pageRoot = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const [manifest, css, view, settings, privacy, map] = await Promise.all([
  readFile(new URL('manifest.json', viewRoot), 'utf8').then(JSON.parse),
  readFile(new URL('view.css', viewRoot), 'utf8'),
  readFile(new URL('view.js', viewRoot), 'utf8'),
  readFile(new URL('settings.js', viewRoot), 'utf8'),
  readFile(new URL('privacy.js', pageRoot), 'utf8'),
  readFile(new URL('page-map.js', pageRoot), 'utf8'),
]);

const structures = {
  youtube: ['<ytd-search>', '<ytd-video-renderer id="%id%"><h3><a href="/watch?v=1">%title%</a></h3></ytd-video-renderer>', '</ytd-search>'],
  amazon: ['<div class="s-main-slot">', '<div id="%id%" data-component-type="s-search-result"><h2><a href="/item">%title%</a></h2></div>', '</div>'],
  google: ['<div id="search"><div id="rso">', '<div class="MjjYud" id="%id%"><div class="g"><h3><a href="/page">%title%</a></h3></div></div>', '</div></div>'],
};

function card(site, id, title) {
  return structures[site][1].replace('%id%', id).replace('%title%', '<span style="visibility:visible">' + title + '</span>');
}

function formattedCard(site) {
  const title = '<span style="visibility:visible">Saved</span>\n    <span>blocked formatted item</span>';
  return structures[site][1].replace('%id%', 'formatted').replace('%title%', title);
}

// The synthetic YouTube elements need the block layout of search results.
const fixtureCss = css + '\nytd-search, ytd-video-renderer, yt-lockup-view-model { display: block; }';
const fixtures = Object.fromEntries(Object.keys(structures).map(site => ['/' + site,
  '<!doctype html><style>' + fixtureCss + '</style><script>' +
  'window.framesSeen = { saved: [], formatted: [] }; let frame = 0; function sample() {' +
  'for (const id of Object.keys(framesSeen)) { const item = document.getElementById(id);' +
  'if (item) { const style = getComputedStyle(item); framesSeen[id].push([style.display, style.opacity,' +
  'getComputedStyle(item.querySelector("span")).visibility]); } }' +
  'if (++frame < 90) requestAnimationFrame(sample); } requestAnimationFrame(sample);</script>' +
  structures[site][0] + card(site, 'saved', 'Saved blocked item') + card(site, 'first', 'First result') +
  card(site, 'second', 'Second result') + card(site, 'third', 'Third result') + structures[site][2],
]));

const native = `
  const closed = new WeakMap();
  const attach = Element.prototype.attachShadow;
  Element.prototype.attachShadow = function(settings) {
    const root = attach.call(this, settings);
    closed.set(this, root);
    return root;
  };
  let listener, paused = 0, settingsListener, resolveSettings, rejectSettings;
  const responses = new Map();
  const browser = { dom: { openOrClosedShadowRoot: element => closed.get(element) }, runtime: {
    onMessage: { addListener: callback => { settingsListener = callback; } },
    sendNativeMessage: (channel, message) => {
      if (channel !== 'lemma.watch_settings' || message.type !== 'read-filters') throw new Error('Wrong settings channel');
      return new Promise((resolve, reject) => { resolveSettings = resolve; rejectSettings = reject; });
    },
  } };
  function getSettings() { return settingsListener('watch-saved-filters', { tab: { id: 1 }, frameId: 0 }); }
  function provide(filters) { resolveSettings({ filters }); }
  function connect() {
    return { onMessage: { addListener: fn => { listener = fn; } },
      onDisconnect: { addListener() {} },
      postMessage: payload => {
        const message = JSON.parse(payload);
        if (message.type === 'paused') paused++;
        else responses.set(message.request, message);
      } };
  }
  async function guard() { return { active: true, finish: () => Promise.resolve(true) }; }
  async function watch(message) {
    responses.delete(message.request);
    if (message.type === 'apply') {
      await listener({ ...message, type: 'prepare-view' });
      const prepared = responses.get(message.request)?.type;
      if (prepared === 'guard-refused') return false;
      if (prepared !== 'guard-armed') return null;
      responses.delete(message.request);
      await listener({ type: 'dispatch-view', request: message.request });
    } else await listener(message);
    return responses.get(message.request)?.data ?? null;
  }
  function chip() {
    for (const child of document.body.children) {
      const button = closed.get(child)?.querySelector('button');
      if (button) {
        const bounds = button.getBoundingClientRect();
        return { name: button.textContent, x: bounds.left + bounds.width / 2, y: bounds.top + bounds.height / 2 };
      }
    }
    return null;
  }
  const urls = { '/youtube': 'https://www.youtube.com/results?search_query=example',
    '/amazon': 'https://www.amazon.in/s?k=example', '/google': 'https://www.google.com/search?q=example' };
`;

const start = `lemmaWatchView.start(() => new URL(urls[location.pathname]), connect, getSettings, guard);`;
const watchScripts = [native, settings, privacy, map, view, start];
const frames = `new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))`;
const cardPaint = `card => {
  const style = getComputedStyle(card);
  const image = card.querySelector('img');
  return { display: style.display, visibility: style.visibility, opacity: style.opacity,
    edge: style.borderInlineStartColor, titleWeight: getComputedStyle(card.querySelector('h2, h3')).fontWeight,
    imageOpacity: image ? getComputedStyle(image).opacity : null };
}`;
const resultPaint = id => `(${cardPaint})(document.getElementById(${JSON.stringify(id)}))`;
const dimPaint = { display: 'block', visibility: 'visible', opacity: '1',
  edge: 'rgb(160, 168, 180)', titleWeight: '400', imageOpacity: null };

test('saved results filters hide existing and newly inserted cards before paint on all three sites', { timeout: 25_000 }, async t => {
  assert.equal(manifest.content_scripts[0].run_at, 'document_start');
  assert.equal(manifest.content_scripts[0].css_origin, 'user');
  assert.deepEqual(manifest.content_scripts[0].css, ['view.css']);
  const paintedFixtures = Object.fromEntries(Object.keys(structures).map(site => [
    '/' + site, fixtures['/' + site].replace(card(site, 'first', 'First result'),
      formattedCard(site) + card(site, 'first', 'First result')),
  ]));
  const browser = await fixtureBrowser(t, paintedFixtures, watchScripts);
  for (const site of Object.keys(structures)) {
    await browser.load('/' + site);
    const filter = { site, field: 'title', contains: '  SaVeD   blocked  ', effect: 'hide' };
    await browser.evaluate(`(async () => {
      await new Promise(resolve => setTimeout(resolve, 500));
      provide([${JSON.stringify(filter)}]);
    })()`, true);
    const sample = await browser.evaluate(`(async () => { await ${frames}; return framesSeen; })()`);
    for (const [id, frames] of Object.entries(sample)) {
      assert.ok(frames.length >= 3, `${site} ${id}`);
      assert.ok(frames.every(([display, opacity, descendant]) =>
        display === 'none' || opacity === '0' || descendant === 'hidden'), `${site} ${id}`);
    }
    assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#first")).visibility'), 'visible');
    assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#saved")).display'), 'none');
    assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#formatted")).display'), 'none');
    await browser.evaluate(`document.querySelector('#second').insertAdjacentHTML('afterend',
      ${JSON.stringify(card(site, 'late', 'Saved blocked async result'))})`);
    const late = await browser.evaluate(`(async () => { await ${frames};
      return getComputedStyle(document.querySelector('#late')).display; })()`);
    assert.equal(late, 'none', site);
    assert.equal((await browser.evaluate('chip()', true)).name, '3 hidden · Show');
    const shown = await browser.evaluate(`watch({ type: 'start' }); watch({ type: 'read', request: 1 })`, true);
    assert.deepEqual(shown.items.map(item => item.name), ['First result', 'Second result', 'Third result']);
  }
});

test('runtime filters release the paint gate even when the native tab port never replies', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  await browser.load('/amazon');
  assert.equal(await browser.evaluate('getComputedStyle(document.getElementById("saved")).visibility'), 'hidden');
  await browser.evaluate(`provide([{ site: 'amazon', field: 'title', contains: 'saved blocked', effect: 'hide' }])`, true);
  assert.equal(await browser.evaluate('getComputedStyle(document.getElementById("saved")).display'), 'none');
  assert.equal(await browser.evaluate('getComputedStyle(document.getElementById("first")).visibility'), 'visible');
  await browser.load('/amazon');
  await browser.evaluate('rejectSettings(new Error("Settings disconnected"))', true);
  assert.equal(await browser.evaluate('getComputedStyle(document.getElementById("saved")).visibility'), 'visible');
});

test('the first Watch read waits for the saved filters to take effect', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  await browser.load('/youtube');
  const result = await browser.evaluate(`(async () => {
    watch({ type: 'start' });
    const pending = watch({ type: 'read', request: 1 });
    provide([{ site: 'youtube', field: 'title', contains: 'saved blocked', effect: 'hide' }]);
    return await pending;
  })()`, true);
  assert.deepEqual(result?.items.map(item => item.name), ['First result', 'Second result', 'Third result']);
  assert.equal(await browser.evaluate('getComputedStyle(document.getElementById("saved")).display'), 'none');
});

test('a source filter keeps unhydrated cards off screen through every frame', { timeout: 15_000 }, async t => {
  const html = fixtures['/amazon'].replace('First result</span></a></h2>',
    'First result</span></a></h2><div id="seller">Fixture seller</div>');
  const browser = await fixtureBrowser(t, { '/amazon': html }, watchScripts);
  await browser.load('/amazon');
  await browser.evaluate(`provide([
    { site: 'amazon', field: 'source', contains: 'fixture seller', effect: 'hide' }
  ])`, true);
  const pending = await browser.evaluate(`(async () => {
    const frames = [];
    for (let i = 0; i < 3; i++) {
      await new Promise(resolve => requestAnimationFrame(resolve));
      frames.push(getComputedStyle(document.querySelector('#first')).opacity);
    }
    return frames;
  })()`);
  assert.deepEqual(pending, ['0', '0', '0']);
  await browser.evaluate('document.querySelector("#seller").setAttribute("data-cy", "brand-recipe")');
  assert.equal(await browser.evaluate(`(async () => { await ${frames};
    return getComputedStyle(document.querySelector('#first')).display; })()`), 'none');
  await browser.evaluate('document.querySelector("#seller").textContent = "Another seller"');
  assert.equal(await browser.evaluate(`(async () => { await ${frames};
    return getComputedStyle(document.querySelector('#first')).visibility; })()`), 'visible');
});

test('a generic Shorts lockup cannot flash before its link hydrates', { timeout: 15_000 }, async t => {
  const lockup = '<yt-lockup-view-model id="first"><h3><a id="late-kind">First result</a></h3></yt-lockup-view-model>';
  const html = fixtures['/youtube'].replace(card('youtube', 'first', 'First result'), lockup);
  const browser = await fixtureBrowser(t, { '/youtube': html }, watchScripts);
  await browser.load('/youtube');
  await browser.evaluate(`provide([{ site: 'youtube', field: 'kind', contains: 'short', effect: 'hide' }])`, true);
  const samples = await browser.evaluate(`(async () => {
    const values = [];
    for (let i = 0; i < 3; i++) {
      await new Promise(resolve => requestAnimationFrame(resolve));
      values.push(getComputedStyle(document.querySelector('#first')).opacity);
    }
    return values;
  })()`);
  assert.deepEqual(samples, ['0', '0', '0']);
  assert.equal((await browser.evaluate('chip()', true)).name, '1 hidden · Show');
  await browser.evaluate('document.querySelector("#late-kind").href = "/shorts/fixture"');
  assert.equal(await browser.evaluate(`(async () => { await ${frames};
    return getComputedStyle(document.querySelector('#first')).display; })()`), 'none');
});

test('a source dim filter keeps cards without source metadata visible', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  await browser.load('/amazon');
  await browser.evaluate(`provide([{ site: 'amazon', field: 'source', contains: 'seller', effect: 'dim' }])`, true);
  assert.deepEqual(await browser.evaluate(resultPaint('first')), dimPaint);
  assert.equal(await browser.evaluate('chip()', true), null);
});

test('reusing a result card invalidates its old Watch ref before a command can apply', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  await browser.load('/amazon');
  await browser.evaluate('provide([]); watch({ type: "start" })', true);
  const observed = await browser.evaluate(`(async () => {
    const snapshot = await watch({ type: 'read', request: 1 });
    const first = snapshot.items.find(item => item.name === 'First result');
    document.querySelector('#first h2').textContent = 'Replacement result';
    const applied = await watch({ type: 'apply', request: 2,
      command: { op: 'dim', snapshot: snapshot.snapshot, items: [first.ref] } });
    const effect = document.querySelector('#first').getAttribute('data-lemma-watch-effect');
    return { applied, effect };
  })()`, true);
  assert.equal(observed.applied, false);
  assert.equal(observed.effect, null);
});

test('an Amazon sponsored-kind filter hides a card while its ad label is still hydrating', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  await browser.load('/amazon');
  await browser.evaluate(`provide([{ site: 'amazon', field: 'kind', contains: 'sponsored', effect: 'hide' }])`, true);
  await browser.evaluate(frames, true);
  const before = await browser.evaluate(`(() => {
    const card = document.querySelector('#saved');
    return [card.getAttribute('data-lemma-watch-effect'), getComputedStyle(card).opacity, chip().name];
  })()`, true);
  assert.deepEqual(before, ['pending', '0', '4 hidden · Show']);
  await browser.evaluate(`document.querySelector('#saved').insertAdjacentHTML('beforeend', '<span class="puis-sponsored-label-text">Sponsored</span>')`);
  await browser.evaluate(frames, true);
  assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#saved")).display'), 'none');
});

test('Amazon keeps organic results visible while filtering upfront and hydrating ads before paint', { timeout: 15_000 }, async t => {
  const product = (id, asin, title, marker = '') => `<div id="${id}" data-component-type="s-search-result" ${marker}>
    <h2><a href="/Fixture-product/dp/${asin}">${title}</a></h2></div>`;
  const html = fixtures['/amazon']
    .replace(card('amazon', 'first', 'First result'), product('first', 'B0FAKE0001', 'First result', 'data-asin="B0FAKE0001"'))
    .replace(card('amazon', 'second', 'Second result'), product('second', 'B0FAKE0002', 'Second result', 'data-asin="B0FAKE0002" class="AdHolder"'))
    .replace(card('amazon', 'third', 'Third result'), product('third', 'B0FAKE0003', 'Third result'));
  const browser = await fixtureBrowser(t, { '/amazon': html }, watchScripts);
  await browser.load('/amazon');
  await browser.evaluate(`provide([{ site: 'amazon', field: 'kind', contains: 'sponsored', effect: 'hide' }])`, true);
  const samples = await browser.evaluate(`(async () => {
    const values = [];
    for (let i = 0; i < 3; i++) {
      await new Promise(resolve => requestAnimationFrame(resolve));
      values.push(['first', 'second', 'third', 'saved'].map(id => {
        const style = getComputedStyle(document.getElementById(id));
        return [style.display, style.visibility, style.opacity];
      }));
    }
    return values;
  })()`);
  for (const [organic, ad, incompleteProduct, incompleteAd] of samples) {
    assert.deepEqual(organic, ['block', 'visible', '1']);
    assert.equal(ad[0], 'none');
    assert.equal(incompleteProduct[2], '0');
    assert.equal(incompleteAd[2], '0');
  }
  assert.equal((await browser.evaluate('chip()', true)).name, '3 hidden · Show');
  await browser.evaluate(`document.getElementById('third').setAttribute('data-asin', 'B0FAKE0003');
    document.getElementById('saved').insertAdjacentHTML('beforeend', '<span class="puis-sponsored-label-text">Sponsored</span>')`);
  await browser.evaluate(frames);
  assert.equal(await browser.evaluate('getComputedStyle(document.getElementById("third")).opacity'), '1');
  assert.equal(await browser.evaluate('getComputedStyle(document.getElementById("saved")).display'), 'none');
  assert.equal((await browser.evaluate('chip()', true)).name, '2 hidden · Show');
  const selected = await browser.evaluate(`watch({ type: 'start' }); watch({ type: 'read', request: 1 })`, true);
  assert.deepEqual(selected.items.map(item => item.name), ['First result', 'Third result']);
});

test('a Watch dim command applies over a saved highlight and pause restores it', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  await browser.load('/amazon');
  const snapshot = await browser.evaluate(`provide([{ site: 'amazon', field: 'title', contains: 'first', effect: 'highlight' }]);
    watch({ type: 'start' }); watch({ type: 'read', request: 1 })`, true);
  const first = snapshot.items.find(item => item.name === 'First result');
  assert.ok(first);
  const highlighted = await browser.evaluate(resultPaint('first'));
  assert.equal(highlighted.edge, 'rgb(45, 119, 212)');
  const command = { op: 'dim', snapshot: snapshot.snapshot, items: [first.ref] };
  assert.equal(await browser.evaluate(`watch({ type: 'apply', request: 2, command: ${JSON.stringify(command)} })`, true), true);
  assert.deepEqual(await browser.evaluate(resultPaint('first')), dimPaint);
  await browser.evaluate('watch({ type: "pause" })', true);
  assert.deepEqual(await browser.evaluate(resultPaint('first')), highlighted);
});

test('Live Watch references use bounded cards and refuse a changed layout before applying', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  await browser.load('/amazon');
  const run = (type, command) => browser.evaluate(`watch(${JSON.stringify({ type, request: 1, command })})`, true);
  await browser.evaluate(`document.querySelector('#third').insertAdjacentHTML('beforeend',
    '<input type="password" value="fixture">')`);
  await browser.evaluate('provide([]); watch({ type: "start" })', true);
  const snapshot = await run('read-view-targets');
  assert.ok(snapshot.items.every(item => item.name !== 'Third result'));
  const first = snapshot.items.find(item => item.name === 'First result');
  assert.ok(first);
  const [left, top, right, bottom] = first.bounds;
  const view = snapshot.view_bounds;
  assert.ok(view[0] <= left && view[1] <= top && right <= view[2] && bottom <= view[3]);
  const hide = { op: 'hide', snapshot: snapshot.snapshot, items: [first.ref] };
  await browser.evaluate('document.querySelector("#first").style.marginLeft = "28px"');
  assert.equal(await run('apply', hide), false);
  assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#first")).display'), 'block');
  const current = await run('read-view-targets');
  const now = current.items.find(item => item.name === 'First result');
  assert.notDeepEqual(first.bounds, now.bounds);
  assert.equal(await run('apply', { ...hide, snapshot: current.snapshot, items: [now.ref] }), true);
  assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#first")).display'), 'none');
});

test('saved filters also apply to results beyond the Watch snapshot limit', { timeout: 15_000 }, async t => {
  const earlierResults = Array.from({ length: 500 }, (_, i) => card('amazon', 'earlier-' + i, 'Other result')).join('');
  const html = fixtures['/amazon'].replace(structures.amazon[0], structures.amazon[0] + earlierResults);
  const browser = await fixtureBrowser(t, { '/amazon': html }, watchScripts);
  await browser.load('/amazon');
  await browser.evaluate(`provide([{ site: 'amazon', field: 'title', contains: 'saved blocked', effect: 'hide' }])`, true);
  assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#saved")).display'), 'none');
  assert.equal((await browser.evaluate('chip()', true)).name, '1 hidden · Show');
});

// B48 Part D spends the map budget on in-view entries first, so the visible result now
// also stays in the truncated full map; Watch refs must still apply.
test('B58 a result that answers a tap keeps the name of its title', { timeout: 15_000 }, async t => {
  const result = (attributes, title) => `<div data-component-type="s-search-result" role="listitem" ${attributes}>${title}<p>₹320</p></div>`;
  const tap = 'onclick="void 0" style="cursor:pointer"';
  const html = '<!doctype html><style>' + css + '</style><div class="s-main-slot">' + result('', '<h2>Plain mug</h2>') +
    result(tap, '<h2>Blue mug</h2>') + result(tap + ' aria-label="Labelled mug"', '') + '</div>';
  const browser = await fixtureBrowser(t, { '/amazon': html }, watchScripts);
  await browser.load('/amazon');
  await browser.evaluate('provide([]); watch({ type: "start" })', true);
  const read = await browser.evaluate("watch({ type: 'read', request: 1 })", true);
  assert.deepEqual(read.items.map(item => item.name), ['Plain mug', 'Blue mug', 'Labelled mug']);
});

test('visible results beyond a truncated full map have Watch refs', { timeout: 15_000 }, async t => {
  const padding = '<p>Public catalogue information in a long fixture page.</p>'.repeat(500);
  const html = fixtures['/google'].replace('<div id="search">', padding + '<div id="search">');
  const browser = await fixtureBrowser(t, { '/google': html }, watchScripts);
  await browser.load('/google');
  await browser.evaluate('provide([]); watch({ type: "start" })', true);
  await browser.evaluate('document.querySelector("#first").scrollIntoView()');
  const observed = await browser.evaluate(`(async () => {
    const page = await lemmaPageMap.read({ scope: 'page' });
    const snapshot = await watch({ type: 'read', request: 1 });
    const item = snapshot.items.find(entry => entry.name === 'First result');
    const applied = await watch({ type: 'apply', request: 2,
      command: { op: 'hide', snapshot: snapshot.snapshot, items: [item.ref] } });
    return { truncated: page.truncated, applied, inFullMap: page.elements.some(entry => entry.name === item.name) };
  })()`, true);
  assert.deepEqual(observed, { truncated: true, applied: true, inFullMap: true });
  assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#first")).display'), 'none');
});

test('Watch awaits asynchronous B12 maps and discards a read across pause and restart', { timeout: 15_000 }, async t => {
  const delay = `
    const readB12 = lemmaPageMap.read;
    let delayNextMap = false;
    let releaseMap;
    lemmaPageMap.read = async options => {
      const result = readB12(options);
      if (delayNextMap) {
        delayNextMap = false;
        await new Promise(resolve => { releaseMap = resolve; });
      }
      return result;
    };
  `;
  const browser = await fixtureBrowser(t, fixtures, [native, settings, privacy, map, delay, view, start]);
  await browser.load('/amazon');
  await browser.evaluate('provide([]); watch({ type: "start" })', true);
  const result = await browser.evaluate(`(async () => {
    const original = await watch({ type: 'read', request: 1 });
    if (!original) return { original };
    delayNextMap = true;
    const old = watch({ type: 'read', request: 2 });
    watch({ type: 'pause' });
    watch({ type: 'start' });
    const fresh = await watch({ type: 'read', request: 3 });
    releaseMap();
    const late = await old;
    const first = fresh.items.find(item => item.name === 'First result');
    const applied = await watch({ type: 'apply', request: 4,
      command: { op: 'hide', snapshot: fresh.snapshot, items: [first.ref] } });
    return { original: original.items.length, late, applied };
  })()`, true);
  assert.deepEqual(result, { original: 4, late: null, applied: true });
  assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#first")).display'), 'none');
});

test('highlight keeps the original Watch ref and label on all three results layouts', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  for (const site of Object.keys(structures)) {
    await browser.load('/' + site);
    const before = await browser.evaluate(`provide([]); watch({ type: 'start' }); watch({ type: 'read', request: 1 })`, true);
    const original = before.items.find(item => item.name === 'Second result');
    assert.ok(original, site);
    const command = { op: 'highlight', snapshot: before.snapshot, items: [original.ref] };
    const after = await browser.evaluate(`(async () => {
      const applied = await watch({ type: 'apply', request: 2, command: ${JSON.stringify(command)} });
      const card = document.getElementById('second');
      const boxes = card.getClientRects().length;
      const border = getComputedStyle(card).borderInlineStartWidth;
      const { items } = await watch({ type: 'read', request: 3 });
      return { applied, boxes, border, items };
    })()`, true);
    assert.equal(after.applied, true, site);
    assert.equal(after.boxes, 1, site);
    assert.equal(after.border, '2px', site);
    assert.deepEqual(after.items.find(item => item.ref === original.ref), original, `${site} returned ${JSON.stringify(after.items)}`);
  }
});

test('saved and chat dim keep audited Watch items usable on all three results layouts', { timeout: 25_000 }, async t => {
  const thumbnail = '<img class="fixture-thumbnail" alt="" width="36" height="16" src="data:image/svg+xml,' +
    encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="36" height="16">' +
      '<rect width="36" height="16" fill="#394f76"/></svg>') + '">';
  const hiddenThumbnail = thumbnail.replace('alt=""', 'alt="" style="opacity: 0"');
  // Chromium clips default images. B12 can bound that clip on a block thumbnail.
  const witness = `<style>
    :root { color-scheme: light; }
    .fixture-thumbnail { display: block; }
  </style><script>
    window.firstVisiblePaint = new Promise(resolve => {
      function sample() {
        const card = document.getElementById('first');
        if (card) {
          const state = (${cardPaint})(card);
          if (state.display !== 'none' && state.visibility === 'visible' && state.opacity !== '0') {
            resolve(state);
            return;
          }
        }
        requestAnimationFrame(sample);
      }
      requestAnimationFrame(sample);
    });
  </script>`;
  const dimFixtures = {};
  for (const site of Object.keys(structures)) {
    let html = fixtures['/' + site].replace('</style>', '</style>' + witness);
    for (const [id, name] of [['first', 'First result'], ['second', 'Second result']]) {
      const plain = card(site, id, name);
      const result = plain.replace(/<h[23]>/, heading => thumbnail + hiddenThumbnail + heading)
        .replace('</a>', ' <span style="color: white">Hidden fixture title</span></a>');
      html = html.replace(plain, result);
    }
    dimFixtures['/' + site] = html;
  }
  const browser = await fixtureBrowser(t, dimFixtures, watchScripts);
  const read = request => browser.evaluate(`watch({ type: 'read', request: ${request} })`, true);
  const apply = (request, snapshot, op, ...items) => browser.evaluate(`watch(${JSON.stringify({
    type: 'apply', request, command: { op, snapshot: snapshot.snapshot, items },
  })})`, true);

  for (const site of Object.keys(structures)) {
    await browser.load('/' + site);
    assert.equal((await browser.evaluate(resultPaint('first'))).opacity, '0', site);
    const filter = { site, field: 'title', contains: 'first result', effect: 'dim' };
    const initial = await browser.evaluate(`(async () => {
      await watch({ type: 'start' });
      const firstRead = watch({ type: 'read', request: 1 });
      provide([${JSON.stringify(filter)}]);
      return firstRead;
    })()`, true);
    assert.equal(initial.untrusted, true, site);
    const firstPaint = await browser.evaluate('firstVisiblePaint');
    assert.deepEqual(initial.items.map(item => item.name),
      ['Saved blocked item', 'First result', 'Second result', 'Third result'],
      `${site} first visible paint ${JSON.stringify(firstPaint)}`);
    const expectedPaint = { ...dimPaint, imageOpacity: '0.4' };
    assert.deepEqual(firstPaint, expectedPaint, site);
    assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#first img + img")).opacity'), '0', site);

    const [, first, second, third] = initial.items;
    const saved = await read(2);
    assert.notEqual(saved.snapshot, initial.snapshot, site);
    assert.deepEqual(saved.items, initial.items, site);
    assert.equal(await apply(3, saved, 'highlight', first.ref), true, site);
    assert.equal((await browser.evaluate(resultPaint('first'))).edge, 'rgb(45, 119, 212)', site);
    const beforeChat = await browser.evaluate(resultPaint('second'));
    assert.equal(beforeChat.titleWeight, '700', site);
    assert.equal(beforeChat.imageOpacity, '1', site);
    assert.equal(await apply(4, saved, 'dim', second.ref), true, site);
    assert.deepEqual(await browser.evaluate(resultPaint('second')), expectedPaint, site);
    assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#second img + img")).opacity'), '0', site);

    const dimmed = await read(5);
    assert.notEqual(dimmed.snapshot, saved.snapshot, site);
    assert.deepEqual(dimmed.items, initial.items, site);
    assert.equal(await apply(6, dimmed, 'reorder', third.ref, second.ref), true, site);
    assert.deepEqual(await browser.evaluate(`[...document.getElementById('first').parentElement.children].map(card => card.id)`),
      ['saved', 'first', 'third', 'second'], site);
    assert.deepEqual((await read(7)).items, [initial.items[0], first, third, second], site);
  }
});

test('Watch changes current B12 results, toggles Show, restores order and rejects stale refs and input', { timeout: 25_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  await browser.load('/youtube');
  const run = (type, command) => browser.evaluate(`watch(${JSON.stringify({ type, request: 1, command })})`, true);
  await browser.evaluate('provide([]); watch({ type: "start" })', true);
  const snapshot = await run('read');
  assert.equal(snapshot.untrusted, true);
  const refs = Object.fromEntries(snapshot.items.map(item => [item.name, item.ref]));
  const first = refs['First result'];
  const second = refs['Second result'];
  const third = refs['Third result'];
  assert.ok(first && second && third);
  const command = (op, ...items) => run('apply', { op, snapshot: snapshot.snapshot, items });
  assert.equal(await command('click', first), false);
  assert.equal(await command('type', first), false);
  assert.equal(await command('dim', first), true);
  assert.deepEqual(await browser.evaluate(resultPaint('first')), dimPaint);
  assert.equal(await command('highlight', second), true);
  assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#second")).borderInlineStartWidth'), '2px');
  assert.equal(await command('reorder', third, first, second), true);
  assert.deepEqual(await browser.evaluate('[...document.querySelector("ytd-search").children].map(item => item.id)'),
    ['saved', 'third', 'first', 'second']);
  assert.equal(await command('hide', first), true);
  const highlighted = await run('read');
  assert.equal(highlighted.items.find(item => item.ref === second)?.name, 'Second result', JSON.stringify(highlighted.items));
  let chip = await browser.evaluate('chip()', true);
  assert.equal(chip.name, '1 hidden · Show');
  for (const type of ['mousePressed', 'mouseReleased']) await browser.command('Input.dispatchMouseEvent',
    { type, x: chip.x, y: chip.y, button: 'left', clickCount: 1 });
  chip = await browser.evaluate('chip()', true);
  assert.equal(chip.name, '1 hidden · Hide');
  assert.notEqual(await browser.evaluate('getComputedStyle(document.querySelector("#first")).display'), 'none');
  assert.equal(await browser.evaluate('paused', true), 1);
  assert.equal(await command('hide', third), null);
  await browser.evaluate('watch({ type: "start" })', true);
  await run('read');
  assert.equal(await command('dim', third), false);
  await browser.evaluate('watch({ type: "pause" })', true);
  assert.deepEqual(await browser.evaluate('[...document.querySelector("ytd-search").children].map(item => item.id)'),
    ['saved', 'first', 'second', 'third']);
  assert.equal(await browser.evaluate('chip()', true), null);
  assert.equal(await command('hide', third), null);
});

test('the saved-filter Show chip works after native owner input pauses and clears chat effects', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, fixtures, watchScripts);
  await browser.load('/amazon');
  const snapshot = await browser.evaluate(`provide([{ site: 'amazon', field: 'title', contains: 'saved blocked', effect: 'hide' }]);
    watch({ type: 'start' }); watch({ type: 'read', request: 1 })`, true);
  const command = { op: 'hide', snapshot: snapshot.snapshot, items: [snapshot.items.find(item => item.name === 'First result').ref] };
  assert.equal(await browser.evaluate(`watch({ type: 'apply', request: 2, command: ${JSON.stringify(command)} })`, true), true);
  assert.equal((await browser.evaluate('chip()', true)).name, '2 hidden · Show');

  await browser.evaluate('watch({ type: "pause" })', true);
  const chip = await browser.evaluate('chip()', true);
  assert.equal(chip.name, '1 hidden · Show');
  assert.notEqual(await browser.evaluate('getComputedStyle(document.querySelector("#first")).display'), 'none');
  assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#saved")).display'), 'none');
  for (const type of ['mousePressed', 'mouseReleased']) await browser.command('Input.dispatchMouseEvent',
    { type, x: chip.x, y: chip.y, button: 'left', clickCount: 1 });
  assert.equal((await browser.evaluate('chip()', true)).name, '1 hidden · Hide');
  assert.equal(await browser.evaluate('getComputedStyle(document.querySelector("#saved")).opacity'), '0.4');
});
