// SPDX-License-Identifier: MPL-2.0
const { ACTOR, ensureActor } = ChromeUtils.importESModule(
  'resource://android/assets/lemma-owner-menu/menu-registration.sys.mjs'
);

this.lemmaOwnerMenu = class extends ExtensionAPI {
  getAPI(context) {
    const extension = context.extension;
    return { lemmaOwnerMenu: {
      initialize: () => ensureActor(extension),
      bindMedia: async (tabId, frameId) => {
        ensureActor(extension);
        const top = extension.tabManager.get(tabId).browser.browsingContext;
        // Gecko gives extension subframes their browsing-context ID; resolve only inside the sender's tab.
        const frame = frameId === 0 ? top : top.getAllBrowsingContextsInSubtree().find(context => context.id === frameId);
        if (!frame?.currentWindowGlobal) return false;
        if (frame !== top) top.currentWindowGlobal?.getActor(ACTOR).sendAsyncMessage('MediaFrame', extension.id);
        return frame.currentWindowGlobal.getActor(ACTOR).sendQuery('BindMedia', extension.id);
      },
    } };
  }
};
