// SPDX-License-Identifier: MPL-2.0
// The Android Components source script and the isolated viewer share this one-use document cache.
"use strict";

browser.runtime.onMessage.addListener(message => {
  const { action, id, doc } = message;
  if (typeof id !== "string" || !/^[0-9a-f-]{36}$/i.test(id)) return false;
  if (action === "addSerializedDoc" && typeof doc === "string") {
    return browser.storage.session.set({ [id]: doc });
  }
  if (action === "getSerializedDoc") {
    return (async () => {
      const { [id]: cached } = await browser.storage.session.get(id);
      // A poll can miss just before the source saves its document. Leave that upcoming entry alone.
      if (typeof cached === "string") await browser.storage.session.remove(id);
      return cached;
    })();
  }
  return false;
});
