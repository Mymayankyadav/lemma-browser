// SPDX-License-Identifier: MPL-2.0
// This extension exists only in the provenance process. BF3 separately admits the exact GET.
const documents = { urls: ['https://*/*'], types: ['main_frame'] };
const attempts = new Map();
browser.webRequest.onBeforeRequest.addListener(async details => {
  if (details.method !== 'GET') return;
  try {
    const result = await browser.runtime.sendNativeMessage('lemma_provenance_peer', {
      phase: 'begin', requestId: details.requestId, url: details.url, method: details.method,
      incognito: details.incognito, tab: details.tabId,
    });
    if (typeof result?.attempt === 'string') {
      attempts.set(details.requestId, result.attempt);
      return { cancel: false };
    }
  } catch {}
  return { cancel: true };
}, documents, ['blocking']);

browser.webRequest.onBeforeSendHeaders.addListener(details => {
  if (details.method !== 'GET') return;
  return { requestHeaders: (details.requestHeaders || []).filter(
    h => !['cookie', 'authorization', 'proxy-authorization', 'referer'].includes(h.name.toLowerCase())) };
}, documents, ['blocking', 'requestHeaders']);

browser.webRequest.onHeadersReceived.addListener(async details => {
  if (details.method !== 'GET') return;
  try {
    const attempt = attempts.get(details.requestId);
    attempts.delete(details.requestId);
    if (!attempt) return { cancel: true };
    const types = (details.responseHeaders || []).filter(h => h.name.toLowerCase() === 'content-type');
    const reply = await browser.runtime.sendNativeMessage('lemma_provenance_peer', {
      phase: 'headers', requestId: details.requestId, attempt, url: details.url, ip: details.ip || '', method: details.method, status: details.statusCode,
      cached: details.fromCache !== false, mime: types.length === 1 ? types[0].value.split(';')[0].trim().toLowerCase() : '',
    });
    return { cancel: reply?.acceptDocument !== true };
  } catch {
    return { cancel: true };
  }
}, documents, ['blocking', 'responseHeaders']);
for (const event of [browser.webRequest.onCompleted, browser.webRequest.onErrorOccurred]) {
  event.addListener(details => attempts.delete(details.requestId), documents);
}
