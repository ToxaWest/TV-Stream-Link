# How the TV browser works

Share a page with **Send to TV**. Use the cursor to select an episode, press a site's Play button or interact with its player. A page may expose no stream URLs until you start its video.

Detected streams appear in **Streams** and are added to the list live while the page remains open. Duplicate URLs are merged. Finding a stream never starts the built-in player automatically: select an entry to play it.

For links that require a referring page, expand **Source page** to enter its URL. The address is sent only with that request. Share also forwards an explicit HTTP(S) Android referrer when supplied by the sending app; normal sharing usually contains only the destination URL, so its source cannot be inferred. No domain-specific rules are used.

Before starting Media3, the browser unloads the page and its iframes to stop web media downloads and release the decoder. The discovered list and captured playback headers are retained; discovery stops until you return to the page. If the chosen stream fails after limited retries, the original page reloads with its Referer for web playback.

## Refreshing and compatibility

**Refresh streams** clears the list and rescans media elements and recorded media resource URLs in the current page and its frames; future media requests are also detected. Existing captured headers are retained when the same URL is found again. **Reload page** clears the list and reloads the page with its explicit Referer. From native playback, either refresh action first returns to the page because it was unloaded during the handoff.

The browser uses the TV's installed Android System WebView. It supports nested frames and open shadow roots. JavaScript, DOM storage, autoplay, mixed content and third-party cookies are enabled. Its user agent uses the installed Chromium version with WebView-specific `wv` and `Version/4.0` markers removed.

New windows and external app navigation are blocked; HTTP(S) redirects in the current window remain allowed. Some intrusive HTML overlays are removed heuristically. These settings do not guarantee playback on sites requiring authentication, CAPTCHA or DRM.
