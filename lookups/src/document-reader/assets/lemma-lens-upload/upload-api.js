// SPDX-License-Identifier: MPL-2.0

this.lemmaLensUpload = class extends ExtensionAPI {
  getAPI(context) {
    const { NetUtil } = ChromeUtils.importESModule('resource://gre/modules/NetUtil.sys.mjs');
    const endpoint = 'https://lens.google.com/v3/upload';
    let active;

    function finish(location = null) {
      const call = active;
      if (!call) return;
      active = null;
      call.parts.length = 0;
      if (call.beforeConnect) Services.obs.removeObserver(call.beforeConnect, 'http-on-before-connect');
      try { call.channel?.cancel(Cr.NS_ERROR_ABORT); } catch { /* channel already stopped */ }
      call.resolve?.(location);
    }

    function receipt(request) {
      if (!active?.connected || request.URI.spec !== endpoint) return null;
      const http = request.QueryInterface(Ci.nsIHttpChannel);
      if (![302, 303].includes(http.responseStatus)) return null;
      const location = http.getResponseHeader('Location');
      if (location.length > 2048 || /[^!-~]|\\/.test(location)) return null;
      const result = Services.io.newURI(location, null, request.URI).QueryInterface(Ci.nsIURL);
      if (result.scheme !== 'https' || result.userPass || result.hasRef ||
          result.port !== -1 || result.filePath !== '/search') return null;
      return result.asciiHost === 'lens.google.com' || (result.asciiHost === 'www.google.com' &&
        result.query.split('&').includes('udm=26')) ? result.spec : null;
    }

    // This built-in has no caller in page content. It can construct only the fixed, anonymous
    // Lens request. The content principal makes BF3 observe the actual channel as a Lens upload.
    function send() {
      const call = active;
      if (!call || call.channel || call.offset !== call.length) return Promise.resolve(null);
      return new Promise(resolve => {
        call.resolve = resolve;
        try {
          const uri = Services.io.newURI(endpoint);
          const principal = Services.scriptSecurityManager.createContentPrincipal(uri,
            { privateBrowsingId: 1, geckoViewSessionContextId: 'ai:public' });
          const channel = call.channel = NetUtil.newChannel({ uri, loadingPrincipal: principal, triggeringPrincipal: principal,
            securityFlags: Ci.nsILoadInfo.SEC_REQUIRE_SAME_ORIGIN_INHERITS_SEC_CONTEXT |
              Ci.nsILoadInfo.SEC_COOKIES_OMIT | Ci.nsILoadInfo.SEC_DONT_FOLLOW_REDIRECTS,
            contentPolicyType: Ci.nsIContentPolicy.TYPE_XMLHTTPREQUEST });
          channel.loadFlags |= Ci.nsIRequest.LOAD_ANONYMOUS | Ci.nsIRequest.LOAD_BYPASS_CACHE |
            Ci.nsIRequest.INHIBIT_CACHING | Ci.nsIChannel.LOAD_BYPASS_SERVICE_WORKER;
          const http = channel.QueryInterface(Ci.nsIHttpChannel);
          http.redirectionLimit = 0;
          http.QueryInterface(Ci.nsIHttpChannelInternal).blockAuthPrompt = true;
          const boundary = 'lemma-' + Services.uuid.generateUUID().toString().slice(1, -1);
          call.parts.unshift('--' + boundary + '\r\nContent-Disposition: form-data; name="encoded_image"; ' +
            'filename="image.jpg"\r\nContent-Type: image/jpeg\r\n\r\n');
          call.parts.push('\r\n--' + boundary + '--\r\n');
          const body = call.parts.join('');
          call.parts.length = 0;
          const stream = Cc['@mozilla.org/io/string-input-stream;1'].createInstance(Ci.nsIStringInputStream);
          stream.setByteStringData(body);
          channel.QueryInterface(Ci.nsIUploadChannel2).explicitSetUploadStream(stream,
            'multipart/form-data; boundary=' + boundary, body.length, 'POST', false);

          // BF3 holds this channel at http-on-modify-request and commits its release audit before
          // resuming it. Refuse wire access if the actual POST missed that hold, or tries to reconnect.
          call.beforeConnect = { observe(subject) {
            const outbound = subject.QueryInterface(Ci.nsIHttpChannel);
            if (outbound.channelId !== http.channelId) return;
            if (!call.granted || call.connected) { outbound.cancel(Cr.NS_ERROR_ABORT); return; }
            call.connected = true;
            call.granted = false;
          } };
          Services.obs.addObserver(call.beforeConnect, 'http-on-before-connect');
          function received(request) {
            if (active !== call) return;
            try { finish(receipt(request)); } catch { finish(); }
          }
          channel.notificationCallbacks = {
            QueryInterface: ChromeUtils.generateQI(['nsIInterfaceRequestor', 'nsIChannelEventSink']),
            getInterface(iid) { return this.QueryInterface(iid); },
            asyncOnChannelRedirect(previous, _next, _flags, callback) {
              callback.onRedirectVerifyCallback(Cr.NS_ERROR_ABORT);
              received(previous);
            },
          };
          channel.asyncOpen({
            QueryInterface: ChromeUtils.generateQI(['nsIStreamListener', 'nsIRequestObserver']),
            onStartRequest: received,
            onDataAvailable: () => { if (active === call) finish(); },
            onStopRequest: received,
          });
        } catch { finish(); }
      });
    }

    context.callOnClose({ close: () => finish() });
    return { lemmaLensUpload: {
      prepare: async length => {
        if (active || !Number.isInteger(length) || length < 4 || length > 1_000_000) throw new Error('Invalid JPEG');
        active = { length, offset: 0, parts: [], granted: false, connected: false };
      },
      append: async (offset, chunk) => {
        const call = active;
        if (!call || call.channel || call.offset !== offset) throw new Error('Upload retired');
        if (chunk.length !== Math.min(24576, call.length - offset) || !chunk.length) throw new Error('Invalid JPEG page');
        call.parts.push(chunk);
        call.offset += chunk.length;
        return call.offset;
      },
      send,
      grant: async () => {
        if (!active?.channel || active.granted || active.connected) return false;
        active.granted = true;
        return true;
      },
      stop: async () => finish(),
    } };
  }
};
