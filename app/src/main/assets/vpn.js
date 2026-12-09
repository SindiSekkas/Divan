// The VPN in words, for the phone's remote, the home screen and the settings: AssetManager.page puts this into each of
// them. Uses the page's own tr() and el(); `v` is the `vpn` part of the state divan sends.
const VPN_RU = {
  'VPN is off': 'VPN выключен',
  'Websites open directly': 'Сайты открываются напрямую',
  'Confirm on the TV': 'Подтвердите на телевизоре',
  'The TV asks for permission the first time': 'Первый раз телевизор спросит разрешение',
  'Connecting…': 'Подключаемся…',
  '{0} · waiting for the server': '{0} · ждём ответ сервера',
  '{0} · setting up the tunnel': '{0} · поднимаем туннель',
  'Checking websites…': 'Проверяем сайты…',
  'Opening a page through the VPN': 'Открываем страницу через VPN',
  'It works': 'Работает',
  '{0} · websites open, {1} ms': '{0} · сайты открываются, {1} мс',
  "Websites don't open": 'Сайты не открываются',
  "{0}: connected, but there's no internet in it": '{0}: подключён, но интернета в нём нет',
  "Doesn't connect": 'Не подключается',
  "{0}: the server doesn't answer": '{0}: сервер не отвечает',
  '{0}: wrong username or password': '{0}: неверный логин или пароль',
  '{0}: the TV is offline': '{0}: у телевизора нет сети',
  'Websites open without the VPN now.': 'Сайты сейчас открываются без VPN.',
  'Works now · {0} ms': 'Работает сейчас · {0} мс',
  "The server doesn't answer": 'Сервер не отвечает',
  "Websites didn't open {0}": 'Сайты не открывались {0}',
  'The server answers · {0} ms': 'Сервер отвечает · {0} мс',
  'Worked {0}': 'Работал {0}',
  'Not used yet': 'Ещё не включали',
  'Without a VPN': 'Без VPN',
};
// The country it comes out in, once it has worked; before that only the file's name is known.
function vpnName(p) {
  try { if (p.cc) return new Intl.DisplayNames([document.documentElement.lang], { type: 'region' }).of(p.cc); } catch (_) {}
  return p ? p.name : '';
}
function vpnCur(v) { return (v.list || []).find(p => p.id === v.cur) || (v.list || [])[0]; }
function vpnFail(v) { return v.phase === 'bad' || v.phase === 'dead'; }
function vpnBusy(v) { return ['ask', 'server', 'tunnel', 'sites'].includes(v.phase); }
function vpnDay(t) { // "today", "yesterday", "5 days ago"
  const day = x => Math.floor((x - new Date(x).getTimezoneOffset() * 6e4) / 864e5);
  return new Intl.RelativeTimeFormat(document.documentElement.lang, { numeric: 'auto' }).format(Math.min(0, day(t) - day(Date.now())), 'day');
}
// [headline, detail]
function vpnHead(v) {
  const p = vpnCur(v), n = p ? vpnName(p) : '';
  switch (v.phase) {
    case 'ask': return [tr('Confirm on the TV'), tr('The TV asks for permission the first time')];
    case 'server': return [tr('Connecting…'), tr('{0} · waiting for the server', n)];
    case 'tunnel': return [tr('Connecting…'), tr('{0} · setting up the tunnel', n)];
    case 'sites': return [tr('Checking websites…'), tr('Opening a page through the VPN')];
    case 'ok': return [tr('It works'), tr('{0} · websites open, {1} ms', n, p ? p.ms : 0)];
    case 'bad': return [tr("Websites don't open"), tr("{0}: connected, but there's no internet in it", n)];
    case 'dead': return [tr("Doesn't connect"), tr({ auth: '{0}: wrong username or password', net: '{0}: the TV is offline' }[v.why]
      || "{0}: the server doesn't answer", n) + (v.missing ? '. ' + tr('Websites open without the VPN now.') : '')];
    default: return [tr('VPN is off'), tr('Websites open directly')];
  }
}
// What's known about a VPN in the list: [text, 'good' | 'bad' | '']
function vpnNote(p, v) {
  if (p.id === v.cur && v.phase === 'ok') return [tr('Works now · {0} ms', p.ms), 'good'];
  if (p.id === v.cur && v.phase !== 'off') return [vpnHead(v)[0], vpnFail(v) ? 'bad' : ''];
  if (p.ping < 0) return [tr("The server doesn't answer"), 'bad'];
  if (p.badAt > p.okAt) return [tr("Websites didn't open {0}", vpnDay(p.badAt)), 'bad'];
  if (p.ping > 0) return [tr('The server answers · {0} ms', p.ping), ''];
  return [p.okAt ? tr('Worked {0}', vpnDay(p.okAt)) : tr('Not used yet'), ''];
}
// The two-letter tile and the name with its note, as in every list of VPNs.
function vpnRow(p, v) {
  const tx = el('span', 'tx'), name = el('b', null, vpnName(p)), [text, tone] = vpnNote(p, v);
  if (p.cc) name.append(el('span', 'file', p.name));
  tx.append(name, el('small', tone, text));
  return [el('span', 'cc', p.cc || ([...p.name.trim()][0] || '?').toUpperCase()), tx];
}
// The TV's list: pick a VPN, or none.
function vpnRadios(v, cls) {
  const radio = (k, on, parts, msg) => {
    const b = el('button', 'radio vpn' + cls);
    b.type = 'button';
    b.dataset.k = 'v-' + k;
    b.setAttribute('role', 'radio');
    b.setAttribute('aria-checked', on);
    b.append(...parts);
    if (on) b.append(el('em', null, tr('selected')));
    b.onclick = () => send(msg);
    return b;
  };
  const off = el('span', 'tx');
  off.append(el('b', null, tr('Without a VPN')), el('small', null, tr('Websites open directly')));
  return [...(v.list || []).map(p => radio(p.id, p.id === v.cur && v.phase !== 'off', vpnRow(p, v), { t: 'vpn', on: true, id: p.id })),
    radio('off', v.phase === 'off', [el('span', 'cc', '–'), off], { t: 'vpn', on: false })];
}
