import { $, S, el, say, uuid, device, setToken, call, forget, desk, change, rows, names, company, can, decimal, money, amount, totals, hours, day, isoDay, clock, field, fields, dialog, editRow, table, preset, monthChart, bars, files, preview } from './app.js';

import { DESKTOP, welcome, computerCards } from './computer.js';

const today = () => isoDay(new Date());
const go = (h) => { if (location.hash === h) render(); else location.hash = h; };
export const btn = (cls, textContent, onclick, more) => el('button' + (cls ? '.' + cls : ''), { type: 'button', textContent, onclick: async (e) => { const b = e.currentTarget; b.disabled = true; try { await onclick(e); } catch (x) { say(x.message); } b.disabled = false; }, ...more });
const head = (title, ...kids) => el('div.head', {}, el('h1', { textContent: title }), kids);
const tag = (s, label) => el(`span.tag.${s}`, { textContent: label || s });
export const card = (title, ...kids) => el('div.card', {}, title ? el('h2', { textContent: title }) : null, kids);
const tile = (value, label) => el('div.tile', {}, el('b', { textContent: value }), el('span', { textContent: label }));
const tabs = (list, on) => el('div.tabs', {}, list.filter(Boolean).map(([h, t]) => el('a' + (h === on ? '.on' : ''), { href: h, textContent: t })));
let unsaved = false;

const DOC = {
  quote: { one: 'Quote', many: 'Quotes', area: 'sales', status: { draft: 'Draft', sent: 'Sent', accepted: 'Accepted', declined: 'Declined' } },
  work_order: { one: 'Work order', many: 'Work orders', area: 'work', status: { open: 'Open', in_progress: 'In progress', on_hold: 'On hold', done: 'Done, not invoiced', invoiced: 'Invoiced', cancelled: 'Cancelled' } },
  invoice: { one: 'Invoice', many: 'Invoices', area: 'sales', status: { draft: 'Draft', sent: 'Sent', partial: 'Partly paid', paid: 'Paid', cancelled: 'Cancelled' } },
  purchase_order: { one: 'Purchase order', many: 'Purchase orders', area: 'purchasing', status: { draft: 'Draft', ordered: 'Ordered', partial: 'Partly received', received: 'Received', cancelled: 'Cancelled' } },
  goods_receipt: { one: 'Goods receipt', many: 'Goods receipts', area: 'purchasing', status: { received: 'Received', cancelled: 'Cancelled' } },
  bill: { one: 'Purchase invoice', many: 'Purchase invoices', area: 'purchasing', status: { open: 'To pay', partial: 'Partly paid', paid: 'Paid', cancelled: 'Cancelled' } },
};
const SALES = ['quote', 'work_order', 'invoice'], BUYING = ['purchase_order', 'goods_receipt', 'bill'];
const EVENTS = { fuel: 'Fuel', service: 'Service', repair: 'Repair', insurance: 'Insurance', registration: 'Registration', inspection: 'Inspection', tax: 'Property tax', warranty: 'Warranty', note: 'Note' };
const AREAS = { time: 'Time', work: 'Work orders', sales: 'Quotes and invoices', money: 'Money', purchasing: 'Purchasing', inventory: 'Inventory', assets: 'Vehicles and assets', projects: 'Projects', contacts: 'People: customers and suppliers', admin: 'Company and people' };
const all = (l) => Object.keys(AREAS).filter((a) => a !== 'admin').map((a) => `${a}=${l}`).join(',');
const ROLES = [['time=own', 'Employee: own time only'], ['time=own,work=edit,purchasing=own,inventory=view', 'Field worker: time, work orders, receipts'], [all('edit'), 'Office: everything except people'], [all('view'), 'Accountant: look only'], [all('edit') + ',admin=edit', 'Owner: everything']];

// ---- Choices for forms: only from the same company, never archived ones.
async function choices(companyId) {
  const get = async (t, where = () => true) => (await rows(t, null, true)).filter((r) => r.company_id === companyId && !r.archived && where(r)).sort((a, b) => (a.name || a.number || '').localeCompare(b.name || b.number || '', undefined, { numeric: true }));
  const c = {
    parties: await get('party'), projects: await get('project'),
    orders: await get('document', (d) => d.type === 'work_order' && !['invoiced', 'cancelled', 'done'].includes(d.status)), accounts: await get('money_account'), categories: await get('category'),
    tasks: (await get('task')).sort((a, b) => a.position - b.position),
    assets: await get('asset'), items: await get('item'), rates: await get('rate'), taxes: await get('tax_rate'), members: await get('member', (m) => m.active),
  };
  const old = Object.assign({}, ...await Promise.all(['party', 'project', 'document', 'task', 'money_account', 'category', 'asset', 'item'].map((t) => names(t))));
  const pick = (k, label, key, more = {}) => ({ k, label, type: 'pick', options: () => c[key].map((r) => [r.id, r.type === 'work_order' ? docName(r, old) : r.name]), was: (id) => old[id] && (old[id].name || docName(old[id], old)), ...more });
  // Everyone can be picked for everything; those who already are a customer (or supplier) come first.
  const whom = (flag, first) => () => [...c.parties.filter((p) => p[flag]).map((p) => [p.id, p.name, first]), ...c.parties.filter((p) => !p[flag]).map((p) => [p.id, p.name, 'Others'])];
  const add = (t, title, list, key, extra) => can({ party: 'contacts', project: 'projects', category: 'money', item: 'inventory', asset: 'assets' }[t], 'edit', companyId) ? async (typed) => { const r = await dialog('New ' + title, list, { company_id: companyId, ...(typeof extra === 'function' ? extra() : extra), ...(typed ? { name: typed } : {}) }, { save: (x) => change('save', { table: t, row: x }) }); if (r) c[key].push(r); return r; } : undefined;
  const person = add('party', 'person or business', PARTY, 'parties', {});
  c.customer = (k = 'party_id', m) => pick(k, 'Customer', 'parties', { add: person, options: whom('is_customer', 'Customers'), ...m });
  c.supplier = (k = 'party_id', m) => pick(k, 'Supplier', 'parties', { add: person, options: whom('is_supplier', 'Suppliers'), ...m });
  c.anyone = (k = 'party_id', m) => pick(k, 'From / to', 'parties', { add: person, ...m });
  c.project = (m) => pick('project_id', 'Project', 'projects', { add: add('project', 'project', [{ k: 'name', label: 'Name', need: true }], 'projects', {}), ...m });
  const mayOrder = can('work', 'edit', companyId);
  c.order = (m) => pick('work_order_id', 'Work order', 'orders', { add: mayOrder ? async (typed) => { const r = await dialog('New work order', [{ k: 'title', label: 'What it is about', need: true, wide: true }, c.customer('party_id', { wide: true })], { company_id: companyId, title: typed || '', party_id: null }, { save: (x) => change('quickOrder', { company: companyId, title: x.title, party_id: x.party_id }) }); if (r) c.orders.push(r); return r; } : undefined, ...m });
  // The parts of the picked work order.
  const tasksOf = (r) => c.tasks.filter((t) => t.document_id === r.work_order_id);
  c.task = (m) => ({ k: 'task_id', label: 'Task', type: 'pick', after: 'work_order_id', when: (r) => !!r.work_order_id && (mayOrder || tasksOf(r).length > 0), options: (r) => tasksOf(r).filter((t) => !t.done || t.id === r.task_id).map((t) => [t.id, t.name]), was: (id) => old[id]?.name,
    add: mayOrder ? async (typed, r) => { const name = typed || (await dialog('New task', [{ k: 'name', label: 'Name, like Electrical', need: true, wide: true }], {}, { save: async (x) => ({ id: x.name }) }))?.id; if (!name) return null; const t = await change('addTask', { document: r.work_order_id, name }); if (!c.tasks.some((x) => x.id === t.id)) c.tasks.push(t); return t; } : undefined, ...m });
  c.account = (k = 'account_id', label = 'Account', m) => pick(k, label, 'accounts', m);
  c.category = (income, m) => ({ ...pick('category_id', 'Category', 'categories', { add: add('category', 'category', CATEGORY, 'categories', { income: income ? 1 : 0 }), ...m }), options: () => c.categories.filter((x) => income === undefined || !!x.income === !!income).map((x) => [x.id, x.name]) });
  // [owner] tells whose job it is: their vehicles come first, then ours; a new one becomes theirs.
  const distance = (await unitsOf(companyId)).distance;
  c.distance = distance;
  c.asset = (m = {}, owner = () => null) => pick('asset_id', 'Vehicle or asset', 'assets', { add: add('asset', 'vehicle or asset', ASSET.map((f) => (f.k === 'party_id' ? c.customer('party_id', { label: 'Belongs to', none: 'Us' }) : f)), 'assets', () => ({ category: 'vehicle', meter_unit: distance, party_id: owner() })),
    options: () => { const o = owner(), g = (a) => (!a.party_id ? 'Ours' : a.party_id === o || !o ? old[a.party_id]?.name || 'Customer' : 'Other customers'), rank = (a) => (a.party_id && a.party_id === o ? 0 : a.party_id ? (o ? 2 : 1) : 0.5); return [...c.assets].sort((a, b) => rank(a) - rank(b)).map((a) => [a.id, assetName(a), g(a)]); }, was: (id) => old[id]?.name, ...m });
  c.item = (m) => pick('item_id', 'Item', 'items', { options: () => c.items.map((i) => [i.id, [i.name, i.size, i.part_number].filter(Boolean).join(' · ')]), ...m });
  c.newItem = (row) => add('item', 'item', [{ k: 'name', label: 'Name', need: true, wide: true }, { k: 'part_number', label: 'Our part number' }, { k: 'size', label: 'Size' }, { k: 'unit', label: 'Unit (ea, ft, box …)' }, { k: 'category', label: 'Group' }, { k: 'cost_price', label: 'What it costs us', type: 'price' }, { k: 'markup_percent', label: 'Markup %', type: 'percent' }, { k: 'sell_price', label: 'Sell price (used without markup)', type: 'price' }], 'items', row);
  c.rate = (m) => pick('rate_id', 'Rate', 'rates', m);
  c.tax = (m) => pick('tax_rate_id', 'Sales tax', 'taxes', { none: 'No tax', ...m });
  return c;
}
const vehicleOf = (d, k) => k.assets.find((a) => a.id === d.asset_id);
/** What a meter counts, for labels: the unit always comes from the record. */
const READING = { mi: 'Miles', km: 'Kilometers', hr: 'Hours' };
const assetName = (a) => [a.name, a.name.includes(a.plate) ? '' : a.plate].filter(Boolean).join(' · ');
/** What a document is about, for whom, and its number last. */
const docName = (d, parties = {}) => { const about = d.title || (d.description || '').split('\n').find((x) => x.trim())?.trim().slice(0, 60) || ''; return [about, parties[d.party_id]?.name, about ? '' : day(d.date), d.number].filter(Boolean).join(' · '); };
/** The same in a list, with the number small behind it. */
const docCell = (d) => el('span', {}, d.title || (d.description || '').split('\n')[0] || '', el('span.small.dim', { textContent: (d.title || d.description ? '  ' : '') + d.number }));
const PARTY = [
  { k: 'name', label: 'Name', need: true, wide: true }, { k: 'contact', label: 'Contact person' }, { k: 'phone', label: 'Phone', type: 'tel' }, { k: 'email', label: 'Email', type: 'email' }, { k: 'website', label: 'Website' },
  { k: 'address', label: 'Address', type: 'area', wide: true }, { k: 'is_customer', label: 'Customer', type: 'bool' }, { k: 'is_supplier', label: 'Supplier', type: 'bool' }, { k: 'tax_exempt', label: 'Pays no sales tax', type: 'bool' }, { k: 'tax_rate_id', label: 'Sales tax', type: 'pick', none: 'The company’s usual', table: 'tax_rate' },
  { k: 'due_days', label: 'Days to pay (empty: as usual)', type: 'whole', empty: null }, { k: 'account_number', label: 'Our account number there' }, { k: 'notes', label: 'Notes', type: 'area', wide: true }, { k: 'archived', label: 'Archived', type: 'bool' },
];
const CATEGORY = [{ k: 'name', label: 'Name', need: true }, { k: 'income', label: 'Income (otherwise spending)', type: 'bool' }, { k: 'tax_line', label: 'Line on the tax return' }, { k: 'archived', label: 'Archived', type: 'bool' }];

/** The company something new belongs to: the one picked at the top, or asked for when all are shown. */
async function forCompany(area, level = 'edit') {
  const list = S.state.companies.filter((c) => can(area, level, c.id));
  if (S.company && can(area, level, S.company)) return S.company;
  if (list.length === 1) return list[0].id;
  if (!list.length) throw new Error("You don't have permission for this.");
  const row = { c: list[0].id };
  const ok = await dialog('For which company?', [{ k: 'c', label: 'Company', type: 'select', options: () => list.map((c) => [c.id, c.name]), wide: true }], row, { save: async () => true, label: 'Next' });
  return ok ? row.c : null;
}
const cur = (r) => company(r.company_id).currency;
const cash = (r, v) => money(v, cur(r));
const companyFilter = () => (S.company || S.state.companies.length < 2 ? [] : [{ name: 'Company', get: (r) => r.company_id, label: (r) => company(r.company_id).name }]);

// ---- Pages
const pages = {};

/** New versions: what they bring, and how the server gets them. A container can't replace itself. */
const notes = (r) => el('ul', {}, r.notes.map((n) => el('li', { textContent: n })));
const newer = (u, more) => card(`BookWatch ${u.newer[0].version} is available`, el('p', { textContent: `This server runs ${u.version}. In TrueNAS, open Apps, BookWatch, Edit and press Save; the YAML needs the line “pull_policy: always” under “image” for that. With Docker, run “docker compose pull” and “docker compose up -d”. Your books stay as they are. Then update the app on your phones.` }),
  u.newer.map((r) => [u.newer.length > 1 ? el('b', { textContent: 'Version ' + r.version }) : null, notes(r)]), more || null);
/** Doesn't hold up the page: GitHub may be slow or out of reach. */
function newsSlot() {
  const slot = el('div');
  if (S.state.admin && localStorage.getItem('later') !== today()) call('GET', '/updates').then((u) => { if (u.newer.length) slot.append(newer(u, el('div.tools', {}, btn('plain', 'Later', () => { localStorage.setItem('later', today()); slot.remove(); })))); }).catch(() => {});
  return slot;
}
pages.home = async () => {
  const out = [head(`Hello, ${S.state.name.split(' ')[0]}`), newsSlot()];
  const run = await desk('running');
  const parties = await names('party'), docs = await names('document');
  const quick = [];
  if (can('time', 'own') && !run.entry) quick.push(btn('go', 'Punch in', () => punchIn()));
  if (can('sales', 'edit')) quick.push(btn('', 'New invoice', () => go('#/invoice')), btn('', 'New quote', () => newDoc('quote')));
  if (can('work', 'edit')) quick.push(btn('', 'New work order', () => newDoc('work_order')));
  if (can('money', 'edit')) quick.push(btn('warm', 'Add expense', () => editTxn(null, 'expense')));
  if (can('purchasing', 'own')) quick.push(btn('warm', 'Add receipt', () => go('#/receipts')));
  if (can('assets', 'edit')) quick.push(btn('warm', 'Add fuel', addFuel));
  out.push(card('', run.entry ? el('p', {}, el('b', { textContent: 'Working since ' + clock(run.entry.start_at) }), ' ' + [docs[run.entry.work_order_id] ? docName(docs[run.entry.work_order_id], parties) : parties[run.entry.party_id]?.name, company(run.entry.company_id).name].filter(Boolean).join(' · ')) : null, el('div.tools', {}, quick)));
  if (can('time', 'own')) {
    const now = new Date(), week = new Date(now); week.setDate(now.getDate() - ((now.getDay() + 6) % 7));
    const until = new Date(now); until.setDate(now.getDate() + 1);
    const q = async (f) => (await desk('timesheet', { from: isoDay(f), to: isoDay(until) })).days.reduce((s, d) => [s[0] + d.unbilled + d.invoiced + d.paid, s[1] + d.cents], [0, 0]);
    const [a, b, c] = await Promise.all([q(now), q(week), q(new Date(now.getFullYear(), 0, 1))]);
    const seeMoney = can('sales');
    out.push(el('div.tiles', {}, [[a, 'Today'], [b, 'This week'], [c, 'This year']].map(([v, t]) => tile(hours(v[0]), t + (seeMoney && v[1] ? ' · ' + money(v[1]) : '')))));
  }
  const due = await desk('reminders'), few = 5;
  if (due.length) {
    const list = el('table'), draw = (all) => list.replaceChildren(...(all ? due : due.slice(0, few)).map((r) => el('tr.open', { onclick: () => openRow(r.table, r.id) }, el('td', {}, el('b', { textContent: r.title }), el('div.small.dim', { textContent: r.detail })), el('td.num', {}, r.overdue ? tag('late', 'Late') : '')))); draw(false);
    out.push(card('To do and coming up', list, due.length > few ? btn('plain', `Show all ${due.length}`, (e) => { draw(true); e.currentTarget.remove(); }) : null));
  }
  if (can('money')) out.push(...await statistics());
  if (can('work')) {
    const open = (await rows('document', { type: 'work_order' })).filter((d) => !['invoiced', 'cancelled'].includes(d.status));
    out.push(card('Open work orders', open.length ? el('table', {}, open.map((d) => el('tr.open', { onclick: () => go('#/doc/' + d.id) }, el('td', {}, docCell(d)), el('td', { textContent: parties[d.party_id]?.name || '' }), el('td.num', {}, tag(d.status, DOC.work_order.status[d.status]))))) : el('p.dim', { textContent: 'None. Start one with “New work order”.' })));
  }
  return out;
};
function openRow(t, id) {
  if (t === 'document') go('#/doc/' + id); else if (t === 'asset') go('#/asset/' + id); else if (t === 'receipt') go('#/receipts'); else if (t === 'item') go('#/items'); else if (t === 'project') go('#/project/' + id);
}

async function punchIn(order, task) {
  const c = order?.company_id || await forCompany('time', 'own'); if (!c) return;
  const k = await choices(c), row = { work_order_id: order?.id || null, task_id: task?.id || null, at: Date.now() };
  const none = !k.orders.length && !can('work', 'edit', c) ? el('p.dim', { textContent: `Time always goes on a work order, and ${company(c).name} has none open. Ask whoever is in charge to make one.` }) : null;
  const ok = await dialog('Punch in', [k.order({ wide: true, need: true, none: 'Pick a work order' }), k.task({ wide: true }), { k: 'at', label: 'Started at', type: 'moment' }], row, { label: 'Start', extra: () => [none], save: (r) => change('punchIn', { company: c, work_order_id: r.work_order_id, task_id: r.task_id, at: Math.min(r.at || Date.now(), Date.now()) }) });
  if (ok) render();
}

// ---- Time
const period = { kind: 'month', at: new Date() };
function span(p) {
  const d = p.at, y = d.getFullYear();
  if (p.kind === 'year') return [new Date(y, 0, 1), new Date(y + 1, 0, 1), String(y)];
  if (p.kind === 'month') return [new Date(y, d.getMonth(), 1), new Date(y, d.getMonth() + 1, 1), d.toLocaleDateString(undefined, { month: 'long', year: 'numeric' })];
  const f = new Date(y, d.getMonth(), d.getDate() - ((d.getDay() + 6) % 7)), t = new Date(f.getFullYear(), f.getMonth(), f.getDate() + 7), l = new Date(t); l.setDate(l.getDate() - 1);
  return [f, t, `${day(isoDay(f))} – ${day(isoDay(l))}`];
}
function stepper(p, kinds = ['week', 'month', 'year']) {
  const move = (n) => { const d = p.at; p.at = p.kind === 'year' ? new Date(d.getFullYear() + n, 0, 1) : p.kind === 'month' ? new Date(d.getFullYear(), d.getMonth() + n, 1) : new Date(d.getFullYear(), d.getMonth(), d.getDate() + 7 * n); render(); };
  return el('div.tools', {}, btn('plain', '‹', () => move(-1), { title: 'Earlier' }), el('b', { textContent: span(p)[2], style: 'align-self:center;min-width:150px;text-align:center' }), btn('plain', '›', () => move(1), { title: 'Later' }), kinds.map((k) => btn(p.kind === k ? 'go' : 'plain', k[0].toUpperCase() + k.slice(1), () => { p.kind = k; render(); })));
}
let dayPicked = null;
pages.time = async () => {
  const [from, to] = span(period), sheet = await desk('timesheet', { from: isoDay(from), to: isoDay(to) });
  const parties = await names('party'), docs = await names('document'), people = await names('member'), jobs = await names('task');
  const seeMoney = can('sales'), out = [];
  const bill = { label: 'Invoice', cls: 'go', run: (some) => {
    const list = some.filter((e) => !e.row.invoice_id && e.row.end_at), cs = new Set(list.map((e) => e.row.company_id));
    if (!list.length) throw new Error('This time has been invoiced already.');
    if (cs.size > 1) throw new Error('Pick time of one company at a time.');
    const customers = new Set(list.map((e) => e.row.party_id));
    if (customers.size > 1) throw new Error('Pick time of one customer at a time.');
    go(`#/invoice?company=${[...cs][0]}&party=${[...customers][0] || ''}&entries=${list.map((e) => e.row.id).join(',')}`);
  } };
  out.push(head('Time', can('time', 'own') ? btn('go', '+ Add time', () => editTime()) : null), stepper(period));
  const secs = (d) => d.unbilled + d.invoiced + d.paid;
  out.push(el('div.tiles', {}, tile(hours(sheet.days.reduce((s, d) => s + secs(d), 0)), 'Worked'), seeMoney ? [tile(money(sheet.days.reduce((s, d) => s + d.cents, 0)), 'Worth'), tile(hours(sheet.days.reduce((s, d) => s + d.unbilled, 0)), 'Not invoiced yet')] : null));
  const year = period.kind === 'year', KINDS = ['unbilled', 'invoiced', 'paid'];
  if (dayPicked && (dayPicked < isoDay(from) || dayPicked >= isoDay(to))) dayPicked = null;
  {
    // Under the hours: how much of them is not invoiced, invoiced and paid.
    const cell = (cls, name, t, label, onclick) => el('div' + cls, { role: 'button', tabIndex: 0, 'aria-label': `${label}: ${hours(secs(t))}`, onclick, onkeydown: (e) => { if (e.key === 'Enter') onclick(); } }, el('b', { textContent: name }), secs(t) ? hours(secs(t)) : '', el('span.split', {}, KINDS.filter((k) => t[k]).map((k) => el('i', { style: `flex-grow:${t[k]};background:var(--${k})` }))));
    const none = { unbilled: 0, invoiced: 0, paid: 0 }, by = Object.fromEntries(sheet.days.map((d) => [d.date, d]));
    /** Every day from [a] to before [b], under its weekday. */
    const grid = (a, b, small) => {
      const cells = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'].map((n) => el('div.name', { textContent: small ? n[0] : n, title: n }));
      for (let i = 0; i < (a.getDay() + 6) % 7; i++) cells.push(el('div.name'));
      for (let d = new Date(a); d < b; d.setDate(d.getDate() + 1)) {
        const iso = isoDay(d), t = by[iso] || none, c = cell((iso === today() ? '.today' : '') + (iso === dayPicked ? '.on' : '') + (secs(t) ? '.worked' : ''), d.getDate(), t, day(iso), () => { dayPicked = dayPicked === iso ? null : iso; render(); });
        if (small) { c.childNodes[1].remove(); if (secs(t)) c.title = `${day(iso)}: ${hours(secs(t))}`; }
        cells.push(c);
      }
      return el('div.cal', {}, cells);
    };
    const y = from.getFullYear(), months = !year ? null : [...Array(12).keys()].map((m) => {
      const a = new Date(y, m, 1), b = new Date(y, m + 1, 1), sum = sheet.days.filter((d) => d.date >= isoDay(a) && d.date < isoDay(b)).reduce((s, d) => s + secs(d), 0);
      return el('div', {}, el('h3', {}, el('button', { type: 'button', title: 'Open this month', textContent: a.toLocaleDateString(undefined, { month: 'long' }), onclick: () => { period.kind = 'month'; period.at = a; render(); } }), el('span', { textContent: sum ? hours(sum) : '' })), grid(a, b, true));
    });
    out.push(card('', year ? el('div.year12', {}, months) : grid(from, to), seeMoney ? el('div.legend', { style: 'margin-top:8px' }, [['--unbilled', 'Not invoiced'], ['--invoiced', 'Invoiced'], ['--paid', 'Paid']].map(([c, t]) => el('span', {}, el('i', { style: `background:var(${c})` }), t))) : null));
  }
  const data = sheet.entries.filter((e) => !dayPicked || isoDay(new Date(e.row.start_at)) === dayPicked).map((e) => ({ ...e, ...{ company_id: e.row.company_id } }));
  const label = { unbilled: 'Not invoiced', invoiced: 'Invoiced', paid: 'Paid' };
  if (dayPicked) out.push(el('div.tools', {}, el('b', { textContent: day(dayPicked), style: 'align-self:center' }), btn('plain', 'Show the whole ' + period.kind, () => { dayPicked = null; render(); })));
  out.push(table('time', data, [
    { name: 'Date', date: true, first: 'desc', get: (e) => isoDay(new Date(e.row.start_at)), show: (e) => day(isoDay(new Date(e.row.start_at))) },
    { name: 'Time', get: (e) => e.row.start_at, show: (e) => `${clock(e.row.start_at)} – ${e.row.end_at ? clock(e.row.end_at) : 'now'}` },
    { name: 'Customer', get: (e) => parties[e.row.party_id]?.name || e.row.mirror_company || '' },
    { name: 'Work order', get: (e) => { const d = docs[e.row.work_order_id]; return d ? docName(d) : ''; }, show: (e) => { const d = docs[e.row.work_order_id]; return d ? docCell(d) : ''; } },
    data.some((e) => e.row.task_id) ? { name: 'Task', get: (e) => jobs[e.row.task_id]?.name || '' } : null,
    { name: 'Note', get: (e) => e.row.note },
    can('time') ? { name: 'Who', get: (e) => people[e.row.member_id]?.name || '' } : null,
    { name: 'Hours', num: true, get: (e) => e.seconds, show: (e) => hours(e.seconds) },
    seeMoney ? { name: 'Amount', num: true, get: (e) => e.cents || 0, show: (e) => (e.cents ? cash(e, e.cents) : '') } : null,
    seeMoney ? { name: 'Status', get: (e) => label[e.status] || e.status || '' } : null,
  ].filter(Boolean), {
    open: (e) => editTime(e.row), actions: seeMoney && can('sales', 'edit') ? [bill] : [], remove: can('time', 'own') ? 'time_entry' : null,
    filters: [...companyFilter(), { name: 'Customer', get: (e) => e.row.party_id, label: (e) => parties[e.row.party_id]?.name || '?' }, { name: 'Work order', get: (e) => e.row.work_order_id, label: (e) => (docs[e.row.work_order_id] ? docName(docs[e.row.work_order_id]) : '?') }, { name: 'Task', get: (e) => jobs[e.row.task_id]?.name, label: (e) => jobs[e.row.task_id]?.name || '?' },
      { name: 'Who', get: (e) => e.row.member_id, label: (e) => people[e.row.member_id]?.name || '?' }, ...(seeMoney ? [{ name: 'Status', get: (e) => e.status, label: (e) => label[e.status] || e.status, short: true }] : [])],
  }));
  return out;
};
/** What a company measures in, and what the units are called. An older linked server only knows miles and gallons. */
const UNIT = { mi: 'Miles', km: 'Kilometers', gal: 'Gallons', L: 'Liters' };
const unitsOf = async (c) => ((await names('company'))[c]?.units === 'metric' ? { distance: 'km', fuel: 'L' } : { distance: 'mi', fuel: 'gal' });
async function editTime(row) {
  const c = row?.company_id || await forCompany('time', 'own'); if (!c) return;
  const k = await choices(c), r = row ? { ...row } : { company_id: c, start_at: new Date(new Date().setHours(8, 0, 0, 0)).getTime(), end_at: new Date(new Date().setHours(16, 0, 0, 0)).getTime(), billable: 1, note: '', break_minutes: 0, mileage_unit: (await unitsOf(c)).distance };
  if (row?.invoice_id) { go('#/doc/' + row.invoice_id); return; }
  const ok = await dialog(row ? 'Time' : 'Add time', [
    { k: 'start_at', label: 'Start', type: 'moment', need: true }, { k: 'end_at', label: 'End', type: 'moment', need: !row || !!row.end_at }, { k: 'break_minutes', label: 'Break, minutes', type: 'whole' },
    // The customer and project come from the work order. Only time from before that was a must can lack one.
    k.order({ need: !row || !!row.work_order_id, none: 'Pick a work order' }), k.task(), row && !row.work_order_id ? k.customer('party_id', { when: (x) => !x.work_order_id }) : null, row && !row.work_order_id ? k.project({ when: (x) => !x.work_order_id }) : null, can('time', 'edit', c) ? { k: 'member_id', label: 'Who', type: 'pick', options: () => k.members.map((m) => [m.id, m.name]), none: 'Me' } : null,
    { k: 'mileage_tenths', label: `${UNIT[r.mileage_unit] || UNIT.mi} driven`, type: 'tenths' }, can('sales', 'view', c) ? { k: 'billable', label: 'To be billed', type: 'bool' } : null, { k: 'note', label: 'What was done', type: 'area', wide: true },
  ], r, {
    save: (x) => change('save', { table: 'time_entry', row: x }),
    remove: row ? () => change('delete', { table: 'time_entry', id: row.id }) : null, extra: () => (row && !row.end_at ? [runningNow(row)] : []),
  });
  if (ok) render();
}
/** What the timer has done so far, in the details of the running time. */
function runningNow(row) {
  const box = el('p');
  desk('running').then(({ entry, pauses }) => {
    if (entry?.id !== row.id) return;
    const off = pauses.reduce((s, p) => s + ((p.end_at || Date.now()) - p.start_at), 0) / 1000;
    box.append(el('b', { textContent: `Worked ${hours(Math.max(0, (Date.now() - entry.start_at) / 1000 - off))}` }), pauses.length ? ` · on a break for ${hours(off)}: ` + pauses.map((p) => `${clock(p.start_at)} – ${p.end_at ? clock(p.end_at) : 'now'}`).join(', ') : '');
  }).catch(() => {});
  return box;
}

// ---- Quotes, work orders, invoices, and the same for purchasing
async function docList(type, group, base) {
  const parties = await names('party'), projects = await names('project'), cars = await names('asset'), data = await rows('document', { type }), t = DOC[type], buying = group === BUYING;
  const prices = can('sales') || can('purchasing');
  const list = [...group.filter((g) => can(DOC[g].area)).map((g) => [`#/${base}/${g}`, DOC[g].many])];
  return [head(buying ? 'Purchasing' : 'Quotes, work orders and invoices', can(t.area, 'edit') ? btn('go', '+ ' + t.one, () => (type === 'invoice' ? go('#/invoice') : newDoc(type))) : null), tabs(list, `#/${base}/${type}`),
    table(type, data, [
      { name: 'Title', get: (d) => d.title || d.their_number || d.description }, { name: buying ? 'Supplier' : 'Customer', get: (d) => parties[d.party_id]?.name || '' }, { name: 'Date', date: true, first: 'desc', get: (d) => d.date, show: (d) => day(d.date) }, { name: 'Number', get: (d) => d.number, show: (d) => el('span.dim', { textContent: d.number }) },
      data.some((d) => d.asset_id) ? { name: 'Vehicle', get: (d) => cars[d.asset_id]?.name || '' } : null, data.some((d) => d.po_number) ? { name: 'PO number', get: (d) => d.po_number || '' } : null,
      type === 'invoice' || type === 'bill' ? { name: 'Due', get: (d) => d.due_on || '', show: (d) => el('span' + (d.due_on < today() && !['paid', 'cancelled'].includes(d.status) ? '.bad' : ''), { textContent: day(d.due_on) }) } : null,
      { name: 'Status', get: (d) => t.status[d.status] || d.status, show: (d) => tag(d.status, t.status[d.status]) }, prices ? { name: 'Total', num: true, get: (d) => d.total_cents, show: (d) => cash(d, d.total_cents) } : null,
    ].filter(Boolean), { open: (d) => go('#/doc/' + d.id), total: prices ? (l) => money(l.reduce((s, d) => s + d.total_cents, 0)) : undefined, remove: can(t.area, 'edit') ? 'document' : null, filters: [...companyFilter(), { name: 'Status', get: (d) => d.status, label: (d) => t.status[d.status] || d.status, short: true }, { name: buying ? 'Supplier' : 'Customer', get: (d) => d.party_id, label: (d) => parties[d.party_id]?.name || '?' }, { name: 'Project', get: (d) => d.project_id, label: (d) => projects[d.project_id]?.name || '?' }, { name: 'Vehicle', get: (d) => d.asset_id, label: (d) => cars[d.asset_id]?.name || '?' }] })];
}
pages.work = (type) => docList(DOC[type] ? type : ['work_order', 'invoice', 'quote'].find((t) => can(DOC[t].area)) || 'work_order', SALES, 'work');
pages.buy = (type) => docList(DOC[type] ? type : 'purchase_order', BUYING, 'buy');

let draft = null;
async function newDoc(type, more = {}) {
  const c = more.company || await forCompany(DOC[type].area); if (!c) return;
  draft = { ...(await desk('newDocument', { company: c, type, ...more })), fresh: true }; go('#/doc/new');
}

/** The lines of a document, editable in place. */
async function lineTable(d, lines, k, onchange, edit, timeLines = {}, tasks = []) {
  const buying = BUYING.includes(d.type), prices = buying ? can('purchasing', 'view', d.company_id) : can('sales', 'view', d.company_id);
  // A work order gets a table for each of its tasks and one for the rest; an invoice made from it shows them in one table.
  const apart = d.type === 'work_order' && tasks.length > 0, known = new Set(tasks.map((t) => t.id)), taskOf = (l) => (known.has(l.task_id) ? l.task_id : null), bodies = new Map();
  const foot = el('div.tiles', { style: 'margin:12px 0 0' });
  const dated = lines.some((l) => l.date);
  const sums = () => { const t = totals(lines, d.tax_percent || 0, d.discount_cents || 0); foot.replaceChildren(...(prices ? [tile(cash(d, t.subtotal), 'Subtotal'), t.discount ? tile('−' + cash(d, t.discount), 'Discount') : null, tile(cash(d, t.tax), d.tax_percent ? `Tax ${decimal(d.tax_percent, 3)}%` : 'Tax'), tile(cash(d, t.total), 'Total')].filter(Boolean) : [])); onchange(t); };
  // What the picked tax applies to decides whether a new line is taxed.
  const rule = (kind) => { const t = k.taxes.find((x) => x.id === d.tax_rate_id); return t && (kind === 'labor' ? t.tax_labor : t.tax_materials) ? 1 : 0; };
  const add = (l) => { lines.push({ id: uuid(), company_id: d.company_id, kind: 'other', qty: 1000, unit: '', unit_price: 0, unit_cost: 0, markup_percent: 0, taxable: rule(l.kind), description: '', ...l }); draw(); };
  // Part number, purchase order, vehicle and its meter, under each line that has them or under all when asked for.
  const DETAILS = ['part_number', 'po_number', 'asset_id', 'meter'];
  let details = localStorage.getItem('lineDetails') === '1';
  const sub = (l) => {
    if (!details && !DETAILS.some((x) => l[x])) return null;
    const cells = 7 + (dated ? 1 : 0) + (apart ? 1 : 0), box = el('div.subs');
    const fill = () => {
      const a = vehicleOf(l, k), unit = l.meter ? l.meter_unit : a ? a.meter_unit : '';
      box.replaceChildren(...(edit ? [field({ k: 'part_number', label: 'Part number' }, l), field({ k: 'po_number', label: 'PO number' }, l),
        field(k.asset({ label: 'Vehicle or asset', none: vehicleOf(d, k) ? `Same: ${vehicleOf(d, k).name}` : '—' }, () => d.party_id), l, () => { const x = vehicleOf(l, k); l.meter_unit = x?.meter_unit || k.distance; l.meter = null; fill(); }),
        READING[unit] ? field({ k: 'meter', label: `${READING[unit]} on it`, type: 'tenths', empty: null }, l) : null].filter(Boolean)
        : [el('span.small.dim', { textContent: lineAbout(l, a) })]));
    };
    fill();
    return el('tr.sub', {}, el('td', { colSpan: cells }, box));
  };
  const draw = () => { bodies.forEach((body, task) => fill(body, apart ? lines.filter((l) => taskOf(l) === task) : lines)); sums(); };
  function fill(body, shown) {
    let last = null;
    body.replaceChildren(...shown.flatMap((l) => {
      const task = apart ? null : taskOf(l), first = task !== last; last = task;
      const under = sub(l);
      const total = el('td.num', { textContent: prices ? cash(d, amount(l)) : '' });
      const cell = (f) => (edit && !(timeLines[l.id] && f.k === 'qty') ? el('td.edit', {}, field({ ...f, bare: true }, l, () => { total.textContent = cash(d, amount(l)); sums(); })) : el(f.type ? 'td.num' : 'td', { textContent: f.type ? decimal(l[f.k] || 0, { qty: 3, price: 4, percent: 3 }[f.type]) : l[f.k] }));
      return [first ? el('tr.group', {}, el('td', { colSpan: 9 }, el('b', { textContent: tasks.find((t) => t.id === task)?.name || 'Other' }), prices ? ` · ${cash(d, shown.filter((x) => taskOf(x) === task).reduce((s, x) => s + amount(x), 0))}` : '')) : null, el(under ? 'tr.has-sub' : 'tr', {}, dated ? el('td.small.dim', { textContent: day(l.date) }) : null, cell({ k: 'description', label: 'Description' }), cell({ k: 'qty', label: 'Quantity', type: 'qty' }), cell({ k: 'unit', label: 'Unit' }),
        prices ? [cell({ k: 'unit_price', label: 'Price each', type: 'price' }), buying ? null : cell({ k: 'markup_percent', label: 'Markup %', type: 'percent' }), el('td', {}, el('input', { type: 'checkbox', checked: !!l.taxable, disabled: !edit, 'aria-label': 'Taxed', onchange: (e) => { l.taxable = e.target.checked ? 1 : 0; sums(); } })), total] : null,
        apart ? el('td.edit', {}, edit ? field({ k: 'task_id', label: 'Task', type: 'select', options: () => [['', 'None'], ...tasks.map((t) => [t.id, t.name])], bare: true }, l, () => { unsaved = true; draw(); }) : null) : null,
        edit ? el('td', {}, el('button.plain', { type: 'button', textContent: '✕', title: 'Remove line', onclick: () => { lines.splice(lines.indexOf(l), 1); unsaved = true; draw(); } })) : null), under];
    }).filter(Boolean));
    if (!shown.length) body.append(el('tr', {}, el('td.dim', { colSpan: 10, textContent: apart ? 'Nothing here yet.' : 'No lines yet.' })));
  }
  /** The table of one task, or of everything without one, with the buttons that add to it. */
  const part = (task = null) => {
  const body = el('tbody'), into = task ? { task_id: task } : {}; bodies.set(task, body);
  const item = el('select', { 'aria-label': 'Add an item', style: 'width:auto', onchange: () => {
    const i = k.items.find((x) => x.id === item.value); item.value = ''; if (!i) return;
    const sell = i.markup_percent ? i.cost_price : i.sell_price;
    add({ kind: 'item', item_id: i.id, description: [i.name, i.size].filter(Boolean).join(', '), unit: i.unit, unit_price: buying ? i.cost_price : sell, markup_percent: buying ? 0 : i.markup_percent, unit_cost: i.cost_price, part_number: i.part_number, taxable: i.taxable ? rule('item') : 0, ...into });
  } }, el('option', { value: '', textContent: '+ Item from inventory' }), k.items.map((i) => el('option', { value: i.id, textContent: [i.name, i.size, i.part_number].filter(Boolean).join(' · ') })));
  return [el('div.scroll', {}, el('table', {}, el('thead', {}, el('tr', {}, [...(dated ? ['Date'] : []), 'Description', 'Quantity', 'Unit', ...(prices ? ['Price each', ...(buying ? [] : ['Markup %']), 'Taxed', 'Amount'] : []), ...(apart ? ['Task'] : []), ...(edit ? [''] : [])].map((h) => el('th', { textContent: h })))), body)), edit ? el('div.tools', { style: 'margin-top:10px' }, btn('', '+ Line', () => add(into)), buying ? null : btn('', '+ Labor', () => add({ kind: 'labor', description: 'Labor', unit: 'hr', ...into })), k.items.length ? item : null, btn('plain', details ? 'Hide PO, vehicle and part number' : 'PO, vehicle and part number per line', (e) => { details = !details; localStorage.setItem('lineDetails', details ? '1' : ''); e.currentTarget.textContent = details ? 'Hide PO, vehicle and part number' : 'PO, vehicle and part number per line'; draw(); })) : null];
  };
  const box = apart ? null : card('Lines', part(), foot);
  if (box) draw();
  return { box, part, foot, sums, draw };
}
/** The small print of a line: its part number, purchase order, vehicle and meter. */
const lineAbout = (l, a) => [l.part_number && `Part ${l.part_number}`, l.po_number && `PO ${l.po_number}`, a && a.name, l.meter ? `${decimal(l.meter, 1)} ${l.meter_unit}` : ''].filter(Boolean).join(' · ');
/** Another vehicle was picked for the whole document: its owner is the customer, and its meter decides what is counted. */
async function vehiclePicked(d, lines, k) {
  const a = vehicleOf(d, k);
  d.meter = null; d.meter_unit = a?.meter_unit || k.distance;
  if (a?.party_id && !d.party_id && !BUYING.includes(d.type)) { d.party_id = a.party_id; await follow(d, lines, 'party_id'); }
}
const docFields = (d, k) => {
  const a = vehicleOf(d, k), unit = d.meter ? d.meter_unit : a ? a.meter_unit : '';
  const buying = BUYING.includes(d.type), s = Object.entries(DOC[d.type].status).filter(([v]) => !(d.type === 'invoice' || d.type === 'bill') || !['partial', 'paid'].includes(v) || v === d.status);
  return [
    { k: 'title', label: 'Title (empty: from the lines)' }, buying ? k.supplier() : k.customer(), k.asset({ label: 'Vehicle or asset' }, () => (buying ? null : d.party_id)), READING[unit] ? { k: 'meter', label: `${READING[unit]} on it`, type: 'tenths', empty: null } : null,
    { k: 'number', label: 'Number', need: true }, d.type === 'purchase_order' ? null : { k: 'po_number', label: buying ? 'PO number' : 'Customer’s PO number' }, { k: 'status', label: 'Status', type: 'select', options: () => s }, { k: 'date', label: 'Date', type: 'date' },
    d.type === 'invoice' || d.type === 'bill' ? { k: 'due_on', label: 'Due', type: 'date' } : null, d.type === 'work_order' ? { k: 'scheduled_on', label: 'Planned for', type: 'date' } : null,
    d.type === 'work_order' ? { k: 'assigned_to', label: 'Assigned to', type: 'pick', options: () => k.members.map((m) => [m.id, m.name]) } : null, k.project(), d.type === 'work_order' && can('sales', 'view', d.company_id) ? k.rate({ label: 'Hourly rate', none: 'The customer’s usual' }) : null,
    buying ? { k: 'their_number', label: 'Their number' } : { k: 'site_address', label: 'Where the work is' }, (buying ? can('purchasing') : can('sales')) ? k.tax() : null, (buying ? can('purchasing') : can('sales')) ? { k: 'discount_cents', label: 'Discount', type: 'money' } : null,
    { k: 'description', label: d.type === 'work_order' ? 'What has to be done' : 'Description', type: 'area', wide: true }, { k: 'notes', label: buying || d.type === 'work_order' ? 'Notes' : 'Notes for ourselves', type: 'area', wide: true }, d.type === 'quote' || d.type === 'invoice' ? { k: 'terms', label: 'Printed at the bottom', type: 'area', wide: true } : null,
  ];
};
/** Another tax or customer was picked: the server says what that does to the tax and to each line. Tells whether anything changed. */
async function follow(d, lines, key) {
  if (key !== 'tax_rate_id' && key !== 'party_id') return false;
  const r = await desk('retax', { document: d, lines, usual: key === 'party_id' && !BUYING.includes(d.type) });
  d.tax_rate_id = r.tax_rate_id; d.tax_percent = r.tax_percent;
  if (key === 'party_id') d.due_on = r.due_on;
  lines.forEach((l) => { l.taxable = r.taxable[l.id]; });
  return true;
}
pages.doc = async (id) => {
  const fresh = id === 'new';
  if (fresh && !draft) { go('#/work'); return []; }
  const full = fresh ? draft : await desk('document', { id }), d = { ...full.document }, lines = full.lines.map((l) => ({ ...l })), t = DOC[d.type], c = d.company_id;
  const k = await choices(c), edit = can(t.area, 'edit', c), parties = await names('party'), people = await names('member');
  const save = async () => { const r = await change('saveDocument', { document: d, lines }); unsaved = false; draft = null; say('Saved.', true); go('#/doc/' + r.id); };
  const tasks = full.tasks || [], lt = await lineTable(d, lines, k, () => {}, edit, {}, tasks), order = d.type === 'work_order' && !fresh;
  const editTask = async (t) => {
    if (unsaved) throw new Error('Save your changes first.');
    const list = [{ k: 'name', label: 'Name, like Electrical', need: true, wide: true }, can('sales', 'view', c) ? k.rate({ label: 'Hourly rate', none: 'The work order’s' }) : null, t.id ? { k: 'done', label: 'Finished: not offered for new time', type: 'bool' } : null, { k: 'notes', label: 'Notes', type: 'area', wide: true }];
    const ok = await dialog(t.id ? 'Task' : 'New task', list, { ...t }, { save: (x) => change('save', { table: 'task', row: x }), remove: t.id ? () => change('delete', { table: 'task', id: t.id }) : null, extra: () => (t.id ? [el('p.dim.small', { textContent: 'Deleting a task keeps its time, lines and purchases on the work order.' })] : []) });
    if (ok) render();
  };
  const form = el('div'), fill = () => form.replaceChildren(fields(docFields(d, k), d, async (key) => { unsaved = true; try { if (key === 'asset_id') { await vehiclePicked(d, lines, k); fill(); lt.draw(); } else if (await follow(d, lines, key)) { fill(); lt.draw(); } else lt.sums(); } catch (e) { say(e.message); } }));
  fill();
  if (!edit) form.querySelectorAll('input,select,textarea,button').forEach((x) => { x.disabled = true; });
  const convert = (type) => async () => {
    if (unsaved) throw new Error('Save your changes first.');
    if (type === 'invoice' && d.type === 'work_order') { go(`#/invoice?company=${c}&party=${d.party_id || ''}&orders=${d.id}`); return; }
    draft = { ...(await desk('convert', { id: d.id, type })), fresh: true }; go('#/doc/new');
  };
  const out = [head(`${fresh ? 'New ' + t.one.toLowerCase() : t.one} ${d.number}`, fresh ? null : tag(d.status, t.status[d.status]),
    edit ? btn('go', 'Save', save) : null, fresh || BUYING.includes(d.type) && d.type !== 'purchase_order' ? null : btn('', 'Print or PDF', () => print(d, lines, parties[d.party_id], tasks)),
    fresh ? null : full.next.filter((n) => can(DOC[n.type].area, 'edit', c)).map((n) => btn('warm', '→ ' + n.label, convert(n.type))),
    !fresh && d.type === 'work_order' && can('time', 'own', c) ? btn('go', 'Punch in', () => punchIn(d)) : null, order && edit ? btn('', '+ Task', () => editTask({ company_id: c, document_id: d.id, name: '', notes: '', rate_id: null, position: tasks.length ? Math.max(...tasks.map((x) => x.position)) + 1 : 0 })) : null,
    edit && !fresh ? btn('danger', 'Delete', async () => { if (!confirm(`Delete ${d.number}?`)) return; await change('delete', { table: 'document', id: d.id }); unsaved = false; go(BUYING.includes(d.type) ? '#/buy/' + d.type : '#/work/' + d.type); }) : null)];
  if (full.duplicate) out.push(el('p.bad', { textContent: 'Another document has this number too.' }));
  out.push(card('', form)); if (lt.box) out.push(lt.box);
  lt.box?.addEventListener('input', () => { unsaved = true; });
  if (fresh) return out;
  if (d.type === 'invoice' || d.type === 'bill') {
    const left = d.total_cents - full.paid;
    out.push(card('Payments', el('div.tiles', {}, tile(cash(d, full.paid), 'Paid'), tile(cash(d, left), left < 0 ? 'Paid too much' : 'Still open')), el('table', {}, full.payments.map((p) => el('tr.open', { onclick: () => editTxn(p) }, el('td', { textContent: day(p.date) }), el('td', { textContent: [p.method, p.check_number && '#' + p.check_number, p.memo].filter(Boolean).join(' · ') }), el('td.num', { textContent: cash(d, p.amount_cents) })))), can('money', 'edit', c) ? btn('go', '+ Payment', () => payment(d, k)) : null));
  }
  if (d.type === 'work_order') {
    const sums = Object.fromEntries((full.taskSums || []).map((s) => [s.task_id, s])), under = (x) => (tasks.some((t) => t.id === x.task_id) ? x.task_id : null), prices = can('sales', 'view', c);
    const time = (l) => (l.length ? el('table', {}, l.map((e) => el('tr.open', { onclick: () => editTime(e) }, el('td', { textContent: day(isoDay(new Date(e.start_at))) }), el('td', { textContent: `${clock(e.start_at)} – ${e.end_at ? clock(e.end_at) : 'now'}` }), el('td', { textContent: people[e.member_id]?.name || '' }), el('td', { textContent: e.note }), el('td', { textContent: e.invoice_id ? 'Invoiced' : '' })))) : null);
    const bought = (l) => (l.length ? el('table', {}, l.map((x) => el('tr.open', { onclick: () => editTxn(x) }, el('td', { textContent: day(x.date) }), el('td', { textContent: parties[x.party_id]?.name || '' }), el('td', { textContent: x.memo }), el('td', { textContent: x.billable ? 'Charged on' : '' }), el('td.num', { textContent: cash(d, x.amount_cents) })))) : null);
    const buy = (task) => (can('money', 'edit', c) ? btn('warm', '+ Purchase', () => editTxn({ company_id: c, work_order_id: d.id, task_id: task, project_id: d.project_id, billable: 1 }, 'expense')) : null);
    if (tasks.length) {
      // Each task with everything that is in it, then what is in none.
      [...tasks, null].forEach((t) => {
        const id = t?.id || null, s = sums[id], mine = { time: full.time.filter((e) => under(e) === id), bought: full.expenses.filter((x) => under(x) === id) };
        if (!t && !mine.time.length && !mine.bought.length && !lines.some((l) => under(l) === null)) return;
        const box = card('', el('div.head', { style: 'margin-bottom:8px' }, el('h2', { style: 'flex:1;margin:0' }, t ? t.name : 'Not in a task', t?.done ? [' ', tag('done', 'Finished')] : null), s ? el('b', { textContent: [s.seconds ? hours(s.seconds) : '', prices ? cash(d, s.total) : ''].filter(Boolean).join(' · ') }) : null,
          t && edit ? btn('plain', 'Edit task', () => editTask(t)) : null, t && !t.done && can('time', 'own', c) ? btn('go', 'Punch in', () => punchIn(d, t)) : null),
        t?.notes ? el('p.dim', { style: 'white-space:pre-line', textContent: t.notes }) : null, el('h3', { textContent: 'Materials and charges' }), lt.part(id),
        mine.time.length ? el('h3', { textContent: `Time · ${hours(s?.seconds || 0)}${prices && s?.labor ? ' · ' + cash(d, s.labor) : ''}` }) : null, time(mine.time), can('money', 'view', c) ? [el('h3', { textContent: 'Purchases' }), bought(mine.bought), buy(id)] : null);
        box.addEventListener('input', () => { unsaved = true; }); out.push(box);
      });
      lt.draw(); if (prices) out.push(card('Materials and charges together', lt.foot));
    } else {
      out.push(card(`Time · ${hours(sums[null]?.seconds || 0)}`, time(full.time)));
      if (can('money', 'view', c)) out.push(card('Purchases for this job', bought(full.expenses), buy(null)));
    }
    if (can('sales', 'view', c) && full.unbilled) out.push(el('p', {}, 'Ready to invoice: ', el('b', { textContent: cash(d, full.unbilled) }), ' before tax'));
  }
  if (full.made.length) out.push(card('Made from this', el('table', {}, full.made.map((m) => el('tr.open', { onclick: () => go('#/doc/' + m.id) }, el('td', { textContent: `${DOC[m.type].one} ${m.number}` }), el('td', { textContent: day(m.date) }), el('td', {}, tag(m.status, DOC[m.type].status[m.status])))))));
  out.push(await files('document', d, edit));
  return out;
};
/** The lines with the name of their task and what it comes to above each group. */
function inTasks(lines, tasks) {
  const id = (l) => (tasks.some((t) => t.id === l.task_id) ? l.task_id : null), groups = [null, ...tasks.map((t) => t.id)].map((t) => [t, lines.filter((l) => id(l) === t)]).filter(([, l]) => l.length);
  if (!groups.some(([t]) => t)) return lines;
  return groups.flatMap(([t, l]) => [{ heading: tasks.find((x) => x.id === t)?.name || 'Other', cents: l.reduce((s, x) => s + amount(x), 0) }, ...l]);
}
async function payment(d, k) {
  const t = await desk('newPayment', { id: d.id });
  const ok = await dialog(`Payment for ${d.number}`, [{ k: 'date', label: 'Date', type: 'date', need: true }, { k: 'amount_cents', label: 'Amount', type: 'money', need: true }, k.account('account_id', d.type === 'bill' ? 'Paid from' : 'Into account'), { k: 'method', label: 'How', type: 'pick', options: () => ['Check', 'Cash', 'Card', 'Bank transfer', 'Other'].map((x) => [x, x]) }, { k: 'check_number', label: 'Check number' }, { k: 'memo', label: 'Memo', wide: true }], t, { save: (x) => change('savePayment', { id: d.id, txn: x }) });
  if (ok) render();
}

async function print(d, lines, party, tasks = []) {
  const cars = await names('asset'), car = cars[d.asset_id];
  const own = (await names('company'))[d.company_id] || {}, t = totals(lines, d.tax_percent, d.discount_cents), priced = lines.some((l) => l.unit_price) && d.type !== 'work_order' || d.type === 'invoice';
  let paid = 0;
  if (d.type === 'invoice') paid = (await desk('document', { id: d.id })).paid;
  const logo = own.logo_id && (await rows('attachment', { owner_id: own.id }, true)).find((a) => a.id === own.logo_id);
  const dated = lines.some((l) => l.date);
  const line = (a, b) => el('tr', {}, el('td', { textContent: a }), el('td.num', { textContent: b }));
  const paper = el('div.paper', {},
    el('header', {}, el('div', {}, logo ? preview(logo) : null, el('b', { textContent: own.name }), el('pre', { textContent: [own.address, own.phone, own.email].filter(Boolean).join('\n') })), el('div', { style: 'text-align:right' }, el('h1', { textContent: DOC[d.type].one }), el('div', { textContent: d.number }), el('div', { textContent: day(d.date) }), d.due_on ? el('div', { textContent: 'Due ' + day(d.due_on) }) : null)),
    el('div', { style: 'display:flex;gap:60px;margin-bottom:20px' }, el('div', {}, el('b', { textContent: party?.name || '' }), el('pre', { textContent: [party?.contact, party?.address].filter(Boolean).join('\n') })), d.site_address ? el('div', {}, el('b', { textContent: 'Job' }), el('pre', { textContent: d.site_address })) : null),
    d.po_number || car ? el('p', { textContent: [d.po_number && `PO ${d.po_number}`, car && [car.name, [car.year, car.make, car.model].filter(Boolean).join(' '), car.plate, car.serial && `VIN/serial ${car.serial}`].filter((x, i, l) => x && l.indexOf(x) === i).join(', '), d.meter ? `${decimal(d.meter, 1)} ${d.meter_unit}` : ''].filter(Boolean).join(' · ') }) : null,
    d.title ? el('h3', { textContent: d.title }) : null, d.description ? el('pre', { textContent: d.description }) : null,
    el('table', {}, el('thead', {}, el('tr', {}, [...(dated ? ['Date'] : []), 'Description', 'Quantity', ...(priced ? ['Price', 'Amount'] : [])].map((h) => el(['Date', 'Description'].includes(h) ? 'th' : 'th.num', { textContent: h })))), el('tbody', {}, inTasks(lines, tasks).map((l) => { if (l.heading) return el('tr', {}, el('td', { colSpan: (dated ? 3 : 2) + (priced ? 1 : 0) }, el('b', { textContent: l.heading })), priced ? el('td.num', {}, el('b', { textContent: cash(d, l.cents) })) : null); const each = l.markup_percent ? Math.round(l.unit_price * (1 + l.markup_percent / 100000)) : l.unit_price; return el('tr', {}, dated ? el('td', { textContent: day(l.date) }) : null, el('td', {}, l.description, lineAbout(l, cars[l.asset_id]) ? el('div.small.dim', { textContent: lineAbout(l, cars[l.asset_id]) }) : null), el('td.num', { textContent: `${decimal(l.qty, 3)} ${l.unit}` }), priced ? [el('td.num', { textContent: (cur(d) || '$') + decimal(each, 4, 2) }), el('td.num', { textContent: cash(d, amount(l)) })] : null); }))),
    priced ? el('div.totals', {}, el('table', {}, line('Subtotal', cash(d, t.subtotal)), t.discount ? line('Discount', '−' + cash(d, t.discount)) : null, d.tax_percent ? line(`Tax ${decimal(d.tax_percent, 3)}%`, cash(d, t.tax)) : null, line('Total', cash(d, t.total)), paid ? [line('Paid', '−' + cash(d, paid)), line('Balance due', cash(d, t.total - paid))] : null)) : null,
    d.terms ? el('pre', { style: 'margin-top:26px', textContent: d.terms }) : null);
  document.body.append(paper);
  if (logo) await new Promise((r) => { setTimeout(r, 600); });
  const title = document.title; document.title = `${d.number} ${party?.name || ''}`.trim();
  window.print(); document.title = title; paper.remove();
}

/** Everything about making an invoice on one page: what goes on it at the top, the invoice itself below. */
pages.invoice = async (_, q) => {
  const c = q.get('company') || await forCompany('sales'); if (!c) { go('#/work/invoice'); return []; }
  const k = await choices(c), src = await desk('invoiceSources', { company: c });
  const list = (n) => (q.get(n) || '').split(',').filter(Boolean);
  const pick = { party_id: q.get('party') || null, orders: new Set(list('orders')), entries: new Set(list('entries')), style: 'PerDay', markup: (await names('company'))[c]?.default_markup_percent || 0 };
  const box = el('div'), choose = el('div'), close = { on: 1 };
  let data = null, d = null, lines = [];
  const touched = new Set(['number', 'date', 'due_on', 'notes', 'terms', 'discount_cents']);
  const redraw = async () => {
    const loose = src.time.filter((e) => (e.party_id || null) === pick.party_id), orders = src.orders.filter((o) => (o.document.party_id || null) === pick.party_id);
    // Picked entries can belong to a work order when they were selected on the time page.
    const entries = pick.orders.size && !pick.entries.size ? null : [...pick.entries];
    choose.replaceChildren(...[
      orders.length ? card('Work orders', orders.map(({ document: o, value }) => el('label', { style: 'display:block;padding:5px 0' }, el('input', { type: 'checkbox', checked: pick.orders.has(o.id), onchange: (e) => { if (e.target.checked) pick.orders.add(o.id); else pick.orders.delete(o.id); redraw(); } }), docCell(o), ' ', el('b', { textContent: money(value, company(c).currency) }), ' ', tag(o.status, DOC.work_order.status[o.status])))) : null,
      loose.length ? card('Time without a work order', el('div', {}, btn('plain', pick.entries.size ? 'None' : 'All', () => { const on = !pick.entries.size; pick.entries = new Set(on ? loose.map((e) => e.id) : []); redraw(); })), loose.map((e) => el('label', { style: 'display:block;padding:5px 0' }, el('input', { type: 'checkbox', checked: pick.entries.has(e.id), onchange: (x) => { if (x.target.checked) pick.entries.add(e.id); else pick.entries.delete(e.id); redraw(); } }), `${day(isoDay(new Date(e.start_at)))}, ${clock(e.start_at)} – ${clock(e.end_at)} ${e.note}`))) : null,
    ].filter(Boolean));
    const kept = d;
    data = await desk('draftInvoice', { company: c, party_id: pick.party_id, orders: [...pick.orders], entries: entries && await withOrders(entries), style: pick.style, markup: pick.markup });
    d = { ...data.document }; lines = data.lines;
    if (kept) for (const key of touched) d[key] = kept[key];
    unsaved = lines.length > 0;
    const lt = await lineTable(d, lines, k, () => {}, true, data.timeLines, data.tasks || []);
    const form = el('div'), fillForm = () => form.replaceChildren(fields(docFields(d, k).filter((x) => x && !['party_id', 'status'].includes(x.k)), d, async (key) => { touched.add(key); if (key === 'asset_id') { touched.add('meter').add('meter_unit'); d.party_id = pick.party_id; } try { if (key === 'asset_id') { await vehiclePicked(d, lines, k); fillForm(); lt.draw(); if (d.party_id !== pick.party_id) { pick.party_id = d.party_id; drawOpt(); redraw(); } } else if (await follow(d, lines, key)) lt.draw(); else lt.sums(); } catch (e) { say(e.message); } }));
    fillForm();
    box.replaceChildren(lt.box, card('Invoice', form, pick.orders.size ? field({ k: 'on', label: 'Close work orders that have nothing left to invoice', type: 'bool' }, close) : null));
  };
  // Time of picked work orders comes along even when single entries were picked as well.
  const withOrders = async (ids) => (pick.orders.size ? [...new Set([...ids, ...(await rows('time_entry', null, true)).filter((e) => pick.orders.has(e.work_order_id) && !e.invoice_id && e.billable && e.end_at).map((e) => e.id)])] : ids);
  const optBox = el('div'), drawOpt = () => optBox.replaceChildren(fields([k.customer('party_id', { wide: false }), { k: 'style', label: 'Hours', type: 'select', options: () => [['PerDay', 'One line per day'], ['PerEntry', 'One line per entry'], ['Total', 'One line in total']] }, { k: 'markup', label: 'Markup on purchases, %', type: 'percent' }], pick, (key) => { if (key === 'party_id') { pick.orders.clear(); pick.entries.clear(); d = null; } redraw(); }));
  drawOpt();
  await redraw();
  const save = async (status) => {
    if (!d.party_id && !pick.party_id) throw new Error('Pick a customer.');
    if (!lines.length) throw new Error('There is nothing on this invoice yet.');
    d.party_id = pick.party_id; d.status = status;
    const r = await change('commitInvoice', { document: d, lines, timeLines: data.timeLines, orders: [...pick.orders], close: !!close.on });
    unsaved = false; say(`Invoice ${r.number} saved.`, true); go('#/doc/' + r.id);
  };
  return [head('New invoice', btn('go', 'Save invoice', () => save('sent')), btn('plain', 'Save as draft', () => save('draft'))), card('', optBox), choose, box];
};

// ---- Money
const signed = (t) => (t.type === 'income' ? t.amount_cents : -t.amount_cents);
pages.money = async (tab = 'txns') => {
  const accounts = await rows('money_account'), byId = await names('money_account'), parties = await names('party'), cats = await names('category'), bal = await desk('balances');
  const top = [head('Money', can('money', 'edit') ? [btn('go', '+ Income', () => editTxn(null, 'income')), btn('warm', '+ Expense', () => editTxn(null, 'expense')), btn('', 'Transfer', () => editTxn(null, 'transfer'))] : null), tabs([['#/money/txns', 'Transactions'], ['#/money/accounts', 'Accounts'], ['#/money/categories', 'Categories']], '#/money/' + tab)];
  const live = accounts.filter((a) => !a.archived);
  if (tab === 'accounts') {
    const list = [{ k: 'name', label: 'Name', need: true }, { k: 'kind', label: 'Kind', type: 'select', options: () => [['bank', 'Bank account'], ['card', 'Credit card'], ['cash', 'Cash'], ['loan', 'Loan']] }, { k: 'last_four', label: 'Last 4 digits' }, { k: 'opening_cents', label: 'Balance at the start (minus if owed)', type: 'money' }, { k: 'opening_on', label: 'As of', type: 'date' }, { k: 'notes', label: 'Notes', type: 'area', wide: true }, { k: 'archived', label: 'Closed', type: 'bool' }];
    const add = async () => { const c = await forCompany('money'); if (c && await editRow('money_account', 'Account', list, { company_id: c, kind: 'bank' })) render(); };
    return [...top, table('accounts', accounts, [{ name: 'Account', first: 'asc', get: (a) => a.name + (a.last_four ? ` ··${a.last_four}` : '') + (a.archived ? ' (closed)' : '') }, { name: 'Kind', get: (a) => ({ bank: 'Bank account', card: 'Credit card', cash: 'Cash', loan: 'Loan' }[a.kind] || a.kind) }, { name: 'Company', get: (a) => company(a.company_id).name }, { name: 'Balance', num: true, get: (a) => bal[a.id] || 0, show: (a) => cash(a, bal[a.id] || 0) }], { open: can('money', 'edit') ? async (a) => { if (await editRow('money_account', 'Account', list, a)) render(); } : null, remove: can('money', 'edit') ? 'money_account' : null, filters: [...companyFilter(), { name: 'Kind', get: (a) => a.kind, label: (a) => ({ bank: 'Bank account', card: 'Credit card', cash: 'Cash', loan: 'Loan' }[a.kind] || a.kind), short: true }, { name: 'Closed', get: (a) => (a.archived ? 'Closed' : 'In use'), short: true }], total: (l) => money(l.reduce((s, a) => s + (bal[a.id] || 0), 0)), tools: can('money', 'edit') ? [btn('go', '+ Account', add)] : [] })];
  }
  if (tab === 'categories') {
    const add = async () => { const c = await forCompany('money'); if (c && await editRow('category', 'Category', CATEGORY, { company_id: c, income: 0 })) render(); };
    return [...top, table('categories', await rows('category'), [{ name: 'Category', first: 'asc', get: (x) => x.name + (x.archived ? ' (archived)' : '') }, { name: 'Kind', get: (x) => (x.income ? 'Income' : 'Spending') }, { name: 'Tax return line', get: (x) => x.tax_line }, { name: 'Company', get: (x) => company(x.company_id).name }], { open: can('money', 'edit') ? async (x) => { if (await editRow('category', 'Category', CATEGORY, x)) render(); } : null, remove: can('money', 'edit') ? 'category' : null, filters: [...companyFilter(), { name: 'Kind', get: (x) => (x.income ? 'Income' : 'Spending'), short: true }, { name: 'Archived', get: (x) => (x.archived ? 'Archived' : 'In use'), short: true }], tools: can('money', 'edit') ? [btn('go', '+ Category', add)] : [] })];
  }
  return [...top, el('div.tiles', {}, live.map((a) => tile(cash(a, bal[a.id] || 0), a.name))), table('txns', await rows('txn'), [
    { name: 'Date', date: true, first: 'desc', get: (t) => t.date, show: (t) => day(t.date) }, { name: 'From / to', get: (t) => (t.type === 'transfer' ? `${byId[t.account_id]?.name || '?'} → ${byId[t.to_account_id]?.name || '?'}` : parties[t.party_id]?.name || '') }, { name: 'Memo', get: (t) => t.memo }, { name: 'Category', get: (t) => (t.type === 'transfer' ? 'Transfer' : cats[t.category_id]?.name || '') }, { name: 'Account', get: (t) => byId[t.account_id]?.name || '' },
    { name: 'Amount', num: true, get: signed, show: (t) => (t.type === 'transfer' ? cash(t, t.amount_cents) : (signed(t) > 0 ? '+' : '') + cash(t, signed(t))) },
  ], { open: (t) => editTxn(t), remove: can('money', 'edit') ? 'txn' : null, total: (l) => money(l.filter((t) => t.type !== 'transfer').reduce((s, t) => s + signed(t), 0)), filters: [...companyFilter(), { name: 'Kind', get: (t) => ({ income: 'Income', expense: 'Expense', transfer: 'Transfer' }[t.type]), short: true }, { name: 'From / to', get: (t) => t.party_id, label: (t) => parties[t.party_id]?.name || '?' }, { name: 'Account', get: (t) => [t.account_id, t.to_account_id], label: (t, x) => byId[x]?.name || '?' }, { name: 'Category', get: (t) => t.category_id, label: (t) => cats[t.category_id]?.name || '?' }] })];
};
async function editTxn(row, type) {
  const c = row?.company_id || await forCompany('money'); if (!c) return;
  const saved = !!row?.id, full = saved ? await desk('txn', { id: row.id }) : { txn: { company_id: c, type, date: today(), amount_cents: 0, ...row }, splits: [] };
  const t = full.txn, k = await choices(c), splits = full.splits, own = (await names('company'))[c];
  if (!saved && !t.account_id) t.account_id = own?.money_account_id || (k.accounts.length === 1 ? k.accounts[0].id : null);
  const kind = t.type, pics = saved ? await files('txn', t, can('money', 'edit', c)) : null;
  const splitBox = el('div');
  const drawSplits = () => splitBox.replaceChildren(...[splits.length ? el('h3', { textContent: 'Split' }) : null, ...splits.map((s, i) => el('div.grid', { style: 'margin-bottom:8px' }, field({ k: 'description', label: 'What' }, s), field(k.category(kind === 'income'), s), field({ k: 'amount_cents', label: 'Amount', type: 'money' }, s, () => sum()), field(k.item(), s), field({ k: 'part_number', label: 'Part number' }, s), field({ k: 'po_number', label: 'PO number' }, s), field(k.asset({ add: undefined }), s), field(k.project({ add: undefined }), s), el('div', { style: 'align-self:end' }, btn('plain', 'Remove', () => { splits.splice(i, 1); drawSplits(); })))), splits.length ? el('p.dim', { id: 'splitsum' }) : null, btn('plain', splits.length ? '+ Split' : 'Split over categories', () => { const left = t.amount_cents - splits.reduce((s, x) => s + x.amount_cents, 0); splits.push({ id: uuid(), description: '', category_id: null, qty: 1000, amount_cents: left, part_number: '', po_number: '' }); drawSplits(); })].filter(Boolean)) || sum();
  const sum = () => { const p = $('#splitsum', splitBox); if (p) { const left = t.amount_cents - splits.reduce((s, x) => s + x.amount_cents, 0); p.textContent = left ? `${money(left)} left to split` : 'Adds up.'; } };
  if (kind !== 'transfer') drawSplits();
  const list = kind === 'transfer' ? [{ k: 'date', label: 'Date', type: 'date', need: true }, { k: 'amount_cents', label: 'Amount', type: 'money', need: true }, k.account('account_id', 'From', { need: true }), k.account('to_account_id', 'To', { need: true }), { k: 'memo', label: 'Memo', wide: true }] : [
    { k: 'date', label: 'Date', type: 'date', need: true }, { k: 'amount_cents', label: 'Amount', type: 'money', need: true }, k.anyone('party_id', { label: kind === 'income' ? 'From' : 'Paid to' }), k.category(kind === 'income'), k.account('account_id', kind === 'income' ? 'Into account' : 'Paid from'), { k: 'tax_cents', label: 'Sales tax in it', type: 'money' },
    k.project(), kind === 'expense' ? k.order() : null, kind === 'expense' ? k.task() : null, k.asset(), { k: 'po_number', label: 'PO number' }, { k: 'their_number', label: kind === 'income' ? 'Their number' : 'Number on their invoice' }, kind === 'expense' ? { k: 'billable', label: 'Charge on to the customer', type: 'bool' } : null, { k: 'method', label: 'How', type: 'pick', options: () => ['Check', 'Cash', 'Card', 'Bank transfer', 'Other'].map((x) => [x, x]) }, { k: 'check_number', label: 'Check number' }, { k: 'memo', label: 'Memo', wide: true }];
  const ok = await dialog({ income: 'Income', expense: 'Expense', transfer: 'Transfer' }[kind], list, t, { save: (x) => change('saveTxn', { txn: x, splits }), remove: saved ? () => change('delete', { table: 'txn', id: t.id }) : null, extra: (r, key) => { if (key === 'amount_cents') sum(); return [kind === 'transfer' ? null : splitBox, pics]; } });
  if (ok) render();
}

// ---- Receipts, invoices and checks to approve
const PAPER = { receipt: 'Receipt', invoice: 'Invoice', check: 'Check' };
const WAY = { income: 'Money in', expense: 'Money out' };
pages.receipts = async (id) => {
  const list = (await rows('receipt')).filter((r) => r.status === 'review').sort((a, b) => a.created_at - b.created_at), out = [];
  if (id) {
    const r = { ...(list.find((x) => x.id === id) || (await rows('receipt', null, true)).find((x) => x.id === id)) }; if (!r.id) { go('#/receipts'); return []; }
    const c = r.company_id, k = await choices(c), pics = await rows('attachment', { owner_id: id }, true), edit = can('purchasing', 'edit', c) && can('money', 'edit', c), money_ = (v) => cash(r, v);
    const parties = await names('party'), open = (await rows('document', null, true)).filter((d) => d.company_id === c && ['invoice', 'bill'].includes(d.type) && ['sent', 'partial', 'open'].includes(d.status));
    const next = () => { const o = list.filter((x) => x.id !== id); go(o.length ? '#/receipts/' + o[0].id : '#/receipts'); };
    const title = el('h1'), way = el('div.seg'), form = el('div'), what = el('div.card'), foot = el('p');
    // What was left out of the stored text has its usual value.
    const read = (x) => JSON.parse(x.lines || '[]').map((l) => ({ qty: 1000, partNumber: '', poNumber: '', ...l }));
    let items = read(r), details = items.some((l) => l.poNumber || l.assetId || l.projectId);
    const store = () => { r.lines = JSON.stringify(items); unsaved = true; sums(); };
    const take = (x) => { Object.assign(r, x); items = read(r); unsaved = true; draw(); };
    const sums = () => {
      const listed = items.reduce((s, l) => s + l.amountCents, 0), rest = r.total_cents - listed, tax = rest === r.tax_cents;
      foot.replaceChildren(...(items.length ? [`Listed ${money_(listed)}`, rest ? ` + ${tax ? 'sales tax' : 'everything else, with tax'} ${money_(rest)}` : '', ' = ', el('b', { textContent: `total ${money_(r.total_cents)}` })] : []));
      foot.className = rest < 0 !== r.total_cents < 0 && rest ? 'bad' : '';
    };
    function draw() {
      const income = r.direction === 'income';
      title.textContent = `${PAPER[r.kind] || 'Receipt'}${r.vendor_name || parties[r.party_id] ? `: ${parties[r.party_id]?.name || r.vendor_name}` : ''}`;
      way.replaceChildren(...['income', 'expense'].map((d) => el(`button.${d === 'income' ? 'in' : 'out'}${r.direction === d ? '.on' : ''}`, { type: 'button', textContent: `${d === 'income' ? '↓' : '↑'} ${WAY[d]}`, onclick: async () => { if (r.direction === d) return; try { take(await desk('turn', { receipt: r, direction: d })); } catch (e) { say(e.message); } } })));
      const fits = () => open.filter((d) => d.type === (income ? 'invoice' : 'bill') && (!r.party_id || d.party_id === r.party_id || d.id === r.document_id));
      const who = (income ? k.customer : k.supplier)('party_id', { label: income ? 'Who paid' : 'Who was paid', none: r.vendor_name ? `New: ${r.vendor_name}` : '—' });
      form.replaceChildren(fields([who, r.party_id ? null : { k: 'vendor_name', label: 'Name on it' }, { k: 'date', label: 'Date', type: 'date' }, { k: 'total_cents', label: r.total_cents < 0 ? 'Total (minus: we got it back)' : 'Total', type: 'money' },
        r.kind === 'check' ? { k: 'check_number', label: 'Check number' } : { k: 'tax_cents', label: 'Sales tax in it', type: 'money' }, k.account('account_id', income ? 'Into account' : 'Paid from'),
        { k: 'document_id', label: income ? 'Pays our invoice' : 'Pays their invoice', type: 'pick', none: 'None', options: () => fits().map((d) => [d.id, `${docName(d, parties)} · ${money_(d.total_cents)}`]), was: (x) => { const d = open.find((o) => o.id === x); return d && docName(d, parties); } },
        r.document_id ? null : k.category(income), { k: 'memo', label: 'Title', wide: true }, { k: 'po_number', label: 'PO number' }, { k: 'their_number', label: 'Their number' }, k.project(), income ? null : k.order(), income ? null : k.task(), k.asset()], r, (key) => { unsaved = true; if (['party_id', 'document_id', 'asset_id'].includes(key)) draw(); else sums(); }));
      what.hidden = !!r.document_id; drawItems();
    }
    function drawItems() {
      const extra = (l) => el('tr.sub', {}, el('td', { colSpan: 6 }, el('div.subs', {}, field({ k: 'poNumber', label: 'PO number' }, l, store), field({ ...k.asset({ none: vehicleOf(r, k) ? `Same: ${vehicleOf(r, k).name}` : '—' }), k: 'assetId', add: undefined }, l, store), field({ ...k.project({ none: '—' }), k: 'projectId', add: undefined }, l, store), field({ ...k.category(r.direction === 'income', { none: 'Same' }), k: 'categoryId', add: undefined }, l, store))));
      what.replaceChildren(el('h2', { textContent: r.direction === 'income' ? 'What it was for' : 'What was bought' }), items.length ? el('p.small.dim', { textContent: 'An item picked here changes the stock' + (r.direction === 'income' ? '.' : ', and its price here is remembered.') }) : '',
        items.length ? el('div.scroll', {}, el('table', {}, el('thead', {}, el('tr', {}, ['Description', 'Part number', 'Quantity', 'Each', 'Amount', 'Inventory item', ''].map((h) => el(['Each', 'Amount'].includes(h) ? 'th.num' : 'th', { textContent: h })))), el('tbody', {}, items.flatMap((l, i) => {
          const each = el('td.num'), show = () => { each.textContent = l.qty ? money_(Math.round((l.amountCents * 1000) / l.qty)) : ''; }; show();
          const cell = (f) => el('td.edit', {}, field({ ...f, bare: true }, l, () => { show(); store(); }));
          return [el(details ? 'tr.has-sub' : 'tr', {}, cell({ k: 'description', label: 'Description' }), cell({ k: 'partNumber', label: 'Part number' }), cell({ k: 'qty', label: 'Quantity', type: 'qty' }), each, cell({ k: 'amountCents', label: 'Amount', type: 'money' }),
            cell({ ...k.item({ none: 'Not stocked' }), k: 'itemId', add: k.newItem(() => ({ name: l.description, part_number: l.partNumber, unit: 'ea', taxable: 1, track_stock: 1, cost_price: l.qty ? Math.round((l.amountCents * 100000) / l.qty) : 0 })) }),
            el('td', {}, el('button.plain', { type: 'button', textContent: '✕', title: 'Remove line', onclick: () => { items.splice(i, 1); store(); drawItems(); } }))), details ? extra(l) : null].filter(Boolean);
        })))) : '',
        foot, el('div.tools', { style: 'margin:10px 0 0' }, btn('', '+ Line', () => { items.push({ description: '', amountCents: Math.max(0, r.total_cents - r.tax_cents - items.reduce((s, l) => s + l.amountCents, 0)), qty: 1000, partNumber: '', poNumber: '' }); store(); drawItems(); }),
          items.length ? btn('plain', details ? 'Hide PO and vehicle' : 'PO, vehicle and category per line', () => { details = !details; drawItems(); }) : null,
          items.length ? btn('plain', 'Title from these', () => { r.memo = summary(items); unsaved = true; draw(); }) : null));
      sums();
    }
    draw(); unsaved = false;
    if (!edit) [way, form, what].forEach((b) => b.querySelectorAll('input,select,textarea,button').forEach((x) => { x.disabled = true; }));
    return [el('div.head', {}, title, edit ? [btn('go', 'Approve', async () => { await change('approve', { receipt: r }); unsaved = false; say('Added to the books.', true); next(); }), btn('plain', 'Save for later', async () => { await change('save', { table: 'receipt', row: r }); unsaved = false; say('Saved.', true); next(); })] : null, can('purchasing', 'own', c) ? btn('danger', 'Delete', async () => { if (confirm('Delete this and its picture?')) { await change('delete', { table: 'receipt', id }); unsaved = false; next(); } }) : null),
      el('div.receipt', {}, el('div.card', {}, pics.length ? pics.map((a) => preview(a, true)) : el('p.dim', { textContent: 'No picture.' })), el('div', {}, el('div.card', {}, el('h2', { textContent: 'Check what was read' }), r.direction ? null : el('p.bad', { textContent: `This check doesn't say clearly whether we got it or wrote it. Pick one:` }), way, form),
        el('details.card', {}, el('summary', { textContent: 'The text on it' }), el('pre.small', { style: 'white-space:pre-wrap', textContent: r.raw_text }), edit && r.raw_text ? btn('plain', 'Read it again', async () => { if (confirm('Read it again? What you changed here is replaced.')) take(await desk('readAgain', { receipt: r })); }) : null))), what];
  }
  const parties = await names('party');
  const send = async (picked) => {
    const c = await forCompany('purchasing', 'own'); if (!c) return;
    for (const f of picked) { say(`Reading ${f.name}…`, true); try { await call('PUT', `/companies/${c}/inbox?name=${encodeURIComponent(f.name)}`, undefined, f); } catch (e) { say(`${f.name}: ${e.message}`); } }
    forget(); await desk('refresh'); render();
  };
  out.push(head('Receipts and checks to approve'));
  if (can('purchasing', 'own')) out.push(el('div.card', {}, el('div', { id: 'drop', ondragover: (e) => { e.preventDefault(); e.currentTarget.classList.add('over'); }, ondragleave: (e) => e.currentTarget.classList.remove('over'), ondrop: (e) => { e.preventDefault(); send(e.dataTransfer.files); } }, el('p', { textContent: 'Drop pictures or PDFs of receipts, invoices or checks here, or pick them:' }), el('input', { type: 'file', multiple: true, accept: 'image/*,application/pdf', style: 'width:auto', 'aria-label': 'Pick receipts', onchange: (e) => send(e.target.files) })), el('p.small.dim', { style: 'margin-top:10px', textContent: 'Files put into the server’s inbox folder show up here by themselves.' })));
  const who = (r) => parties[r.party_id]?.name || r.vendor_name || '?', about = (r) => r.memo || summary(JSON.parse(r.lines || '[]')), sign = (r) => (r.direction === 'income' ? 1 : -1) * r.total_cents;
  out.push(table('receipts', list, [{ name: 'Title', get: about }, { name: 'From / to', get: who }, { name: 'Date', date: true, first: 'desc', get: (r) => r.date || '', show: (r) => (r.date ? day(r.date) : 'No date read') }, { name: 'Kind', get: (r) => PAPER[r.kind] || 'Receipt' }, { name: 'In or out', get: (r) => WAY[r.direction] || '', show: (r) => WAY[r.direction] || el('span.bad', { textContent: 'In or out?' }) }, { name: 'Total', num: true, get: sign, show: (r) => (r.direction ? (sign(r) > 0 ? '+' : '') + cash(r, sign(r)) : cash(r, r.total_cents)) }], {
    open: (r) => go('#/receipts/' + r.id), remove: can('purchasing', 'own') ? 'receipt' : null, filters: [...companyFilter(), { name: 'From / to', get: who }, { name: 'Kind', get: (r) => r.kind || 'receipt', label: (r) => PAPER[r.kind] || 'Receipt', short: true }, { name: 'In or out', get: (r) => r.direction || '?', label: (r) => WAY[r.direction] || 'Not clear', short: true }, { name: 'Source', get: (r) => r.source, label: (r) => ({ phone: 'Phone', inbox: 'Inbox folder', web: 'Web page' }[r.source] || r.source), short: true }] }));
  return out;
};
/** A short title from what was bought, like the one the server makes; only for older receipts and the button. */
function summary(items) {
  const names_ = items.filter((l) => l.amountCents >= 0 && l.description).sort((a, b) => b.amountCents - a.amountCents).map((l) => l.description.split(' ').slice(0, 5).join(' '));
  return names_.length > 3 ? `${names_.slice(0, 2).join(', ')} and ${names_.length - 2} more` : names_.length > 1 ? `${names_.slice(0, -1).join(', ')} and ${names_.at(-1)}` : names_[0] || '';
}

// ---- People: customers, suppliers, or both
async function shareContacts(list) {
  const f = await desk('vcard', { ids: list.map((p) => p.id) }), blob = new Blob([f.text], { type: 'text/vcard' });
  // Phones and tablets offer their share menu; a computer saves the file.
  const file = new File([blob], f.name, { type: 'text/vcard' });
  if (matchMedia('(pointer:coarse)').matches && navigator.canShare?.({ files: [file] })) { try { await navigator.share({ files: [file] }); return; } catch (e) { if (e.name === 'AbortError') return; } }
  const a = el('a', { href: URL.createObjectURL(blob), download: f.name }); a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 10000);
}
const KIND = { customer: 'Customer', supplier: 'Supplier', none: 'Neither yet' };
const kindsOf = (p) => [p.is_customer && 'customer', p.is_supplier && 'supplier'].filter(Boolean);
async function editPerson(p) {
  const k = await choices(p.company_id);
  return editRow('party', 'Person or business', [...PARTY, can('sales', 'view', p.company_id) ? k.rate({ label: 'Hourly rate', none: 'The company’s usual' }) : null, can('money', 'view', p.company_id) ? k.category(false, { label: 'Usual category when we buy there' }) : null], p);
}
pages.people = async () => {
  const list = await rows('party'), edit = can('contacts', 'edit');
  const add = async () => { const c = await forCompany('contacts'); if (!c) return; const r = await editPerson({ company_id: c }); if (r) go('#/contact/' + r.id); };
  return [head('People', edit ? btn('go', '+ Person or business', add) : null),
    table('people', list, [{ name: 'Name', first: 'asc', get: (p) => p.name + (p.archived ? ' (archived)' : '') }, { name: 'Kind', get: (p) => kindsOf(p).map((x) => KIND[x]).join(', '), show: (p) => el('span', {}, kindsOf(p).map((x) => el('span.tag', { textContent: KIND[x], style: 'margin-right:4px' }))) }, { name: 'Contact', get: (p) => p.contact }, { name: 'Phone', get: (p) => p.phone }, { name: 'Email', get: (p) => p.email }, { name: 'Address', get: (p) => p.address }], {
      open: (p) => go('#/contact/' + p.id), actions: [{ label: 'Share as contact file', run: shareContacts }], remove: edit ? 'party' : null,
      filters: [...companyFilter(), { name: 'Customer or supplier', get: (p) => { const x = kindsOf(p); return x.length ? x : ['none']; }, label: (p, x) => KIND[x], short: true }, { name: 'Archived', get: (p) => (p.archived ? 'Archived' : 'In use'), short: true }] })];
};
pages.customers = () => { views_('customer'); return pages.people(); };
pages.suppliers = () => { views_('supplier'); return pages.people(); };
const views_ = (kind) => preset('people', 'Customer or supplier', kind);
pages.contact = async (id) => {
  const p = (await names('party'))[id]; if (!p) { go('#/people'); return []; }
  const c = p.company_id, edit = can('contacts', 'edit', c), mine = (t) => rows(t, { party_id: id }, true).catch(() => []);
  const [docs, cars, projects, txns] = await Promise.all([mine('document'), mine('asset'), mine('project'), mine('txn')]);
  const line = (h, ...cells) => el('tr.open', { onclick: () => go(h) }, cells.map((x) => (x instanceof Node ? el('td', {}, x) : el('td', { textContent: x }))));
  const known = [[p.contact], [p.phone, 'tel:'], [p.email, 'mailto:'], [p.address]].filter(([t]) => t);
  return [head(p.name, kindsOf(p).map((x) => tag('', KIND[x])), btn('', 'Share contact', () => shareContacts([p])), edit ? btn('', 'Edit', async () => { const r = await editPerson(p); if (r === true) go('#/people'); else if (r) render(); }) : null),
    known.length || p.notes ? card('', known.map(([t, link]) => el('p', { style: 'white-space:pre-line' }, link ? el('a', { href: link + t, textContent: t }) : t)), p.notes ? el('p.dim', { style: 'white-space:pre-line', textContent: p.notes }) : null) : null,
    can('assets', 'view', c) ? card('Vehicles and assets', cars.length ? el('table', {}, cars.map((a) => line('#/asset/' + a.id, el('b', { textContent: a.name }), [a.year, a.make, a.model].filter(Boolean).join(' '), a.plate))) : el('p.dim', { textContent: 'None yet.' }), can('assets', 'edit', c) ? btn('plain', '+ Vehicle or asset', () => newAsset({ company_id: c, party_id: id })) : null) : null,
    docs.length ? table('contact-docs', docs, [{ name: 'Title', get: (d) => d.title || d.their_number }, { name: 'Kind', get: (d) => DOC[d.type].one }, { name: 'Date', date: true, first: 'desc', get: (d) => d.date, show: (d) => day(d.date) }, { name: 'Number', get: (d) => d.number }, { name: 'Status', get: (d) => DOC[d.type].status[d.status], show: (d) => tag(d.status, DOC[d.type].status[d.status]) }, { name: 'Total', num: true, get: (d) => d.total_cents, show: (d) => cash(d, d.total_cents) }], { title: 'Quotes, orders, invoices', open: (d) => go('#/doc/' + d.id), filters: [{ name: 'Kind', get: (d) => d.type, label: (d) => DOC[d.type].one, short: true }, { name: 'Status', get: (d) => DOC[d.type].status[d.status], short: true }] }) : null,
    projects.length ? card('Projects', el('table', {}, projects.map((x) => line('#/project/' + x.id, x.name, x.status === 'closed' ? 'Finished' : 'Active')))) : null,
    txns.length ? card('Money', el('table', {}, txns.sort((a, b) => b.date.localeCompare(a.date)).slice(0, 50).map((t) => el('tr.open', { onclick: () => editTxn(t) }, el('td', { textContent: day(t.date) }), el('td', { textContent: t.memo }), el('td.num', { textContent: cash(t, signed(t)) }))))) : null,
    await files('party', p, edit)];
};

pages.items = async () => {
  const sold = {}, pts = await names('party');
  (await rows('item_vendor').catch(() => [])).forEach((v) => { (sold[v.item_id] ||= []).push(v.party_id); });
  const items = await rows('item'), stock = await desk('stock'), edit = can('inventory', 'edit'), sell = (i) => (i.markup_percent ? Math.round(i.cost_price * (1 + i.markup_percent / 100000)) : i.sell_price);
  const list = [{ k: 'name', label: 'Name', need: true, wide: true }, { k: 'description', label: 'Description', type: 'area', wide: true }, { k: 'part_number', label: 'Our part number' }, { k: 'barcode', label: 'Barcode' }, { k: 'size', label: 'Size' }, { k: 'weight', label: 'Weight' }, { k: 'unit', label: 'Unit (ea, ft, box …)' }, { k: 'category', label: 'Group' }, { k: 'location', label: 'Where it is kept' },
    { k: 'cost_price', label: 'What it costs us', type: 'price' }, { k: 'markup_percent', label: 'Markup %', type: 'percent' }, { k: 'sell_price', label: 'Sell price (used without markup)', type: 'price' }, { k: 'taxable', label: 'Taxed', type: 'bool' }, { k: 'track_stock', label: 'Keep count of stock', type: 'bool' }, { k: 'min_qty', label: 'Remind me below', type: 'qty' }, { k: 'archived', label: 'Archived', type: 'bool' }];
  const open = async (row) => {
    const k = await choices(row.company_id), sup = await names('party'), it = { ...row }, vendors = row.id ? await rows('item_vendor', { item_id: row.id }, true) : [], box = el('div');
    const pic = row.id ? await files('item', row, edit) : null;
    const vf = [k.supplier('party_id', { need: true }), { k: 'part_number', label: 'Their part number' }, { k: 'price', label: 'Price each', type: 'price' }];
    const vendor = async (v) => { if (await editRow('item_vendor', 'Supplier price', vf, v)) { document.querySelector('dialog').close(); document.querySelector('dialog').remove(); render(); } };
    if (row.id) box.append(el('h3', { textContent: 'Suppliers' }), el('table', {}, vendors.sort((a, b) => a.price - b.price).map((v) => el('tr.open', { onclick: () => vendor(v) }, el('td', { textContent: sup[v.party_id]?.name || '' }), el('td', { textContent: v.part_number }), el('td.num', { textContent: (cur(v) || '$') + decimal(v.price, 4, 2) }), el('td', { textContent: day(v.last_on) })))), edit ? el('div.tools', { style: 'margin-top:8px' }, btn('plain', '+ Supplier price', () => vendor({ company_id: row.company_id, item_id: row.id })), row.track_stock ? btn('plain', `Correct the count (${decimal(stock[row.id] || 0, 3)})`, async () => {
      const m = { now: stock[row.id] || 0, note: '' };
      if (await dialog('Count', [{ k: 'now', label: 'There are now', type: 'qty', zero: true }, { k: 'note', label: 'Why' }], m, { save: (x) => change('save', { table: 'stock_move', row: { company_id: row.company_id, item_id: row.id, date: today(), qty: x.now - (stock[row.id] || 0), note: x.note } }) })) { document.querySelector('dialog').close(); document.querySelector('dialog').remove(); render(); }
    }) : null) : null);
    if (await dialog(row.id ? 'Item' : 'New item', list, it, { save: (x) => change('save', { table: 'item', row: x }), remove: row.id ? () => change('delete', { table: 'item', id: row.id }) : null, extra: () => [box, pic] })) render();
  };
  return [head('Inventory', edit ? btn('go', '+ Item', async () => { const c = await forCompany('inventory'); if (c) await open({ company_id: c, unit: 'ea', taxable: 1, track_stock: 1 }); }) : null),
    table('items', items, [{ name: 'Item', first: 'asc', get: (i) => i.name + (i.archived ? ' (archived)' : '') }, { name: 'Part number', get: (i) => i.part_number }, { name: 'Size', get: (i) => i.size }, { name: 'Group', get: (i) => i.category }, { name: 'In stock', num: true, get: (i) => (i.track_stock ? stock[i.id] || 0 : 0), show: (i) => (i.track_stock ? el('span' + (i.min_qty && (stock[i.id] || 0) < i.min_qty ? '.bad' : ''), { textContent: `${decimal(stock[i.id] || 0, 3)} ${i.unit}` }) : '—') },
      can('purchasing') || edit ? { name: 'Cost', num: true, get: (i) => i.cost_price, show: (i) => (cur(i) || '$') + decimal(i.cost_price, 4, 2) } : null, { name: 'Sells for', num: true, get: sell, show: (i) => (cur(i) || '$') + decimal(sell(i), 4, 2) }].filter(Boolean), { open: edit ? open : null, remove: edit ? 'item' : null, filters: [...companyFilter(), { name: 'Group', get: (i) => i.category }, { name: 'Supplier', get: (i) => sold[i.id], label: (i, x) => pts[x]?.name || '?' }, { name: 'Stock', get: (i) => (!i.track_stock ? 'Not counted' : (stock[i.id] || 0) <= 0 ? 'None left' : i.min_qty && (stock[i.id] || 0) < i.min_qty ? 'Running low' : 'In stock'), short: true }, { name: 'Archived', get: (i) => (i.archived ? 'Archived' : 'In use'), short: true }] })];
};

// ---- Vehicles, buildings, tools
const ASSET = [{ k: 'name', label: 'Name', need: true }, { k: 'party_id', label: 'Belongs to', type: 'pick', none: 'Us', table: 'party' }, { k: 'category', label: 'Kind', type: 'select', options: () => [['vehicle', 'Vehicle'], ['trailer', 'Trailer'], ['equipment', 'Equipment'], ['tool', 'Tool'], ['property', 'Building or land'], ['other', 'Other']] }, { k: 'make', label: 'Make' }, { k: 'model', label: 'Model' }, { k: 'year', label: 'Year' }, { k: 'serial', label: 'VIN or serial number' }, { k: 'plate', label: 'License plate' }, { k: 'location', label: 'Address or place' }, { k: 'meter_unit', label: 'Meter', type: 'select', options: () => [['', 'None'], ['mi', 'Miles'], ['km', 'Kilometers'], ['hr', 'Hours']] }, { k: 'purchased_on', label: 'Bought on', type: 'date' }, { k: 'price_cents', label: 'Bought for', type: 'money' }, { k: 'value_cents', label: 'Worth now', type: 'money' }, { k: 'notes', label: 'Notes', type: 'area', wide: true }, { k: 'archived', label: 'Sold or gone', type: 'bool' }];
/** The form for a vehicle, with its owner picked from the customers or added on the spot. */
const assetForm = async (c) => { const k = await choices(c); return ASSET.map((f) => (f.k === 'party_id' ? k.customer('party_id', { label: 'Belongs to', none: 'Us' }) : f)); };
async function newAsset(more = {}) {
  const c = more.company_id || await forCompany('assets'); if (!c) return;
  const r = await editRow('asset', 'Vehicle or asset', await assetForm(c), { company_id: c, category: 'vehicle', meter_unit: (await unitsOf(c)).distance, ...more }); if (r) go('#/asset/' + r.id);
}
pages.assets = async () => {
  const kinds = Object.fromEntries(ASSET.find((f) => f.k === 'category').options()), pts = await names('party'), owner = (a) => pts[a.party_id]?.name || 'Us';
  return [head('Vehicles, property and tools', can('assets', 'edit') ? [btn('go', '+ Vehicle or asset', () => newAsset()), btn('warm', 'Add fuel', () => addFuel())] : null), table('assets', await rows('asset'), [{ name: 'Name', first: 'asc', get: (a) => a.name + (a.archived ? ' (gone)' : '') }, { name: 'Belongs to', get: owner }, { name: 'Kind', get: (a) => kinds[a.category] || a.category }, { name: 'Make and model', get: (a) => [a.year, a.make, a.model].filter(Boolean).join(' ') }, { name: 'Plate', get: (a) => a.plate }, { name: 'VIN or serial', get: (a) => a.serial }], { open: (a) => go('#/asset/' + a.id), remove: can('assets', 'edit') ? 'asset' : null, filters: [...companyFilter(), { name: 'Belongs to', get: owner }, { name: 'Kind', get: (a) => a.category, label: (a) => kinds[a.category] || a.category, short: true }, { name: 'Make', get: (a) => a.make }, { name: 'Gone', get: (a) => (a.archived ? 'Sold or gone' : 'In use'), short: true }] })];
};
async function editEvent(asset, row, kind) {
  const c = asset.company_id, k = await choices(c), r = row ? { ...row } : { company_id: c, asset_id: asset.id, kind, date: today(), full_tank: 1, cost_cents: 0, qty: 0, fuel_unit: (await unitsOf(c)).fuel }, seeMoney = can('money', 'edit', c), fuel = r.kind === 'fuel', until = ['insurance', 'registration', 'inspection', 'tax', 'warranty'].includes(r.kind);
  const txn = r.txn_id && can('money', 'view', c) ? (await desk('txn', { id: r.txn_id })).txn : null, own = (await names('company'))[c];
  r.account_id = txn?.account_id || own?.money_account_id || null;
  const plans = (await rows('service_plan', { asset_id: asset.id }, true)), pics = row ? await files('asset_event', row, can('assets', 'edit', c)) : null;
  const ok = await dialog(`${EVENTS[r.kind]} · ${asset.name}`, [{ k: 'date', label: 'Date', type: 'date', need: true }, asset.meter_unit ? { k: 'meter', label: `Meter, ${asset.meter_unit}`, type: 'tenths', empty: null } : null, fuel ? { k: 'qty', label: UNIT[r.fuel_unit] || UNIT.gal, type: 'qty', need: true } : null, { k: 'cost_cents', label: 'Cost', type: 'money' }, fuel ? { k: 'full_tank', label: 'Filled up', type: 'bool' } : null, k.supplier('party_id', { label: fuel ? 'Station' : 'With whom' }), seeMoney ? k.account('account_id', 'Paid from') : null,
    until ? { k: 'expires_on', label: r.kind === 'tax' ? 'Next due' : 'Runs out', type: 'date' } : null, r.kind === 'service' && plans.length ? { k: 'plan_id', label: 'Which regular service', type: 'pick', options: () => plans.map((p) => [p.id, p.name]) } : null, { k: 'description', label: r.kind === 'warranty' ? 'What it covers, claims' : 'Description', type: 'area', wide: true }], r, {
    save: ({ account_id: a, ...x }) => change('saveEvent', { event: x, account_id: a, money: seeMoney }), remove: row ? () => change('delete', { table: 'asset_event', id: row.id }) : null, extra: () => (pics ? [pics] : []) });
  if (ok) render();
}
async function addFuel() {
  const list = (await rows('asset')).filter((a) => !a.archived && a.meter_unit).sort((a, b) => !!a.party_id - !!b.party_id); if (!list.length) { go('#/assets'); say('Add your vehicle first.'); return; }
  const row = { id: localStorage.getItem('car') || list[0].id }; if (!list.some((a) => a.id === row.id)) row.id = list[0].id;
  if (list.length > 1 && !await dialog('Fuel for', [{ k: 'id', label: 'Vehicle', type: 'select', options: () => list.map((a) => [a.id, a.name]), wide: true }], row, { save: async () => true, label: 'Next' })) return;
  localStorage.setItem('car', row.id); await editEvent(list.find((a) => a.id === row.id), null, 'fuel');
}
pages.asset = async (id) => {
  const f = await desk('asset', { id }), a = f.asset, edit = can('assets', 'edit', a.company_id), unit = a.meter_unit, year = today().slice(0, 4), m = (v) => (v === null || v === undefined ? '' : `${decimal(v, 1).replace(/\B(?=(\d{3})+(?!\d)(?!.*\.\d*$))/g, ',')} ${unit}`);
  const economy = Object.values(f.economy), kinds = (Object.keys(EVENTS)).filter((k) => k !== 'fuel' || unit);
  const plan = [{ k: 'name', label: 'What (Oil change …)', need: true, wide: true }, unit ? { k: 'every_meter', label: `Every … ${unit}`, type: 'tenths' } : null, { k: 'every_months', label: 'Every … months', type: 'whole' }, { k: 'last_on', label: 'Last done on', type: 'date' }, unit ? { k: 'last_meter', label: `Last done at, ${unit}`, type: 'tenths', empty: null } : null];
  const openPlan = async (p) => { if (await editRow('service_plan', 'Regular service', plan, p)) render(); };
  const owner = (await names('party'))[a.party_id], start = (type) => () => newDoc(type, { company: a.company_id, asset_id: a.id, party_id: a.party_id || null });
  const invoiced = f.work.filter((w) => w.document.type === 'invoice' && !['draft', 'cancelled'].includes(w.document.status)).reduce((s, w) => s + w.cents, 0);
  return [head(a.name, can('sales', 'edit', a.company_id) ? btn('go', '+ Invoice', start('invoice')) : null, can('work', 'edit', a.company_id) ? btn('go', '+ Work order', start('work_order')) : null, edit ? btn('', 'Edit', async () => { const r = await editRow('asset', 'Vehicle or asset', await assetForm(a.company_id), a); if (r === true) go('#/assets'); else if (r) render(); }) : null),
    owner ? el('p', {}, 'Belongs to ', can('contacts', 'view', a.company_id) ? el('a', { href: '#/contact/' + owner.id, textContent: owner.name }) : el('b', { textContent: owner.name })) : null,
    el('p.dim', { textContent: [a.year, a.make, a.model, a.plate, a.serial, a.location].filter(Boolean).join(' · ') }),
    el('div.tiles', {}, f.meter !== null ? tile(m(f.meter), 'Meter') : null, economy.length ? [tile(decimal(economy[economy.length - 1], 1), `Last ${f.economyUnit}`), tile(decimal(Math.round(economy.reduce((s, x) => s + x, 0) / economy.length), 1), 'On average')] : null, tile(cash(a, f.events.filter((e) => e.date.startsWith(year)).reduce((s, e) => s + e.cost_cents, 0)), 'Spent this year'), invoiced ? tile(cash(a, invoiced), 'Invoiced, before tax') : null),
    f.work.length ? table('asset-work', f.work.map((w) => ({ ...w, id: w.document.id })), [{ name: 'What', get: (w) => w.document.title || w.what }, { name: 'Kind', get: (w) => DOC[w.document.type].one }, { name: 'Date', date: true, first: 'desc', get: (w) => w.document.date || '', show: (w) => day(w.document.date) }, { name: 'Number', get: (w) => w.document.number }, unit ? { name: READING[unit] || 'Meter', num: true, get: (w) => w.meter || 0, show: (w) => m(w.meter) } : null, { name: 'Status', get: (w) => DOC[w.document.type].status[w.document.status], show: (w) => tag(w.document.status, DOC[w.document.type].status[w.document.status]) }, { name: 'For this one', num: true, get: (w) => w.cents, show: (w) => (w.cents ? cash(a, w.cents) : '') }].filter(Boolean), { title: 'Invoices and work', open: (w) => go('#/doc/' + w.id), filters: [{ name: 'Kind', get: (w) => w.document.type, label: (w) => DOC[w.document.type].one, short: true }, { name: 'Status', get: (w) => DOC[w.document.type].status[w.document.status], short: true }] }) : null,
    edit ? card('Add', el('div.tools', {}, kinds.map((k) => btn(k === 'fuel' ? 'go' : 'plain', EVENTS[k], () => editEvent(a, null, k))))) : null,
    card('Regular service', el('table', {}, f.plans.map(({ plan: p, due_on: d, due_meter: dm }) => el('tr.open', { onclick: () => edit && openPlan(p) }, el('td', { textContent: p.name }), el('td', { textContent: [p.every_meter && `every ${m(p.every_meter)}`, p.every_months && `every ${p.every_months} months`].filter(Boolean).join(' or ') }), el('td', {}, el('span' + ((d && d < today()) || (dm && f.meter >= dm) ? '.bad' : ''), { textContent: ['Next', d && day(d), dm && `at ${m(dm)}`].filter(Boolean).join(' ') }))))), edit ? btn('plain', '+ Regular service', () => openPlan({ company_id: a.company_id, asset_id: a.id })) : null),
    table('asset-events', f.events, [{ name: 'Date', date: true, first: 'desc', get: (e) => e.date, show: (e) => day(e.date) }, { name: 'What', get: (e) => EVENTS[e.kind] || e.kind }, { name: 'Description', get: (e) => [e.qty ? `${decimal(e.qty, 3)} ${e.fuel_unit || 'gal'}` : '', f.economy[e.id] ? `${decimal(f.economy[e.id], 1)} ${f.economyUnit}` : '', e.description, e.expires_on ? `until ${day(e.expires_on)}` : ''].filter(Boolean).join(' · ') }, { name: 'Meter', num: true, get: (e) => e.meter || 0, show: (e) => m(e.meter) }, { name: 'Cost', num: true, get: (e) => e.cost_cents, show: (e) => (e.cost_cents ? cash(e, e.cost_cents) : '') }], { open: edit ? (e) => editEvent(a, e) : null, remove: edit ? 'asset_event' : null, filters: [{ name: 'What', get: (e) => e.kind, label: (e) => EVENTS[e.kind] || e.kind, short: true }], total: (l) => money(l.reduce((s, e) => s + e.cost_cents, 0)) }),
    await files('asset', a, edit)];
};

// ---- Projects
const PROJECT = (k) => [{ k: 'name', label: 'Name', need: true }, k.customer(), { k: 'status', label: 'Status', type: 'select', options: () => [['active', 'Active'], ['closed', 'Finished']] }, { k: 'budget_cents', label: 'Budget', type: 'money' }, { k: 'start_on', label: 'Start', type: 'date' }, { k: 'due_on', label: 'Due', type: 'date' }, { k: 'notes', label: 'Notes', type: 'area', wide: true }, { k: 'archived', label: 'Archived', type: 'bool' }];
pages.projects = async () => {
  const p = await names('party'), add = async () => { const c = await forCompany('projects'); if (!c) return; const r = await editRow('project', 'Project', PROJECT(await choices(c)), { company_id: c, status: 'active' }); if (r) go('#/project/' + r.id); };
  return [head('Projects', can('projects', 'edit') ? btn('go', '+ Project', add) : null), table('projects', await rows('project'), [{ name: 'Name', first: 'asc', get: (x) => x.name }, { name: 'Customer', get: (x) => p[x.party_id]?.name || '' }, { name: 'Status', get: (x) => (x.status === 'closed' ? 'Finished' : 'Active') }, { name: 'Due', get: (x) => x.due_on || '', show: (x) => day(x.due_on) }, { name: 'Budget', num: true, get: (x) => x.budget_cents || 0, show: (x) => (x.budget_cents ? cash(x, x.budget_cents) : '') }], { open: (x) => go('#/project/' + x.id), remove: can('projects', 'edit') ? 'project' : null, filters: [...companyFilter(), { name: 'Customer', get: (x) => x.party_id, label: (x) => p[x.party_id]?.name || '?' }, { name: 'Status', get: (x) => (x.status === 'closed' ? 'Finished' : 'Active'), short: true }] })];
};
pages.project = async (id) => {
  const f = await desk('project', { id }), p = f.project, seeMoney = can('money', 'view', p.company_id), pts = await names('party');
  return [head(p.name, can('projects', 'edit', p.company_id) ? btn('', 'Edit', async () => { const r = await editRow('project', 'Project', PROJECT(await choices(p.company_id)), p); if (r === true) go('#/projects'); else if (r) render(); }) : null), el('p.dim', { textContent: [pts[p.party_id]?.name, p.notes].filter(Boolean).join(' · ') }),
    el('div.tiles', {}, tile(hours(f.hours * 3600), 'Worked'), seeMoney ? [tile(cash(p, f.labor), 'Labor cost'), tile(cash(p, f.purchases), 'Purchases'), tile(cash(p, f.cost), p.budget_cents ? `Cost of ${cash(p, p.budget_cents)} budget` : 'Cost in total'), tile(cash(p, f.invoiced), 'Invoiced'), tile(cash(p, f.profit), 'Profit')] : null),
    card('Work orders, quotes, invoices', el('table', {}, f.documents.map((d) => el('tr.open', { onclick: () => go('#/doc/' + d.id) }, el('td', {}, docCell(d)), el('td', { textContent: DOC[d.type].one }), el('td', {}, tag(d.status, DOC[d.type].status[d.status])), el('td.num', { textContent: d.total_cents ? cash(d, d.total_cents) : '' }))))), seeMoney ? card('Income and expenses', el('table', {}, f.txns.map((t) => el('tr.open', { onclick: () => editTxn(t) }, el('td', { textContent: day(t.date) }), el('td', { textContent: pts[t.party_id]?.name || '' }), el('td', { textContent: t.memo }), el('td.num', { textContent: cash(t, signed(t)) }))))) : null, await files('project', p, can('projects', 'edit', p.company_id))];
};

// ---- Statistics, on Home
const sumPeriod = { kind: 'year', at: new Date() };
async function statistics() {
  const [from, to] = span(sumPeriod), s = await desk('summary', { from: isoDay(from), to: isoDay(to) });
  return [el('div.head', {}, el('h2.grow', { textContent: 'Statistics' }), btn('', 'Save as CSV', () => {
    const q = (v) => `"${String(v).replace(/^[=+\-@]/, "'$&").replace(/"/g, '""')}"`, n = (c) => (c / 100).toFixed(2);
    const text = [['Kind', 'Name', 'Amount'], ...s.incomeBy.map((x) => [q('Income'), q(x.name), n(x.cents)]), ...s.spendingBy.map((x) => [q('Spending'), q(x.name), n(x.cents)]), [q('Result'), q('Profit'), n(s.profit)], [q('Owed on'), q('Sales tax'), n(s.tax)]].map((r) => r.join(',')).join('\r\n');
    el('a', { href: URL.createObjectURL(new Blob([text], { type: 'text/csv' })), download: `BookWatch ${span(sumPeriod)[2]}.csv` }).click();
  })), stepper(sumPeriod, ['month', 'year']),
  el('div.tiles', {}, tile(money(s.income), 'Income'), tile(money(s.spending), 'Spending'), tile(money(s.profit), s.profit < 0 ? 'Loss' : 'Profit'), tile(money(s.tax), 'Sales tax'), tile(hours(s.seconds), 'Worked'), tile(money(s.earned), 'Worth of work'), tile(money(s.owedToUs), 'Customers owe us'), tile(money(s.weOwe), 'We owe suppliers')),
  sumPeriod.kind === 'year' ? card('Per month', monthChart(s.months)) : null, el('div.two', {}, card('Where the money went', bars(s.spendingBy, true)), card('Where it came from', bars(s.incomeBy))), el('p.dim', { textContent: s.basis })];
}

// ---- Settings
let checkNow = false;
pages.settings = async () => {
  const out = [head('Settings')], st = S.state;
  const linked = st.companies.filter((c) => c.via);
  if (DESKTOP) out.push(...(await computerCards(reload, st.companies)).filter(Boolean));
  else
  out.push(card('Companies', el('table', {}, st.companies.map((c) => el('tr', {}, el('td', {}, el('b', { textContent: c.name }), el('div.small.dim', { textContent: [c.via && 'On ' + c.via, c.away && 'Not reachable right now; showing what was last known', c.unsent && `${c.unsent} changes waiting`, c.problem].filter(Boolean).join(' · ') })), el('td', {}, st.companies.length > 1 ? field({ k: 'to', label: 'Also keep my time in', type: 'select', options: () => [['', 'Nowhere else'], ...st.companies.filter((x) => x.id !== c.id).map((x) => [x.id, x.name])] }, { to: c.mirror_to || '' }, () => {}) : null), el('td.num', {}, can('admin', 'edit', c.id) ? btn('plain', 'Details', () => companyDialog(c)) : null, c.via ? btn('plain', 'Unlink', async () => { if (confirm(`Stop showing ${c.name} here? Nothing is deleted on its server.`)) { await call('DELETE', '/links/' + c.id); await reload(); } }) : null)))),
    el('div.tools', { style: 'margin-top:12px' }, st.admin ? btn('go', '+ Company', async () => { const r = { name: '' }; if (await dialog('New company', [{ k: 'name', label: 'Name', need: true, wide: true }], r, { save: (x) => call('POST', '/companies', { id: uuid(), memberId: uuid(), name: x.name }) })) await reload(); }) : null, btn('', 'Use an invite', async () => { if (await dialog('Join a company on this server', [{ k: 'code', label: 'Invite code', need: true, wide: true }], {}, { save: (x) => call('POST', '/accept', { code: x.code }) })) await reload(); }), st.admin ? btn('', 'Link another server', linkServer) : null)));
  // The mirror pick saves on its own.
  if (!DESKTOP) out[1].querySelectorAll('tr').forEach((tr, i) => tr.querySelector('select')?.addEventListener('change', async (e) => { try { await change('mirror', { company: st.companies[i].id, to: e.target.value || null }); await load(); say('Saved. It counts from the next entry on.', true); } catch (x) { say(x.message); } }));
  if (st.admin && !DESKTOP) out.push(card('Other servers', el('p', { textContent: 'If you also work for someone with their own BookWatch server, link it here. Their company then shows up when you sign in to your own server, on the web and in the app, with whatever they allow you to see.' }), linked.length ? null : el('p.dim', { textContent: 'None linked.' })));
  const c = S.company || (st.companies.length === 1 ? st.companies[0].id : null);
  if (!c && st.companies.length > 1) out.push(el('p.dim', { textContent: 'Pick a company at the top to change its people, rates and taxes.' }));
  if (c && can('admin', 'view', c)) {
    const people = await rows('member', null, true);
    out.push(card('Who works here', el('table', {}, people.filter((p) => p.company_id === c).map((p) => el('tr.open', { onclick: () => person(p) }, el('td', {}, el('b', { textContent: p.name })), el('td', { textContent: p.active ? roleName(p.access) : 'No access' }), el('td.num', { textContent: p.pay_cents ? `${money(p.pay_cents)}/h` : '' })))), can('admin', 'edit', c) ? btn('go', 'Invite someone', () => invite(c)) : null));
  }
  if (c && can('sales', 'view', c)) for (const [t, title, list, show] of [
    ['rate', 'Hourly rates', [{ k: 'name', label: 'Name', need: true }, { k: 'hourly_cents', label: 'Per hour', type: 'money' }, { k: 'overtime_daily_minutes', label: 'Overtime after … minutes a day', type: 'whole', empty: null }, { k: 'overtime_weekly_minutes', label: 'Overtime after … minutes a week', type: 'whole', empty: null }, { k: 'overtime_percent', label: 'Overtime pays … % of the rate', type: 'whole' }], (r) => `${money(r.hourly_cents)}/h`],
    ['tax_rate', 'Sales taxes', [{ k: 'name', label: 'Name, for example the state', need: true }, { k: 'percent', label: 'Percent', type: 'percent' }, { k: 'tax_materials', label: 'Applies to materials', type: 'bool' }, { k: 'tax_labor', label: 'Applies to labor', type: 'bool' }, { k: 'tax_purchases', label: 'Applies to purchases charged on', type: 'bool' }, { k: 'tax_mileage', label: 'Applies to mileage', type: 'bool' }], (r) => `${decimal(r.percent, 3)}% on ${[r.tax_materials && 'materials', r.tax_labor && 'labor', r.tax_purchases && 'purchases', r.tax_mileage && 'mileage'].filter(Boolean).join(', ') || 'nothing'}`]]) {
    const open = async (r) => { if (await editRow(t, title.replace(/s$/, '').replace(/xe$/, 'x'), list, r)) render(); };
    out.push(card(title, el('table', {}, (await rows(t, null, true)).filter((r) => r.company_id === c).map((r) => el('tr.open', { onclick: () => open(r) }, el('td', { textContent: r.name }), el('td.num', { textContent: show(r) })))), btn('plain', '+ Add', () => open(t === 'rate' ? { company_id: c, overtime_percent: 150 } : { company_id: c, tax_materials: 1 }))));
  }
  if (c && can('admin', 'edit', c)) {
    const own = (await names('company'))[c], closed = new Set((own.closed_years || '').split(',').filter(Boolean).map(Number)), years = await desk('years', { company: c });
    const { ways, example, choosing } = await desk('accounting'), way = { accounting: own.accounting || 'cash' };
    const measures = await desk('units', { company: c }), measure = { units: own.units || 'imperial' };
    out.push(card('Units', field({ k: 'units', label: 'Distance and fuel', type: 'select', options: () => measures.map((u) => [u.key, u.label]) }, measure, async () => {
      const to = measures.find((u) => u.key === measure.units);
      if (confirm(`Switch ${own.name} to ${to.label.toLowerCase()} units?\n\n${to.warning}`)) { try { await change('setUnits', { company: c, units: to.key }); say('Saved.', true); } catch (e) { say(e.message); } }
      render();
    }), el('p.dim', { textContent: measures.find((u) => u.key === measure.units).hint })));
    out.push(card('Accounting', field({ k: 'accounting', label: 'Income and spending count as', type: 'select', options: () => ways.map((w) => [w.key, w.label]) }, way, async () => {
      const to = ways.find((w) => w.key === way.accounting);
      if (confirm(`Switch ${own.name} to ${to.label.toLowerCase()} accounting?\n\n${to.warning}`)) { try { await change('save', { table: 'company', row: { id: c, company_id: c, accounting: to.key } }); say('Saved.', true); } catch (e) { say(e.message); } }
      render();
    }), el('dl.explain', {}, [...ways.map((w) => [w.label, w.hint]), ['Example', example], ['Which one?', choosing]].flatMap(([t, x]) => [el('dt', { textContent: t }), el('dd', { textContent: x })]))));
    out.push(card('Closed years', el('p.dim', { textContent: 'Nobody can change the invoices, money, time and stock of a closed year. Invoices from it can still be paid. If you find a mistake, unlock the year, correct it, and close it again.' }), years.length ? null : el('p', { textContent: 'No finished year has anything in it yet. Once one does, you can close it here.' }), el('table', {}, years.map((y) => el('tr', {}, el('td', {}, el('b', { textContent: y })), el('td', { textContent: closed.has(y) ? 'Closed' : 'Open' }), el('td.num', {}, btn(closed.has(y) ? 'warm' : '', closed.has(y) ? 'Unlock' : 'Close', async () => {
      if (!confirm(closed.has(y) ? `Unlock ${y}? Its records can then be changed again until you close it.` : `Close ${y}? Its invoices, money, time and stock can’t be changed until you unlock it.`)) return;
      await change('closeYear', { company: c, year: y, close: !closed.has(y) }); render();
    })))))));
  }
  if (c && can('admin', 'view', c)) {
    out.push(card('History', el('p.dim', { textContent: 'Everything anyone has changed in this company: who, when, and what it was before.' }), btn('', 'Show the history', () => go('#/history/' + c))));
    const conflicts = (await rows('conflict', null, true)).filter((x) => x.company_id === c && !x.resolved);
    if (conflicts.length) out.push(card('Changed on two devices at once', el('p.dim', { textContent: 'The later change was kept. This is what the other one said.' }), el('table', {}, conflicts.map((x) => el('tr', {}, el('td', { textContent: `${x.table_name}: ${x.column_name.replace(/_/g, ' ')}` }), el('td', { textContent: `Kept: ${x.kept ?? ''}` }), el('td', { textContent: `Other: ${x.lost ?? ''}` }), el('td.num', {}, btn('plain', 'OK', async () => { await change('save', { table: 'conflict', row: { ...x, resolved: 1 } }); render(); })))))));
  }
  const about = await call('GET', '/updates' + (checkNow ? '?now=1' : '')); const asked = checkNow; checkNow = false;
  if (about.newer.length) out.splice(1, 0, newer(about));
  const sw = { auto: about.auto };
  out.push(card('About BookWatch ' + about.version, !st.admin || DESKTOP ? null : !about.checks ? el('p.dim', { textContent: 'Looking for new versions is turned off with UPDATE_CHECK in the YAML of this server.' }) : el('div', {}, field({ k: 'auto', label: 'Check for new versions once a day', type: 'bool' }, sw, async () => { try { await call('PUT', '/updates', { auto: !!sw.auto }); say('Saved.', true); } catch (e) { say(e.message); } render(); }), el('p.small.dim', { textContent: 'This is for this server. Each phone has its own switch in the settings of the app.' })),
    about.checks ? el('div.tools', {}, btn('', 'Look for a new version', () => { checkNow = true; render(); }), el('span.dim', { textContent: about.problem || (about.newer.length ? `Version ${about.newer[0].version} is available.` : asked ? 'You have the newest version.' : about.auto ? 'BookWatch asks GitHub once a day; nothing about you or your books is sent.' : 'BookWatch only asks GitHub when you press the button.') })) : null,
    el('h3', { textContent: 'What changed' }), about.versions.map((r, i) => { const d = el('details', {}, el('summary', { textContent: 'Version ' + r.version + (r.version === about.version ? ' (this one)' : '') }), notes(r)); d.open = i === 0; return d; })));
  if (!DESKTOP) out.push(card('Account', el('p', { textContent: `Signed in as ${st.username}.` }), el('div.tools', {}, btn('', 'Change password', async () => { if (await dialog('Change password', [{ k: 'current', label: 'Now', type: 'password', need: true }, { k: 'new', label: 'New, at least 10 characters', type: 'password', need: true }], {}, { save: (x) => call('POST', '/password', x) })) say('Changed.', true); }), btn('danger', 'Sign out', async () => { await call('POST', '/logout').catch(() => {}); setToken(null); location.reload(); }))));
  return out;
};
/** Who changed what, newest first. Older changes are fetched when asked for. */
const past = {};
pages.history = async (c) => {
  if (!S.state.companies.some((x) => x.id === c)) { go('#/settings'); return []; }
  const load = async (before) => { const r = await desk('history', { company: c, before }); past[c] = { next: r.next, list: [...(before ? past[c].list : []), ...r.entries] }; };
  if (!past[c]?.more) await load(0); else past[c].more = false;
  const { list, next } = past[c];
  return [head(`History of ${company(c).name}`, btn('', 'Back', () => go('#/settings'))), table('history', list, [
    { name: 'When', date: true, first: 'desc', get: (h) => isoDay(new Date(h.at)), show: (h) => el('span', { textContent: `${day(isoDay(new Date(h.at)))}, ${clock(h.at)}` }) }, { name: 'Who', get: (h) => h.who, show: (h) => el('div', {}, h.who, h.web ? el('div.small.dim', { textContent: 'on the web' }) : null) },
    { name: 'What', get: (h) => `${h.kind} ${h.title}`, show: (h) => el('div', {}, el('b', { textContent: h.title || h.kind }), el('div.small.dim', { textContent: h.kind })) }, { name: 'Change', get: (h) => `${h.action} ${h.lines.join(' ')}`, show: (h) => el('div', {}, tag(h.action, h.action), h.lines.map((l) => el('div.small', { textContent: l }))) },
  ], { filters: [{ name: 'Who', get: (h) => h.who }, { name: 'Kind', get: (h) => h.kind }, { name: 'Change', get: (h) => h.action }] }),
  next ? el('div.tools', {}, btn('', 'Load older changes', async () => { await load(next); past[c].more = true; render(); }), el('span.dim', { textContent: `These go back to ${day(isoDay(new Date(Math.min(...list.map((h) => h.at)))))}. Search and filters only look at what is loaded.` })) : el('p.dim', { textContent: 'That is everything.' })];
};
const roleName = (a) => ROLES.find((r) => r[0].split(',').sort().join() === (a || '').split(',').sort().join())?.[1] || 'Custom';
async function companyDialog(c) {
  const row = (await names('company'))[c.id], k = await choices(c.id), pics = await files('company', { ...row, company_id: c.id }, true), logos = await rows('attachment', { owner_id: c.id }, true);
  if (await dialog('Company', [{ k: 'name', label: 'Name', need: true }, { k: 'currency', label: 'Currency sign' }, { k: 'phone', label: 'Phone' }, { k: 'email', label: 'Email' }, { k: 'address', label: 'Address', type: 'area', wide: true }, k.rate({ label: 'Usual hourly rate' }), k.tax({ label: 'Usual sales tax' }), k.account('money_account_id', 'Usual account'), { k: 'due_days', label: 'Days to pay', type: 'whole' }, { k: 'mileage_price', label: row.units === 'metric' ? 'Per kilometer' : 'Per mile', type: 'price' }, { k: 'default_markup_percent', label: 'Usual markup, %', type: 'percent' }, { k: 'logo_id', label: 'Logo', type: 'pick', options: () => logos.map((a) => [a.id, a.name]) }, { k: 'quote_terms', label: 'Printed at the bottom of quotes', type: 'area', wide: true }, { k: 'invoice_terms', label: 'Printed at the bottom of invoices', type: 'area', wide: true }], { ...row }, { save: (x) => change('save', { table: 'company', row: x }), extra: () => [pics] })) await reload();
}
/** Levels per area; "Own" only means something for time and receipts. */
function accessFields(row) {
  const parts = Object.fromEntries((row.access || '').split(',').filter(Boolean).map((p) => p.split('=')));
  const sync = () => { row.access = Object.keys(AREAS).filter((a) => parts[a] && parts[a] !== 'none').map((a) => `${a}=${parts[a]}`).join(','); };
  return el('div', {}, el('h3', { textContent: 'What they may do' }), el('div.grid', {}, Object.entries(AREAS).map(([a, label]) => field({ k: a, label, type: 'select', options: () => [['none', 'Nothing'], ...(a === 'time' || a === 'purchasing' ? [['own', 'Only their own']] : []), ['view', 'See everything'], ['edit', 'See and change']] }, Object.assign(parts, { [a]: parts[a] || 'none' }), sync))));
}
async function person(p) {
  if (!can('admin', 'edit', p.company_id)) return;
  if (await dialog(p.name, [{ k: 'name', label: 'Name', need: true }, { k: 'pay_cents', label: 'What they are paid an hour', type: 'money' }, { k: 'active', label: 'Has access', type: 'bool' }], { ...p }, { save: (x) => change('save', { table: 'member', row: x }), extra: (r, key) => (key ? undefined : accessFields(r)) || accessFields(r) })) { await load(); render(); }
}
async function invite(c) {
  const row = { name: '', access: 'time=own', role: 'time=own', payCents: 0 };
  let code;
  await dialog('Invite someone', [{ k: 'name', label: 'Name', need: true }, { k: 'role', label: 'As', type: 'select', options: () => ROLES }, { k: 'payCents', label: 'What they are paid an hour', type: 'money' }], row, { label: 'Make invite', save: async (x) => { code = await call('POST', `/companies/${c}/invites`, { name: x.name, access: x.access, payCents: x.payCents }); }, extra: (r, key) => { if (key === 'role') r.access = r.role; return accessFields(r); } });
  if (code) await dialog(`Invite for ${row.name}`, [], {}, { label: 'Done', save: async () => true, extra: () => [el('p', { textContent: 'In the app: add a server, enter this address and the code. On the web: open this address and choose “I have an invite”.' }), el('p', {}, el('b', { textContent: code.address || location.origin })), el('div.code', { textContent: code.code }), el('p.dim', { textContent: `Works once, until ${new Date(code.expiresAt).toLocaleString()}.` })] });
}
async function linkServer() {
  const r = { url: '', username: '', password: '', code: '' };
  if (await dialog('Link another server', [{ k: 'url', label: 'Address (https://…)', need: true, wide: true }, { k: 'username', label: 'User name there', need: true }, { k: 'password', label: 'Password there', type: 'password', need: true }, { k: 'code', label: 'Invite code, if you have no login there yet', wide: true }], r, { label: 'Link', save: (x) => call('POST', '/links', x) })) await reload();
}

// ---- Around the pages
const MENU = [['#/home', 'Home', () => true], ['#/time', 'Time', () => can('time', 'own')], ['#/work', 'Quotes, orders, invoices', () => can('work') || can('sales')], ['#/money', 'Money', () => can('money')], ['#/receipts', 'Receipts', () => can('purchasing', 'own')], ['#/buy', 'Purchasing', () => can('purchasing')], null, ['#/people', 'People', () => can('contacts')], ['#/items', 'Inventory', () => can('inventory')], ['#/assets', 'Vehicles and assets', () => can('assets')], ['#/projects', 'Projects', () => can('projects')], null, ['#/settings', 'Settings', () => true]];
const PARENT = { history: 'settings', doc: 'work', invoice: 'work', asset: 'assets', project: 'projects', contact: 'people', customers: 'people', suppliers: 'people' };
let current = '', turn = 0, ticking;
async function render() {
  const mine = ++turn, [path, query] = (location.hash.slice(2) || 'home').split('?'), [name, arg] = path.split('/'), page = pages[name] ? name : 'home';
  document.querySelectorAll('dialog').forEach((d) => d.remove());
  const nav = $('nav'), waiting = can('purchasing') ? (await rows('receipt').catch(() => [])).filter((r) => r.status === 'review').length : 0;
  if (mine !== turn) return;
  nav.classList.remove('show');
  nav.replaceChildren(el('div.brand', {}, el('img', { src: '/icon.svg', alt: '' }), 'BookWatch'), ...MENU.filter((m) => !m || m[2]()).map((m) => (m ? el('a' + (m[0] === '#/' + (PARENT[page] || page) ? '.on' : ''), { href: m[0] }, m[1], m[0] === '#/receipts' && waiting ? el('span.count', { textContent: waiting }) : null) : el('hr'))));
  const box = $('#page');
  try {
    const content = await pages[page](arg, new URLSearchParams(query));
    if (mine !== turn) return;
    box.replaceChildren(...content.flat(9).filter(Boolean));
  } catch (e) { if (mine === turn) box.replaceChildren(card('', el('p.bad', { textContent: e.message }), btn('', 'Try again', () => render()))); }
  if (current !== path) { scrollTo(0, 0); current = path; }
  timer();
}
/** The symbols of the phone's timer notification. */
const SIGN = { play: 'M8 5v14l11-7z', pause: 'M6 19h4V5H6zm8-14v14h4V5z', stop: 'M6 6h12v12H6z', edit: 'M3 17.25V21h3.75L17.81 9.94l-3.75-3.75zM20.71 7.04a1 1 0 0 0 0-1.41l-2.34-2.34a1 1 0 0 0-1.41 0l-1.83 1.83 3.75 3.75z' };
const sym = (cls, signs, title, run) => { const b = btn(cls + '.sym', '', run, { title, 'aria-label': title }); b.innerHTML = signs.map((s) => `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="${SIGN[s]}"/></svg>`).join(''); return b; };
/** At the top of every page: what is running, a click for its details, and buttons that fit the state it's in. */
async function timer() {
  clearInterval(ticking); const box = $('#timer'); if (!box || !can('time', 'own')) return;
  const run = await desk('running').catch(() => null); if (!run) return;
  const { entry, pauses } = run;
  if (!entry) { box.replaceChildren(sym('go', ['play'], 'Punch in', async () => { await punchIn(); timer(); })); return; }
  const docs = await names('document').catch(() => ({})), parties = await names('party').catch(() => ({})), d = docs[entry.work_order_id], on = pauses.some((p) => !p.end_at);
  const task = entry.task_id ? (await names('task').catch(() => ({})))[entry.task_id]?.name : '';
  const about = (d && [d.title || d.description || d.number, task].filter(Boolean).join(', ')) || parties[entry.party_id]?.name || entry.note || company(entry.company_id).name, who = d ? parties[d.party_id]?.name : '';
  const top = el('b'), what = el('button.what' + (on ? '.rest' : ''), { type: 'button', title: 'Details of the running time', onclick: () => editTime(entry).catch((e) => say(e.message)) }, top, el('span', { textContent: [who, d?.title && d.number, S.state.companies.length > 1 && company(entry.company_id).name].filter(Boolean).join(' · ') || `since ${clock(entry.start_at)}` }));
  const show = () => { const now = Date.now(), off = pauses.reduce((s, p) => s + ((p.end_at || now) - p.start_at), 0); top.textContent = `${hours(Math.max(0, (now - entry.start_at - off) / 1000))} · ${on ? 'On a break · ' : ''}${about}`; };
  show(); ticking = setInterval(show, 20000);
  const stop = async () => { await change('punchOut'); say('Punched out.', true); };
  box.replaceChildren(what, on ? sym('go', ['play'], 'Carry on after the break', async () => { await change('pause'); timer(); }) : sym('', ['pause'], 'Take a break', async () => { await change('pause'); timer(); }),
    sym('danger', ['stop'], 'Punch out', async () => { await stop(); render(); }), sym('warm', ['stop', 'edit'], 'Punch out and edit the time', async () => { const e = await change('punchOut'); timer(); await editTime(e); render(); }));
}
addEventListener('rows-deleted', () => render());
async function load() { S.state = await desk('state', { companies: [] }); if (S.company && !S.state.companies.some((c) => c.id === S.company)) S.company = ''; }
async function reload() { forget(); await desk('refresh'); await load(); if (DESKTOP && !S.state.companies.length) return start(); shell(); await render(); }
function shell() {
  const pick = el('select', { 'aria-label': 'Company', onchange: () => { S.company = pick.value; localStorage.setItem('company', S.company); forget(); render(); } }, S.state.companies.length === 1 ? null : el('option', { value: '', textContent: 'All companies' }), S.state.companies.map((c) => el('option', { value: c.id, textContent: c.name + (c.away ? ' (offline)' : '') })));
  if (S.state.companies.length === 1) S.company = S.state.companies[0].id;
  pick.value = S.company;
  $('#app').replaceChildren(el('div', { id: 'shell' }, el('nav'), el('div', { id: 'main' }, el('div', { id: 'top' }, el('button', { id: 'menu', textContent: '☰', title: 'Menu', onclick: () => $('nav').classList.toggle('show') }), pick, el('span.grow'), el('div', { id: 'timer' }), btn('plain', '⟳', async () => { forget(); await desk('refresh'); render(); }, { title: 'Get the latest' })), el('div', { id: 'page' }))));
}

function enter(kind) {
  const F = { login: ['Sign in', '/login', []], setup: ['Set up this server', '/setup', [{ k: 'code', label: 'Setup code (shown in the server’s log, or the SETUP_CODE you chose)', need: true }, { k: 'name', label: 'Your name', need: true }]], join: ['Join with an invite', '/join', [{ k: 'code', label: 'Invite code', need: true }, { k: 'name', label: 'Your name', need: true }]] }[kind];
  const row = {}, go_ = el('button.go', { textContent: F[0] });
  const form = el('form.card.enter', { onsubmit: async (e) => { e.preventDefault(); go_.disabled = true; try { const s = await call('POST', F[1], { ...row, device: device(), deviceName: 'Web browser' }); setToken(s.token); await start(); if (kind === 'setup' && !S.state.companies.length) location.hash = '#/settings'; } catch (x) { say(x.message); } go_.disabled = false; } }, el('h1', { textContent: 'BookWatch' }), el('p.dim', { textContent: F[0] }), [...F[2], { k: 'username', label: 'User name', need: true }, { k: 'password', label: kind === 'login' ? 'Password' : 'Password, at least 10 characters', type: 'password', need: true }].map((f) => field(f, row)), el('div.row', {}, kind === 'setup' ? null : el('button.plain.left', { type: 'button', textContent: kind === 'login' ? 'I have an invite' : 'Sign in instead', onclick: () => enter(kind === 'login' ? 'join' : 'login') }), go_));
  $('#app').replaceChildren(form);
}
async function start() {
  try {
    // The desktop app has let its own window in already; there is nothing to sign in to.
    if (DESKTOP) { await load(); if (!S.state.companies.length) { welcome(async () => { forget(); await start(); }); return; } shell(); await render(); return; }
    if (!S.token) { const h = await call('GET', '/health'); enter(h.setupNeeded ? 'setup' : 'login'); return; }
    await load(); shell(); await render();
  } catch (e) { $('#app').replaceChildren(el('div.card.enter', {}, el('p.bad', { textContent: e.message }), btn('', 'Try again', start))); }
}
let here = location.hash;
addEventListener('hashchange', () => {
  if (location.hash === here) return;
  if (unsaved && !confirm('Leave without saving?')) { history.replaceState(null, '', here); return; }
  unsaved = false; here = location.hash; if (S.state) render();
});
addEventListener('beforeunload', (e) => { if (unsaved) e.preventDefault(); });
// Changes made elsewhere show up when you come back to the page.
let left = 0;
// The desktop app says when a sync brought something.
addEventListener('news', async () => { if (!S.state || unsaved || $('dialog')) return; forget(); await load(); if (!$('#shell')) return start(); shell(); render(); });
document.addEventListener('visibilitychange', () => { if (document.hidden) left = Date.now(); else if (S.state && Date.now() - left > 60000 && !unsaved && !$('dialog')) { forget(); render(); } });
start();
