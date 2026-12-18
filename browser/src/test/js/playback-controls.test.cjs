const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const assets = path.resolve(__dirname, '../../main/assets/tv_controls');
const listeners = {};
const timers = [];
const intervals = [];
let fullWalks = 0;
const delivered = [];
const window = {TVLink: {postMessage() {}}, addEventListener() {}};
const receive = message => window.__tvControl(message.type);
let plays = 0;
let pauses = 0;
const video = {
  isConnected: true, currentSrc: '', src: '', muted: true,
  querySelector: () => null,
  getBoundingClientRect: () => ({width: 1280, height: 720}),
  play: () => { plays++; return Promise.resolve(); },
  pause: () => { pauses++; },
};
const document = {
  documentElement: {}, title: 'Test',
  addEventListener(type, listener) { listeners[type] = listener; },
  querySelectorAll(selector) { if (selector === "*") fullWalks++; return selector === 'video' || selector === 'video, audio' ? [video] : selector === 'iframe, frame' ? [{contentWindow: {postMessage(message) {delivered.push(message.tvLinkControl)}}}] : []; },
};
vm.runInNewContext(fs.readFileSync(path.join(assets, 'controls.js'), 'utf8'), {
  document, window, location: {href: 'https://example.test/player'},
  innerWidth: 1280, innerHeight: 720,
  getComputedStyle: () => ({display: 'block', visibility: 'visible', opacity: '1'}),
  MutationObserver: class { observe() {} },
  setTimeout(fn) { timers.push(fn); }, setInterval(fn) { intervals.push(fn); },
});

receive({type: 'resumePage'});
assert.equal(plays, 1, 'Recovery can start a web video detected before its first play event');
plays = 0;
listeners.play({target: video});
assert.equal(pauses, 0, 'Detecting web playback must not pause it');
receive({type: 'pausePage'});
assert.equal(pauses, 1, 'Native takeover pauses web playback');
timers.forEach(fn => fn());
assert.equal(plays, 0, 'Autoplay must not restart web audio during native playback');
listeners.play({target: video});
assert.equal(pauses, 2, 'A site cannot restart audio behind the native player');
receive({type: 'resumePage'});
assert.equal(plays, 1, 'Native failure resumes the previously playing web video');

const initialWalks = fullWalks;
for (let i = 0; i < 10; i++) intervals.forEach(fn => fn());
assert.equal(fullWalks, initialWalks, 'Repeated source scans must not walk every DOM element');

assert.ok(delivered.includes('resumePage'), 'Recovery must reach nested player frames');
console.log('WebView playback controls and iframe recovery: passed');
