// SPDX-License-Identifier: MPL-2.0
// Only the native parent experiment can call this fixed actor; no web messages are accepted.
export class LemmaSiteCaptureChild extends JSWindowActorChild {
  handleEvent(event) {
    const media = event.target;
    if (!this.manager.isCurrentGlobal || !event.isTrusted ||
        !(media instanceof this.contentWindow.HTMLMediaElement) || media.paused || media.muted || media.volume === 0) return;
    if (event.type === "play" || event.type === "volumechange") this.sendAsyncMessage("MediaStarted");
  }

  receiveMessage({ name, data }) {
    if (name !== "StopCapture" || !this.manager.isCurrentGlobal ||
        String(this.browsingContext.top.currentWindowContext?.innerWindowId) !== data.expectedTopId) return false;
    const service = Cc["@mozilla.org/mediaManagerService;1"].getService(Ci.nsIMediaManagerService);
    const camera = {}, microphone = {}, screen = {}, window = {}, browser = {}, devices = {};
    service.mediaCaptureWindowState(this.contentWindow, camera, microphone, screen, window, browser, devices);
    if ((data.cameraOff && camera.value !== Ci.nsIMediaManagerService.STATE_NOCAPTURE) ||
        (data.microphoneOff && microphone.value !== Ci.nsIMediaManagerService.STATE_NOCAPTURE)) {
      // Gecko ends capture per document, including both tracks of a combined stream, without navigation.
      // The integer must be supplied by Gecko, never parsed from a native or page message.
      Services.obs.notifyObservers(null, "getUserMedia:revoke", String(this.manager.innerWindowId));
    }
    return true;
  }
}
