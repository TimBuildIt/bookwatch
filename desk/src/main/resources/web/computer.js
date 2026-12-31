// The parts of the page that only the desktop app has: starting without a server, and connecting to one if wanted.
import { el, call, say, dialog, company } from './app.js';
import { btn, card } from './pages.js';

export const DESKTOP = 'desktop' in document.documentElement.dataset;
const ask = (what, q = {}) => call('POST', '/desktop/' + what, q);
const NEW = [{ k: 'name', label: 'Company', need: true, wide: true }, { k: 'me', label: 'Your name', need: true }, { k: 'personal', label: 'Personal books, not a business', type: 'bool' }];
const SERVER = { k: 'url', label: 'Server address (https://…)', need: true, wide: true };
const LOGIN = [SERVER, { k: 'username', label: 'User name', need: true }, { k: 'password', label: 'Password', type: 'password', need: true }];
const JOIN = [SERVER, { k: 'code', label: 'Invite code', need: true }, { k: 'name', label: 'Your name', need: true }, { k: 'username', label: 'User name', need: true }, { k: 'password', label: 'Password, at least 8 characters', type: 'password', need: true }];

const signIn = () => dialog('Connect to a server', LOGIN, {}, { label: 'Connect', save: (x) => ask('login', x) });
const join = () => dialog('Use an invite', JOIN, {}, { label: 'Join', save: (x) => ask('join', x) });
const create = (servers = [], me = '') => dialog('New company', [...NEW, servers.length ? { k: 'server', label: 'Keep it', type: 'select', options: () => [['', 'Only on this computer'], ...servers.map((s) => [s.id, 'Also on ' + s.url])] } : null].filter(Boolean), { me, server: '' }, { label: 'Create', save: (x) => ask('create', x) });

/** The first page of a fresh install. */
export function welcome(done) {
  const go = (run) => async () => { try { if (await run()) await done(); } catch (e) { say(e.message); } };
  document.querySelector('#app').replaceChildren(el('div.card.enter', {}, el('h1', { textContent: 'BookWatch' }), el('p', { textContent: 'Everything works on this computer alone, without a server or an account. You can connect to a server later to share your books with your phone or other people.' }),
    el('div.starts', {}, btn('go', 'Start on this computer', go(() => create())), btn('', 'Connect to a server', go(signIn)), btn('', 'I have an invite', go(join)))));
}

/** For the settings: where each company is kept, servers, and changes a server didn't accept. */
export async function computerCards(reload, all) {
  const s = await ask('status'), url = Object.fromEntries(s.servers.map((x) => [x.id, x.url]));
  const changes = (n) => (n === 1 ? '1 change waiting' : `${n} changes waiting`);
  const run = (f) => async () => { try { if (await f()) { await reload(); } } catch (e) { say(e.message); } };
  const leave = async (c) => {
    const here = !s.companies[c.id], unsent = c.unsent > 0;
    const text = here ? `“${c.name}” is only on this computer. This deletes all of its records for good. Type its name to confirm.` : unsent ? `Changes in “${c.name}” haven’t been sent to its server yet and would be lost. Type its name to take it off anyway.` : null;
    if (!text) return confirm(`Take ${c.name} off this computer? It stays on its server.`) && ask('leave', { company: c.id, sure: false });
    return dialog(here ? 'Delete this company' : 'Take off this computer', [{ k: 'typed', label: c.name, need: true, wide: true }], {}, { label: here ? 'Delete for good' : 'Take off', extra: (r, key) => (key ? undefined : [el('p.bad', { textContent: text })]) || [el('p.bad', { textContent: text })], save: (x) => { if (x.typed.trim() !== c.name.trim()) throw new Error('That isn’t its name.'); return ask('leave', { company: c.id, sure: true }); } });
  };
  const move = (c) => dialog(`Put ${c.name} on a server`, [{ k: 'server', label: 'Server', type: 'select', options: () => s.servers.map((x) => [x.id, x.url]) }], { server: s.servers[0].id }, { label: 'Put it there', save: (x) => ask('move', { company: c.id, server: x.server }) });
  return [
    s.refused.length ? card('Not accepted by the server', el('p.dim', { textContent: 'These changes are only on this computer. Correct them and send them again, or give them up.' }), el('table', {}, s.refused.map((r) => el('tr', {}, el('td', {}, el('b', { textContent: r.title }), el('div.small.dim', { textContent: company(r.company).name })), el('td.bad', { textContent: r.why }), el('td.num', {}, btn('plain', 'Give up', run(async () => confirm('Give up this change?') && ask('giveUp', { company: r.company, id: r.id }))))))), btn('', 'Send again', run(() => ask('sendAgain')))) : null,
    card('Companies', el('table', {}, all.map((c) => el('tr', {}, el('td', {}, el('b', { textContent: c.name }), el('div.small.dim', { textContent: [s.companies[c.id] ? 'On ' + url[s.companies[c.id]] : 'Only on this computer', c.away && 'not reachable right now', s.companies[c.id] && c.unsent && changes(c.unsent), c.problem].filter(Boolean).join(' · ') })), el('td.num', {}, !s.companies[c.id] && s.servers.length ? btn('plain', 'Put on a server', run(() => move(c))) : null, btn('plain', s.companies[c.id] ? 'Take off' : 'Delete', run(() => leave(c))))))),
      el('div.tools', { style: 'margin-top:12px' }, btn('go', '+ Company', run(() => create(s.servers, all.length ? '' : undefined))))),
    card('Servers', s.servers.length ? el('table', {}, s.servers.map((x) => el('tr', {}, el('td', {}, el('b', { textContent: x.url }), el('div.small.dim', { textContent: ['Signed in as ' + x.username, x.unsent && changes(x.unsent)].filter(Boolean).join(' · ') })), el('td.num', {},
      btn('plain', 'Use an invite', run(() => dialog('Join another company there', [{ k: 'code', label: 'Invite code', need: true, wide: true }], {}, { label: 'Join', save: (r) => ask('accept', { server: x.id, code: r.code }) }))),
      btn('plain', 'Sign-ins', () => { location.hash = '#/signins/' + x.id; }), btn('plain', 'Sign out', run(async () => confirm(`Sign out of ${x.url}? Its companies are taken off this computer and stay on the server.`) && ask('signOut', { server: x.id })))))))
      : el('p', { textContent: 'None, and none is needed. A server lets you use the same books on your phone and other computers, and share them with other people.' }),
      el('div.tools', { style: 'margin-top:12px' }, btn('', 'Connect to a server', run(signIn)), btn('', 'I have an invite', run(join)))),
    card('On this computer', el('p', { textContent: 'Your books are kept in ' + s.folder }), el('p.dim', { textContent: `A copy of the books is made each day BookWatch is opened, and the last 30 are kept in ${s.backups}. They are on the same disk, so also copy the whole folder to another disk now and then while BookWatch is closed.` })),
  ];
}
