// SPDX-License-Identifier: MPL-2.0
const ACTOR = 'LemmaOwnerMenu';
const registrationKey = Symbol.for('owner-menu@lemma.invalid.window-actor');

function ensureActor(extension, at = () => {}) {
  // The startup call and a later media bind may arrive through different API instances.
  if (extension[registrationKey]) return;
  at('alias-id');
  const resource = 'lemma-owner-menu-' + Services.uuid.generateUUID().toString().slice(1, -1);
  at('resource-handler');
  const resources = Services.io.getProtocolHandler('resource').QueryInterface(Ci.nsISubstitutingProtocolHandler);
  at('set-substitution');
  resources.setSubstitution(resource, extension.rootURI);
  try {
    at('register-window-actor');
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
  at('save-registration');
  extension[registrationKey] = registration;
  at('attach-close');
  extension.callOnClose(registration);
}

this.lemmaOwnerMenu = class extends ExtensionAPI {
  getAPI(context) {
    const extension = context.extension;
    return { lemmaOwnerMenu: {
      initialize: () => ensureActor(extension),
      bindMedia: async (tabId, frameId, trace = false) => {
        let phase = 'begin';
        const at = value => { phase = value; };
        const declined = stage => trace ? { bound: false, stage } : false;
        const details = error => String(error?.name || 'Error') + ': ' +
          String(error?.message ?? '').replace(/[\r\n]/g, ' ').slice(0, 200);
        async function bindFrame(diagnostic) {
          at('find-tab');
          const top = extension.tabManager.get(tabId).browser.browsingContext;
          if (!top) return declined('missing-tab-context');
          at('find-frame');
          const frame = frameId === 0 ? top : top.getAllBrowsingContextsInSubtree().find(context => context.id === frameId);
          if (!frame) return declined('missing-sender-frame');
          if (!frame.currentWindowGlobal) return declined('missing-frame-global');
          if (frame !== top) {
            at('notify-top');
            top.currentWindowGlobal?.getActor(ACTOR).sendAsyncMessage('MediaFrame', extension.id);
          }
          at('get-window-actor');
          const actor = frame.currentWindowGlobal.getActor(ACTOR);
          at('query-window-actor');
          if (!diagnostic) return actor.sendQuery('BindMedia', extension.id);
          const result = await actor.sendQuery('BindMedia', { trace: true, extension: extension.id });
          return typeof result?.bound === 'boolean' ? result : declined('unexpected-child-response');
        }
        try {
          ensureActor(extension, at);
        } catch (error) {
          if (!trace) throw error;
          const setup = phase + ': ' + details(error);
          let existing;
          try {
            const result = await bindFrame(false);
            existing = typeof result === 'object' ? JSON.stringify(result) : String(result);
          } catch (probeError) {
            existing = phase + ': ' + details(probeError);
          }
          return { bound: false, stage: 'registration-failed', setup, existing };
        }
        try { return await bindFrame(trace); }
        catch (error) {
          if (!trace) throw error;
          return { bound: false, stage: 'bind-failed', setup: phase + ': ' + details(error) };
        }
      },
    } };
  }
};
