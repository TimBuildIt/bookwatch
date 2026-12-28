// The small toolkit the pages are made of: talking to the server, forms, lists and charts.
export const $ = (s, e = document) => e.querySelector(s);
const API = '/api/v1';
export const S = { token: localStorage.getItem('token'), state: null, company: localStorage.getItem('company') || '' };

export function el(tag, props = {}, ...kids) {
  const [name, ...cls] = tag.split('.');
  const e = document.createElement(name || 'div');
  if (cls.length) e.className = cls.join(' ');
  for (const [k, v] of Object.entries(props)) {
    if (v === undefined || v === null) continue;
    if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (k in e && k !== 'list' && k !== 'style') e[k] = v;
    else e.setAttribute(k, v);
  }
  e.append(...kids.flat(9).filter((k) => k !== null && k !== undefined && k !== false));
  return e;
}

let toastTimer;
export function say(text, good) {
  const t = $('#toast');
  t.textContent = text; t.className = good ? 'good' : ''; t.hidden = !text;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, good ? 3000 : 8000);
}

export function uuid() {
  const b = crypto.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 15) | 64; b[8] = (b[8] & 63) | 128;
  return [...b].map((x, i) => ([4, 6, 8, 10].includes(i) ? '-' : '') + x.toString(16).padStart(2, '0')).join('');
}
export function device() {
  let d = localStorage.getItem('device');
  if (!d) { d = 'web-' + uuid(); localStorage.setItem('device', d); }
  return d;
}
export function setToken(t) { S.token = t; if (t) localStorage.setItem('token', t); else localStorage.removeItem('token'); }

// Rows as they came in. A changed one goes back with what it was, so that the server only takes over what was changed here.
const came = new Map();
const rowKey = (r) => (r.id && r.updated_at ? r.id + r.updated_at : null);
const walk = (v, f) => (Array.isArray(v) ? v.map((x) => walk(x, f)) : v && typeof v === 'object' ? f(Object.fromEntries(Object.entries(v).map(([k, x]) => [k, walk(x, f)]))) : v);
const remember = (data) => { if (came.size > 20000) came.clear(); walk(data, (r) => { const k = rowKey(r); if (k) came.set(k, r); return r; }); return data; };
const withWas = (body) => walk(body, (r) => { const w = came.get(rowKey(r)); return w ? { ...r, _was: w } : r; });

export async function call(method, path, body, raw) {
  let r;
  try {
    r = await fetch(API + path, {
      method,
      headers: { ...(S.token ? { Authorization: 'Bearer ' + S.token } : {}), 'X-Zone': Intl.DateTimeFormat().resolvedOptions().timeZone },
      body: raw || (body === undefined ? undefined : JSON.stringify(withWas(body))),
    });
  } catch (e) { throw new Error("The server can't be reached. What you typed is still here; try again."); }
  if (r.status === 401 && S.token) { setToken(null); location.reload(); }
  const data = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(data.error || `The server answered ${r.status}.`);
  return remember(data);
}

// ---- The desk: every page's data. Lists are kept until something changes.
let kept = new Map();
export const forget = () => { kept = new Map(); };
const scope = () => (S.company ? [S.company] : []);
export const desk = (action, q = {}) => call('POST', '/desk/' + action, { companies: scope(), ...q });
export async function change(action, q) { const r = await desk(action, q); forget(); return r; }
export function rows(table, match, all) {
  const key = table + JSON.stringify(match || 0) + (all ? '*' : S.company);
  if (!kept.has(key)) kept.set(key, desk('rows', { table, match, ...(all ? { companies: [] } : {}) }).catch((e) => { kept.delete(key); throw e; }));
  return kept.get(key);
}
/** Names by id, in every company. */
export async function names(table) { return Object.fromEntries((await rows(table, null, true)).map((r) => [r.id, r])); }

export const company = (id) => S.state.companies.find((c) => c.id === id) || S.state.companies[0] || {};
export function can(area, level = 'view', id = S.company) {
  const list = id ? [company(id)] : S.state.companies;
  const order = ['none', 'own', 'view', 'edit'];
  return list.some((c) => (c.access || '').split(',').some((p) => { const [a, l] = p.split('='); return a === area && order.indexOf(l) >= order.indexOf(level); }));
}

// ---- Numbers. Money is whole cents, prices ten-thousandths of a dollar, quantities and percentages thousandths.
export function decimal(v, digits, min = 0) {
  const s = String(Math.abs(v)).padStart(digits + 1, '0');
  const f = s.slice(-digits).replace(/0+$/, '').padEnd(min, '0');
  return (v < 0 ? '-' : '') + s.slice(0, -digits) + (f ? '.' + f : '');
}
export function parse(text, digits) {
  const t = String(text).trim().replace(/[$€£,\s]/g, '');
  const m = /^(-?)(\d*)(?:\.(\d*))?$/.exec(t);
  if (!m || (!m[2] && !m[3])) return null;
  const f = (m[3] || '').replace(/0+$/, '');
  if (f.length > digits) return null;
  return Number(m[1] + (m[2] || '0') + f.padEnd(digits, '0'));
}
export function money(c, cur = (company(S.company).currency || '$')) {
  if (c === null || c === undefined) return '';
  const s = String(Math.abs(c)).padStart(3, '0');
  return (c < 0 ? '-' : '') + cur + s.slice(0, -2).replace(/\B(?=(\d{3})+$)/g, ',') + '.' + s.slice(-2);
}
const half = (v, by) => (v >= 0 ? Math.floor((v + by / 2) / by) : -Math.floor((-v + by / 2) / by));
/** The same rounding as the server's, only to show amounts while typing; the server works them out again. */
export function amount(l) { const b = half(l.qty * l.unit_price, 100000); return b + half(b * (l.markup_percent || 0), 100000); }
export const hours = (s) => `${Math.floor(s / 3600)}h ${String(Math.floor((s % 3600) / 60)).padStart(2, '0')}m`;
export const day = (iso) => (iso ? new Date(iso + 'T12:00').toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }) : '');
export const isoDay = (d) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
export const clock = (ms) => new Date(ms).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });

// ---- Forms. A field is { k: column, label, type, options, add }. Values go straight into the row object.
const UNITS = { money: 2, price: 4, qty: 3, percent: 3, tenths: 1 };
export function field(f, row, changed = () => {}) {
  let input;
  const set = (v) => { row[f.k] = v; changed(f.k); };
  if (f.type === 'bool') {
    input = el('input', { type: 'checkbox', checked: !!row[f.k], onchange: () => set(input.checked ? 1 : 0) });
    return el('label.f.check' + (f.wide ? '.wide' : ''), {}, input, f.label);
  }
  if (f.type === 'area') input = el('textarea', { value: row[f.k] || '', oninput: () => set(input.value) });
  else if (f.type === 'date') input = el('input', { type: 'date', value: row[f.k] || '', onchange: () => set(input.value || null) });
  else if (f.type === 'moment') {
    const t = row[f.k] ? new Date(row[f.k]) : null;
    input = el('input', { type: 'datetime-local', value: t ? `${isoDay(t)}T${String(t.getHours()).padStart(2, '0')}:${String(t.getMinutes()).padStart(2, '0')}` : '', onchange: () => set(input.value ? new Date(input.value).getTime() : null) });
  } else if (f.type === 'select' || f.type === 'pick') {
    const fill = () => {
      const o = f.options().map(([v, t]) => el('option', { value: v, textContent: t }));
      if (f.type === 'pick') o.unshift(el('option', { value: '', textContent: f.none || '—' }));
      input.replaceChildren(...o); input.value = row[f.k] ?? '';
      // A finished or archived choice isn't offered any more, but what is chosen stays visible.
      if (row[f.k] && input.value !== String(row[f.k])) { input.append(el('option', { value: row[f.k], textContent: (f.was && f.was(row[f.k])) || 'No longer listed' })); input.value = row[f.k]; }
    };
    input = el('select', { onchange: () => set(input.value === '' ? null : f.number ? Number(input.value) : input.value) });
    fill();
    if (f.add) {
      const plus = el('button', { type: 'button', textContent: '+', title: 'Add new', onclick: async () => { const r = await f.add(); if (r) { row[f.k] = r.id; fill(); changed(f.k); } } });
      return el('label.f' + (f.wide ? '.wide' : ''), {}, f.label, el('div.with', {}, input, plus));
    }
  } else if (UNITS[f.type]) {
    const digits = UNITS[f.type];
    const show = () => (row[f.k] || f.zero ? decimal(row[f.k] || 0, digits, f.type === 'money' || f.type === 'price' ? 2 : 0) : '');
    input = el('input', { inputMode: 'decimal', value: show(), oninput: () => { const v = input.value.trim() === '' ? (f.empty === undefined ? 0 : f.empty) : parse(input.value, digits); input.setCustomValidity(v === null && input.value.trim() ? 'Not a number' : ''); if (v !== null || !input.value.trim()) set(v); } });
  } else if (f.type === 'whole') input = el('input', { inputMode: 'numeric', value: row[f.k] ?? '', oninput: () => { const v = input.value.trim(); input.setCustomValidity(/^\d*$/.test(v) ? '' : 'Not a whole number'); if (/^\d*$/.test(v)) set(v === '' ? (f.empty === undefined ? 0 : f.empty) : Number(v)); } });
  else input = el('input', { type: f.type || 'text', value: row[f.k] || '', oninput: () => set(input.value) });
  if (f.need) input.required = true;
  if (f.bare) { input.setAttribute('aria-label', f.label); return input; }
  return el('label.f' + (f.wide ? '.wide' : ''), {}, f.label, input);
}
export const fields = (list, row, changed) => el('div.grid', {}, list.filter(Boolean).map((f) => field(f, row, changed)));

/** Fills in the choices of pickers that only name their table. */
async function withChoices(list, row) {
  return Promise.all(list.filter(Boolean).map(async (f) => {
    if (!f.table) return f;
    const all = await rows(f.table, null, true);
    return { ...f, options: () => all.filter((r) => r.company_id === row.company_id && !r.archived).map((r) => [r.id, r.name]) };
  }));
}

/** A dialog with a form. Resolves with whatever [save] returned, or null when it was closed. */
export async function dialog(title, given, row, { save, remove, extra, label = 'Save' } = {}) {
  const list = await withChoices(given, row);
  return new Promise((done) => {
    const ok = el('button.go', { textContent: label });
    const more = el('div');
    const form = el('form', {}, el('h2', { textContent: title }), fields(list, row, (k) => { if (extra) more.replaceChildren(...[extra(row, k)].flat().filter(Boolean)); }), more,
      el('div.row', {}, remove ? el('button.danger.left', { type: 'button', textContent: 'Delete', onclick: async () => { if (!confirm('Delete this?')) return; try { await remove(); end(true); } catch (e) { say(e.message); } } }) : null,
        el('button.plain', { type: 'button', textContent: 'Cancel', onclick: () => end(null) }), ok));
    if (extra) more.replaceChildren(...[extra(row)].flat().filter(Boolean));
    const box = el('dialog', { oncancel: () => end(null) }, form);
    const end = (v) => { box.close(); box.remove(); done(v); };
    form.addEventListener('submit', async (e) => {
      e.preventDefault(); ok.disabled = true;
      try { end((await save(row)) || true); } catch (x) { say(x.message); ok.disabled = false; }
    });
    document.body.append(box); box.showModal();
  });
}

/** Add or change a plain row. */
export const editRow = (table, title, list, row) => dialog(row.id ? title : 'New ' + title.toLowerCase(), list, { ...row }, {
  save: (r) => change('save', { table, row: r }), remove: row.id ? () => change('delete', { table, id: row.id }) : undefined,
});

// ---- Lists: search, filters that only offer what occurs, sorting by heading.
const views = {};
export function table(id, data, cols, { open, filters = [], total, tools = [] } = {}) {
  const v = (views[id] ||= { q: '', sort: null, desc: false, pick: {}, from: '', to: '' });
  const body = el('tbody'), foot = el('tfoot'), head = el('tr'), bar = el('div.tools');
  const dated = cols.find((c) => c.date);
  const matches = (r, upTo = filters.length) => {
    if (v.q && !cols.some((c) => String(c.text ? c.text(r) : c.get(r) ?? '').toLowerCase().includes(v.q.toLowerCase()))) return false;
    if (dated && ((v.from && (dated.get(r) || '') < v.from) || (v.to && (dated.get(r) || '9') > v.to))) return false;
    return filters.slice(0, upTo).every((f) => !v.pick[f.name] || f.get(r) === v.pick[f.name]);
  };
  function draw() {
    const shown = data.filter((r) => matches(r));
    const c = v.sort === null ? cols.find((x) => x.first) : cols[v.sort];
    if (c) { const desc = v.sort === null ? c.first === 'desc' : v.desc; shown.sort((a, b) => { const x = c.get(a) ?? '', y = c.get(b) ?? ''; return (typeof x === 'number' && typeof y === 'number' ? x - y : String(x).localeCompare(String(y), undefined, { numeric: true })) * (desc ? -1 : 1); }); }
    body.replaceChildren(...shown.slice(0, 500).map((r) => el(open ? 'tr.open' : 'tr', open ? { tabIndex: 0, onclick: () => open(r), onkeydown: (e) => { if (e.key === 'Enter') open(r); } } : {}, cols.map((k) => el(k.num ? 'td.num' : 'td', {}, k.show ? k.show(r) : String(k.get(r) ?? ''))))));
    if (!shown.length) body.append(el('tr', {}, el('td.dim', { colSpan: cols.length, textContent: data.length ? 'Nothing matches.' : 'Nothing here yet.' })));
    foot.replaceChildren(...(shown.length > 500 ? [el('tr', {}, el('td.dim', { colSpan: cols.length, textContent: `Showing 500 of ${shown.length}. Search or filter to see the rest.` }))] : []), ...(total && shown.length ? [el('tr', {}, el('td', { colSpan: cols.length - 1, textContent: `${shown.length} shown` }), el('td.num', { textContent: total(shown) }))] : []));
    head.replaceChildren(...cols.map((k, i) => el((k.num ? 'th.num' : 'th') + '.sort', { textContent: k.name + (v.sort === i ? (v.desc ? ' ↓' : ' ↑') : ''), onclick: () => { if (v.sort === i) v.desc = !v.desc; else { v.sort = i; v.desc = !!(k.num || k.date); } draw(); } })));
    selects.forEach(([f, s], i) => {
      const seen = new Map(data.filter((r) => matches(r, i)).map((r) => [f.get(r), f.label ? f.label(r) : f.get(r)]).filter(([k]) => k));
      if (v.pick[f.name] && !seen.has(v.pick[f.name])) seen.set(v.pick[f.name], v.pick[f.name + '-label'] || '…');
      s.replaceChildren(el('option', { value: '', textContent: f.name + ': all' }), ...[...seen].sort((a, b) => a[1].localeCompare(b[1])).map(([k, t]) => el('option', { value: k, textContent: t })));
      s.value = v.pick[f.name] || '';
    });
  }
  const selects = filters.map((f) => [f, el('select', { 'aria-label': f.name, onchange: (e) => { v.pick[f.name] = e.target.value; v.pick[f.name + '-label'] = e.target.selectedOptions[0].textContent; draw(); } })]);
  bar.append(el('input', { type: 'search', placeholder: 'Search', value: v.q, oninput: (e) => { v.q = e.target.value; draw(); } }), ...selects.map((s) => s[1]));
  if (dated) bar.append(...['from', 'to'].map((k) => el('input', { type: 'date', title: k === 'from' ? 'From' : 'To', 'aria-label': k === 'from' ? 'From' : 'To', value: v[k], onchange: (e) => { v[k] = e.target.value; draw(); } })));
  bar.append(...tools);
  draw();
  return el('div.card', {}, bar, el('div.scroll', {}, el('table', {}, el('thead', {}, head), body, foot)));
}

// ---- Charts
let tip;
function hover(e, text) {
  e.addEventListener('pointermove', (p) => { tip ||= document.body.appendChild(el('div', { id: 'tip' })); tip.hidden = false; tip.textContent = text; tip.style.left = Math.min(p.clientX + 12, innerWidth - tip.offsetWidth - 8) + 'px'; tip.style.top = p.clientY - tip.offsetHeight - 10 + 'px'; });
  e.addEventListener('pointerleave', () => { if (tip) tip.hidden = true; });
}
const svg = (t, a, ...k) => { const e = document.createElementNS('http://www.w3.org/2000/svg', t); Object.entries(a).forEach(([n, v]) => e.setAttribute(n, v)); e.append(...k); return e; };

/** Income and spending side by side per month. */
export function monthChart(months) {
  const W = Math.max(months.length * 52, 300), H = 210, base = 180, top = 12;
  const max = Math.max(1, ...months.flatMap((m) => [m.income, m.spending]));
  const step = [1, 2, 5, 10].map((n) => n * 10 ** Math.floor(Math.log10(max / 4 || 1))).find((s) => max / s <= 5) || max;
  const y = (v) => base - (Math.max(v, 0) / max) * (base - top);
  const g = svg('svg', { viewBox: `0 0 ${W + 60} ${H}`, width: '100%', style: `max-width:${(W + 60) * 1.6}px`, role: 'img', 'aria-label': 'Income and spending per month' });
  for (let v = 0; v <= max; v += step) g.append(svg('line', { x1: 56, x2: W + 60, y1: y(v), y2: y(v), stroke: v ? 'var(--grid)' : 'var(--axis)' }), svg('text', { x: 50, y: y(v) + 4, 'text-anchor': 'end' }, money(Math.round(v)).replace(/\.\d\d$/, '')));
  const bar = (x, v, fill) => { const h = base - y(v), r = Math.min(4, h); return svg('path', { d: `M${x} ${base}v${-(h - r)}q0 ${-r} ${r} ${-r}h${16 - 2 * r}q${r} 0 ${r} ${r}v${h - r}z`, fill }); };
  months.forEach((m, i) => {
    const x = 64 + i * 52, name = new Date(m.month + '-15').toLocaleDateString(undefined, { month: 'short' });
    const hit = svg('g', { tabindex: 0 }, svg('rect', { x: x - 6, y: 0, width: 50, height: H, fill: 'transparent' }), bar(x, m.income, 'var(--s1)'), bar(x + 18, m.spending, 'var(--s2)'), svg('text', { x: x + 17, y: base + 16, 'text-anchor': 'middle' }, name));
    hover(hit, `${name} ${m.month.slice(0, 4)}\nIncome ${money(m.income)}\nSpending ${money(m.spending)}`);
    g.append(hit);
  });
  return el('div', {}, el('div.legend', {}, el('span', {}, el('i', { style: 'background:var(--s1)' }), 'Income'), el('span', {}, el('i', { style: 'background:var(--s2)' }), 'Spending')), el('div.scroll', {}, g),
    el('details.small', {}, el('summary', { textContent: 'As a table' }), el('table', {}, months.map((m) => el('tr', {}, el('td', { textContent: m.month }), el('td.num', { textContent: money(m.income) }), el('td.num', { textContent: money(m.spending) }), el('td.num', { textContent: money(m.income - m.spending) }))))));
}
/** Named amounts, largest first; the tail is summed up. */
export function bars(list, spend) {
  const top = list.slice(0, 9), rest = list.slice(9).reduce((s, x) => s + x.cents, 0);
  if (rest) top.push({ name: 'Everything else', cents: rest });
  const max = Math.max(1, ...top.map((x) => x.cents));
  return top.length ? el('div.hbar' + (spend ? '.spend' : ''), {}, top.flatMap((x) => [el('span', { textContent: x.name }), el('span', {}, el('i', { style: `width:${Math.max(0, (x.cents / max) * 100)}%` })), el('span.num', { textContent: money(x.cents) })])) : el('p.dim', { textContent: 'Nothing in this period.' });
}

/** What a document comes to, the way the server works it out. */
export function totals(lines, taxPercent, discount) {
  const subtotal = lines.reduce((s, l) => s + amount(l), 0);
  const taxable = lines.filter((l) => l.taxable).reduce((s, l) => s + amount(l), 0);
  const off = subtotal ? half(discount * taxable, subtotal) : 0;
  const tax = half((taxable - off) * taxPercent, 100000);
  return { subtotal, discount, tax, total: subtotal - discount + tax };
}

// ---- Files
/** SHA-256 in plain JS: browsers only offer their own on https, and many servers at home are plain http. */
export function sha256(bytes) {
  const K = [], H = []; let n = 2;
  const frac = (x) => ((x - Math.floor(x)) * 4294967296) | 0;
  while (K.length < 64) { let p = true; for (let i = 2; i * i <= n; i++) if (n % i === 0) { p = false; break; } if (p) { if (H.length < 8) H.push(frac(Math.sqrt(n))); K.push(frac(Math.cbrt(n))); } n++; }
  const len = bytes.length, size = ((len + 8) >> 6) * 64 + 64, m = new Uint8Array(size), v = new DataView(m.buffer);
  m.set(bytes); m[len] = 128; v.setUint32(size - 8, Math.floor(len / 536870912)); v.setUint32(size - 4, (len << 3) >>> 0);
  const w = new Int32Array(64), r = (x, s) => (x >>> s) | (x << (32 - s));
  for (let o = 0; o < size; o += 64) {
    for (let i = 0; i < 16; i++) w[i] = v.getInt32(o + i * 4);
    for (let i = 16; i < 64; i++) { const a = w[i - 15], b = w[i - 2]; w[i] = (w[i - 16] + (r(a, 7) ^ r(a, 18) ^ (a >>> 3)) + w[i - 7] + (r(b, 17) ^ r(b, 19) ^ (b >>> 10))) | 0; }
    let [a, b, c, d, e, f, g, h] = H;
    for (let i = 0; i < 64; i++) {
      const t = (h + (r(e, 6) ^ r(e, 11) ^ r(e, 25)) + ((e & f) ^ (~e & g)) + K[i] + w[i]) | 0;
      const u = ((r(a, 2) ^ r(a, 13) ^ r(a, 22)) + ((a & b) ^ (a & c) ^ (b & c))) | 0;
      h = g; g = f; f = e; e = (d + t) | 0; d = c; c = b; b = a; a = (t + u) | 0;
    }
    [a, b, c, d, e, f, g, h].forEach((x, i) => { H[i] = (H[i] + x) | 0; });
  }
  return H.map((x) => (x >>> 0).toString(16).padStart(8, '0')).join('');
}
const urls = new Map();
async function fileUrl(a) {
  if (!urls.has(a.id)) {
    const r = await fetch(`${API}/companies/${a.company_id}/files/${a.id}`, { headers: { Authorization: 'Bearer ' + S.token } });
    if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || "The file can't be opened.");
    // Only pictures, videos and PDFs are ever shown; anything else can only be saved.
    const type = /^(image\/(jpeg|png|gif|webp)|video\/|application\/pdf)/.test(a.mime) ? a.mime : 'application/octet-stream';
    urls.set(a.id, URL.createObjectURL(new Blob([await r.arrayBuffer()], { type })));
  }
  return urls.get(a.id);
}
export function preview(a, big) {
  const box = el('span', {}, el('span.dim', { textContent: a.name + ' …' }));
  fileUrl(a).then((u) => {
    if (a.mime.startsWith('image/')) box.replaceChildren(el('a', { href: u, target: '_blank', title: a.name }, el('img', { src: u, alt: a.name })));
    else if (a.mime === 'application/pdf' && big) box.replaceChildren(el('iframe', { src: u, title: a.name }));
    else box.replaceChildren(el('a', { href: u, download: a.name, textContent: a.name }));
  }).catch((e) => box.replaceChildren(el('span.dim', { textContent: `${a.name}: ${e.message}` })));
  return box;
}
export async function files(table_, owner, edit = true) {
  const list = await rows('attachment', { owner_id: owner.id }, true);
  const box = el('div.card', {}, el('h2', { textContent: 'Pictures and files' }), el('div.thumbs', {}, list.map((a) => el('div', {}, preview(a), edit ? el('div', {}, el('button.plain.small', { textContent: 'Remove', onclick: async () => { if (confirm(`Delete ${a.name}?`)) { await change('delete', { table: 'attachment', id: a.id }); box.replaceWith(await files(table_, owner, edit)); } } })) : null))));
  if (edit) {
    box.append(el('p'), el('input', { type: 'file', multiple: true, accept: 'image/*,video/*,application/pdf', 'aria-label': 'Add files', onchange: async (e) => {
      try {
        for (const f of e.target.files) {
          say(`Sending ${f.name}…`, true);
          const bytes = new Uint8Array(await f.arrayBuffer());
          const a = await change('save', { table: 'attachment', row: { company_id: owner.company_id, owner_table: table_, owner_id: owner.id, name: f.name, mime: f.type || 'application/octet-stream', size: f.size, sha256: sha256(bytes), date: isoDay(new Date()), project_id: owner.project_id || null } });
          await call('PUT', `/companies/${a.company_id}/files/${a.id}`, undefined, f);
        }
        say('Saved.', true);
      } catch (x) { say(x.message); }
      forget(); box.replaceWith(await files(table_, owner, edit));
    } }));
  }
  return box;
}
