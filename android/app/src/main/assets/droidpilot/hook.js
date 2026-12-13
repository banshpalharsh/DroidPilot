/* DroidPilot page hook. Injected at document start (WebViewCompat.addDocumentStartJavaScript) in
 * DroidPilot's own WebView only. Records fetch/XHR metadata in-page and routes uncaught errors to
 * console.error so WebChromeClient.onConsoleMessage sees them. No native bridge is exposed. */
(function () {
  if (window.__droidpilot) return;
  var dp = (window.__droidpilot = { net: [], max: 500, version: 1 });
  function push(e) { dp.net.push(e); if (dp.net.length > dp.max) dp.net.shift(); }
  function now() { return (window.performance && performance.now) ? performance.now() : Date.now(); }

  var origFetch = window.fetch;
  if (typeof origFetch === 'function') {
    window.fetch = function (input, init) {
      var t0 = now();
      var url = typeof input === 'string' ? input : (input && input.url) || String(input);
      var method = (init && init.method) || (input && input.method) || 'GET';
      var e = { src: 'fetch', url: String(url), method: String(method).toUpperCase(), ts: Date.now() };
      push(e);
      return origFetch.apply(this, arguments).then(function (r) {
        e.status = r.status; e.ok = r.ok; e.type = r.type; e.ms = Math.round(now() - t0);
        try { e.contentType = r.headers.get('content-type'); var cl = r.headers.get('content-length'); if (cl) e.size = Number(cl); } catch (_) {}
        return r;
      }, function (err) {
        e.error = String((err && err.message) || err); e.ms = Math.round(now() - t0);
        throw err;
      });
    };
  }

  var XHR = window.XMLHttpRequest;
  if (XHR && XHR.prototype) {
    var open = XHR.prototype.open, send = XHR.prototype.send;
    XHR.prototype.open = function (method, url) {
      this.__dp = { src: 'xhr', method: String(method).toUpperCase(), url: String(url), ts: Date.now() };
      return open.apply(this, arguments);
    };
    XHR.prototype.send = function () {
      var x = this, e = x.__dp, t0 = now();
      if (e) {
        push(e);
        x.addEventListener('loadend', function () {
          e.status = x.status; e.ok = x.status >= 200 && x.status < 400; e.ms = Math.round(now() - t0);
          try { e.contentType = x.getResponseHeader('content-type'); } catch (_) {}
          if (x.status === 0) e.error = 'network error, CORS or aborted';
        });
      }
      return send.apply(this, arguments);
    };
  }

  window.addEventListener('error', function (ev) {
    var t = ev.target;
    if (t && t !== window && (t.src || t.href)) {
      console.error('[resource] failed to load ' + (t.src || t.href) + ' <' + (t.tagName || '').toLowerCase() + '>');
    } else if (ev.message) {
      console.error('[uncaught] ' + ev.message + ' @ ' + (ev.filename || '?') + ':' + (ev.lineno || 0) + ':' + (ev.colno || 0) +
        (ev.error && ev.error.stack ? '\n' + ev.error.stack : ''));
    }
  }, true);
  window.addEventListener('unhandledrejection', function (ev) {
    var r = ev.reason;
    console.error('[unhandledrejection] ' + ((r && (r.stack || r.message)) || String(r)));
  });
})();
