// SPDX-License-Identifier: MPL-2.0
"use strict";

this.lemmaSiteData = class extends ExtensionAPI {
  getAPI() {
    if (!this.captureActorRegistered) {
      ChromeUtils.registerWindowActor("LemmaSiteCapture", {
        allFrames: true,
        child: { esModuleURI: this.extension.rootURI.resolve("capture-child.sys.mjs") },
      });
      this.captureActorRegistered = true;
    }
    return {
      lemmaSiteData: {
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
    if (this.captureActorRegistered) ChromeUtils.unregisterWindowActor("LemmaSiteCapture");
  }
};
