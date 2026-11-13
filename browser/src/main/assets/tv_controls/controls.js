// Runs in every frame, including cross-origin player iframes.
(() => {
  const notifyNative = (type, extra = {}) => {
    try { browser.runtime.sendNativeMessage('tvcontrols', { type, frame: location.href, ...extra }); } catch (_) {}
  };
  const controlPort = browser.runtime.connect({ name: 'frame-control' });
  let nativePlayback = false;
  let lastPlayingMedia = null;
  controlPort.onMessage.addListener((message) => {
    if (message?.type === 'pausePage') {
      nativePlayback = true;
      document.querySelectorAll('video, audio').forEach((media) => media.pause());
    } else if (message?.type === 'resumePage') {
      nativePlayback = false;
      const media = lastPlayingMedia?.isConnected ? lastPlayingMedia : videos()[0];
      if (media) media.play().catch(() => {});
    }
  });

  const reportSources = () => {
    const pageArea = Math.max(1, innerWidth * innerHeight);
    videos().forEach((video) => {
      const source = video.currentSrc || video.src || video.querySelector('source')?.src;
      const rect = video.getBoundingClientRect();
      const area = rect.width * rect.height;
      // Ads and tracking pixels are normally tiny. A stream candidate must occupy
      // a material part of its frame; the native side repeats this guard.
      if (source && !source.startsWith('blob:') && area >= pageArea * 0.18) {
        notifyNative('candidate', { url: source, title: document.title, width: rect.width, height: rect.height, area });
      }
    });
  };
  const visible = (el) => {
    const r = el.getBoundingClientRect();
    const s = getComputedStyle(el);
    return r.width > 24 && r.height > 24 && s.display !== 'none' && s.visibility !== 'hidden' && Number(s.opacity || 1) > 0;
  };

  const clearClickTraps = () => {
    document.querySelectorAll('#localpp, [id*="popup" i], [id*="overlay" i]').forEach((el) => {
      const s = getComputedStyle(el);
      const z = Number.parseInt(s.zIndex, 10);
      if (el.id === 'localpp' || (Number.isFinite(z) && z > 100000 && (s.position === 'absolute' || s.position === 'fixed'))) el.remove();
    });
  };

  const videos = () => Array.from(document.querySelectorAll('video')).filter(visible)
    .sort((a, b) => (b.getBoundingClientRect().width * b.getBoundingClientRect().height) - (a.getBoundingClientRect().width * a.getBoundingClientRect().height));

  const clickLikeRemote = (el) => {
    const options = { bubbles: true, cancelable: true, view: window };
    try { el.dispatchEvent(new PointerEvent('pointerdown', { ...options, pointerType: 'mouse', isPrimary: true })); } catch (_) {}
    el.dispatchEvent(new MouseEvent('mousedown', options));
    try { el.dispatchEvent(new PointerEvent('pointerup', { ...options, pointerType: 'mouse', isPrimary: true })); } catch (_) {}
    el.dispatchEvent(new MouseEvent('mouseup', options));
    el.dispatchEvent(new MouseEvent('click', options));
  };

  const playerButton = () => Array.from(document.querySelectorAll(
    'button, [role="button"], input[type="button"], input[type="submit"], [class*="play" i], [id*="play" i], [aria-label*="play" i]'
  )).filter(visible).find((el) => /play|start|watch|запуск|воспроиз/i.test(
    `${el.textContent} ${el.getAttribute('aria-label')} ${el.value} ${el.className} ${el.id}`
  ));

  const playBest = (allowSyntheticClick = false) => {
    if (nativePlayback) return false;
    clearClickTraps();
    const video = videos()[0];
    if (video) {
      video.muted = false;
      const result = video.play();
      if (result) result.catch(() => {});
      // Fullscreen is allowed only during a genuine key gesture; this handler is one.
      const full = video.requestFullscreen || video.webkitRequestFullscreen;
      if (full) try { full.call(video); } catch (_) {}
      return true;
    }
    const candidate = playerButton();
    if (candidate && allowSyntheticClick) { clickLikeRemote(candidate); return true; }
    return false;
  };

  document.addEventListener('keydown', (event) => {
    if (event.key !== 'Enter' && event.key !== ' ' && event.key !== 'MediaPlayPause') return;
    if (playBest(true)) { event.preventDefault(); event.stopPropagation(); }
  }, true);
  // Gecko's MediaSession callback is not emitted by every custom iframe player.
  // Native messaging gives the TV shell the authoritative HTML5 play/pause signal.
  document.addEventListener('play', (event) => {
    if (nativePlayback) { event.target.pause(); return; }
    lastPlayingMedia = event.target;
    reportSources(); notifyNative('playing');
  }, true);
  document.addEventListener('pause', () => notifyNative('paused'), true);
  document.addEventListener('loadedmetadata', reportSources, true);
  document.addEventListener('canplay', reportSources, true);
  document.addEventListener('fullscreenchange', () => notifyNative(document.fullscreenElement ? 'fullscreen' : 'windowed'), true);

  const observer = new MutationObserver(clearClickTraps);
  const start = () => {
    clearClickTraps();
    observer.observe(document.documentElement, { childList: true, subtree: true });
    setInterval(reportSources, 2000);
    // Sites that permit autoplay will start without a remote click; failures are harmless.
    setTimeout(() => playBest(false), 900);
    setTimeout(() => playBest(false), 3000);
  };
  if (document.documentElement) start(); else document.addEventListener('DOMContentLoaded', start, { once: true });
})();
