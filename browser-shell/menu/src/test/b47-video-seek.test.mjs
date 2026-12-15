// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const source = readFileSync(new URL('../main/assets/lemma-owner-menu/media_bridge.js', import.meta.url), 'utf8');
const address = 'https://fixture.invalid/lecture';

function fixture({ incognito = false, topLevel = true } = {}) {
  const messages = [];
  const player = { isConnected: true, currentTime: 0, duration: 900, readyState: 1,
    seekable: { length: 1, start: () => 0, end: () => 820 } };
  const videos = [player];
  let receive;
  let disconnect;
  const port = {
    onMessage: { addListener(listener) { receive = listener; } },
    onDisconnect: { addListener(listener) { disconnect = listener; } },
    postMessage(message) { messages.push(JSON.parse(message)); },
  };
  const window = { addEventListener() {} };
  window.top = topLevel ? window : {};
  runInNewContext(source, {
    window, location: { href: address }, addEventListener() {},
    document: { querySelector: () => player, querySelectorAll: () => videos },
    MutationObserver: class { observe() {} },
    browser: { extension: { inIncognitoContext: incognito }, runtime: { connectNative: () => port } },
  });
  return { messages, player, videos, receive, disconnect };
}

test('video seek requires explicit Personal opt-in and an in-range position', async () => {
  const { messages, player, receive } = fixture();
  const seek = seconds => receive({ operation: 'b47-video-seek', seconds, address });
  assert.equal(messages[0].videoDuration, undefined);
  await seek(20);
  assert.equal(player.currentTime, 0);
  await receive({ operation: 'b36-presence', videoLinks: true });
  assert.equal(messages.at(-1).videoDuration, 900);
  for (const seconds of [-1, NaN, Infinity, 821, 901, '3']) await seek(seconds);
  assert.equal(player.currentTime, 0);
  await seek(751);
  assert.equal(player.currentTime, 751);
});

test('never seek a Private, framed, ambiguous, replaced or different document player', async () => {
  assert.equal(fixture({ incognito: true }).receive, undefined);
  const seek = { operation: 'b47-video-seek', seconds: 12, address };
  const frame = fixture({ topLevel: false });
  await frame.receive({ operation: 'b36-presence', videoLinks: true });
  await frame.receive(seek);
  assert.equal(frame.player.currentTime, 0);
  const { player, receive, videos } = fixture();
  await receive({ operation: 'b36-presence', videoLinks: true });
  await receive({ ...seek, address: address + '/other' });
  videos.push({ ...player });
  await receive(seek);
  assert.equal(player.currentTime, 0);
  videos.shift();
  await receive(seek);
  assert.equal(videos[0].currentTime, 0);
});

test('a retired port or disconnected player can no longer seek', async () => {
  const { receive, player, disconnect } = fixture();
  const command = { operation: 'b47-video-seek', seconds: 20, address };
  await receive({ operation: 'b36-presence', videoLinks: true });
  player.isConnected = false;
  await receive(command);
  assert.equal(player.currentTime, 0);
  player.isConnected = true;
  disconnect();
  await receive(command);
  assert.equal(player.currentTime, 0);
});
