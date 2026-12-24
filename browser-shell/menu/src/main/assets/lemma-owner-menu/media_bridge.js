// SPDX-License-Identifier: MPL-2.0
// Discover Personal players after parsing. Documents without media need no native delegate.
(() => {
  if (browser.extension.inIncognitoContext) return;
  let mediaPort;
  let shown = true;
  let reported;
  let timer;
  let videoLinks = false;
  let advertisedVideo;

  // A never-played video does not yet have a Gecko MediaSession. Expose its
  // duration only to the native Personal tab, never a URL or a frame selector.
  function linkVideo() {
    if (!videoLinks || !shown || window !== window.top) return;
    const videos = document.querySelectorAll('video');
    if (videos.length !== 1) return;
    const video = videos[0];
    if (video.isConnected && video.readyState >= 1 && Number.isFinite(video.duration) &&
        video.duration > 0 && video.seekable.length > 0) return video;
  }
  const observer = new MutationObserver(schedule);
  const bind = () => browser.runtime.sendMessage({ type: 'lemma-bind-owner-media' }).catch(() => false);

  function retire(current) {
    if (mediaPort !== current) return;
    mediaPort = null;
    reported = undefined;
    videoLinks = false;
    advertisedVideo = undefined;
    globalThis.lemmaOwnerMediaCommand?.('{"operation":"b36-release"}', () => {});
  }

  function hide() {
    shown = false;
    globalThis.lemmaOwnerMediaRootNeeded = false;
    clearTimeout(timer);
    timer = undefined;
    observer.disconnect();
    const current = mediaPort;
    if (current) {
      retire(current);
      current.disconnect();
    }
  }

  function connectMedia() {
    const current = browser.runtime.connectNative('lemma.media_save');
    mediaPort = current;
    let revision = 0;
    current.onMessage.addListener(async message => {
      if (mediaPort !== current) return;
      const operation = message?.operation;
      if (operation === 'b36-close-port') { hide(); return; }
      if (operation === 'b36-presence') {
        if (typeof message.videoLinks === 'boolean') videoLinks = message.videoLinks;
        report(true);
        return;
      }
      if (operation === 'b47-video-seek') {
        const video = linkVideo();
        const seconds = message.seconds;
        if (!video || video !== advertisedVideo || location.href !== message.address ||
            !Number.isFinite(seconds) || seconds < 0 || seconds > video.duration) return;
        for (let i = 0; i < video.seekable.length; i++) {
          if (video.seekable.start(i) <= seconds && seconds <= video.seekable.end(i)) {
            video.currentTime = seconds;
            break;
          }
        }
        return;
      }
      if (!/^b36-(?:list|size|check|moment|resume|captions|caption-seek|download|site-download|resource-ack|resource-wait|resource-cancel|resource-redirect|release)$/.test(operation)) return;
      if (operation === 'b36-release') revision++;
      const atRequest = revision;
      if (typeof globalThis.lemmaOwnerMediaCommand !== 'function') {
        // Only a new owner request needs the actor. Navigation can release an unused document.
        if (operation === 'b36-list' || operation === 'b36-resume') await bind();
      }
      if (mediaPort !== current || atRequest !== revision) return;
      const command = globalThis.lemmaOwnerMediaCommand;
      if (typeof command !== 'function') {
        if (message.request !== undefined) current.postMessage(JSON.stringify({ type: 'reply', request: message.request, ok: false }));
        return;
      }
      command(JSON.stringify(message), value => {
        if (mediaPort === current) current.postMessage(value);
      });
    });
    current.onDisconnect.addListener(() => retire(current));
    // Android also needs an authenticated top document for a player that lives in a frame.
    if (window !== window.top) void bind();
    return current;
  }

  function hasPlayer() {
    const roots = [document];
    let inspected = 0;
    for (const root of roots) {
      if (root !== document) observer.observe(root, { childList: true, subtree: true });
      if (root.querySelector('audio,video')) return true;
      for (const element of root.querySelectorAll('*')) {
        if (element.shadowRoot) roots.push(element.shadowRoot);
        if (++inspected >= 12_000) return false;
      }
    }
    return false;
  }

  function report(force = false) {
    if (!shown) return;
    const present = hasPlayer();
    if (!present && !mediaPort && !globalThis.lemmaOwnerMediaRootNeeded) return;
    try {
      const port = mediaPort ?? connectMedia();
      advertisedVideo = linkVideo();
      const state = JSON.stringify({ type: 'b36-media-present', present, address: location.href,
        videoDuration: advertisedVideo?.duration });
      if (force || state !== reported) {
        port.postMessage(state);
        reported = state;
      }
    } catch { /* The document may already be closing. */ }
  }

  function schedule() {
    if (shown && timer === undefined) timer = setTimeout(() => { timer = undefined; report(); }, 80);
  }

  function observe() {
    shown = true;
    observer.observe(document, { childList: true, subtree: true });
    report();
  }

  globalThis.lemmaOwnerMediaRootReady = () => report();
  window.addEventListener('loadedmetadata', () => report(), true);
  for (const event of ['durationchange', 'canplay', 'emptied']) {
    window.addEventListener(event, () => { if (videoLinks) report(); }, true);
  }
  window.addEventListener('hashchange', schedule);
  window.addEventListener('popstate', schedule);
  addEventListener('pageshow', observe);
  addEventListener('pagehide', hide);
  observe();
})();
