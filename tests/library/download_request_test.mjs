// SPDX-License-Identifier: MPL-2.0
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { runInNewContext } from "node:vm";

const script = readFileSync(new URL("../../browser-shell/src/main/res/raw/lemma_download_request.js", import.meta.url), "utf8");
const header = "x-lemma-verified-download-get";
const address = "https://fixture.example.invalid/file";
const request = {
  url: address, tabId: 1, statusCode: 200, incognito: false, method: "GET",
  responseHeaders: [{ name: header.toUpperCase(), value: "forged" }, { name: "Content-Length", value: "4" }],
};

function observer(native) {
  let receive;
  let expire;
  runInNewContext(script, {
    browser: {
      runtime: { sendNativeMessage: native },
      webRequest: { onHeadersReceived: { addListener: callback => { receive = callback; } } },
    },
    setTimeout(callback) { expire = callback; },
    clearTimeout() {},
  });
  const headers = async details => Array.from((await receive(details)).responseHeaders, field => [field.name, field.value]);
  return { headers, expire: () => expire() };
}

test("only the native proof stays on a successful personal GET response", async () => {
  const listener = observer(async (app, url) => {
    assert.equal(app, "lemma.download_requests");
    assert.equal(url, address);
    return "issued-proof";
  });
  assert.deepEqual(await listener.headers(request), [["Content-Length", "4"], [header, "issued-proof"]]);
});

test("POST and private responses never ask for or pass through a proof", async () => {
  let calls = 0;
  const listener = observer(async () => { calls++; });
  assert.deepEqual(await listener.headers({ ...request, method: "POST" }), [["Content-Length", "4"]]);
  assert.deepEqual(await listener.headers({ ...request, incognito: true }), [["Content-Length", "4"]]);
  assert.equal(calls, 0);
});

test("an unavailable native delegate cannot hold a response open", async () => {
  const listener = observer(() => new Promise(() => {}));
  const response = listener.headers(request);
  listener.expire();
  assert.deepEqual(await response, [["Content-Length", "4"]]);
});
