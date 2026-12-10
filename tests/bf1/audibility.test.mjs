// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import test from 'node:test';
import { AudibilityWatch } from '../../browser-shell/siteinfo/src/main/assets/lemma-site-data/audibility.sys.mjs';

function browser(audible) {
  const handlers = new Map();
  return {
    browsingContext: { mediaController: { isAudible: audible } },
    addEventListener(type, handler, capture) { assert.equal(capture, true); handlers.set(type, handler); },
    removeEventListener(type, handler, capture) {
      assert.equal(capture, true); assert.equal(handlers.get(type), handler); handlers.delete(type);
    },
    emit(type, trusted = true) { handlers.get(type)?.({ isTrusted: trusted }); },
    handlers,
  };
}

test('muted video stays inaudible and an engine mute/unmute updates the correct session', () => {
  const audio = browser(true), video = browser(false);
  const sessions = new Map([['audio', audio], ['muted-video', video]]);
  const watch = new AudibilityWatch(id => sessions.get(id));
  const changed = [];
  watch.listeners.add(event => changed.push([event.sessionId, watch.current(event.sessionId)]));
  watch.watch('audio', true);
  watch.watch('muted-video', true);
  assert.deepEqual(changed, [['audio', true], ['muted-video', false]]);
  // Audio-track count and the page's playing state do not establish audibility.
  video.emit('DOMAudioPlaybackStarted', false);
  assert.equal(changed.length, 2);
  video.browsingContext.mediaController.isAudible = true;
  video.emit('DOMAudioPlaybackStarted');
  audio.browsingContext.mediaController.isAudible = false;
  audio.emit('DOMAudioPlaybackStopped');
  assert.deepEqual(changed.slice(2), [['muted-video', true], ['audio', false]]);
  watch.close();
  assert.equal(audio.handlers.size + video.handlers.size, 0);
});

test('closed and replaced sessions cannot report audibility for their old browser', () => {
  const old = browser(true), replacement = browser(false);
  const sessions = new Map([['tab', old]]);
  const watch = new AudibilityWatch(id => sessions.get(id));
  watch.watch('tab', true);
  sessions.set('tab', replacement);
  assert.equal(watch.current('tab'), null);
  watch.watch('tab', true);
  assert.equal(old.handlers.size, 0);
  assert.equal(watch.current('tab'), false);
  watch.watch('tab', false);
  assert.equal(watch.current('tab'), null);
  assert.equal(replacement.handlers.size, 0);
});
