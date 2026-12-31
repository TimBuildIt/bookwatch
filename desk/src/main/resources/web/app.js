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
export const half = (v, by) => (by < 0 ? half(-v, -by) : v >= 0 ? Math.floor((v + by / 2) / by) : -Math.floor((-v + by / 2) / by));
/** The same rounding as the server's, only to show amounts while typing; the server works them out again. */
export function amount(l) { const b = half(l.qty * l.unit_price, 100000); return b + half(b * (l.markup_percent || 0), 100000); }
export const hours = (s) => `${Math.floor(s / 3600)}h ${String(Math.floor((s % 3600) / 60)).padStart(2, '0')}m`;
export const day = (iso) => (iso ? new Date(iso + 'T12:00').toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }) : '');
export const isoDay = (d) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
export const clock = (ms) => new Date(ms).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });

/**
 * A dropdown with a search box at its top, and a plus beside it when something new can be added; what was searched for
 * becomes the new one's name. It opens in the top layer, so tables and dialogs don't cut it off.
 */
function picker(f, row, set) {
  let list = [], at = -1;
  const none = ['', f.none || '—'];
  const read = () => { list = f.options(row).map(([v, t, g]) => [String(v), t, g]); const now = row[f.k]; if (now && !list.some(([v]) => v === String(now))) list.push([String(now), (f.was && f.was(now)) || 'No longer listed']); };
  const name = () => { const on = list.find(([v]) => v === String(row[f.k] ?? '')); show.textContent = on ? on[1] : none[1]; box.title = on ? on[1] : ''; box.classList.toggle('none', !on); box.setCustomValidity(f.need && !on ? 'Pick one' : ''); };
  const show = el('span');
  const box = el('button.pickbox', { type: 'button', 'aria-label': f.label, 'aria-haspopup': 'listbox', onclick: () => { if (drop.matches(':popover-open')) drop.hidePopover(); else open(); }, onkeydown: (e) => { if (e.key === 'ArrowDown') { e.preventDefault(); open(); } } }, show);
  const find = el('input', { type: 'search', placeholder: f.add ? 'Search or add' : 'Search', 'aria-label': 'Search', oninput: (e) => { e.stopPropagation(); at = find.value ? 0 : -1; fill(); }, onkeydown: (e) => {
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') { e.preventDefault(); const n = opts.querySelectorAll('button').length; at = n ? (at + (e.key === 'ArrowDown' ? 1 : -1) + n) % n : -1; mark(); }
    else if (e.key === 'Enter') { e.preventDefault(); opts.querySelectorAll('button')[Math.max(at, 0)]?.click(); }
  } });
  const choose = (v) => { drop.hidePopover(); set(v === '' ? null : f.number ? Number(v) : v); name(); box.focus(); };
  const make = async () => { const typed = find.value.trim(); drop.hidePopover(); try { const r = await f.add(typed, row); if (r?.id) { read(); choose_(r.id); } } catch (e) { say(e.message); } };
  const choose_ = (id) => { set(id); read(); name(); };
  const opts = el('div.options', { role: 'listbox' });
  const mark = () => opts.querySelectorAll('button').forEach((b, i) => { b.classList.toggle('at', i === at); if (i === at) b.scrollIntoView({ block: 'nearest' }); });
  function fill() {
    const words = find.value.toLowerCase().split(/\s+/).filter(Boolean), hits = list.filter(([, t, g]) => words.every((w) => `${t} ${g || ''}`.toLowerCase().includes(w))), out = []; let group;
    const one = ([v, t]) => el('button' + (v === String(row[f.k] ?? '') ? '.on' : ''), { type: 'button', role: 'option', 'aria-selected': v === String(row[f.k] ?? ''), textContent: t, onclick: () => choose(v) });
    if (!words.length && !f.need) out.push(one(none));
    hits.slice(0, 200).forEach((o) => { if (o[2] !== group) { group = o[2]; if (group) out.push(el('div.group', { textContent: group })); } out.push(one(o)); });
    if (hits.length > 200) out.push(el('div.group', { textContent: `${hits.length - 200} more. Type to find them.` }));
    if (words.length && f.add) out.push(el('button.new', { type: 'button', textContent: `+ Add “${find.value.trim()}”`, onclick: make }));
    else if (!out.length) out.push(el('div.group', { textContent: 'Nothing matches.' }));
    opts.replaceChildren(...out); mark();
  }
  const drop = el('div.drop.picker', { popover: 'auto', onclick: (e) => e.stopPropagation() }, el('div.with', {}, find, f.add ? el('button.plain', { type: 'button', textContent: '+', title: 'Add a new one', 'aria-label': 'Add a new one', onclick: make }) : null), opts);
  function open() {
    if (box.disabled) return;
    read(); find.value = ''; at = -1; fill(); drop.showPopover();
    const r = box.getBoundingClientRect(), w = Math.min(Math.max(r.width, 260), innerWidth - 16), below = innerHeight - r.bottom - 10, up = below < 240 && r.top > below;
    opts.style.maxHeight = Math.max(120, Math.min(320, (up ? r.top - 10 : below) - 60)) + 'px';
    Object.assign(drop.style, { width: w + 'px', left: Math.max(8, Math.min(r.left, innerWidth - w - 8)) + 'px', top: up ? 'auto' : r.bottom + 2 + 'px', bottom: up ? innerHeight - r.top + 2 + 'px' : 'auto' });
    find.focus();
  }
  // It stays where it opened, so it closes when the page moves under it.
  const away = (e) => { if (!drop.contains(e.target)) drop.hidePopover(); };
  drop.addEventListener('toggle', (e) => { box.classList.toggle('open', e.newState === 'open'); if (e.newState === 'open') addEventListener('scroll', away, true); else removeEventListener('scroll', away, true); });
  read(); name();
  return [box, drop];
}

/**
 * Offers matches under a text field while something is typed in it; what was typed may also just stay. [find] gives
 * [label, run] for the words. With [all] everything is offered as soon as the field is entered. Arrow keys and Enter pick one.
 */
export function suggest(input, find, { all = false, width = 280 } = {}) {
  let at = -1;
  const drop = el('div.drop.picker.options.hints', { popover: 'manual', role: 'listbox' });
  const close = () => { if (drop.matches(':popover-open')) drop.hidePopover(); removeEventListener('scroll', close, true); at = -1; };
  const mark = () => [...drop.children].forEach((b, i) => b.classList.toggle('at', i === at));
  const open = (typed = true) => {
    const words = typed ? input.value.toLowerCase().split(/\s+/).filter(Boolean) : [], hits = words.length || all ? find(words) : [];
    if (!hits.length) { close(); return; }
    // The mouse button going down would take the cursor out of the field, which closes this before the click arrives.
    drop.replaceChildren(...hits.map(([label, run]) => el('button', { type: 'button', role: 'option', textContent: label, onpointerdown: (e) => e.preventDefault(), onclick: () => { close(); run(); } })));
    at = -1;
    if (!drop.matches(':popover-open')) { drop.showPopover(); addEventListener('scroll', close, true); }
    const r = input.getBoundingClientRect(), up = innerHeight - r.bottom < 200 && r.top > 200;
    Object.assign(drop.style, { width: Math.min(Math.max(r.width, width), innerWidth - 16) + 'px', left: Math.max(8, Math.min(r.left, innerWidth - width - 16)) + 'px', top: up ? 'auto' : r.bottom + 2 + 'px', bottom: up ? innerHeight - r.top + 2 + 'px' : 'auto' });
  };
  input.setAttribute('autocomplete', 'off');
  input.addEventListener('input', () => open());
  if (all) { input.addEventListener('focus', () => open(false)); input.addEventListener('click', () => { if (!drop.matches(':popover-open')) open(false); }); }
  input.addEventListener('blur', close);
  input.addEventListener('keydown', (e) => {
    if (!drop.matches(':popover-open')) return;
    const n = drop.children.length;
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') { e.preventDefault(); at = at < 0 ? (e.key === 'ArrowDown' ? 0 : n - 1) : (at + (e.key === 'ArrowDown' ? 1 : -1) + n) % n; mark(); }
    else if (e.key === 'Enter' && at >= 0) { e.preventDefault(); e.stopPropagation(); drop.children[at].click(); }
    else if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); close(); }
  });
  return drop;
}

// ---- Forms. A field is { k: column, label, type, options, add }. Values go straight into the row object.
const UNITS = { money: 2, price: 4, qty: 3, percent: 3, tenths: 1 };
export function field(f, row, changed = () => {}) {
  let input;
  const set = (v) => { row[f.k] = v; changed(f.k); };
  if (f.type === 'bool') {
    input = el('input', { type: 'checkbox', checked: !!row[f.k], onchange: () => set(input.checked ? 1 : 0) });
    return el('label.f.check' + (f.wide ? '.wide' : ''), {}, input, f.label);
  }
  // Longer lists, and those that can grow, are searched.
  if (f.type === 'pick' && (f.add || f.options(row).length > 7)) {
    const both = picker(f, row, set);
    return f.bare ? el('div.f.bare', {}, both) : el('div.f' + (f.wide ? '.wide' : ''), {}, f.label, both);
  }
  if (f.type === 'area') input = el('textarea', { value: row[f.k] || '', oninput: () => set(input.value) });
  else if (f.type === 'date') input = el('input', { type: 'date', value: row[f.k] || '', onchange: () => set(input.value || null) });
  else if (f.type === 'moment') {
    const t = row[f.k] ? new Date(row[f.k]) : null;
    input = el('input', { type: 'datetime-local', value: t ? `${isoDay(t)}T${String(t.getHours()).padStart(2, '0')}:${String(t.getMinutes()).padStart(2, '0')}` : '', onchange: () => set(input.value ? new Date(input.value).getTime() : null) });
  } else if (f.type === 'select' || f.type === 'pick') {
    const fill = () => {
      const groups = new Map(), o = [];
      f.options(row).forEach(([v, t, g]) => { const one = el('option', { value: v, textContent: t }); if (!g) o.push(one); else { if (!groups.has(g)) { groups.set(g, el('optgroup', { label: g })); o.push(groups.get(g)); } groups.get(g).append(one); } });
      if (f.type === 'pick') o.unshift(el('option', { value: '', textContent: f.none || '—' }));
      input.replaceChildren(...o); input.value = row[f.k] ?? '';
      // A finished or archived choice isn't offered any more, but what is chosen stays visible.
      if (row[f.k] && input.value !== String(row[f.k])) { input.append(el('option', { value: row[f.k], textContent: (f.was && f.was(row[f.k])) || 'No longer listed' })); input.value = row[f.k]; }
    };
    input = el('select', { onchange: () => set(input.value === '' ? null : f.number ? Number(input.value) : input.value) });
    fill();
  } else if (UNITS[f.type]) {
    const digits = UNITS[f.type];
    const show = () => (row[f.k] || f.zero ? decimal(row[f.k] || 0, digits, f.type === 'money' || f.type === 'price' ? 2 : 0) : '');
    input = el('input', { inputMode: 'decimal', value: show(), oninput: () => { const v = input.value.trim() === '' ? (f.empty === undefined ? 0 : f.empty) : parse(input.value, digits); input.setCustomValidity(v === null && input.value.trim() ? 'Not a number' : ''); if (v !== null || !input.value.trim()) set(v); } });
  } else if (f.type === 'whole') input = el('input', { inputMode: 'numeric', value: row[f.k] ?? '', oninput: () => { const v = input.value.trim(); input.setCustomValidity(/^\d*$/.test(v) ? '' : 'Not a whole number'); if (/^\d*$/.test(v)) set(v === '' ? (f.empty === undefined ? 0 : f.empty) : Number(v)); } });
  else input = el('input', { type: f.type || 'text', value: row[f.k] || '', oninput: () => set(input.value) });
  if (f.need) input.required = true;
  // Words to choose from, while anything else can still be typed.
  if (f.offer) {
    const drop = suggest(input, (words) => { const l = f.offer(row).filter((x) => words.every((w) => x.toLowerCase().includes(w))); return l.length === 1 && l[0] === input.value.trim() ? [] : l.map((x) => [x, () => { input.value = x; set(x); }]); }, { all: true, width: 120 });
    if (f.bare) { input.setAttribute('aria-label', f.label); return el('div', {}, input, drop); }
    return el('div.f' + (f.wide ? '.wide' : ''), {}, el('label', {}, f.label, input), drop);
  }
  if (f.bare) { input.setAttribute('aria-label', f.label); if (f.hint) input.placeholder = f.hint; return input; }
  return el('label.f' + (f.wide ? '.wide' : ''), {}, f.label, input);
}
/** A field with [when] only shows while that is true for what is filled in; one with [after] starts over when that other field changes. */
export function fields(list, row, changed = () => {}) {
  const make = (f) => field(f, row, (k) => {
    all.forEach((x) => { if (x[0].after !== k) return; row[x[0].k] = null; const e = make(x[0]); x[1].replaceWith(e); x[1] = e; });
    look(); changed(k);
  });
  const look = () => all.forEach(([f, e]) => { if (f.when) e.hidden = !f.when(row); });
  const all = list.filter(Boolean).map((f) => [f, make(f)]);
  look();
  return el('div.grid', {}, all.map(([, e]) => e));
}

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
    // Nothing happens on a button that can't work yet, so it is greyed out instead.
    const ready = () => { ok.disabled = list.some((f) => f && f.need && (!f.when || f.when(row)) && (row[f.k] === null || row[f.k] === undefined || row[f.k] === '' || UNITS[f.type] && !f.zero && !row[f.k])); };
    const form = el('form', {}, el('h2', { textContent: title }), fields(list, row, (k) => { ready(); if (extra) more.replaceChildren(...[extra(row, k)].flat().filter(Boolean)); }), more,
      el('div.row', {}, remove ? el('button.danger.left', { type: 'button', textContent: 'Delete', onclick: async () => { if (!confirm('Delete this?')) return; try { await remove(); end(true); } catch (e) { say(e.message); } } }) : null,
        el('button.plain', { type: 'button', textContent: 'Cancel', onclick: () => end(null) }), ok));
    if (extra) more.replaceChildren(...[extra(row)].flat().filter(Boolean));
    ready();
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

// ---- Lists: search, filters that only offer what occurs, a sort box, and checkboxes when something can be done with several rows.
const views = {};
document.addEventListener('pointerdown', (e) => document.querySelectorAll('details.menu[open]').forEach((d) => { if (!d.contains(e.target)) d.open = false; }));
document.addEventListener('keydown', (e) => { if (e.key === 'Escape') document.querySelectorAll('details.menu[open]').forEach((d) => { d.open = false; }); });
/** Opens a list with one filter already set. */
export function preset(id, filter, key) { views[id] = { q: '', sort: null, desc: false, pick: { [filter]: new Set([key]) }, from: '', to: '' }; }
const listOf = (x) => (Array.isArray(x) ? x : [x]).filter((k) => k !== null && k !== undefined && k !== '');

/**
 * [filters] are { name, get, label, short }: get gives a row's key or several, label its name. [actions] are { label, cls, run(rows) }
 * for the picked rows, [remove] deletes them from that table. [can] says which rows may be picked.
 */
export function table(id, data, cols, { open, filters = [], total, tools = [], actions = [], title, remove, can: may = () => true } = {}) {
  const v = (views[id] ||= { q: '', sort: null, desc: false, pick: {}, from: '', to: '' });
  const body = el('tbody'), foot = el('tfoot'), head = el('tr'), bar = el('div.tools'), picks = el('div.tools.picked'), picked = new Set();
  const many = actions.length > 0 || !!remove, dated = cols.find((c) => c.date), wide = cols.length + (many ? 1 : 0);
  let shown = [], last = null;
  const key = (r) => r.id || r.row?.id;
  const matches = (r, upTo = filters.length) => {
    if (v.q && !cols.some((c) => String(c.text ? c.text(r) : c.get(r) ?? '').toLowerCase().includes(v.q.toLowerCase()))) return false;
    if (dated && ((v.from && (dated.get(r) || '') < v.from) || (v.to && (dated.get(r) || '9') > v.to))) return false;
    return filters.slice(0, upTo).every((f) => { const want = v.pick[f.name]; return !want?.size || listOf(f.get(r)).some((k) => want.has(k)); });
  };
  const sorted = () => { const i = v.sort === null ? cols.findIndex((x) => x.first) : v.sort; return i < 0 ? null : { c: cols[i], i, desc: v.sort === null ? cols[i].first === 'desc' : v.desc }; };
  const sortBy = (i) => { v.sort = i; v.desc = !!(cols[i].num || cols[i].date); draw(); };
  const flip = () => { const s = sorted(); if (s) { v.sort = s.i; v.desc = !s.desc; draw(); } };
  function toggle(r, shift) {
    const on = !picked.has(key(r)), a = shift && last ? shown.findIndex((x) => key(x) === last) : -1, b = shown.indexOf(r);
    (a < 0 ? [r] : shown.slice(Math.min(a, b), Math.max(a, b) + 1)).filter(may).forEach((x) => { if (on) picked.add(key(x)); else picked.delete(key(x)); });
    last = key(r); marks();
  }
  // Only the ticks and the bar change, so the list stays where it is.
  function marks() {
    const list = shown.filter((r) => picked.has(key(r))), able = shown.filter(may);
    body.querySelectorAll('input.pick').forEach((x) => { x.checked = picked.has(x.value); x.closest('tr').classList.toggle('sel', x.checked); });
    const top = head.querySelector('input'); if (top) { top.checked = list.length > 0 && list.length === able.length; top.indeterminate = list.length > 0 && !top.checked; }
    picks.hidden = !list.length;
    const act = (cls, label, run) => el('button' + (cls ? '.' + cls : ''), { type: 'button', textContent: label, onclick: async (e) => { const b = e.currentTarget; b.disabled = true; try { await run(list); } catch (x) { say(x.message); } b.disabled = false; } });
    picks.replaceChildren(el('b', { textContent: `${list.length} selected` }), act('plain', `Select all ${able.length}`, () => { able.forEach((r) => picked.add(key(r))); marks(); }), ...actions.map((a) => act(a.cls || '', a.label, a.run)),
      remove ? act('danger', 'Delete', async () => {
        if (!confirm(list.length === 1 ? 'Delete this?' : `Delete these ${list.length}?`)) return;
        const r = await change('deleteAll', { table: remove, ids: list.map(key) });
        if (r.problems.length) say(r.problems.slice(0, 3).join(' ') + (r.problems.length > 3 ? ` And ${r.problems.length - 3} more.` : '')); else say(`${r.deleted} deleted.`, true);
        dispatchEvent(new Event('rows-deleted'));
      }) : '', act('plain', 'Cancel', () => { picked.clear(); marks(); }));
  }
  function draw() {
    shown = data.filter((r) => matches(r));
    const s = sorted();
    if (s) shown.sort((a, b) => { const x = s.c.get(a) ?? '', y = s.c.get(b) ?? ''; return (typeof x === 'number' && typeof y === 'number' ? x - y : String(x).localeCompare(String(y), undefined, { numeric: true })) * (s.desc ? -1 : 1); });
    // What is hidden by a filter isn't picked any more, so nothing unseen gets deleted.
    const here = new Set(shown.map(key)); [...picked].forEach((k) => { if (!here.has(k)) picked.delete(k); });
    body.replaceChildren(...shown.slice(0, 500).map((r) => el(open ? 'tr.open' : 'tr', open ? { tabIndex: 0, onclick: () => open(r), onkeydown: (e) => { if (e.key === 'Enter' && e.target === e.currentTarget) open(r); } } : {},
      many ? el('td.check', { onclick: (e) => { e.stopPropagation(); if (may(r)) toggle(r, e.shiftKey); } }, may(r) ? el('input.pick', { type: 'checkbox', value: key(r), 'aria-label': 'Select', onclick: (e) => { e.stopPropagation(); toggle(r, e.shiftKey); } }) : null) : null,
      cols.map((k) => el(k.num ? 'td.num' : 'td', {}, k.show ? k.show(r) : String(k.get(r) ?? ''))))));
    if (!shown.length) body.append(el('tr', {}, el('td.dim', { colSpan: wide, textContent: data.length ? 'Nothing matches.' : 'Nothing here yet.' })));
    foot.replaceChildren(...(shown.length > 500 ? [el('tr', {}, el('td.dim', { colSpan: wide, textContent: `Showing 500 of ${shown.length}. Search or filter to see the rest.` }))] : []), ...(total && shown.length ? [el('tr', {}, el('td', { colSpan: wide - 1, textContent: `${shown.length} shown` }), el('td.num', { textContent: total(shown) }))] : []));
    head.replaceChildren(...(many ? [el('th.check', {}, el('input', { type: 'checkbox', 'aria-label': 'Select all', onclick: () => { const able = shown.filter(may), on = able.some((r) => !picked.has(key(r))); able.forEach((r) => (on ? picked.add(key(r)) : picked.delete(key(r)))); marks(); } }))] : []),
      ...cols.map((k, i) => el((k.num ? 'th.num' : 'th') + '.sort', { textContent: k.name + (s && s.i === i ? (s.desc ? ' ↓' : ' ↑') : ''), onclick: () => (s && s.i === i ? flip() : sortBy(i)) })));
    sort.value = s ? s.i : ''; arrow.textContent = s?.desc ? '↓' : '↑'; arrow.hidden = !s; arrow.title = s?.desc ? 'Descending. Click for ascending' : 'Ascending. Click for descending'; arrow.setAttribute('aria-label', arrow.title);
    boxes.forEach((b) => b.fill());
    clear.hidden = !(v.q || v.from || v.to || Object.values(v.pick).some((x) => x.size));
    marks();
  }
  // Each menu offers what is left by the filters before it, plus what is already picked.
  const boxes = filters.map((f, i) => {
    const name = el('summary'), list = el('div.choices'), find = el('input', { type: 'search', placeholder: 'Search', oninput: () => fill() });
    const every = new Set(data.flatMap((r) => listOf(f.get(r)))).size; // one choice isn't worth a menu
    const label = new Map(), want = () => (v.pick[f.name] ||= new Set());
    const fill = () => {
      const seen = new Set(data.filter((r) => matches(r, i)).flatMap((r) => listOf(f.get(r)).map((k) => { if (!label.has(k)) label.set(k, String((f.label ? f.label(r, k) : k) ?? '?')); return k; })));
      want().forEach((k) => { if (!label.has(k)) { const r = data.find((x) => listOf(f.get(x)).includes(k)); if (r) label.set(k, String(f.label ? f.label(r, k) : k)); else want().delete(k); } if (want().has(k)) seen.add(k); });
      const n = want().size; box.classList.toggle('on', n > 0); box.hidden = every < 2 && !n;
      name.textContent = n === 1 ? label.get([...want()][0]) : n ? `${f.name} · ${n}` : f.name;
      find.hidden = f.short || seen.size < 8;
      const q = find.hidden ? '' : find.value.toLowerCase();
      list.replaceChildren(...[...seen].filter((k) => label.get(k).toLowerCase().includes(q)).sort((a, b) => label.get(a).localeCompare(label.get(b), undefined, { numeric: true })).map((k) => el('label', {}, el('input', { type: 'checkbox', checked: want().has(k), onchange: (e) => { if (e.target.checked) want().add(k); else want().delete(k); draw(); } }), label.get(k))),
        n ? el('button.plain.small', { type: 'button', textContent: 'Clear', onclick: () => { want().clear(); draw(); } }) : '');
    };
    const box = el('details.menu', { ontoggle: () => { if (box.open && !find.hidden) find.focus(); } }, name, el('div.drop', {}, find, list));
    return { box, fill };
  });
  const sort = el('select', { 'aria-label': 'Sort by', onchange: () => sortBy(Number(sort.value)) }, cols.map((c, i) => (c.name ? el('option', { value: i, textContent: 'Sort: ' + c.name }) : null)));
  const arrow = el('button', { type: 'button', onclick: flip });
  const find = el('input', { type: 'search', placeholder: 'Search', value: v.q, oninput: (e) => { v.q = e.target.value; draw(); } });
  const range = dated ? ['from', 'to'].map((k) => el('input', { type: 'date', title: k === 'from' ? 'From' : 'To', 'aria-label': k === 'from' ? 'From' : 'To', value: v[k], onchange: (e) => { v[k] = e.target.value; draw(); } })) : [];
  const clear = el('button.plain', { type: 'button', textContent: '✕ Clear', onclick: () => { Object.assign(v, { q: '', from: '', to: '', pick: {} }); find.value = ''; range.forEach((x) => { x.value = ''; }); draw(); } });
  bar.append(find, ...(dated ? [el('span.range', {}, range[0], '–', range[1])] : []), ...boxes.map((b) => b.box), el('span.sortbox', {}, sort, arrow), clear, ...tools);
  draw();
  return el('div.card', {}, title ? el('h2', { textContent: title }) : '', bar, picks, el('div.scroll', {}, el('table', {}, el('thead', {}, head), body, foot)));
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
