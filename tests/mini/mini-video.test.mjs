// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import { test } from 'node:test';

const script = readFileSync(new URL('../../browser-shell/tabs/src/main/assets/lemma-tab-icons/video.js', import.meta.url), 'utf8');

function fixture(privateMode = false) {
  const messages = [];
  const commands = [];
  const pageListeners = new Map();
  const mediaListeners = new Map();
  const ports = [];
  class Video {
    paused = true;
    ended = false;
    videoWidth = 320;
    isConnected = true;
    play() {
      this.paused = false;
      mediaListeners.get('playing')?.({ target: this });
      return Promise.resolve();
    }
    pause() {
      this.paused = true;
      mediaListeners.get('pause')?.({ target: this });
    }
  }
  const videos = [new Video(), new Video()];
  let mutation;
  const document = {
    querySelectorAll: name => name === 'video' ? videos : [],
    addEventListener: (event, handler) => mediaListeners.set(event, handler),
    removeEventListener: event => mediaListeners.delete(event),
  };
  const browser = {
    extension: { inIncognitoContext: privateMode },
    runtime: {
      connectNative(name) {
        assert.equal(name, 'lemma.tab_media');
        let onDisconnect;
        const port = {
          onMessage: { addListener: run => commands.push(run) },
          onDisconnect: { addListener: run => { onDisconnect = run; } },
          postMessage: state => messages.push(state),
          disconnect: () => onDisconnect?.(),
        };
        ports.push(port);
        return port;
      },
    },
  };
  runInNewContext(script, {
    addEventListener: (event, handler) => pageListeners.set(event, handler), browser, document,
    HTMLVideoElement: Video,
    MutationObserver: class {
      constructor(callback) { mutation = callback; }
      observe() {}
      disconnect() {}
    },
  });
  return { commands, mediaListeners, messages, mutation, pageListeners, ports, videos };
}

test('observes playing video and controls the same element after pausing', async () => {
  const { commands: [command], messages, videos: [video, idle] } = fixture();
  await video.play();
  assert.deepEqual(messages, []);
  command({ type: 'observe' });
  command({ type: 'pause' });
  command({ type: 'play' });
  assert.deepEqual(messages, ['playing', 'paused', 'playing']);
  assert.equal(idle.paused, true);
});

test('ignores an audio-only media element and clears video removed from the document', async () => {
  const { commands: [command], messages, mutation, videos: [video, audio] } = fixture();
  command({ type: 'observe' });
  audio.videoWidth = 0;
  await audio.play();
  await video.play();
  video.isConnected = false;
  mutation();
  assert.deepEqual(messages, ['none', 'playing', 'none']);
});

test('old ports cannot control a restored document and Private opens no native connection', async () => {
  const { commands, mediaListeners, messages, pageListeners, ports, videos: [video] } = fixture();
  commands[0]({ type: 'observe' });
  await video.play();
  pageListeners.get('pagehide')();
  assert.equal(mediaListeners.size, 0);
  pageListeners.get('pageshow')({ persisted: true });
  assert.equal(ports.length, 2);
  commands[1]({ type: 'observe' });
  commands[0]({ type: 'pause' });
  assert.equal(video.paused, false);
  assert.deepEqual(messages, ['none', 'playing', 'playing']);
  assert.equal(fixture(true).ports.length, 0);
});
