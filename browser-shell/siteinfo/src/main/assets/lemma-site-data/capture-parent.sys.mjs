// SPDX-License-Identifier: MPL-2.0
// Carries only an engine-owned actor identity, never a URL or permission supplied by page script.
export const playbackListeners = new Set();

export class LemmaSiteCaptureParent extends JSWindowActorParent {
  receiveMessage({ name }) {
    if (name !== "MediaStarted" || !this.manager.isCurrentGlobal) return;
    for (const listener of playbackListeners) listener(this.manager);
  }
}
