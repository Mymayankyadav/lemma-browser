// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const assets = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = await Promise.all(['input-boundary.js', 'privacy.js', 'page-map.js']
  .map(file => readFile(new URL(file, assets), 'utf8')));
const fixture = name => readFile(new URL('../../testing/fixtures/b36/' + name + '.html', import.meta.url), 'utf8');

test('media_info screens the S-7 fixtures and never publishes a download address', { timeout: 25_000 }, async t => {
  const pages = {};
  for (const name of ['direct-ask', 'direct-off', 'hls', 'dash', 'mse', 'eme']) {
    pages['/' + name + '.html'] = await fixture(name);
  }
  pages['/protected.mp4'] = await readFile(new URL('../../testing/fixtures/b36/protected.mp4', import.meta.url));
  const browser = await fixtureBrowser(t, pages, [
    'const browser = { dom: { openOrClosedShadowRoot() { return null; } } };',
    // Chromium exposes the decoder's EME event in place of Gecko's native isEncrypted flag.
    `const encryptedPlayers = new WeakSet();
     document.addEventListener('encrypted', event => {
       if (event.isTrusted && event.initDataType === 'cenc' && event.initData?.byteLength) {
         encryptedPlayers.add(event.target);
       }
     }, true);
     globalThis.lemmaNativeMediaEvidence = (node, _, reply) =>
       reply(encryptedPlayers.has(node) ? 'protected' : 'direct');`,
    ...scripts,
  ]);
  for (const [name, expected] of Object.entries({
    'direct-ask': 'direct', 'direct-off': 'direct', hls: 'stream', dash: 'stream', mse: 'stream', eme: 'protected',
  })) {
    await browser.load('/' + name + '.html');
    if (name === 'eme') {
      await browser.evaluate(`(async () => {
        const player = document.querySelector('video');
        if (!encryptedPlayers.has(player)) {
          await new Promise(resolve => player.addEventListener('encrypted', resolve, { once: true }));
        }
      })()`, true);
      assert.equal(await browser.evaluate('document.title'), 'B36 EME encrypted');
    }
    const read = await browser.evaluate(`(async () => {
      const data = await lemmaPageMap.mediaInfo();
      return { data, proof: lemmaPageMap.validateRead(data.id) };
    })()`, true);
    assert.equal(read.proof.snapshot, read.data.id);
    assert.equal(read.data.media.length, 1, name);
    const media = read.data.media[0];
    assert.match(media.element_id, /^pm:[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}$/);
    assert.equal(media.source, expected, name);
    assert.equal(media.kind, 'video');
    assert.equal(media.current_s, 0);
    assert.equal(media.app_link, false);
    assert.equal(media.site_download_links.length, expected === 'direct' ? 1 : 0, name);
    assert.doesNotMatch(JSON.stringify(read.data), /direct\.mp4|protected\.mp4|m3u8|manifest\.mpd|captions\.vtt|blob:/);
    if (name === 'direct-ask') {
      assert.equal(media.licence.kind, 'cc');
      assert.deepEqual(media.captions, [{ lang: 'en', kind: 'captions' }]);
      assert.equal(Object.hasOwn(media.site_download_links[0], 'href'), false);
    }
  }
});

test('unknown and replaced sources stay closed and titles cannot repeat a media URL or a card value', { timeout: 15_000 }, async t => {
  const html = `<!doctype html><title>Synthetic</title>
    <video id="unknown" title="4900 1234 1234 1234 https://example.invalid/private.mp4?token=fixture" src="/opaque"></video>
    <video id="direct" src="/direct.mp4"></video>
    <audio id="audio" src="/lecture.m4a" title="Lecture audio"></audio>
    <script type="application/ld+json">{"@graph":[{"license":"https://creativecommons.org/publicdomain/zero/1.0/"}]}</script>`;
  const browser = await fixtureBrowser(t, { '/': html }, [
    'const browser = { dom: { openOrClosedShadowRoot() { return null; } } };',
    ...scripts,
  ]);
  await browser.load('/');
  const data = await browser.evaluate(`(async () => {
    const withoutNative = await lemmaPageMap.mediaInfo();
    globalThis.lemmaNativeMediaEvidence = (node, _, reply) => {
      if (node.id === 'direct') node.src = '/new.mp4';
      reply('direct');
    };
    return { withoutNative, changed: await lemmaPageMap.mediaInfo() };
  })()`, true);
  assert.deepEqual(data.withoutNative.media.map(item => item.source), ['unknown', 'unknown', 'unknown']);
  assert.deepEqual(data.changed.media.map(item => item.source), ['unknown', 'direct']);
  assert.equal(data.changed.media[1].kind, 'audio');
  assert.equal(data.changed.media[1].licence.kind, 'public_domain');
  assert.doesNotMatch(JSON.stringify(data), /4900|example\.invalid\/private|token=fixture/);
});

test('Drive proof only acknowledges an exact live clear file and surfaces licence evidence', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': await fixture('direct-ask'),
  }, [
    'const browser = { dom: { openOrClosedShadowRoot() { return null; } } };',
    ...scripts,
  ]);
  await browser.load('/');
  const proof = await browser.evaluate(`(async () => {
    globalThis.lemmaNativeMediaEvidence = (_, __, reply) => reply('direct');
    globalThis.lemmaNativeMediaDownloadCheck = (_, __, reply) => reply(true);
    const exact = new URL('/direct.mp4', location.href).href;
    const proven = await lemmaPageMap.mediaDownloadProof(exact);
    const other = await lemmaPageMap.mediaDownloadProof(exact + '?other=1');
    globalThis.lemmaNativeMediaEvidence = (_, __, reply) => reply('protected');
    const protectedProof = await lemmaPageMap.mediaDownloadProof(exact);
    return { proven, other, protectedProof };
  })()`, true);
  assert.deepEqual(proof, { proven: { direct: true, licenceHint: true }, other: null, protectedProof: null });
});

test('media_info includes media and download controls inside an open shadow root', { timeout: 15_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': `<!doctype html><section id="player"></section>
    <script>
      document.getElementById('player').attachShadow({ mode: 'open' }).innerHTML =
        '<video src="/direct.mp4" title="Nested lecture"></video><a download href="/official">Download</a>';
    </script>` }, [
    'const browser = { dom: { openOrClosedShadowRoot() { return null; } } };',
    'globalThis.lemmaNativeMediaEvidence = (_, __, reply) => reply("direct");',
    ...scripts,
  ]);
  await browser.load('/');
  const result = await browser.evaluate('lemmaPageMap.mediaInfo()', true);
  assert.equal(result.media.length, 1);
  assert.equal(result.media[0].source, 'direct');
  assert.equal(result.media[0].title, 'Nested lecture');
  assert.equal(result.media[0].site_download_links.length, 1);
});
