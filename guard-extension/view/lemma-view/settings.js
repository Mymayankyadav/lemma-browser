// SPDX-License-Identifier: MPL-2.0

browser.runtime.onMessage.addListener((message, sender) => {
  if (message === 'watch-saved-filters' && sender.tab && sender.frameId === 0) {
    return browser.runtime.sendNativeMessage('lemma.watch_settings', { type: 'read-filters' }).then(reply => reply?.filters);
  }
  return undefined;
});
