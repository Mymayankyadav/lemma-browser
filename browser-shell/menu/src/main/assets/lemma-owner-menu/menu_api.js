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
            events: { contextmenu: { capture: true, mozSystemGroup: true }, pagehide: {} },
          },
        });
        this.registered = true;
        this.extension.callOnClose(this);
      } catch (error) {
        this.resources.setSubstitution(this.resource, null);
        throw error;
      }
    }, bindMedia: async (tabId, frameId, trace = false) => {
      const declined = stage => trace ? { bound: false, stage } : false;
      if (!this.registered) return declined('actor-unregistered');
      const top = this.extension.tabManager.get(tabId).browser.browsingContext;
      // Gecko gives extension subframes their browsing-context ID; resolve only inside the sender's tab.
      const frame = frameId === 0 ? top : top.getAllBrowsingContextsInSubtree().find(context => context.id === frameId);
      if (!frame) return declined(frameId === 0 ? 'missing-tab-context' : 'missing-sender-frame');
      if (!frame.currentWindowGlobal) return declined('missing-frame-global');
      if (frame !== top) top.currentWindowGlobal?.getActor(ACTOR).sendAsyncMessage('MediaFrame', this.extension.id);
      const actor = frame.currentWindowGlobal.getActor(ACTOR);
      if (!trace) return actor.sendQuery('BindMedia', this.extension.id);
      const result = await actor.sendQuery('BindMedia', { trace: true, extension: this.extension.id });
      return typeof result?.bound === 'boolean' ? result : declined('unexpected-child-response');
    } } };
  }

  close() {
    try { ChromeUtils.unregisterWindowActor(ACTOR); }
    finally { this.resources.setSubstitution(this.resource, null); }
  }
};
