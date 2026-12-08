// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const source = readFileSync(new URL('../../browser-shell/settings/src/main/assets/lemma-captions/captions.js', import.meta.url), 'utf8');

function fixture(tracks) {
  const events = new Map();
  const trackEvents = new Map();
  let receive;
  let mutation;
  let disconnected = false;
  let observing = false;
  const list = Object.assign(tracks, {
    addEventListener: (name, listener) => trackEvents.set(name, listener),
    removeEventListener: name => trackEvents.delete(name),
  });
  const element = { textTracks: list, isConnected: true, addEventListener() {}, removeEventListener() {} };
  vm.runInNewContext(source, {
    browser: { runtime: { connect: () => ({
      onMessage: { addListener: listener => { receive = listener; } },
      disconnect: () => { disconnected = true; },
    }) } },
    document: { querySelectorAll: () => [element] },
    window: { addEventListener: (name, listener) => events.set(name, listener) },
    MutationObserver: class {
      constructor(listener) { mutation = listener; }
      observe() { observing = true; }
      disconnect() { observing = false; }
    },
  });
  return {
    settings: (enabled, languages = []) => receive({ enabled, languages }),
    addTrack: track => { tracks.push(track); trackEvents.get('addtrack')?.(); },
    mutation: () => mutation(),
    event: (name, event = {}) => events.get(name)?.(event),
    observing: () => observing,
    disconnected: () => disconnected,
  };
}

const track = (language = 'en', mode = 'disabled', kind = 'captions') => ({ language, mode, kind });

test('the disabled preference leaves caption modes and DOM observation alone', () => {
  const original = track();
  const page = fixture([original]);
  page.settings(false);
  assert.equal(original.mode, 'disabled');
  assert.equal(page.observing(), false);
});

test('enabling selects a matching readable language and disabling restores the prior mode', () => {
  const english = track('en');
  const hindi = track('hi', 'hidden', 'subtitles');
  const page = fixture([english, hindi]);
  page.settings(true, ['hi-IN']);
  assert.equal(hindi.mode, 'showing');
  assert.equal(english.mode, 'disabled');
  page.settings(false);
  assert.equal(hindi.mode, 'hidden');
  assert.equal(page.observing(), false);
});

test('the browser preserves captions already selected by the owner or website', () => {
  const owner = track('en', 'showing');
  const available = track('hi');
  const page = fixture([owner, available]);
  page.settings(true, ['hi']);
  page.settings(false);
  assert.equal(owner.mode, 'showing');
  assert.equal(available.mode, 'disabled');
});

test('Undo does not overwrite a newer selection made in the media controls', () => {
  const selected = track();
  const page = fixture([selected]);
  page.settings(true);
  assert.equal(selected.mode, 'showing');
  selected.mode = 'hidden';
  page.settings(false);
  assert.equal(selected.mode, 'hidden');
});

test('captions added after playback starts are selected, but metadata tracks are not', () => {
  const metadata = track('en', 'hidden', 'metadata');
  const page = fixture([metadata]);
  page.settings(true);
  assert.equal(metadata.mode, 'hidden');
  const captions = track();
  page.addTrack(captions);
  assert.equal(captions.mode, 'showing');
});

test('back-forward cache preserves the live preference connection', () => {
  const captions = track();
  const page = fixture([captions]);
  page.settings(true);
  page.event('pagehide', { persisted: true });
  assert.equal(page.disconnected(), false);
  page.settings(false);
  page.event('pageshow', { persisted: true });
  assert.equal(captions.mode, 'disabled');
  page.event('pagehide', { persisted: false });
  assert.equal(page.disconnected(), true);
});
