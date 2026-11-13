# TV Stream Link

TV Stream Link is a small local-network toolkit for sending a stream from an Android phone, macOS, or another LAN device to Android TV.

It contains three APKs:

- **phone** — Android 6+ client. Paste an HTTP URL, AceStream Content ID, or `acestream://` URL; choose a TV player; or use Android Share actions **Play on TV**, **Parse and play**, and **Open in TV Browser**.
- **tv** — hidden Android TV 9+ receiver. It starts a LAN HTTP receiver and does not appear in the Android TV launcher.
- **browser** — optional TV-only GeckoView browser. It opens web players and iframes, detects playable streams, and hands them to a fullscreen ExoPlayer overlay.

## Features

- TV player selection: Vimu, VLC, JustPlayer, UA Player, or Automatic.
- UA Player integration launches the separately installed [`com.lampaua.player`](https://github.com/Hlushok/lampaua-player) app with the stream URL and title. Install it on the TV first. Existing saved player selections are preserved.
- AceStream URL construction with configurable engine host, port, output, transcoding flags, and preferred audio language.
- mDNS TV discovery plus manual `TV_IP:8765` entry.
- Three distinct Android share targets:
  - **Play on TV** sends a stream to the selected TV player.
  - **Open in TV Browser** opens a web page or iframe in the GeckoView browser.
  - **Parse and play** checks a page on the phone and lets you choose a discovered stream to send to a TV player.
- A new request replaces the current one. The receiver closes its own browser, sends media pause to the active session, briefly takes audio focus, then starts the requested destination and releases its focus request. Android apps cannot force-stop third-party players, so Vimu/VLC/JustPlayer/UA Player must honour normal media/audio-focus behaviour.

## Parse and play

Share a page or media URL to **Parse and play**, or use the button below the main input. The phone checks static HTML, media elements, quoted inline-player URLs and accessible iframes, then shows a selectable stream list. Direct media URLs are available immediately. Nothing renders the page or executes its scripts: no WebView or Gecko engine is included in the phone parser.

A scan checks at most six pages, with iframe nesting limited to two levels, a 20-second time budget and a 2 MiB limit per page. Media segments are excluded and duplicate URLs are merged. Cancel stops the current scan. Selected streams are sent as ordinary URL/title/player requests using the existing TV player selection, without cookies or custom playback headers. Pages needing JavaScript, login, CAPTCHA or DRM remain a job for the TV browser; the scanner does not import cookies from the phone's browser.


## Why the browser APK is large

`browser-debug.apk` is intentionally much larger than the phone client and receiver (roughly 150 MB in debug builds). It embeds Mozilla GeckoView, including its browser engine, media stack, JavaScript runtime, and native libraries for Android TV's `armeabi-v7a` CPU.

Android System WebView would make the APK smaller, but it is not reliable enough for this use case: some live pages and cross-origin iframe players work in Gecko yet fail or render incorrectly in WebView. GeckoView also lets the browser keep the page's cookies and referrer while detecting the actual media request, then pass that stream to the fullscreen ExoPlayer overlay. This is necessary for streams that otherwise return `403` outside their original iframe context.

The browser fully exits and releases its Gecko processes when the user leaves it or when playback is moved to an external TV player, so the size is an installation/download cost rather than permanent RAM usage.

While using the browser's native player, the page remains loaded for recovery. Web playback is paused only once native playback is ready. Transient failures get up to three attempts per stream; updated request headers reset that budget. If native playback cannot start, the browser resumes the page's own player.

## Build requirements

- Android SDK Platforms 34 and 35, and Build Tools 34 (Gradle installs missing SDK components)
- JDK 17
- GeckoView `134.0.20250113121357`, downloaded from Mozilla's Maven repository by Gradle

```sh
./gradlew :phone:assembleDebug :tv:assembleDebug :browser:assembleDebug
```

Debug APKs are produced in:

```text
phone/build/outputs/apk/debug/phone-debug.apk
tv/build/outputs/apk/debug/tv-debug.apk
browser/build/outputs/apk/debug/browser-debug.apk
```

## Releases

APK files are build artefacts and are deliberately ignored by Git. Publish `phone-debug.apk`, `tv-debug.apk`, and `browser-debug.apk` (or signed release builds) as assets of a GitHub Release; do not commit them to the repository. The included `.gitignore` enforces this policy.

## Installation

1. Install `tv-debug.apk` on Android TV.
2. It intentionally has no Android TV launcher tile. In the file manager choose **Open** once after installation to activate its receiver. If needed, use ADB:

   ```sh
   adb connect TV_IP:5555
   adb shell am start -n com.acestreamtvlink.tv/.ActivationActivity
   ```

   After that it starts after TV boot and listens on port `8765`.

3. Install `browser-debug.apk` if you want **Open in TV Browser**.
4. Install `phone-debug.apk`, enter or discover the TV receiver, and configure the AceStream engine reachable from the TV.

## LAN API

The receiver intentionally has no authentication. Keep port `8765` inside your trusted LAN; do not expose it to the internet.

```sh
curl http://TV_IP:8765/health
```

Start a player from macOS or another device:

```sh
curl -X POST http://TV_IP:8765/play \
  -H 'Content-Type: application/json' \
  -d '{"url":"http://ENGINE_IP:6878/ace/manifest.m3u8?id=CONTENT_ID","player":"auto","title":"Example stream"}'
```

`player` accepts `vimu`, `vlc`, `just`, `ua`, or `auto`. UA Player also accepts the aliases `uaplayer`, `ua_player`, `lampaua`, `lampaua-player`, and `com.lampaua.player`.

Automatic tries installed players in this order: Vimu, VLC, JustPlayer, UA Player. Explicitly selecting an uninstalled player returns HTTP `409`; an unknown player ID returns HTTP `422`.

For UA Player, send the same request with `"player":"ua"`. HTTP `202` confirms that the request was queued, not that playback has started successfully.

Requests use a UTF-8 JSON body with `Content-Length` in bytes (maximum 16 KiB); chunked request bodies are not supported. The receiver bounds concurrent clients and applies a five-second socket read timeout.


Open a web page in the optional TV browser:

```sh
curl -X POST http://TV_IP:8765/open \
  -H 'Content-Type: application/json' \
  -d '{"url":"https://example.org/player"}'
```
