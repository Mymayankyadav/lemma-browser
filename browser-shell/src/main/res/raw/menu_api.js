// SPDX-License-Identifier: MPL-2.0
const ACTOR = 'LemmaOwnerMenu';

this.lemmaOwnerMenu = class extends ExtensionAPI {
  getAPI() {
    return { lemmaOwnerMenu: { initialize: () => {
      if (this.registered) return;
      this.resource = 'lemma-owner-menu-' + Services.uuid.generateUUID().toString().slice(1, -1);
      this.resources = Services.io.getProtocolHandler('resource').QueryInterface(Ci.nsISubstitutingProtocolHandler);
      this.resources.setSubstitution(this.resource, this.extension.rootURI);
      try {
        ChromeUtils.registerWindowActor(ACTOR, {
          allFrames: true,
          matches: ['http://*/*', 'https://*/*'],
          child: {
            esModuleURI: `resource://${this.resource}/menu_child.mjs`,
            events: { contextmenu: { capture: true, mozSystemGroup: true }, pageshow: {}, pagehide: {} },
          },
        });
        this.registered = true;
        this.extension.callOnClose(this);
      } catch (error) {
        this.resources.setSubstitution(this.resource, null);
        throw error;
      }
    }, bindMedia: async tabId => {
      if (!this.registered) return false;
      const global = this.extension.tabManager.get(tabId).browser.browsingContext.currentWindowGlobal;
      return global ? global.getActor(ACTOR).sendQuery('BindMedia', this.extension.id) : false;
    } } };
  }

  close() {
    try { ChromeUtils.unregisterWindowActor(ACTOR); }
    finally { this.resources.setSubstitution(this.resource, null); }
  }
};
