const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const assets = path.resolve(__dirname, '../../main/assets/tv_controls');
const listeners = {};
const timers = [];
let receive;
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
  querySelectorAll(selector) { return selector === 'video' || selector === 'video, audio' ? [video] : []; },
};
vm.runInNewContext(fs.readFileSync(path.join(assets, 'controls.js'), 'utf8'), {
  document, window: {}, location: {href: 'https://example.test/player'},
  innerWidth: 1280, innerHeight: 720,
  browser: {runtime: {
    connect: () => ({onMessage: {addListener(fn) { receive = fn; }}}),
    sendNativeMessage: () => Promise.resolve(),
  }},
  getComputedStyle: () => ({display: 'block', visibility: 'visible', opacity: '1'}),
  MutationObserver: class { observe() {} },
  setTimeout(fn) { timers.push(fn); }, setInterval() {},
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

let onNativeMessage;
let onFrameConnect;
const delivered = [];
vm.runInNewContext(fs.readFileSync(path.join(assets, 'network.js'), 'utf8'), {
  browser: {
    runtime: {
      connectNative: () => ({onMessage: {addListener(fn) { onNativeMessage = fn; }}}),
      sendNativeMessage: () => Promise.resolve(),
      onConnect: {addListener(fn) { onFrameConnect = fn; }},
      onMessage: {addListener() {}},
    },
    webRequest: {onBeforeRequest: {addListener() {}}},
  },
});
for (let frame = 0; frame < 2; frame++) {
  onFrameConnect({name: 'frame-control', onDisconnect: {addListener() {}},
    postMessage(message) { delivered.push([frame, message.type]); }});
}
onNativeMessage({type: 'resumePage'});
assert.deepEqual(delivered, [[0, 'resumePage'], [1, 'resumePage']], 'Recovery must reach nested player frames');
console.log('Playback controls and cross-frame recovery: passed');
