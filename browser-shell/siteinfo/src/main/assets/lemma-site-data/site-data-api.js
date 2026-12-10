// SPDX-License-Identifier: MPL-2.0
"use strict";

// Built-in add-on rootURIs resolve to jar: URLs. Gecko's system-module loader
// requires the original resource: URL for native experiment modules and actors.
const MODULE_ROOT = "resource://android/assets/lemma-site-data/";

this.lemmaSiteData = class extends ExtensionAPI {
  getAPI(context) {
    if (!this.captureActorRegistered) {
      ChromeUtils.registerWindowActor("LemmaSiteCapture", {
        allFrames: true,
        parent: { esModuleURI: `${MODULE_ROOT}capture-parent.sys.mjs` },
        child: { esModuleURI: `${MODULE_ROOT}capture-child.sys.mjs`,
          events: { play: { capture: true, mozSystemGroup: true }, volumechange: { capture: true, mozSystemGroup: true } } },
      });
      this.captureActorRegistered = true;
    }
    if (!this.pickerActorRegistered) {
      ChromeUtils.registerWindowActor("LemmaPickerStep", {
        allFrames: true,
        parent: { esModuleURI: `${MODULE_ROOT}picker-parent.sys.mjs` },
        child: { esModuleURI: `${MODULE_ROOT}picker-child.sys.mjs`, events: {
          MozOpenDateTimePicker: { capture: true, mozSystemGroup: true },
          click: { capture: true, mozSystemGroup: true },
        } },
      });
      this.pickerActorRegistered = true;
    }
    this.mediaSessions ||= new Set();
    const mediaSessions = this.mediaSessions;
    const mediaModule = () => ChromeUtils.importESModule(`${MODULE_ROOT}capture-parent.sys.mjs`);
    const currentMediaDocument = (sessionId, origin, contextId, privateMode, documentId) => {
      const top = Services.ww.getWindowByName(sessionId)?.browser?.browsingContext;
      const global = top?.currentWindowGlobal;
      const principal = global?.documentPrincipal;
      return mediaSessions.has(sessionId) && global?.isCurrentGlobal && global.isActiveInTab &&
        String(global.innerWindowId) === documentId && principal?.isContentPrincipal &&
        principal.originNoSuffix === origin &&
        (principal.originAttributes.geckoViewSessionContextId || "") === contextId &&
        principal.originAttributes.privateBrowsingId === (privateMode ? 1 : 0);
    };
    return {
      lemmaSiteData: {
        async pickerStepBase(sessionId, type, value, min, max, step) {
          const top = Services.ww.getWindowByName(sessionId)?.browser?.browsingContext;
          const global = top?.currentWindowGlobal;
          if (!global?.isCurrentGlobal || !global.isActiveInTab) return null;
          const frames = [];
          function collect(context) {
            if (context.currentWindowGlobal?.isCurrentGlobal) frames.push(context.currentWindowGlobal);
            for (const child of context.children) collect(child);
          }
          collect(top);
          const values = await Promise.all(frames.map(async frame => {
            try {
              return await frame.getActor("LemmaPickerStep").sendQuery("PickerStepBase", {
                expectedTopId: String(global.innerWindowId), type, value, min, max, step,
              });
            } catch { return null; }
          }));
          const matches = values.filter(value => typeof value === "number" && Number.isFinite(value));
          return global.isCurrentGlobal && top.currentWindowGlobal === global && matches.length === 1 ? matches[0] : null;
        },
        initialize: async () => {
          if (!this.audibility) {
            const { AudibilityWatch } = ChromeUtils.importESModule(`${MODULE_ROOT}audibility.sys.mjs`);
            this.audibility = new AudibilityWatch(id => Services.ww.getWindowByName(id)?.browser);
          }
          if (!this.uninstallClipboard) {
            const { installClipboardAttribution } = ChromeUtils.importESModule(
              `${MODULE_ROOT}clipboard-attribution.sys.mjs`);
            const { GeckoViewClipboardPermission } = ChromeUtils.importESModule(
              "resource://gre/modules/GeckoViewClipboardPermission.sys.mjs");
            const { PromptUtils } = ChromeUtils.importESModule("resource://gre/modules/PromptUtils.sys.mjs");
            this.uninstallClipboard = installClipboardAttribution(GeckoViewClipboardPermission,
              () => PromptUtils.objectToPropBag({ ok: false }));
          }
        },
        watchAudibility: async (sessionId, enabled) => { this.audibility?.watch(sessionId, enabled); },
        audibility: async sessionId => this.audibility?.current(sessionId) ?? null,
        onAudibilityChanged: new ExtensionCommon.EventManager({
          context, name: "lemmaSiteData.onAudibilityChanged", register: fire => {
            const listener = event => fire.async(event);
            // initialize precedes native requests; subscription may be registered first by the bridge.
            const { AudibilityWatch } = ChromeUtils.importESModule(`${MODULE_ROOT}audibility.sys.mjs`);
            this.audibility ||= new AudibilityWatch(id => Services.ww.getWindowByName(id)?.browser);
            this.audibility.listeners.add(listener);
            return () => this.audibility.listeners.delete(listener);
          },
        }).api(),
        async watchMedia(sessionId, enabled) {
          if (enabled) mediaSessions.add(sessionId); else mediaSessions.delete(sessionId);
        },
        async validateMedia(sessionId, origin, contextId, privateMode, documentId) {
          return Boolean(currentMediaDocument(sessionId, origin, contextId, privateMode, documentId));
        },
        async safeBrowsingStatus() {
          const { safeBrowsingStatus } = ChromeUtils.importESModule(
            `${MODULE_ROOT}safe-browsing.sys.mjs`);
          const { SafeBrowsing } = ChromeUtils.importESModule("resource://gre/modules/SafeBrowsing.sys.mjs");
          const manager = Cc["@mozilla.org/url-classifier/listmanager;1"].getService(Ci.nsIUrlListManager);
          const database = Cc["@mozilla.org/url-classifier/dbservice;1"].getService(Ci.nsIUrlClassifierDBService);
          return safeBrowsingStatus(SafeBrowsing, manager, database, Services.prefs);
        },
        onMediaStarted: new ExtensionCommon.EventManager({
          context, name: "lemmaSiteData.onMediaStarted", register: fire => {
            const listeners = mediaModule().playbackListeners;
            const listener = frame => {
              if (!frame.isCurrentGlobal) return;
              const top = frame.browsingContext.top;
              const global = top.currentWindowGlobal;
              const principal = global?.documentPrincipal;
              if (!global?.isCurrentGlobal || !global.isActiveInTab || !principal?.isContentPrincipal ||
                  (!principal.URI.schemeIs("http") && !principal.URI.schemeIs("https"))) return;
              for (const sessionId of mediaSessions) {
                if (Services.ww.getWindowByName(sessionId)?.browser?.browsingContext !== top) continue;
                fire.async({ sessionId, documentId: String(global.innerWindowId), origin: principal.originNoSuffix,
                  contextId: principal.originAttributes.geckoViewSessionContextId || "",
                  privateMode: principal.originAttributes.privateBrowsingId === 1 });
              }
            };
            listeners.add(listener);
            return () => listeners.delete(listener);
          },
        }).api(),
        async revokeCapture(sessionId, origin, contextId, privateMode, cameraOff, microphoneOff) {
          const window = Services.ww.getWindowByName(sessionId);
          const top = window?.browser?.browsingContext;
          const global = top?.currentWindowGlobal;
          const principal = global?.documentPrincipal;
          const attributes = principal?.originAttributes;
          if ((!cameraOff && !microphoneOff) || !global?.isCurrentGlobal || !principal?.isContentPrincipal ||
              principal.originNoSuffix !== origin ||
              (attributes.geckoViewSessionContextId || "") !== contextId ||
              attributes.privateBrowsingId !== (privateMode ? 1 : 0)) return false;
          const expectedTopId = String(global.innerWindowId);
          const frames = [];
          function collect(context) {
            const frame = context.currentWindowGlobal;
            if (frame?.isCurrentGlobal) frames.push(frame);
            for (const child of context.children) collect(child);
          }
          collect(top);
          const results = await Promise.all(frames.map(async frame => {
            try {
              return await frame.getActor("LemmaSiteCapture").sendQuery("StopCapture", {
                expectedTopId, cameraOff, microphoneOff,
              });
            } catch {
              // Closing or navigating a frame already ends its captures. An actor
              // failure in another live frame must not interrupt the remaining queries.
              return !frame.isCurrentGlobal;
            }
          }));
          return global.isCurrentGlobal && top.currentWindowGlobal === global && results.every(Boolean);
        },
        async usage(origin, contextId, privateMode) {
          const url = Services.io.newURI(origin);
          if ((!url.schemeIs("http") && !url.schemeIs("https")) ||
              url.userPass || url.pathQueryRef !== "/" ||
              (contextId && !/^gvctx(?:empty|[a-f0-9]+)$/.test(contextId))) {
            return {};
          }
          const attributes = { privateBrowsingId: privateMode ? 1 : 0 };
          if (contextId) attributes.geckoViewSessionContextId = contextId;
          const principal = Services.scriptSecurityManager.createContentPrincipal(url, attributes);
          const host = url.asciiHost;
          let cookies;
          try {
            cookies = Services.cookies.getCookiesFromHost(host, attributes, false)
              .filter(cookie => cookie.rawHost === host)
              .length;
          } catch {
            cookies = null;
          }
          // Gecko's quota total is for this principal, including IndexedDB, Cache API and filesystem data.
          // It is separate from the cookie count and the network cache.
          const bytes = await new Promise(resolve => {
            Services.qms.getUsageForPrincipal(principal, request => {
              try {
                resolve(Components.isSuccessCode(request.resultCode)
                  ? request.result.QueryInterface(Ci.nsIQuotaOriginUsageResult).usage
                  : null);
              } catch {
                resolve(null);
              }
            });
          }).catch(() => null);
          return { bytes, cookies };
        },
      },
    };
  }

  onShutdown() {
    this.audibility?.close();
    this.uninstallClipboard?.();
    if (this.captureActorRegistered) ChromeUtils.unregisterWindowActor("LemmaSiteCapture");
    if (this.pickerActorRegistered) ChromeUtils.unregisterWindowActor("LemmaPickerStep");
  }
};
