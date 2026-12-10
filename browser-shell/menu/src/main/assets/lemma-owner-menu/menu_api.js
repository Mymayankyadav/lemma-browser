// SPDX-License-Identifier: MPL-2.0
const ACTOR = 'LemmaOwnerMenu';
const registrationKey = Symbol.for('owner-menu@lemma.invalid.window-actor');

function ensureActor(extension) {
  // The startup call and a later media bind may arrive through different API instances.
  if (extension[registrationKey]) return;
  const resource = 'lemma-owner-menu-' + Services.uuid.generateUUID().toString().slice(1, -1);
  const resources = Services.io.getProtocolHandler('resource').QueryInterface(Ci.nsISubstitutingProtocolHandler);
  resources.setSubstitution(resource, extension.rootURI);
  try {
    ChromeUtils.registerWindowActor(ACTOR, {
      allFrames: true,
      matches: ['http://*/*', 'https://*/*'],
      child: {
        esModuleURI: `resource://${resource}/menu_child.mjs`,
        events: { contextmenu: { capture: true, mozSystemGroup: true }, pagehide: {} },
      },
    });
  } catch (error) {
    resources.setSubstitution(resource, null);
    throw error;
  }
  const registration = {
    close() {
      if (extension[registrationKey] !== registration) return;
      delete extension[registrationKey];
      try { ChromeUtils.unregisterWindowActor(ACTOR); }
      finally { resources.setSubstitution(resource, null); }
    },
  };
  extension[registrationKey] = registration;
  extension.callOnClose(registration);
}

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
