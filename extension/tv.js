import { PORT, aceId, aceUrl, isHttp, mediaType, networks } from './lib.js';

/** An error with a message for the user, by its key in _locales. */
export class TvError extends Error {
  constructor(key, detail = '') { super(chrome.i18n.getMessage(key, [detail])); }
}

export const settings = () => chrome.storage.local.get({ tv: '', name: '', engine: '' });

/** The name of the TV at this address, or null when it does not answer. */
export async function health(tv, timeout = 2000) {
  try {
    const response = await fetch(`http://${tv}/health`, { signal: AbortSignal.timeout(timeout), cache: 'no-store', credentials: 'omit' });
    const body = await response.json();
    return body.ok === true ? String(body.name || tv) : null;
  } catch { return null; }
}

/** An extension cannot use mDNS, so ask every address of the usual home networks. */
export async function findTv(onProgress = () => {}) {
  const { tv, engine } = await settings();
  for (const network of networks([tv, engine])) {
    onProgress(network);
    const hosts = Array.from({ length: 254 }, (_, i) => `${network}.${i + 1}:${PORT}`);
    const found = [];
    await Promise.all(Array.from({ length: 64 }, async () => {
      while (hosts.length && !found.length) {
        const host = hosts.shift();
        const name = await health(host, 1200);
        if (name) found.push({ tv: host, name });
      }
    }));
    if (found.length) { await chrome.storage.local.set(found[0]); return found[0]; }
  }
  return null;
}

/** Send a page, a stream or an AceStream link to the TV. */
export async function send({ url, title = '', referer = '' }) {
  const { tv, engine } = await settings();
  if (!tv) throw new TvError('errorNoTv');
  const id = aceId(url);
  if (id && !engine) throw new TvError('errorNoEngine');
  const target = id ? aceUrl(id, engine) : url;
  if (!isHttp(target)) throw new TvError('errorLink');
  const body = { url: target, title };
  if (!id && isHttp(referer) && referer !== target) body.referer = referer;
  let response;
  try {
    response = await fetch(`http://${tv}${mediaType(target) ? '/play' : '/open'}`, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
      signal: AbortSignal.timeout(8000), credentials: 'omit',
    });
  } catch { throw new TvError('errorOffline', tv); }
  if (response.status === 409) throw new TvError('errorPermission');
  if (!response.ok) throw new TvError('errorHttp', String(response.status));
}
