// Shared by the background worker and the popup. No Chrome API here, so it can be tested in Node.
export const PORT = 8765;
const MEDIA = new Set(['m3u8', 'mpd', 'mp4', 'm4v', 'mkv', 'webm', 'mov', 'avi']);

export const isHttp = (value) => {
  try { return ['http:', 'https:'].includes(new URL(value).protocol); } catch { return false; }
};

/** The file extension of a stream the TV can play, or null. Only the path counts, as in the TV app. */
export function mediaType(value) {
  if (!isHttp(value)) return null;
  const type = new URL(value).pathname.replace(/\/+$/, '').split('.').pop().toLowerCase();
  return MEDIA.has(type) ? type : null;
}

/** "192.168.0.5", "http://tv.local:8765/" → "192.168.0.5:8765"; null when it is not an address. */
export function address(value, defaultPort = PORT) {
  const raw = value.trim().replace(/^https?:\/\//i, '').replace(/\/+$/, '');
  if (!raw || raw.endsWith(':') || /[\s/?#@]/.test(raw)) return null;
  try {
    const url = new URL(`http://${raw}`);
    // URL drops port 80, so read the port from the text.
    const port = Number(raw.match(/:(\d+)$/)?.[1] ?? defaultPort);
    return url.hostname && port > 0 && port < 65536 ? `${url.hostname}:${port}` : null;
  } catch { return null; }
}

/** The ID in an acestream:// link or a bare content ID. */
export function aceId(value) {
  const id = value.trim().replace(/^acestream:(\/\/)?/i, '').split(/[/?]/)[0];
  return /^acestream:/i.test(value.trim()) ? (/^[a-z0-9]{20,128}$/i.test(id) ? id : null)
    : /^[a-f0-9]{40}$/i.test(id) ? id : null;
}

export const aceUrl = (id, engine) =>
  `http://${engine}/ace/manifest.m3u8?id=${id}&hlc=1&transcode_audio=0&transcode_mp3=0&transcode_ac3=0`;

/** Playlists first: a page may also load pieces of the same video as separate files. */
export const sortStreams = (streams) => {
  const rank = ({ url }) => (['m3u8', 'mpd'].includes(mediaType(url)) ? 0 : 1);
  return [...streams].sort((a, b) => rank(a) - rank(b));
};

/** Home networks to look for the TV in: those already known, then the usual ones of routers. */
export function networks(known = []) {
  const found = known.map((item) => item?.match(/^(\d+\.\d+\.\d+)\.\d+(:|$)/)?.[1]).filter(Boolean);
  return [...new Set([...found, '192.168.0', '192.168.1', '192.168.31', '192.168.100', '192.168.88',
    '192.168.50', '192.168.2', '192.168.178', '10.0.0'])];
}
