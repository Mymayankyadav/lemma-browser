// SPDX-License-Identifier: MPL-2.0
// Captures only the numeric HTML step base of an engine-opened date/time picker.
const TYPES = new Set(["date", "time", "datetime-local", "month", "week"]);

export class LemmaPickerStepChild extends JSWindowActorChild {
  handleEvent(event) {
    const input = event.composedTarget;
    if (!event.isTrusted || !this.manager.isCurrentGlobal ||
        !(input instanceof this.contentWindow.HTMLInputElement) || !TYPES.has(input.type) ||
        (event.type !== "MozOpenDateTimePicker" &&
          !(event.type === "click" && ["month", "week"].includes(input.type) && !input.openOrClosedShadowRoot))) return;
    this.picker = { input, base: input.getStepBase() };
  }

  receiveMessage({ name, data }) {
    if (name !== "PickerStepBase") return null;
    const pending = this.picker;
    this.picker = null;
    if (!pending || !this.manager.isCurrentGlobal ||
        String(this.browsingContext.top.currentWindowContext?.innerWindowId) !== data.expectedTopId) return null;
    const { input, base } = pending;
    if (!input.isConnected || input.ownerDocument !== this.document || !Number.isFinite(base) ||
        input.type !== data.type || input.value !== data.value || input.min !== data.min ||
        input.max !== data.max || input.step !== data.step || input.getStepBase() !== base) return null;
    return base;
  }
}
