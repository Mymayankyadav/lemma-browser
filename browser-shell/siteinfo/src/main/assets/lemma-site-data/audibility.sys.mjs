// SPDX-License-Identifier: MPL-2.0
/** Observe engine audio state, including muted media and audio in child frames. */
export class AudibilityWatch {
  constructor(browserForSession) {
    this.browserForSession = browserForSession;
    this.sessions = new Map();
    this.listeners = new Set();
  }

  watch(sessionId, enabled) {
    this.unwatch(sessionId);
    if (!enabled) return;
    const browser = this.browserForSession(sessionId);
    if (!browser) return;
    const changed = event => {
      if (event && !event.isTrusted) return;
      if (this.sessions.get(sessionId)?.browser !== browser) return;
      for (const listener of this.listeners) listener({ sessionId });
    };
    this.sessions.set(sessionId, { browser, changed });
    browser.addEventListener("DOMAudioPlaybackStarted", changed, true);
    browser.addEventListener("DOMAudioPlaybackStopped", changed, true);
    changed();
  }

  current(sessionId) {
    const watched = this.sessions.get(sessionId);
    if (!watched || watched.browser !== this.browserForSession(sessionId)) return null;
    const audible = watched.browser.browsingContext?.mediaController?.isAudible;
    return typeof audible === "boolean" ? audible : null;
  }

  unwatch(sessionId) {
    const watched = this.sessions.get(sessionId);
    if (!watched) return;
    this.sessions.delete(sessionId);
    watched.browser.removeEventListener("DOMAudioPlaybackStarted", watched.changed, true);
    watched.browser.removeEventListener("DOMAudioPlaybackStopped", watched.changed, true);
  }

  close() {
    for (const sessionId of this.sessions.keys()) this.unwatch(sessionId);
    this.listeners.clear();
  }
}
