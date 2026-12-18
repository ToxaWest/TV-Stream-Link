// Runs in every frame, including cross-origin player iframes.
(() => {
  if (window.__tvControlsInstalled) return;
  window.__tvControlsInstalled = true;
  const notifyNative = (type, extra = {}) => {
    try { window.TVLink.postMessage(JSON.stringify({ type, frame: location.href, ...extra })); } catch (_) {}
  };
  let nativePlayback = false;
  let lastPlayingMedia = null;
  const roots = new Set([document]);
  const observers = new Map();
  const changed = new Set();
  let sweepPending = false;
  const discoverRoots = (node) => {
    if (node.shadowRoot) watchRoot(node.shadowRoot);
    node.querySelectorAll?.('*').forEach(el => { if (el.shadowRoot) watchRoot(el.shadowRoot); });
  };
  const queueSweep = (node) => {
    changed.add(node);
    if (sweepPending) return;
    sweepPending = true;
    setTimeout(() => {
      sweepPending = false;
      const nodes = Array.from(changed); changed.clear();
      nodes.forEach(node => { discoverRoots(node); clearClickTraps(node); });
    }, 100);
  };
  const watchRoot = (root) => {
    if (observers.has(root)) return;
    roots.add(root);
    const observer = new MutationObserver(records => records.forEach(record => {
      record.addedNodes.forEach(node => { if (node.querySelectorAll) queueSweep(node); });
    }));
    observers.set(root, observer);
    observer.observe(root, {childList: true, subtree: true});
    discoverRoots(root);
    clearClickTraps(root);
  };
  // Cache roots rather than walking the whole DOM on every source report.
  const all = (selector) => {
    const found = [];
    for (const root of roots) {
      if (root.host && !root.host.isConnected) {
        observers.get(root)?.disconnect(); observers.delete(root); roots.delete(root);
      } else found.push(...root.querySelectorAll(selector));
    }
    return found;
  };
  window.__tvControl = (type) => {
    if (type === 'pausePage') {
      nativePlayback = true;
      all('video, audio').forEach((media) => media.pause());
    } else if (type === 'resumePage') {
      nativePlayback = false;
      const media = lastPlayingMedia?.isConnected ? lastPlayingMedia : videos()[0];
      if (media) media.play().catch(() => {});
    } else if (type === 'toggle') {
      const media = videos()[0];
      if (media && !media.paused) media.pause(); else playBest(true);
    } else if (type === 'scanSources') {
      reportSources();
      // Re-read resources already observed in this frame, including MSE manifests.
      if (typeof performance !== 'undefined') {
        performance.getEntriesByType('resource').forEach(({name}) => {
          if (/^https?:\/\//i.test(name) && /\.(m3u8|mpd|mp4)(?:$|[?#])/i.test(name)) {
            notifyNative('resource', {url: name});
          }
        });
      }
    }
    all('iframe, frame').forEach((frame) => {
      try { frame.contentWindow.postMessage({ tvLinkControl: type }, '*'); } catch (_) {}
    });
  };
  window.addEventListener('message', (event) => {
    if (event.source === window.parent && ['pausePage', 'resumePage', 'toggle', 'scanSources'].includes(event.data?.tvLinkControl)) {
      window.__tvControl(event.data.tvLinkControl);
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

  const clearClickTraps = (scope = document) => {
    const selector = '#localpp, [id*="popup" i], [id*="overlay" i]';
    const candidates = Array.from(scope.querySelectorAll(selector));
    if (scope.matches?.(selector)) candidates.push(scope);
    candidates.forEach((el) => {
      const s = getComputedStyle(el);
      const z = Number.parseInt(s.zIndex, 10);
      if (el.id === 'localpp' || (Number.isFinite(z) && z > 100000 && (s.position === 'absolute' || s.position === 'fixed'))) el.remove();
    });
  };

  const videos = () => all('video').filter(visible)
    .sort((a, b) => (b.getBoundingClientRect().width * b.getBoundingClientRect().height) - (a.getBoundingClientRect().width * a.getBoundingClientRect().height));

  const clickLikeRemote = (el) => {
    const options = { bubbles: true, cancelable: true, view: window };
    try { el.dispatchEvent(new PointerEvent('pointerdown', { ...options, pointerType: 'mouse', isPrimary: true })); } catch (_) {}
    el.dispatchEvent(new MouseEvent('mousedown', options));
    try { el.dispatchEvent(new PointerEvent('pointerup', { ...options, pointerType: 'mouse', isPrimary: true })); } catch (_) {}
    el.dispatchEvent(new MouseEvent('mouseup', options));
    el.dispatchEvent(new MouseEvent('click', options));
  };

  const playerButton = () => all(
    'button, [role="button"], input[type="button"], input[type="submit"], [class*="play" i], [id*="play" i], [aria-label*="play" i]'
  ).filter(visible).find((el) => /play|start|watch|запуск|воспроиз/i.test(
    `${el.textContent} ${el.getAttribute('aria-label')} ${el.value} ${el.className} ${el.id}`
  ));

  const playBest = (allowSyntheticClick = false) => {
    if (nativePlayback) return false;
    clearClickTraps();
    const video = videos()[0];
    if (video) {
      if (allowSyntheticClick) video.muted = false;
      const result = video.play();
      if (result) result.catch(() => {});
      // Fullscreen is allowed only during a genuine key gesture; this handler is one.
      const full = video.requestFullscreen || video.webkitRequestFullscreen;
      if (full && allowSyntheticClick) try { full.call(video)?.catch(() => {}); } catch (_) {}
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
  // Report playback from every frame to the TV shell.
  document.addEventListener('play', (event) => {
    if (nativePlayback) { event.target.pause(); return; }
    lastPlayingMedia = event.target;
    reportSources(); notifyNative('playing');
  }, true);
  document.addEventListener('pause', () => notifyNative('paused'), true);
  document.addEventListener('loadedmetadata', reportSources, true);
  document.addEventListener('canplay', reportSources, true);
  document.addEventListener('fullscreenchange', () => notifyNative(document.fullscreenElement ? 'fullscreen' : 'windowed'), true);

  const start = () => {
    watchRoot(document);
    // A component may attach its shadow root after its host is already connected.
    if (typeof Element !== 'undefined' && Element.prototype.attachShadow) {
      const attachShadow = Element.prototype.attachShadow;
      Element.prototype.attachShadow = function(options) {
        const root = attachShadow.call(this, options);
        if (options.mode === 'open') watchRoot(root);
        return root;
      };
    }
    setInterval(reportSources, 2000);
    // Sites that permit autoplay will start without a remote click; failures are harmless.
    setTimeout(() => playBest(false), 900);
    setTimeout(() => playBest(false), 3000);
  };
  if (document.documentElement) start(); else document.addEventListener('DOMContentLoaded', start, { once: true });
})();
