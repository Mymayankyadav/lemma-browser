// SPDX-License-Identifier: MPL-2.0
"use strict";

const proofHeader = "x-lemma-verified-download-get";

// Bind Gecko's request method to the same response that B9 receives. A server
// header bearing this name has no authority and is removed before delivery.
browser.webRequest.onHeadersReceived.addListener(async (request) => {
  const headers = (request.responseHeaders || []).filter(
    ({ name }) => name.toLowerCase() !== proofHeader
  );
  if (!request.incognito && request.tabId >= 0 && request.method === "GET" &&
      request.statusCode === 200) {
    let deadline;
    try {
      const proof = await Promise.race([
        browser.runtime.sendNativeMessage("lemma.download_requests", request.url),
        new Promise(resolve => { deadline = setTimeout(resolve, 1_000); }),
      ]);
      if (typeof proof === "string") headers.push({ name: proofHeader, value: proof });
    } catch {
      // The download still works if the native delegate cannot attest to its method.
    } finally {
      clearTimeout(deadline);
    }
  }
  return { responseHeaders: headers };
}, { urls: ["http://*/*", "https://*/*"], types: ["main_frame", "sub_frame", "other"] },
["blocking", "responseHeaders"]);
