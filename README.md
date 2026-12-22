# TV Stream Link

TV Stream Link is a small local-network toolkit for sending a stream from an Android phone, macOS, or another LAN device to Android TV.

It contains two APKs:

- **phone** — Android client. Send an HTTP URL, AceStream Content ID, or `acestream://` URL to the TV, including through Android Share.
- **tv** — hidden Android TV 9+ receiver with the built-in WebView browser and Media3 player. It starts a LAN HTTP receiver and does not appear in the Android TV launcher.

The TV APK includes the receiver, browser and built-in player. Closing the browser releases its process and leaves the receiver available for the next link.

## Getting started

1. Install `tv-release.apk` on Android TV and choose **Open** once in the installer or file manager to activate the receiver. It intentionally has no Android TV launcher tile. After activation, it also starts when the TV boots.
2. Install `phone-release.apk` on your phone. Connect both devices to the same local network, then select the TV discovered in the app or enter `TV_IP:8765` manually.
3. Paste a link and tap **Send to TV**, or use the same action in Android Share. Configure an AceStream engine only if you use AceStream links; it must be reachable by the TV.

If the receiver needs activating through ADB:

```sh
adb connect TV_IP:5555
adb -s TV_IP:5555 shell am start -n com.acestreamtvlink.tv/.ActivationActivity
```

The phone re-discovers the selected TV when its saved address stops responding. If no TV was selected, discovery can use the only receiver found on the network.

## Features

- The TV plays direct video links (including MP4, MKV, WebM, HLS and DASH) in Media3. Playback depends on the codecs available on the TV.
- Other links open in the built-in browser. Choose a detected stream to switch to Media3.
- AceStream URL construction with configurable engine host, port, output, transcoding flags, and preferred audio language.
- mDNS TV discovery plus manual `TV_IP:8765` entry.
- mDNS advertises the TV name, service type and port; `/health` returns availability and the TV model.
- Sending another link replaces the current page or video.

## Phone app

The main screen has a compact TV selector, a link field with Paste and Clear actions and one **Send to TV** button. The app follows the system light or dark theme and uses the system accent on Android 12 and later.

The phone and TV interfaces support English and Ukrainian. They follow the device language, with English as the fallback for other languages.

The TV is selected automatically when it is the only discovered receiver and no address has been saved. Tap the TV row to change devices, search again or enter an address manually. Configure AceStream in the top-right settings menu.

Expand **Source page** only when a site needs a Referer. This field is not saved as a global setting. Status messages appear only after sending or when an action fails.

The phone does not parse web pages. For stream discovery, open the page in the TV browser and select a detected stream there.

## TV browser

Share a page with **Send to TV**. Use the cursor to select an episode, press a site's Play button or interact with its player. A page may expose no stream URLs until you start its video.

Detected streams appear in **Потоки** and are added to the list live while the page remains open. Duplicate URLs are merged. Finding a stream never starts the built-in player automatically: select an entry to play it.

For links that require a referring page, expand **Source page** to enter its URL. The address is sent only with that request. Share also forwards an explicit HTTP(S) Android referrer when supplied by the sending app; normal sharing usually contains only the destination URL, so its source cannot be inferred. No domain-specific rules are used.

Before starting Media3, the browser unloads the page and its iframes to stop web media downloads and release the decoder. The discovered list and captured playback headers are retained; discovery stops until you return to the page. If the chosen stream fails after limited retries, the original page reloads with its Referer for web playback.

### Remote controls

Only arrows, **OK** and **Back** are needed; a Menu button is optional.

| Control | Web page | Built-in player |
| --- | --- | --- |
| Arrows | Move the cursor; scroll at the top or bottom edge | Left/right seek 10 seconds when supported. Up selects quality or streams. Down shows controls, then moves to settings |
| Hold an arrow | Accelerate cursor movement | Normal remote key repeat |
| OK | Click under the cursor | Play/pause or activate the focused control |
| Hold Back | Open the live stream list | Open the stream list for a web page |
| Short Back | Close the browser process | Return to the page or exit a direct video |
| Home | Leave the browser in the background and pause playback | Leave the player in the background and pause playback |

The on-screen **Потоки** button also opens the stream list. **Якість** offers automatic selection and the available video tracks of a master playlist; it appears when more than one supported video track is available. The player uses a black background. Seeking is available for seekable media; previous/next stream buttons are hidden.

Returning from the player reloads the page at its saved scroll position. Reloading does not preserve a site's selected episode or web-video position.

### Refresh and compatibility

**Оновити потоки** clears the list and rescans media elements and recorded media resource URLs in the current page and its frames; future media requests are also detected. Existing captured headers are retained when the same URL is found again. **Оновити сторінку** clears the list and reloads the page with its explicit Referer. From native playback, either refresh action first returns to the page because it was unloaded during the handoff.

The browser uses the TV's installed Android System WebView. It supports nested frames and open shadow roots. JavaScript, DOM storage, autoplay, mixed content and third-party cookies are enabled. Its user agent uses the installed Chromium version with WebView-specific `wv` and `Version/4.0` markers removed.

New windows and external app navigation are blocked; HTTP(S) redirects in the current window remain allowed. Some intrusive HTML overlays are removed heuristically. These settings do not guarantee playback on sites requiring authentication, CAPTCHA or DRM.

## Upgrading from the standalone browser

Install the combined `tv-release.apk` over the existing receiver. Update the TV first so it can route links from the new phone app. Older clients can still use both LAN endpoints.

The old standalone `com.acestreamtvlink.browser` app is no longer used. To remove it if it is not visible in the TV's app list:

```sh
adb -s TV_IP:5555 uninstall com.acestreamtvlink.browser
```

Uninstalling removes the old browser's data. Its website cookies and sessions are not automatically transferred into the combined TV app.

## Project structure

| Module | Output | Purpose |
| --- | --- | --- |
| `phone` | Phone APK | Link sending, Share and TV discovery |
| `tv` | Combined TV APK | Background LAN receiver, browser and player |
| `browser` | Android library included in `tv` | WebView UI, stream discovery and Media3 playback |
| `core` | Kotlin library included in both apps | Protocol constants, URL/address validation, AceStream links and HTTP parsing |

The receiver runs in the default `com.acestreamtvlink.tv` process. The browser activity uses `com.acestreamtvlink.tv:browser` and a separate task. Closing it destroys WebView and Media3, then terminates only the browser process. The receiver never terminates its own package to close the browser.

WebView debugging is enabled only in debug builds. The internal `web_only` Intent extra disables stream collection for web-playback diagnostics.

Phone discovery and Share use one mDNS implementation with serialized resolution. Multicast locks are limited to an active discovery session where the system does not already manage reception. Playback headers are merged without case-sensitive duplicates, and Media3 handles audio focus during native playback.

## Build requirements

- Android SDK Platforms 34 and 35, and Build Tools 34 (Gradle installs missing SDK components)
- JDK 17

```sh
./gradlew :phone:assembleDebug :tv:assembleDebug
```

Debug APKs are produced in:

```text
phone/build/outputs/apk/debug/phone-debug.apk
tv/build/outputs/apk/debug/tv-debug.apk
```

## Releases

Build release APKs with R8 code optimization, obfuscation and resource shrinking:

```sh
./gradlew :phone:assembleRelease :tv:assembleRelease
```

| Install on | Release APK |
| --- | --- |
| Phone | `phone/build/outputs/apk/release/phone-release.apk` |
| Android TV | `tv/build/outputs/apk/release/tv-release.apk` |

The `browser` library is built automatically as part of `tv`; it has no separate APK. Release builds are not debuggable, and WebView debugging is disabled.

Release signing must be configured explicitly. Set `TV_LINK_KEYSTORE`, `TV_LINK_KEY_ALIAS`, `TV_LINK_STORE_PASSWORD` and `TV_LINK_KEY_PASSWORD` in the environment, or add these entries to the ignored `local.properties` file:

```properties
release.storeFile=/path/to/original.keystore
release.keyAlias=your-alias
release.storePassword=your-store-password
release.keyPassword=your-key-password
```

Environment variables take precedence. Missing credentials stop a release build; there is no automatic debug-key fallback. Use the same original key as earlier APKs to preserve update compatibility, including if those APKs were signed with a debug keystore. Moving the configuration does not require changing that key.

### Releasing

GitHub Actions tests and builds every push to `main` and `dev`, with the signing key from the repository secrets `TV_LINK_KEYSTORE_BASE64`, `TV_LINK_KEY_ALIAS`, `TV_LINK_STORE_PASSWORD` and `TV_LINK_KEY_PASSWORD`. It fails if the key differs from the one of the earlier releases.

1. Raise `versionName` and `versionCode` in both `phone/build.gradle` and `tv/build.gradle`.
2. Push to `main`. When the build ends, a draft release with the APKs is on the Releases page.
3. Check the notes and publish it. The tag is created then.

To release by hand, publish `phone-release.apk` and `tv-release.apk` as GitHub Release assets. Keep each app module's `build/outputs/mapping/release/mapping.txt` with the corresponding release for decoding crash reports. APKs, build outputs and signing material are ignored by Git; do not commit them to the repository.

## LAN API

The receiver intentionally has no authentication. Keep port `8765` inside your trusted LAN; do not expose it to the internet.

Requests must use a Host matching the TV's local address, localhost, a single-label LAN hostname or a `.local` name, with the receiver port. Arbitrary public Host names are rejected. If an Origin is supplied, it must match the request's HTTP origin. POST requests require `Content-Type: application/json`; cross-origin browser requests and non-JSON form submissions are rejected. These checks do not authenticate other devices on the LAN.

```sh
curl http://TV_IP:8765/health
```

`/health` returns `ok` and the TV model as `name`. It does not return a list of installed players.

Start a player from macOS or another device:

```sh
curl -X POST http://TV_IP:8765/play \
  -H 'Content-Type: application/json' \
  -d '{"url":"http://ENGINE_IP:6878/ace/manifest.m3u8?id=CONTENT_ID","title":"Example stream"}'
```

`/play` sends a URL directly to Media3, including URLs without a file extension. Legacy `player` fields are ignored. HTTP `202` confirms the request was queued.

Requests use a UTF-8 JSON body with `Content-Length` in bytes (maximum 16 KiB); chunked request bodies are not supported. The receiver bounds concurrent clients and applies a five-second socket read timeout.


Send a link with automatic routing:

```sh
curl -X POST http://TV_IP:8765/open \
  -H 'Content-Type: application/json' \
  -d '{"url":"https://example.org/player"}'
```

`/open` routes known media paths and AceStream engine streams to Media3 and opens other URLs in WebView. Query parameters and fragments do not affect this decision. Both endpoints accept an optional `title` and HTTP(S) `referer`. The phone forwards the Android Share subject and explicit web referrer when available. Browser sessions and cookies are not copied from the phone.
