import assert from 'node:assert/strict';
import fs from 'node:fs';
import test from 'node:test';
import { aceId, address, mediaType, networks, sortStreams } from '../lib.js';

test('only the path decides whether a link is a stream', () => {
  assert.equal(mediaType('https://cdn.example/live.M3U8?sig=a.b'), 'm3u8');
  assert.equal(mediaType('https://cdn.example/film.mp4'), 'mp4');
  for (const url of ['https://example.org/watch?src=film.mp4', 'https://video.mp4/', 'https://cdn.example/1.ts', 'blob:https://a.b/c.mp4', 'nonsense'])
    assert.equal(mediaType(url), null, url);
});
test('addresses', () => {
  assert.equal(address(' http://192.168.0.5/ '), '192.168.0.5:8765');
  assert.equal(address('tv.local:80'), 'tv.local:80');
  assert.equal(address('192.168.0.9', 6878), '192.168.0.9:6878');
  assert.equal(address('[fe80::1]'), '[fe80::1]:8765');
  for (const bad of ['', 'a b', 'host/path', 'user@host', 'host:0', 'host:70000', 'host:']) assert.equal(address(bad), null, bad);
});
test('AceStream IDs', () => {
  const id = 'a1'.repeat(20);
  assert.equal(aceId(`acestream://${id}?x=1`), id);
  assert.equal(aceId(id), id);
  assert.equal(aceId('acestream://short'), null);
  assert.equal(aceId('https://example.org/' + id), null);
});
test('playlists go first and known networks are searched first', () => {
  assert.deepEqual(sortStreams([{ url: 'http://a/1.mp4' }, { url: 'http://a/2.m3u8' }]).map(({ url }) => url), ['http://a/2.m3u8', 'http://a/1.mp4']);
  assert.equal(networks(['192.168.7.3:8765', ''])[0], '192.168.7');
  assert.equal(networks(['192.168.1.3:8765']).filter((item) => item === '192.168.1').length, 1);
});
test('both languages have every text the code uses', () => {
  const read = (name) => fs.readFileSync(new URL(`../${name}`, import.meta.url), 'utf8');
  const [en, uk] = ['en', 'uk'].map((lang) => Object.keys(JSON.parse(read(`_locales/${lang}/messages.json`))));
  assert.deepEqual(en, uk);
  const code = ['popup.html', 'popup.js', 'background.js', 'tv.js', 'manifest.json'].map(read).join('\n');
  const used = [...code.matchAll(/(?:text\(|TvError\(|data-text="|data-placeholder="|__MSG_)'?([a-zA-Z]+)/g)].map(([, name]) => name)
    .filter((name) => name !== 'el' && name !== 'key');
  for (const name of used) assert.ok(en.includes(name), name);
});
