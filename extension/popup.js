import { address, isHttp, mediaType, sortStreams } from './lib.js';
import { findTv, health, send, settings } from './tv.js';

const $ = (id) => document.getElementById(id);
const text = chrome.i18n.getMessage;
document.documentElement.lang = chrome.i18n.getUILanguage();
document.querySelectorAll('[data-text]').forEach((el) => { el.textContent = text(el.dataset.text); });
document.querySelectorAll('[data-placeholder]').forEach((el) => { el.placeholder = text(el.dataset.placeholder); });

const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });

function status(message, bad = false) {
  $('status').textContent = message;
  $('status').className = bad ? 'bad' : '';
  $('status').hidden = !message;
}

async function renderTv() {
  const { tv, name, engine } = await settings();
  $('tv').textContent = name || tv || text('chooseTv');
  $('address').value = tv;
  $('engine').value = engine;
  $('dot').className = '';
  if (!tv) { $('settings').hidden = false; return; }
  const answer = await health(tv);
  if ((await settings()).tv !== tv) return;
  $('dot').className = answer ? 'on' : '';
  if (answer && answer !== name) { await chrome.storage.local.set({ name: answer }); $('tv').textContent = answer; }
  if (!answer) status(text('errorOffline', [tv]), true);
}

async function sendAndReport(item, button) {
  button.disabled = true;
  status(text('sending'));
  try { await send(item); status(text('sent')); } catch (error) { status(error.message, true); }
  button.disabled = false;
}

$('tv').onclick = () => { $('settings').hidden = !$('settings').hidden; };
$('settings').onsubmit = async (event) => {
  event.preventDefault();
  const tv = address($('address').value);
  const engine = $('engine').value.trim() ? address($('engine').value, 6878) : '';
  if (!tv || engine === null) { status(text('errorAddress'), true); return; }
  const old = await settings();
  await chrome.storage.local.set({ tv, engine, name: old.tv === tv ? old.name : '' });
  $('settings').hidden = true;
  status('');
  await renderTv();
};
$('find').onclick = async () => {
  $('find').disabled = true;
  const found = await findTv((network) => status(text('searching', [`${network}.*`])));
  $('find').disabled = false;
  if (!found) { status(text('notFound'), true); return; }
  $('settings').hidden = true;
  status('');
  await renderTv();
};

$('page').disabled = !isHttp(tab?.url);
$('page').onclick = () => sendAndReport({ url: tab.url, title: tab.title }, $('page'));
$('link').onsubmit = (event) => {
  event.preventDefault();
  const url = $('url').value.trim();
  if (url) sendAndReport({ url }, event.submitter ?? $('link').querySelector('button'));
};

async function renderStreams() {
  const key = `tab${tab?.id}`;
  const streams = sortStreams((await chrome.storage.session.get(key))[key] ?? []);
  $('found').hidden = !streams.length;
  $('streams').replaceChildren(...streams.map(({ url, referer }) => {
    const { hostname, pathname } = new URL(url);
    const button = document.createElement('button');
    button.type = 'button';
    button.title = url;
    for (const [tag, value] of [['b', mediaType(url).toUpperCase()], ['span', pathname.split('/').filter(Boolean).slice(-2).join('/')], ['small', hostname]]) {
      button.append(Object.assign(document.createElement(tag), { textContent: value }));
    }
    button.onclick = () => sendAndReport({ url, title: tab.title, referer: referer || tab.url }, button);
    const item = document.createElement('li');
    item.append(button);
    return item;
  }));
}
chrome.storage.session.onChanged.addListener((changes) => { if (changes[`tab${tab?.id}`]) renderStreams(); });
await Promise.all([renderStreams(), renderTv()]);
