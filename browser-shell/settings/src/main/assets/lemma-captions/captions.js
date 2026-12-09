// SPDX-License-Identifier: MPL-2.0
"use strict";

(() => {
  let enabled = false;
  let languages = [];
  const media = new Map();
  const changed = new Map();

  function restore() {
    for (const [track, previous] of changed) {
      // Preserve a newer choice made by the page or the owner using the media controls.
      if (track.mode === "showing") track.mode = previous;
    }
    changed.clear();
  }

  function apply(element) {
    if (!enabled || !element.isConnected) return;
    const tracks = Array.from(element.textTracks || []).filter(track =>
      track.kind === "captions" || track.kind === "subtitles");
    if (tracks.some(track => track.mode === "showing")) return;
    const preferred = languages.map(tag => tag.toLowerCase());
    const chosen = preferred.map(language => tracks.find(track => {
      const actual = track.language.toLowerCase();
      return actual === language || actual.split("-")[0] === language.split("-")[0];
    })).find(Boolean) || tracks[0];
    if (chosen) {
      if (!changed.has(chosen)) changed.set(chosen, chosen.mode);
      chosen.mode = "showing";
    }
  }

  function scan() {
    for (const [element, listener] of media) {
      if (!element.isConnected) {
        element.textTracks.removeEventListener("addtrack", listener);
        element.removeEventListener("loadedmetadata", listener);
        media.delete(element);
      }
    }
    for (const element of document.querySelectorAll("video, audio")) {
      if (!media.has(element)) {
        const listener = () => apply(element);
        element.textTracks.addEventListener("addtrack", listener);
        element.addEventListener("loadedmetadata", listener);
        media.set(element, listener);
      }
      apply(element);
    }
  }

  const port = browser.runtime.connect({ name: "lemma-captions-frame" });
  port.onMessage.addListener(settings => {
    if (typeof settings?.enabled !== "boolean" || !Array.isArray(settings.languages)) return;
    const nextLanguages = settings.languages.filter(tag => typeof tag === "string");
    if (!settings.enabled || nextLanguages.join(",") !== languages.join(",")) restore();
    enabled = settings.enabled;
    languages = nextLanguages;
    observer.disconnect();
    if (enabled) {
      observer.observe(document, { subtree: true, childList: true });
      scan();
    }
  });
  const observer = new MutationObserver(scan);
  window.addEventListener("pageshow", () => { if (enabled) scan(); });
  window.addEventListener("pagehide", event => {
    if (event.persisted) return;
    observer.disconnect();
    restore();
    port.disconnect();
  });
})();
