// Runs at document start in every frame of every page (see MainActivity.setupWeb).
// Reports playing videos, focused text fields and page scroll to divan, and does what divan asks with them.
(() => {
  if (window.__divanInjected || typeof divan === 'undefined') return;
  Object.defineProperty(window, '__divanInjected', { value: true });
  const TOKEN = '%TOKEN%'; // lets frames trust each other's "pin me" requests; lives only in this closure
  const TOP = window.top === window;
  const post = o => { try { divan.postMessage(JSON.stringify(o)); } catch (e) {} };
  let cur = null;

  const tracks = v => [...(v.textTracks || [])].filter(t => t.kind === 'subtitles' || t.kind === 'captions');
  const buffered = v => {
    const b = v.buffered;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= v.currentTime + 1 && v.currentTime <= b.end(i)) return b.end(i);
    return 0;
  };
  const info = v => {
    const ts = tracks(v);
    return {
      t: 'video', src: v.currentSrc || location.href, playing: !v.paused && !v.ended,
      muted: v.muted || v.volume === 0, time: v.currentTime || 0, dur: isFinite(v.duration) ? v.duration : 0,
      rate: v.playbackRate, w: v.videoWidth || v.clientWidth, h: v.videoHeight || 0, buf: buffered(v),
      subs: ts.length ? ts.some(t => t.mode === 'showing') : null, vol: v.volume, title: document.title || '',
    };
  };

  const onMedia = e => {
    const v = e.target;
    if (!(v instanceof HTMLVideoElement)) return;
    if (e.type === 'play' || e.type === 'playing') cur = v;
    if (v === cur) post(info(v));
  };
  for (const t of ['play', 'playing', 'pause', 'ended', 'ratechange', 'seeked', 'volumechange']) {
    document.addEventListener(t, onMedia, true);
  }
  setInterval(() => { if (cur && !cur.paused) post(info(cur)); }, 1000);

  // "Fullscreen" without the Fullscreen API (which needs a real user gesture): pin the element over the
  // viewport with a stylesheet that beats the site's inline styles, then ask each parent frame to pin our iframe.
  const css = '[data-divan-full]{position:fixed!important;inset:0!important;width:100vw!important;height:100vh!important;' +
    'max-width:none!important;max-height:none!important;margin:0!important;padding:0!important;border:0!important;' +
    'z-index:2147483647!important;background:#000!important;object-fit:contain!important;transform:none!important}' +
    '[data-divan-anc]{transform:none!important;filter:none!important;contain:none!important;will-change:auto!important;z-index:2147483647!important}' +
    'html:has([data-divan-full]){overflow:hidden!important}' +
    'video[data-divan-full]::-webkit-media-controls{display:none!important}'; // divan's own controls show instead
  let zoom = '';
  const pin = (el, on) => {
    if (on && !document.getElementById('divan-css')) {
      const s = document.createElement('style');
      s.id = 'divan-css';
      s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    }
    el.toggleAttribute('data-divan-full', on);
    for (let a = el.parentElement; a; a = a.parentElement) a.toggleAttribute('data-divan-anc', on);
    if (TOP) document.documentElement.style.zoom = on ? '' : zoom; // a zoomed page would blow 100vw up
  };
  const up = on => { if (!TOP) parent.postMessage({ divanFull: on, token: TOKEN }, '*'); };

  // Spotlight around a found video: the top frame dims everything else and draws lime brackets and a chip.
  // A video inside iframes sends its rect up; each frame shifts it by its iframe's position.
  let spotEl = null, spotTimer = 0;
  const spotCss = ':host{all:initial}*{box-sizing:border-box}' +
    '.h{position:fixed;left:var(--x);top:var(--y);width:var(--w);height:var(--h);border-radius:calc(8px*var(--u));box-shadow:0 0 0 200vmax rgba(13,14,16,.76)}' +
    '.c{position:fixed;width:calc(32px*var(--u));height:calc(32px*var(--u));border:0 solid #D7FF3F}' +
    '.l{left:calc(var(--x) - 10px*var(--u));border-left-width:calc(3px*var(--u))}' +
    '.r{left:calc(var(--x) + var(--w) - 22px*var(--u));border-right-width:calc(3px*var(--u))}' +
    '.t{top:calc(var(--y) - 10px*var(--u));border-top-width:calc(3px*var(--u))}' +
    '.b{top:calc(var(--y) + var(--h) - 22px*var(--u));border-bottom-width:calc(3px*var(--u))}' +
    '.l.t{border-top-left-radius:calc(14px*var(--u))}.r.t{border-top-right-radius:calc(14px*var(--u))}' +
    '.l.b{border-bottom-left-radius:calc(14px*var(--u))}.r.b{border-bottom-right-radius:calc(14px*var(--u))}' +
    '.p{position:fixed;left:calc(var(--x) + 12px*var(--u));top:calc(var(--y) + 12px*var(--u));height:calc(24px*var(--u));' +
    'padding:0 calc(10px*var(--u)) 0 calc(8px*var(--u));border-radius:calc(12px*var(--u));background:#0D0E10;color:#D7FF3F;' +
    'font:700 calc(10px*var(--u)) Manrope,system-ui,sans-serif;display:flex;align-items:center;gap:calc(5px*var(--u));white-space:nowrap}' +
    '.p i{width:calc(5px*var(--u));height:calc(5px*var(--u));border-radius:50%;background:#D7FF3F}' +
    '.h,.c,.p{animation:f .3s}@keyframes f{from{opacity:0}}';
  const drawSpot = (r, label) => {
    if (!r) { spotEl?.remove(); spotEl = null; return; }
    if (!spotEl) {
      spotEl = document.createElement('div');
      spotEl.style.cssText = 'position:fixed!important;inset:0!important;pointer-events:none!important;z-index:2147483646!important;display:block!important';
      const root = spotEl.attachShadow({ mode: 'closed' });
      root.innerHTML = '<style>' + spotCss + '</style><i class="h"></i><b class="c l t"></b><b class="c r t"></b>' +
        '<b class="c l b"></b><b class="c r b"></b><span class="p"><i></i><span></span></span>';
      root.querySelector('.p span').textContent = label;
      document.documentElement.appendChild(spotEl);
    }
    const s = spotEl.style;
    s.setProperty('--u', innerWidth / 960); // the design's sizes are TV dp; 960 dp across
    s.setProperty('--x', r.x + 'px'); s.setProperty('--y', r.y + 'px');
    s.setProperty('--w', r.w + 'px'); s.setProperty('--h', r.h + 'px');
  };
  const spotUp = (r, label) => TOP ? drawSpot(r, label) : parent.postMessage({ divanSpot: r, label, token: TOKEN }, '*');
  const spot = (v, on, label) => {
    clearInterval(spotTimer);
    if (!on) return spotUp(null);
    const send = () => { const b = v.getBoundingClientRect(); spotUp({ x: b.left, y: b.top, w: b.width, h: b.height }, label); };
    send();
    spotTimer = setInterval(send, 300); // follows the page while it scrolls under the card
  };

  window.addEventListener('message', e => {
    const d = e.data;
    if (!d || d.token !== TOKEN) return;
    for (const f of document.querySelectorAll('iframe')) {
      if (f.contentWindow !== e.source) continue;
      if (typeof d.divanFull === 'boolean') { pin(f, d.divanFull); up(d.divanFull); }
      if ('divanSpot' in d) {
        const r = d.divanSpot, b = f.getBoundingClientRect();
        spotUp(r && { x: b.left + f.clientLeft + r.x, y: b.top + f.clientTop + r.y, w: r.w, h: r.h }, String(d.label));
      }
    }
  });

  // The page's own scroller: the document, or a big inner box on sites that scroll one.
  const scroller = () => {
    const se = document.scrollingElement || document.documentElement;
    if (se.scrollHeight > se.clientHeight + 1 && getComputedStyle(document.body || se).overflowY !== 'hidden') return se;
    for (let el = document.elementFromPoint(innerWidth / 2, innerHeight / 2); el; el = el.parentElement) {
      const o = getComputedStyle(el).overflowY;
      if ((o === 'auto' || o === 'scroll') && el.scrollHeight > el.clientHeight + 1) return el;
    }
    return se;
  };
  if (TOP) {
    post({ t: 'top', host: location.hostname });
    // A page that paints no background of its own (and has no dark scheme) expects a browser's white under it,
    // not divan's ink. Told once its styles are in, and again when everything's loaded.
    const bare = () => {
      const clear = el => { const s = el && getComputedStyle(el); return !s || (s.backgroundImage === 'none' && /, 0\)$/.test(s.backgroundColor)); };
      post({ t: 'bare', on: clear(document.documentElement) && clear(document.body) && !/dark/.test(getComputedStyle(document.documentElement).colorScheme) });
    };
    document.addEventListener('DOMContentLoaded', bare);
    addEventListener('load', bare);
    let timer = 0, last = null;
    document.addEventListener('scroll', e => {
      const t = e.target;
      const el = t === document || t === document.documentElement || t === document.body ? document.scrollingElement || document.documentElement : t;
      if (el.clientHeight < innerHeight / 2) return; // a carousel or a menu isn't "the page"
      last = el;
      if (!timer) timer = setTimeout(() => {
        timer = 0;
        post({ t: 'scroll', y: Math.round(last.scrollTop), max: last.scrollHeight - last.clientHeight });
      }, 200);
    }, true);
  }

  divan.onmessage = ev => {
    const m = JSON.parse(ev.data);
    if (m.c === 'text') { document.execCommand('insertText', false, m.s); return; }
    if (m.c === 'cue') { // subtitle size: the video's own text tracks, at m.z times their usual size
      let s = document.getElementById('divan-cue');
      if (!s) { s = document.createElement('style'); s.id = 'divan-cue'; (document.head || document.documentElement).appendChild(s); }
      s.textContent = m.z === 1 ? '' : 'video::cue{font-size:' + Math.round(m.z * 100) + '%!important}';
      return;
    }
    if (m.c === 'zoom') { zoom = m.z === 1 ? '' : String(m.z); document.documentElement.style.zoom = zoom; return; }
    if (m.c === 'scroll') { scroller().scrollBy({ top: m.d * innerHeight, behavior: 'smooth' }); return; }
    if (m.c === 'scrollTo') { const el = scroller(); el.scrollTo({ top: m.f * (el.scrollHeight - el.clientHeight) }); return; }
    const v = cur;
    if (!v) return;
    if (m.c === 'toggle') v.paused ? v.play() : v.pause();
    else if (m.c === 'seek') v.currentTime = Math.max(0, v.currentTime + m.d);
    else if (m.c === 'to') v.currentTime = m.at;
    else if (m.c === 'rate') v.playbackRate = m.r;
    else if (m.c === 'vol') { v.volume = Math.min(1, Math.max(0, v.volume + m.d)); if (m.d > 0) v.muted = false; }
    else if (m.c === 'subs') {
      const ts = tracks(v), on = ts.some(t => t.mode === 'showing');
      ts.forEach((t, i) => { t.mode = !on && i === 0 ? 'showing' : 'disabled'; });
    }
    else if (m.c === 'spot') { spot(v, m.on, m.label || 'Video'); return; }
    else if (m.c === 'full') { spot(v, false); pin(v, true); up(true); }
    else if (m.c === 'exit') { pin(v, false); up(false); }
    post(info(v));
  };

  const editable = el => !!el && (el.isContentEditable || (!el.readOnly && (el.tagName === 'TEXTAREA' ||
    (el.tagName === 'INPUT' && !/^(button|checkbox|radio|submit|reset|file|range|color|image|hidden)$/i.test(el.type)))));
  document.addEventListener('focusin', e => post({ t: 'focus', editable: editable(e.target) }), true);
  document.addEventListener('focusout', () => post({ t: 'focus', editable: false }), true);
})();
