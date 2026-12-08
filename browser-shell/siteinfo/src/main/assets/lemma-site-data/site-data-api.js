// SPDX-License-Identifier: MPL-2.0
"use strict";

this.lemmaSiteData = class extends ExtensionAPI {
  getAPI(context) {
    if (!this.captureActorRegistered) {
      ChromeUtils.registerWindowActor("LemmaSiteCapture", {
        allFrames: true,
        parent: { esModuleURI: this.extension.rootURI.resolve("capture-parent.sys.mjs") },
        child: { esModuleURI: this.extension.rootURI.resolve("capture-child.sys.mjs"),
          events: { play: { capture: true }, volumechange: { capture: true } } },
      });
      this.captureActorRegistered = true;
    }
    this.mediaSessions ||= new Set();
    const mediaSessions = this.mediaSessions;
    const mediaModule = () => ChromeUtils.importESModule(this.extension.rootURI.resolve("capture-parent.sys.mjs"));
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
        initialize: async () => {
          if (!this.uninstallClipboard) {
            const { installClipboardAttribution } = ChromeUtils.importESModule(
              this.extension.rootURI.resolve("clipboard-attribution.sys.mjs"));
            const { GeckoViewClipboardPermission } = ChromeUtils.importESModule(
              "resource://gre/modules/GeckoViewClipboardPermission.sys.mjs");
            const { PromptUtils } = ChromeUtils.importESModule("resource://gre/modules/PromptUtils.sys.mjs");
            this.uninstallClipboard = installClipboardAttribution(GeckoViewClipboardPermission,
              () => PromptUtils.objectToPropBag({ ok: false }));
          }
        },
        async watchMedia(sessionId, enabled) {
          if (enabled) mediaSessions.add(sessionId); else mediaSessions.delete(sessionId);
        },
        async validateMedia(sessionId, origin, contextId, privateMode, documentId) {
          return Boolean(currentMediaDocument(sessionId, origin, contextId, privateMode, documentId));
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
          if ((!cameraOff && !microphoneOff) || !principal?.isContentPrincipal ||
              principal.originNoSuffix !== origin ||
              (attributes.geckoViewSessionContextId || "") !== contextId ||
              attributes.privateBrowsingId !== (privateMode ? 1 : 0)) return false;
          const expectedTopId = String(global.innerWindowId);
          const frames = [];
          function collect(context) {
            if (context.currentWindowGlobal) frames.push(context.currentWindowGlobal);
            for (const child of context.children) collect(child);
          }
          collect(top);
          const results = await Promise.all(frames.map(frame =>
            frame.getActor("LemmaSiteCapture").sendQuery("StopCapture", {
              expectedTopId, cameraOff, microphoneOff,
            }).catch(() => false)
          ));
          return top.currentWindowGlobal === global && results.every(Boolean);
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
    this.uninstallClipboard?.();
    if (this.captureActorRegistered) ChromeUtils.unregisterWindowActor("LemmaSiteCapture");
  }
};
