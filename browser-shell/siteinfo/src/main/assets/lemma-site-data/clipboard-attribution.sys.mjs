// SPDX-License-Identifier: MPL-2.0
// GeckoView 145 has the trusted requesting WindowContext, but drops its URI from the Java message.
// Preserve Gecko's own clipboard service, pending-request handling and native Paste UI.
function topLevelRequester(context) {
  try {
    const browsing = context?.browsingContext;
    const global = browsing?.currentWindowGlobal;
    const window = browsing?.topChromeWindow;
    const principal = global?.documentPrincipal;
    if (!browsing || browsing !== browsing.top || context !== browsing.currentWindowContext ||
        context !== global || !global.isCurrentGlobal || !global.isActiveInTab ||
        window?.browser?.browsingContext !== browsing || !principal?.isContentPrincipal ||
        (!principal.URI.schemeIs("http") && !principal.URI.schemeIs("https"))) return null;
    // Gecko coalesces simultaneous reads by the same principal. Keep native Paste if such a frame
    // could join this request, even though same-origin frames share the web security principal.
    function containsSamePrincipal(parent) {
      return Array.from(parent.children).some(child =>
        child.currentWindowGlobal?.documentPrincipal.equals(principal) || containsSamePrincipal(child));
    }
    if (containsSamePrincipal(browsing)) return null;
    return { origin: principal.originNoSuffix, dispatcher: window.WindowEventDispatcher };
  } catch {
    return null;
  }
}

export function installClipboardAttribution(clipboard, deniedResponse) {
  const original = clipboard.confirmUserPaste;
  if (typeof original !== "function") return () => {};
  function attributed(context) {
    const requester = topLevelRequester(context);
    if (!requester) return Reflect.apply(original, this, [context]);
    const dispatcher = requester.dispatcher;
    const send = dispatcher?.sendRequestForResult;
    if (typeof send !== "function") return Reflect.apply(original, this, [context]);
    const descriptor = Object.getOwnPropertyDescriptor(dispatcher, "sendRequestForResult");
    // The original sends the message inside a synchronous Promise executor. No global/permanent
    // dispatcher change is needed, and no page-provided URI or frame identity enters this path.
    function sendAttributed(message, ...args) {
      if (message?.type === "GeckoView:ClipboardPermissionRequest") {
        const current = topLevelRequester(context);
        message = { ...message, uri: current?.dispatcher === dispatcher ? current.origin : null };
      }
      return Reflect.apply(send, this, [message, ...args]);
    }
    try {
      Object.defineProperty(dispatcher, "sendRequestForResult", { configurable: true, writable: true, value: sendAttributed });
    } catch {
      return Reflect.apply(original, this, [context]);
    }
    let result;
    try {
      result = Reflect.apply(original, this, [context]);
    } finally {
      if (descriptor) Object.defineProperty(dispatcher, "sendRequestForResult", descriptor);
      else delete dispatcher.sendRequestForResult;
    }
    return Promise.resolve(result).then(response => {
      const current = topLevelRequester(context);
      return current?.dispatcher === dispatcher && current.origin === requester.origin
        ? response : deniedResponse();
    });
  }
  clipboard.confirmUserPaste = attributed;
  return () => { if (clipboard.confirmUserPaste === attributed) clipboard.confirmUserPaste = original; };
}
