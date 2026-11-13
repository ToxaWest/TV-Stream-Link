// Detect streams that custom players expose only as blob: URLs in the DOM.
const mediaUrl = /\.(m3u8|mpd|mp4|m4s|ts)(?:$|[?#])/i;
const announced = new Set();
const nativePort = browser.runtime.connectNative('tvcontrols');
const emit = (payload) => browser.runtime.sendNativeMessage('tvcontrols', payload).catch(() => {});
const framePorts = new Set();
browser.runtime.onConnect.addListener((port) => {
  if (port.name !== 'frame-control') return;
  framePorts.add(port);
  port.onDisconnect.addListener(() => framePorts.delete(port));
});
browser.runtime.onMessage.addListener((message) => {
  if (message?.type === 'native') emit(message.payload);
});
nativePort.onMessage.addListener((message) => {
  if (message?.type === 'pausePage' || message?.type === 'resumePage') {
    framePorts.forEach((port) => port.postMessage(message));
  }
});
browser.webRequest.onBeforeRequest.addListener((details) => {
  if (!mediaUrl.test(details.url) || announced.has(details.url)) return;
  announced.add(details.url);
  // Segments (.ts/.m4s) are not playable standalone. Only manifests and MP4
  // are handed to ExoPlayer; their request proves that the enclosing player is real.
  if (/\.(m3u8|mpd|mp4)(?:$|[?#])/i.test(details.url)) {
    browser.cookies.getAll({ url: details.url }).then((cookies) => {
      emit({
        type: 'networkCandidate', url: details.url, frame: details.originUrl || details.documentUrl || '',
        cookie: cookies.map((cookie) => `${cookie.name}=${cookie.value}`).join('; ')
      });
    }).catch(() => {});
  }
}, { urls: ['<all_urls>'] });
