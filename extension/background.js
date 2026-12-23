import { isHttp, mediaType } from './lib.js';
import { TvError, send } from './tv.js';

const text = chrome.i18n.getMessage;
const LIMIT = 40;

chrome.runtime.onInstalled.addListener(async () => {
  await chrome.contextMenus.removeAll();
  chrome.contextMenus.create({ id: 'send', title: text('sendToTv'), contexts: ['page', 'frame', 'link', 'video', 'audio'] });
});

// The TV refuses requests that carry the Origin of a website, so that a page cannot start something
// on it. Chrome adds an Origin to requests of extensions too; remove it from our own ones only.
chrome.declarativeNetRequest.updateSessionRules({
  removeRuleIds: [1],
  addRules: [{
    id: 1,
    condition: { initiatorDomains: [chrome.runtime.id], resourceTypes: ['xmlhttprequest'], requestMethods: ['post'] },
    action: { type: 'modifyHeaders', requestHeaders: [{ header: 'origin', operation: 'remove' }] },
  }],
});

// Streams found in each tab. Chrome stops this worker when idle, so they live in session storage,
// and changes go one after another to not lose any.
const key = (tab) => `tab${tab}`;
let queue = Promise.resolve();
const change = (tab, edit) => {
  queue = queue.then(async () => {
    const streams = (await chrome.storage.session.get(key(tab)))[key(tab)] ?? [];
    const next = edit(streams);
    if (next === streams) return;
    await chrome.storage.session.set({ [key(tab)]: next });
    await chrome.action.setBadgeBackgroundColor({ tabId: tab, color: '#0f766e' });
    await chrome.action.setBadgeText({ tabId: tab, text: next.length ? String(next.length) : '' });
  }).catch(() => {}); // The tab may be closed already.
  return queue;
};

chrome.webRequest.onSendHeaders.addListener(({ tabId, type, url, requestHeaders }) => {
  if (tabId < 0) return;
  if (type === 'main_frame') change(tabId, (streams) => (streams.length ? [] : streams));
  if (!mediaType(url)) return;
  const referer = requestHeaders?.find(({ name }) => name.toLowerCase() === 'referer')?.value ?? '';
  change(tabId, (streams) => (streams.length >= LIMIT || streams.some((item) => item.url === url)
    ? streams : [...streams, { url, referer }]));
}, { urls: ['http://*/*', 'https://*/*'] }, ['requestHeaders', 'extraHeaders']);

chrome.tabs.onRemoved.addListener((tab) => {
  queue = queue.then(() => chrome.storage.session.remove(key(tab))).catch(() => {});
});

chrome.contextMenus.onClicked.addListener(async (info, tab) => {
  const page = info.frameUrl || info.pageUrl || tab?.url || '';
  // A player usually has a blob: address that means nothing outside the page; send the page then.
  const url = info.linkUrl || (isHttp(info.srcUrl) ? info.srcUrl : '') || info.pageUrl || tab?.url || '';
  try {
    await send({ url, title: info.linkUrl ? '' : tab?.title, referer: url === info.pageUrl ? '' : page });
    if (tab?.id >= 0) flash(tab.id);
  } catch (error) {
    chrome.notifications.create({
      type: 'basic', iconUrl: 'icons/128.png', title: text('name'),
      message: error instanceof TvError ? error.message : String(error),
    });
  }
});

async function flash(tabId) {
  try {
    const before = await chrome.action.getBadgeText({ tabId });
    await chrome.action.setBadgeText({ tabId, text: '✓' });
    await new Promise((done) => setTimeout(done, 2000));
    await chrome.action.setBadgeText({ tabId, text: before });
  } catch { /* The tab was closed. */ }
}
