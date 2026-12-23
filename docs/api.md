# HTTP API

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

`/play` sends a URL directly to Media3, including URLs without a file extension. Legacy `player` fields are ignored. HTTP `202` confirms the request was queued. HTTP `409` means that Android 10 or later does not let the TV app open windows: allow it to display over other apps.

Requests use a UTF-8 JSON body with `Content-Length` in bytes (maximum 16 KiB); chunked request bodies are not supported. The receiver bounds concurrent clients and applies a five-second socket read timeout.


Send a link with automatic routing:

```sh
curl -X POST http://TV_IP:8765/open \
  -H 'Content-Type: application/json' \
  -d '{"url":"https://example.org/player"}'
```

`/open` routes known media paths and AceStream engine streams to Media3 and opens other URLs in WebView. Query parameters and fragments do not affect this decision. Both endpoints accept an optional `title` and HTTP(S) `referer`. The phone forwards the Android Share subject and explicit web referrer when available. Browser sessions and cookies are not copied from the phone.
