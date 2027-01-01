// Answers the app's questions about this page (find.js); the page itself cannot reach this port.
(function () {
  let port = null, tries = 0;
  function connect() {
    const p = port = browser.runtime.connectNative("hxpage");
    p.onMessage.addListener(function (q) {
      tries = 0;
      let r;
      try { r = hxFind(q); } catch (e) { r = { error: String(e) }; }
      p.postMessage(Object.assign({ id: q.id }, r));
    });
    // the app may not be listening yet when the first page of a tab loads
    p.onDisconnect.addListener(function () { if (port === p) { port = null; if (tries++ < 10) setTimeout(function () { if (!port) connect(); }, 1000); } });
  }
  connect();
  // a page kept for "back" loses its port
  addEventListener("pageshow", function (e) { if (e.persisted) { if (port) port.disconnect(); connect(); } });
})();
