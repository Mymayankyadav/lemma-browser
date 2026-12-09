// SPDX-License-Identifier: MPL-2.0
browser.lemmaOwnerMenu.initialize();
browser.runtime.onMessage.addListener((message, sender) => {
  if (message?.type === 'lemma-bind-owner-media' && sender.id === browser.runtime.id &&
      Number.isSafeInteger(sender.frameId) && sender.frameId >= 0 && Number.isInteger(sender.tab?.id)) {
    return browser.lemmaOwnerMenu.bindMedia(sender.tab.id, sender.frameId);
  }
});
