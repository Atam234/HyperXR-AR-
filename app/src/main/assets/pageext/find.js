/**
 * Finds what a voice command names in this page and answers where to tap it, as fractions of the
 * visible page: {x, y, name}. Without x = not found; ready = the page has finished loading. Used by the extension (GeckoView) and by the WebView.
 * q.op: "press" (q.label), "nth" (q.kind: video|result|link|button|any, q.n: 1.. or -1 = last),
 * "field" (the text field to type in), "pause", "resume".
 */
function hxFind(q) {
  return Object.assign({ ready: document.readyState === "complete" && location.href !== "about:blank" }, hxLook(q));
}
function hxLook(q) {
  const norm = s => (s || "").toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "").replace(/[^\p{L}\p{N}]+/gu, " ").trim();

  function all(sel) {
    const out = [];
    (function walk(root) {
      for (const e of root.querySelectorAll("*")) {
        if (e.matches(sel)) out.push(e);
        if (e.shadowRoot) walk(e.shadowRoot);
      }
    })(document);
    return out;
  }
  function visible(e) {
    const r = e.getBoundingClientRect();
    if (r.width < 4 || r.height < 4 || r.right <= 0 || r.left >= innerWidth || r.bottom + scrollY <= 0) return false;
    const s = getComputedStyle(e);
    return s.visibility !== "hidden" && s.display !== "none" && s.opacity !== "0" && !e.disabled && !e.closest("[aria-hidden=true],[inert]");
  }
  function names(e) {
    const by = (e.getAttribute("aria-labelledby") || "").split(/\s+/).map(i => i && document.getElementById(i)).filter(Boolean).map(x => x.textContent).join(" ");
    const img = e.querySelector && e.querySelector("img[alt],svg[aria-label]");
    const label = e.labels && e.labels[0] ? e.labels[0].innerText : "";
    const value = e.tagName === "INPUT" && /^(submit|button|reset)$/.test(e.type) ? e.value : "";
    return [e.getAttribute("aria-label"), by, label, value, e.innerText, e.getAttribute("placeholder"), e.title,
      img && (img.getAttribute("alt") || img.getAttribute("aria-label"))].map(norm).filter(Boolean);
  }
  /** The point to tap, after bringing [e] into view; null when something else covers it. */
  function at(e, name) {
    let r = e.getBoundingClientRect();
    if (r.top < 60 || r.bottom > innerHeight - 40) { e.scrollIntoView({ block: "center", behavior: "instant" }); r = e.getBoundingClientRect(); }
    const l = Math.max(r.left, 0), t = Math.max(r.top, 0), w = Math.min(r.right, innerWidth) - l, h = Math.min(r.bottom, innerHeight) - t;
    if (w <= 0 || h <= 0) return null;
    for (const [fx, fy] of [[.5, .5], [.5, .25], [.25, .5], [.75, .5], [.5, .75]]) {
      const x = l + w * fx, y = t + h * fy;
      let hit = document.elementFromPoint(x, y);
      while (hit && hit.shadowRoot && hit.shadowRoot.elementFromPoint(x, y) && hit.shadowRoot.elementFromPoint(x, y) !== hit) hit = hit.shadowRoot.elementFromPoint(x, y);
      let up = hit;
      while (up && up !== e) up = up.parentElement || (up.getRootNode() && up.getRootNode().host);
      const label = hit && hit.closest && hit.closest("label");
      if (up || (label && label.control === e)) {
        const v = window.visualViewport || { offsetLeft: 0, offsetTop: 0, width: innerWidth, height: innerHeight };
        return { x: (x - v.offsetLeft) / v.width, y: (y - v.offsetTop) / v.height, name: (name || "").slice(0, 80) };
      }
    }
    return null;
  }
  const first = (list, name) => { for (const e of list) { const p = at(e, name || names(e)[0]); if (p) return p; } return {}; };

  if (q.op === "pause" || q.op === "resume") {
    const m = all("video,audio").filter(v => v.readyState > 0).sort((a, b) => b.clientWidth * b.clientHeight - a.clientWidth * a.clientHeight);
    const v = q.op === "pause" ? m.find(x => !x.paused) || m[0] : m[0];
    if (!v) return {};
    if (q.op === "pause") v.pause(); else { const p = v.play(); if (p && p.catch) p.catch(() => {}); }
    return { ok: true };
  }

  const FIELD = "textarea,[contenteditable=''],[contenteditable=true],[role=textbox],[role=searchbox],input:not([type]),input[type=text],input[type=search],input[type=email],input[type=url],input[type=tel],input[type=number]";
  if (q.op === "field") {
    let a = document.activeElement;
    while (a && a.shadowRoot && a.shadowRoot.activeElement) a = a.shadowRoot.activeElement;
    if (a && (a.matches(FIELD) || (a.tagName === "INPUT" && a.type === "password"))) return { focused: true };
    const f = all(FIELD).filter(e => visible(e) && !e.readOnly);
    const search = e => e.type === "search" || e.getAttribute("role") === "searchbox" || /search|hanap/i.test((e.name || "") + (e.placeholder || "") + (e.getAttribute("aria-label") || ""));
    const onScreen = e => { const r = e.getBoundingClientRect(); return r.top >= 0 && r.bottom <= innerHeight; };
    f.sort((x, y) => (onScreen(y) - onScreen(x)) || (search(y) - search(x)));
    return first(f);
  }

  const PRESS = "a[href],button,summary,select,label,textarea,input:not([type=hidden]),[role=button],[role=link],[role=tab],[role=menuitem],[role=option],[role=checkbox],[role=radio],[role=switch],[role=searchbox],[role=textbox],[onclick],[tabindex]:not([tabindex='-1'])";
  if (q.op === "nth") {
    const once = list => { const seen = new Set(); return list.filter(e => { const k = e.href || e; if (seen.has(k)) return false; seen.add(k); return true; }); };
    const video = () => {
      const l = all("a[href]").filter(e => visible(e) && /\/watch\?|\/shorts\/.|\/videos?\/.|\/reel\/.|youtu\.be\/./.test(e.href) && e.pathname + e.search !== location.pathname + location.search);
      return once(l.length ? l : all("video").filter(visible));
    };
    const result = () => once(all("a[href]").filter(e => visible(e) && (e.querySelector("h1,h2,h3,[role=heading]") || e.closest("h1,h2,h3")) && !/^(javascript|#)/.test(e.getAttribute("href"))));
    const link = () => once(all("a[href]").filter(e => visible(e) && names(e).length));
    const button = () => all("button,[role=button],input[type=submit],input[type=button]").filter(visible);
    let l = { video, result, link, button }[q.kind] ? { video, result, link, button }[q.kind]() : video();
    if (!l.length && (q.kind === "any" || q.kind === "result")) l = result();
    if (!l.length && (q.kind === "any" || q.kind === "result")) l = link();
    const e = q.n < 0 ? l[l.length - 1] : l[q.n - 1];
    return e ? first([e]) : {};
  }

  // press: the closest name wins
  const SAME = { hanapin: "search", maghanap: "search", hanap: "search", susunod: "next", laktawan: "skip", "mag subscribe": "subscribe", "mag log in": "log in", "mag login": "login",
    "mag sign in": "sign in", isara: "close", tanggapin: "accept", "tanggapin lahat": "accept all", ipadala: "send", "i save": "save", "mag play": "play", "full screen": "fullscreen", fullscreen: "full screen", login: "log in", "sign in": "log in" };
  const want = norm(q.label), wants = [want, SAME[want]].filter(Boolean);
  // names that cost money, send or delete are pressed only when said exactly
  const RISKY = /\b(buy|pay|purchase|order|checkout|send|post|delete|remove|unsubscribe|unfollow|block|bumili|bayad|bayaran|ipadala|burahin|i delete)\b/;
  function distance(a, b) {
    let d = Array.from({ length: b.length + 1 }, (_, i) => i);
    for (let i = 1; i <= a.length; i++) { let p = d[0]; d[0] = i; for (let j = 1; j <= b.length; j++) { const c = d[j]; d[j] = Math.min(d[j] + 1, d[j - 1] + 1, p + (a[i - 1] === b[j - 1] ? 0 : 1)); p = c; } }
    return d[b.length];
  }
  function score(n, w) {
    if (n === w) return 100;
    if (RISKY.test(n) && !RISKY.test(w)) return 0;
    if (n.length < 200) {
      if ((" " + n + " ").startsWith(" " + w + " ")) return 85 - Math.min(20, (n.length - w.length) / 8);
      if ((" " + n + " ").includes(" " + w + " ")) return 70 - Math.min(20, (n.length - w.length) / 8);
    }
    if (RISKY.test(n)) return 0;
    const ws = w.split(" ");
    if (ws.length > 1) { const have = new Set(n.split(" ")); const k = ws.filter(x => have.has(x)).length / ws.length; if (k >= .6) return 30 + 20 * k; }
    if (w.length >= 4 && n.length < 60) { const d = distance(n, w) / Math.max(n.length, w.length); if (d <= .3) return 45 - 50 * d; }
    return 0;
  }
  const found = [];
  for (const e of all(PRESS)) {
    if (!visible(e)) continue;
    let s = 0, name = "";
    for (const n of names(e)) for (const w of wants) { const v = score(n, w); if (v > s) { s = v; name = n; } }
    if (s > 0) found.push([s, e, name]);
  }
  found.sort((a, b) => b[0] - a[0]);
  for (const [, e, name] of found.slice(0, 12)) { const p = at(e, name); if (p) return p; }
  return {};
}
