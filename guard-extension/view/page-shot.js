// SPDX-License-Identifier: MPL-2.0
// This reader peer owns only the owner's scroll. All paint and masks stay on
// the existing verified Companion port. No page message or page text crosses here.
function linePictureScroll(native) {
  let origin;
  let timer;
  let sequence = 0;
  function close() {
    sequence++;
    clearTimeout(timer);
    if (!origin) return;
    const start = origin;
    origin = null;
    if (start.url === location.href) window.scrollTo({left: start.x, top: start.y, behavior: 'instant'});
    window.removeEventListener('pagehide', close);
    document.removeEventListener('visibilitychange', hide);
  }
  function hide() { if (document.hidden) close(); }
  function reply(id, data) { native.postMessage({type: 'picturePosition', id, ...data}); }
  async function receive(request) {
    const { id, url, key, y } = request;
    if (!id || !key || url !== location.href || window.top !== window) return;
    if (request.end) {
      if (origin?.key === key) close();
      return;
    }
    if (document.hidden || !Number.isFinite(y) || y < 0 || y > 20000) return;
    if (!origin) {
      if (y !== 0) return;
      origin = {url, key, x: scrollX, y: scrollY};
      window.addEventListener('pagehide', close);
      document.addEventListener('visibilitychange', hide);
    }
    if (origin.key !== key || origin.url !== url) return;
    clearTimeout(timer);
    timer = setTimeout(close, 12000);
    const turn = ++sequence;
    window.scrollTo({left: origin.x, top: y, behavior: 'instant'});
    await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    if (!origin || sequence !== turn || document.hidden || url !== location.href) return;
    const view = window.visualViewport;
    const root = document.scrollingElement;
    if (!view || view.scale !== 1 || !root || view.offsetTop !== 0) return reply(id, {});
    let header = 0, footer = 0, seen = 0;
    // Intersecting strips are joined in document coordinates after cropping
    // bars. The top is kept on the first piece, the bottom on the last.
    for (const element of document.querySelectorAll('*')) {
      if (++seen > 12000) return reply(id, {});
      const style = getComputedStyle(element);
      if (style.position !== 'fixed' && style.position !== 'sticky') continue;
      const rect = element.getBoundingClientRect();
      if (rect.width <= 0 || rect.bottom <= 0 || rect.top >= view.height || style.visibility !== 'visible') continue;
      if (rect.top <= 1) header = Math.max(header, rect.bottom);
      else if (rect.bottom >= view.height - 1) footer = Math.max(footer, view.height - rect.top);
    }
    // scrollHeight rounds to whole CSS pixels. Gecko also exposes the actual
    // fractional range, so the last strip can end on a reachable bitmap row.
    const maximum = root.scrollTopMax;
    if (maximum !== undefined && !Number.isFinite(maximum)) return reply(id, {});
    reply(id, { top: view.pageTop, height: view.height, full: root.scrollHeight, header, footer,
      ...(maximum !== undefined && { maximum }) });
  }
  return { receive, close, get moving() { return !!origin; } };
}
