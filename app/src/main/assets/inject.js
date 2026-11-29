// Runs at document start in every frame of every page (see MainActivity.setupWeb).
// Reports playing videos and focused text fields to divan, and does what divan asks with them.
(() => {
  if (window.__divanInjected || typeof divan === 'undefined') return;
  Object.defineProperty(window, '__divanInjected', { value: true });
  const TOKEN = '%TOKEN%'; // lets frames trust each other's "pin me" requests; lives only in this closure
  const post = o => { try { divan.postMessage(JSON.stringify(o)); } catch (e) {} };
  let cur = null;

  const info = v => ({
    t: 'video', src: v.currentSrc || location.href, playing: !v.paused && !v.ended,
    muted: v.muted || v.volume === 0, time: v.currentTime || 0, dur: isFinite(v.duration) ? v.duration : 0,
    rate: v.playbackRate, w: v.videoWidth || v.clientWidth, title: document.title || '',
  });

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
    'video[data-divan-full]::-webkit-media-controls{display:none!important}'; // divan's own HUD shows instead
  const pin = (el, on) => {
    if (on && !document.getElementById('divan-css')) {
      const s = document.createElement('style');
      s.id = 'divan-css';
      s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    }
    el.toggleAttribute('data-divan-full', on);
    for (let a = el.parentElement; a; a = a.parentElement) a.toggleAttribute('data-divan-anc', on);
  };
  const up = on => { if (window.top !== window) parent.postMessage({ divanFull: on, token: TOKEN }, '*'); };
  window.addEventListener('message', e => {
    const d = e.data;
    if (!d || d.token !== TOKEN || typeof d.divanFull !== 'boolean') return;
    for (const f of document.querySelectorAll('iframe')) {
      if (f.contentWindow === e.source) { pin(f, d.divanFull); up(d.divanFull); }
    }
  });

  divan.onmessage = ev => {
    const m = JSON.parse(ev.data);
    if (m.c === 'text') { document.execCommand('insertText', false, m.s); return; }
    const v = cur;
    if (!v) return;
    if (m.c === 'toggle') v.paused ? v.play() : v.pause();
    else if (m.c === 'seek') v.currentTime = Math.max(0, v.currentTime + m.d);
    else if (m.c === 'to') v.currentTime = m.at;
    else if (m.c === 'rate') v.playbackRate = m.r;
    else if (m.c === 'full') { pin(v, true); up(true); }
    else if (m.c === 'exit') { pin(v, false); up(false); }
    post(info(v));
  };

  const editable = el => !!el && (el.isContentEditable || el.tagName === 'TEXTAREA' ||
    (el.tagName === 'INPUT' && !/^(button|checkbox|radio|submit|reset|file|range|color|image|hidden)$/i.test(el.type)));
  document.addEventListener('focusin', e => post({ t: 'focus', editable: editable(e.target) }), true);
  document.addEventListener('focusout', () => post({ t: 'focus', editable: false }), true);
})();
