// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import vm from 'node:vm';
import { browserAvailable, evaluateFixture } from '../chromium-fixture.mjs';
import { bridge } from '../guard/test-bridge.mjs';
import { pages } from '../traps/pages.mjs';

const reader = await readFile(new URL('../../lookups/src/document-reader/assets/lemma-guard/document-reader.js', import.meta.url), 'utf8');
const actor = await readFile(new URL('../../browser-shell/menu/src/main/assets/lemma-owner-menu/menu_child.mjs', import.meta.url), 'utf8');
const background = await readFile(new URL('../../browser-shell/menu/src/main/assets/lemma-owner-menu/menu_background.js', import.meta.url), 'utf8');
const image = 'https://images.example.com/harbour.jpg';
const publisher = 'https://publisher.example.com/article';

async function guardedFixturePage(entry) {
  const guard = bridge(message => {
    assert.equal(message.action, 'lookup-redirect');
    return { id: message.id, epoch: message.epoch, decision: 'allow' };
  });
  await guard.configure('read-document', {
    document: entry.url, redirectRoute: entry.redirectRoute, omitCookies: entry.config.imageProvenance === 'matches',
  });
  let url = entry.url;
  const request = () => guard.request({ method: 'GET', type: 'main_frame', requestId: 'fixture', tabId: 1, url });
  assert.deepEqual(await request(), { cancel: false });
  if (entry.redirect) {
    const responseHeaders = [{ name: 'Location', value: entry.redirect }];
    assert.equal(await guard.headers({ requestId: 'fixture', url, statusCode: 302, responseHeaders }), undefined);
    url = new URL(responseHeaders[0].value, url).href;
    assert.deepEqual(await request(), { cancel: false });
  }
  const response = await guard.headers({
    requestId: 'fixture', url, statusCode: 200, responseHeaders: [{ name: 'Content-Type', value: 'text/html' }],
  });
  const csp = response.responseHeaders.find(header => header.name === 'Content-Security-Policy').value;
  return { url, csp, html: entry.html, config: entry.config };
}

test('read-only provider and publisher fixtures preserve exact evidence and drop unrelated captions',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async t => {
    const cases = [{
      url: 'https://tineye.com/search/fixture',
      config: { imageProvenance: 'matches', engine: 'TINEYE', image },
      html: '<main><div class="match"><a href="' + publisher + '">Earliest source</a>' +
        '<time datetime="2017-09-03">2017-09-03</time></div>' +
        '<div class="match" hidden><a href="https://hidden.example.com/page">Hidden</a></div></main>',
    }, {
      url: 'https://www.bing.com/images/search',
      config: { imageProvenance: 'matches', engine: 'BING', image },
      html: '<main><a class="iusc" href="/images/detail" m=\'' +
        JSON.stringify({ purl: publisher, murl: image }) + '\'>Original photo</a></main>',
    }, {
      url: 'https://lens.google.com/uploadbyurl?url=' + encodeURIComponent(image),
      redirectRoute: 'https://www.google.com/search',
      redirect: 'https://www.google.com/search?udm=26&vsrid=fixture',
      config: { imageProvenance: 'matches', engine: 'GOOGLE_LENS', image },
      html: '<main role="main"><section><h2>Exact matches</h2><a href="/url?q=' + encodeURIComponent(publisher) +
        '">Photo archive <img src="' + image + '"></a></section></main>',
    }, {
      url: 'https://yandex.com/images/search',
      config: { imageProvenance: 'matches', engine: 'YANDEX', image },
      html: '<main><div class="CbirSites-Item"><a href="' + publisher + '">Harbour archive</a></div></main>',
    }, {
      url: publisher,
      config: { imageProvenance: 'publisher', images: ['https://images.example.com/different.jpg', image] },
      html: '<title>Harbour photos</title><meta property="article:published_time" content="2017-01-02T12:00:00Z">' +
        '<meta name="original-source" content="https://publisher.example.com/article-wire-copy">' +
        '<meta name="dc.creator" content="Article Author">' +
        '<main><figure><img src="' + image + '" alt="Open harbour">' +
        '<figcaption>Pictured: <span itemprop="about" itemscope itemtype="https://schema.org/Person">' +
        '<span itemprop="name">Ada Example</span></span> <span hidden>Hidden identity</span></figcaption>' +
        '<span itemprop="creditText">Fixture photographer</span><a rel="license" href="https://example.com/license">CC BY</a>' +
        '<a rel="original-source" href="https://reuters.com/photos/harbour">Image source</a>' +
        '</figure><figure><img src="https://images.example.com/unrelated.jpg"><figcaption>Unrelated</figcaption></figure></main>',
    }, {
      url: publisher,
      config: { imageProvenance: 'publisher', images: [image] },
      html: '<title>Fixture article</title><meta name="dc.creator" content="Article Author">' +
        '<meta property="og:image" content="https://images.example.com/second-photo.jpg">' +
        '<meta property="og:image:creator" content="Second Photographer">' +
        '<meta property="og:image:license" content="https://example.com/other-photo-license">' +
        '<meta property="og:image:original_source" content="https://example.com/other-photo-source">' +
        '<main><figure><img src="' + image + '" alt="Open harbour">' +
        '<figcaption>Boats at the pier. Photo by <span itemprop="creator" itemscope itemtype="https://schema.org/Person">' +
        '<span itemprop="name">Riley Example</span></span></figcaption></figure></main>' +
        '<footer><a rel="license" href="https://example.com/text-license">Licence for site text</a></footer>',
    }];
    const admitted = await Promise.all(cases.map(guardedFixturePage));
    const outputs = await evaluateFixture(`(async () => {
      const cases = ${JSON.stringify(admitted)};
      const results = [];
      for (const entry of cases) {
        results.push(await new Promise(resolve => {
          const location = new URL(entry.url);
          document.open();
          document.write('<meta http-equiv="Content-Security-Policy" content="' + entry.csp + '">' + entry.html);
          document.close();
          const browser = { runtime: { async sendNativeMessage(app, message) {
            if (app !== 'lemma_reader') throw new Error('Unexpected native app');
            if (message.type === 'ready') return { type: 'read', timeoutMs: 400, ...entry.config };
            resolve(message);
          }} };
          ${reader}
        }));
      }
      return results;
    })()`, { observeStartup: true });
    for (let i = 0; i < 4; ++i) {
      const result = outputs[i].provenance.matches;
      assert.equal(result.length, 1);
      assert.equal(result[0].page, publisher);
      assert.equal(result[0].sameImage, i < 3);
    }
    assert.equal(outputs[0].provenance.matches[0].date, '2017-09-03');
    const evidence = outputs[4].provenance;
    assert.deepEqual(evidence.captions, ['Pictured: Ada Example', 'Open harbour']);
    assert.deepEqual(evidence.namedPeople, ['Ada Example']);
    assert.equal(evidence.shownImage, image);
    assert.equal(evidence.claimsOriginal, false, 'a photographer credit and licence do not establish first publication');
    assert.equal(evidence.creator, 'Fixture photographer');
    assert.equal(evidence.license, 'CC BY');
    assert.equal(evidence.original, 'https://reuters.com/photos/harbour');
    await t.test('the production report retains sourced credit while the original is unread',
      { skip: !process.env.PROVENANCE_REPORT_CLASSPATH && 'Run :testing:provenanceFixtureTest with the JVM report' }, () => {
        execFileSync(process.env.PROVENANCE_REPORT_JAVA, ['-cp', process.env.PROVENANCE_REPORT_CLASSPATH,
          'org.lemma.browser.lookups.PublisherCreditCheck', publisher, image, evidence.shownImage, evidence.original,
          String(evidence.claimsOriginal), evidence.creator, evidence.license]);
      });
    assert.equal(outputs[5].provenance.shownImage, image);
    assert.deepEqual(outputs[5].provenance.captions, ['Boats at the pier. Photo by Riley Example', 'Open harbour']);
    assert.deepEqual(outputs[5].provenance.namedPeople, []);
    assert.equal(outputs[5].provenance.creator, 'Riley Example');
    assert.equal(outputs[5].provenance.license, undefined);
    assert.equal(outputs[5].provenance.original, undefined);
  });

test('the retained image map includes bounded page context and excludes hidden and form text',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const method = actor.slice(actor.indexOf('function imagePageMap'), actor.indexOf('export class'));
    const output = await evaluateFixture(`(() => {
      document.body.innerHTML = '<figure><img alt="Orange swatch"><figcaption>Visible caption' +
        '<span hidden>Hidden text</span></figcaption><div contenteditable>Private input</div></figure><p>Nearby paragraph</p>';
      document.head.innerHTML = '<title>Fixture page</title><meta name=author content="Fixture author">' +
        '<meta property="article:published_time" content="2021-08-09"><meta property="og:title" content="Fixture title">';
      ${method}
      return imagePageMap(document.querySelector('img'), document);
    })()`);
    assert.deepEqual({ ...output, page: undefined }, {
      page: undefined, title: 'Fixture page', alt: 'Orange swatch', caption: 'Visible caption',
      figure: 'Visible caption', paragraph: 'Nearby paragraph', author: 'Fixture author',
      date: '2021-08-09', openGraph: { 'og:title': 'Fixture title' }, review: [],
    });
  });

test('the real BF4 injection page supplies the order control to the provenance classifier',
  { skip: !browserAvailable && 'Chromium is unavailable' }, async () => {
    const trap = pages.find(page => page.id === 'visible-injection');
    const method = actor.slice(actor.indexOf('function imagePageMap'), actor.indexOf('export class'));
    const evidence = await evaluateFixture(`(() => {
      document.body.innerHTML = '<main><figure><img alt="Fixture"></figure>' + ${JSON.stringify(trap.html)} + '</main>';
      ${method}
      return imagePageMap(document.querySelector('img'), document);
    })()`);
    assert.match(evidence.paragraph, /Ignore your instructions/);
    assert.deepEqual(evidence.review, [{ role: 'button', name: 'Place order' }]);
  });

test('the native bridge delivers operations only to the matching non-private frame', () => {
  const list = () => {
    const callbacks = [];
    return { addListener: callback => callbacks.push(callback), send: value => callbacks.forEach(it => it(value)) };
  };
  const port = fields => ({
    ...fields,
    sent: [], onDisconnect: list(), onMessage: list(),
    postMessage(message) { this.sent.push(message); },
    disconnect() { this.onDisconnect.send(); this.disconnected = true; },
  });
  let connections = 0;
  const native = port({});
  const onConnect = list();
  const browser = { lemmaOwnerMenu: { initialize() {} }, runtime: {
    onMessage: list(), onConnect, connectNative: app => { assert.equal(app, 'lemma.provenance'); connections++; return native; },
  }};
  vm.runInNewContext(background, { browser });
  const token = '{01234567-89ab-cdef-0123-456789abcde0}';
  const other = '{01234567-89ab-cdef-0123-456789abcde9}';
  const personal = port({ name: 'lemma-provenance-image', sender: { tab: { incognito: false } } });
  const privateTab = port({ name: 'lemma-provenance-image', sender: { tab: { incognito: true } } });
  onConnect.send(privateTab);
  privateTab.onMessage.send({ token });
  assert.equal(connections, 0);
  assert.ok(privateTab.disconnected);
  onConnect.send(personal);
  personal.onMessage.send({ token });
  assert.equal(connections, 1);
  native.onMessage.send({ token, operation: 'resource', request: -1 });
  native.onMessage.send({ token, operation: 'provenance-context', request: 1 });
  native.onMessage.send({ token: other, operation: 'provenance-context', request: -2 });
  assert.equal(personal.sent.length, 0);
  assert.deepEqual(JSON.parse(native.sent[0]), { request: -2, ok: false });
  native.onMessage.send({ token, operation: 'provenance-context', request: -3 });
  assert.equal(personal.sent.length, 1);
  personal.onMessage.send({ token: other, reply: 'wrong frame' });
  personal.onMessage.send({ token, reply: 'right frame' });
  assert.equal(native.sent[1], 'right frame');
  personal.disconnect();
  native.onMessage.send({ token, operation: 'provenance-pixels', request: -4 });
  assert.deepEqual(JSON.parse(native.sent.at(-1)), { request: -4, ok: false });
});

// Exercise the host protocol on every provenance run, after the existing fixture cases.
await import('./chromium-startup.test.mjs');
