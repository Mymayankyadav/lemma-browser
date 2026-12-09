// SPDX-License-Identifier: MPL-2.0
(() => {
  "use strict";
  if (browser.extension.inIncognitoContext) return;

  const events = ["playing", "pause", "ended", "emptied", "loadedmetadata", "resize"];
  let port = null;
  let observed = false;
  let video = null;
  let lastState;
  const observer = new MutationObserver(update);

  function hasVideo(media) {
    return media.isConnected && !media.ended && media.videoWidth > 0;
  }

  function update() {
    if (!observed) return;
    const previous = video;
    if (!video || !hasVideo(video) || video.paused) {
      const playing = Array.from(document.querySelectorAll("video")).find(media => hasVideo(media) && !media.paused);
      video = playing || (video && hasVideo(video) ? video : null);
    }
    if (!previous && video) observer.observe(document, { childList: true, subtree: true });
    if (previous && !video) observer.disconnect();
    const state = video ? (video.paused ? "paused" : "playing") : "none";
    if (state !== lastState) {
      lastState = state;
      port.postMessage(state);
    }
  }

  function onMedia(event) {
    if (event.target instanceof HTMLVideoElement) update();
  }

  function stopObserving() {
    for (const event of events) document.removeEventListener(event, onMedia, true);
    observer.disconnect();
    observed = false;
    video = null;
    lastState = undefined;
  }

  function connect() {
    const next = browser.runtime.connectNative("lemma.tab_media");
    port = next;
    next.onMessage.addListener(message => {
      if (port !== next) return;
      if (message?.type === "observe" && !observed) {
        observed = true;
        for (const event of events) document.addEventListener(event, onMedia, true);
        update();
      } else if (message?.type === "detach") {
        disconnect();
      } else if (video && hasVideo(video)) {
        if (message?.type === "pause") video.pause();
        if (message?.type === "play") video.play().catch(() => {});
      }
    });
    next.onDisconnect.addListener(() => {
      if (port !== next) return;
      port = null;
      stopObserving();
    });
  }

  function disconnect() {
    const previous = port;
    port = null;
    stopObserving();
    previous?.disconnect();
  }

  connect();
  addEventListener("pagehide", disconnect);
  addEventListener("pageshow", event => { if (event.persisted) connect(); });
})();
