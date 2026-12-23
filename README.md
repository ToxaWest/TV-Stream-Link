<div align="center">

<img src="docs/icon.svg" width="108" alt="">

# TV Stream Link

**Found a video on your phone? Watch it on the TV.**

Share a link from any Android app, and it opens on Android TV: in a real video player if it is a stream, in a browser made for the remote if it is a page.<br>
Links go straight to the TV over your home network. No cloud, no account, no ads.

[![Release](https://img.shields.io/github/v/release/ToxaWest/TV-Stream-Link?color=14B8A6&label=release)](https://github.com/ToxaWest/TV-Stream-Link/releases/latest)
[![Build](https://img.shields.io/github/actions/workflow/status/ToxaWest/TV-Stream-Link/build.yml?branch=main&label=build)](https://github.com/ToxaWest/TV-Stream-Link/actions/workflows/build.yml)
[![Android TV 9+](https://img.shields.io/badge/Android%20TV-9%2B-3DDC84?logo=android&logoColor=white)](#install)
[![License: GPL v3](https://img.shields.io/badge/license-GPLv3-blue)](LICENSE)

**[Download the latest version](https://github.com/ToxaWest/TV-Stream-Link/releases/latest)**

</div>

## How it works

<p align="center"><img src="docs/how-it-works.svg" width="480" alt="The phone or the computer sends a link over the home network to the receiver on the TV. It opens videos and streams in the built-in player and web pages in the built-in browser, which passes streams it finds to the player."></p>

<p align="center">
  <img src="docs/phone.png" width="270" alt="Phone app: the chosen TV, a field for the link and the Send to TV button">
  &nbsp;&nbsp;
  <img src="docs/acestream.png" width="270" alt="AceStream settings: engine host, port, format and audio options">
</p>

## Features

- **Share from anywhere.** Use Android Share or paste a link. The phone finds the TV by itself.
- **A real player.** Direct links to MP4, MKV, WebM, HLS and DASH play in Media3, with seeking and a choice of quality. What plays depends on the codecs of the TV.
- **A browser for the remote.** The arrows move a cursor, OK clicks. Streams found on the page are listed, and any of them can be opened in the player.
- **AceStream.** Send a Content ID or an `acestream://` link. It needs an AceStream engine that the TV can reach.
- **Out of the way.** The receiver has no tile in the launcher, starts with the TV, and closes the browser completely when you leave it.
- **Small.** The phone app is under 100 KB, the TV app under 2 MB.
- **From the computer too.** The [Chrome extension](#chrome-extension) sends pages and the videos found on them.
- **Open to scripts.** Anything in your network can send a link with [one HTTP request](docs/api.md).
- English and Ukrainian.

## Install

| | Download | Needs |
| --- | --- | --- |
| 📺 TV | [tv-release.apk](https://github.com/ToxaWest/TV-Stream-Link/releases/latest/download/tv-release.apk) | Android TV 9 or later |
| 📱 Phone | [phone-release.apk](https://github.com/ToxaWest/TV-Stream-Link/releases/latest/download/phone-release.apk) | Android 6 or later |

1. **On the TV**, install the APK and press **Open** once in the installer. This turns the receiver on. There is no tile in the launcher, that is intended. After a restart it starts by itself. On Android 10 and later, also allow it to display over other apps when asked: without this, Android does not let links open. If Google Play Protect says that the app was built for an older version of Android, choose **Install anyway**.
2. **On the phone**, install the APK and connect to the same network. Choose the TV, or enter `TV_IP:8765` by hand.
3. Paste a link and tap **Send to TV**, or choose **Send to TV** in the Share menu of any app.

New versions install over the old ones. [Obtainium](https://github.com/ImranR98/Obtainium) can watch this page and offer updates.

<details>
<summary>The receiver does not start, or there was no Open button</summary>

Turn it on through ADB:

```sh
adb connect TV_IP:5555
adb -s TV_IP:5555 shell am start -n com.acestreamtvlink.tv/.ActivationActivity
```

If the TV has no setting for displaying over other apps:

```sh
adb -s TV_IP:5555 shell appops set com.acestreamtvlink.tv SYSTEM_ALERT_WINDOW allow
```

</details>

<details>
<summary>Upgrading from the version with a separate browser app</summary>

Install the combined `tv-release.apk` over the existing receiver. Update the TV first so it can route links from the new phone app. Older clients can still use both LAN endpoints.

The old standalone `com.acestreamtvlink.browser` app is no longer used. To remove it if it is not visible in the TV's app list:

```sh
adb -s TV_IP:5555 uninstall com.acestreamtvlink.browser
```

Uninstalling removes the old browser's data. Its website cookies and sessions are not automatically transferred into the combined TV app.

</details>

## Chrome extension

Send the open page, a link or a video found on the page from the computer. Works in Chrome, Edge, Brave and other browsers based on Chromium 123 or later.

<img src="docs/extension.png" width="340" alt="The extension: the chosen TV, the Send this page button and two videos found on the page">

1. Download [chrome-extension.zip](https://github.com/ToxaWest/TV-Stream-Link/releases/latest/download/chrome-extension.zip) and unpack it to a folder you will keep: the browser runs the extension from there.
2. Open `chrome://extensions` and turn on **Developer mode** at the top right.
3. Click **Load unpacked** and choose the `tv-stream-link-extension` folder.
4. Pin the extension: the puzzle icon on the toolbar, then the pin.
5. Click its icon and press **Find the TV**, or enter the address of the TV. The computer has to be in the same network.

Then:

- **The icon** shows the videos found on the page. Choose one, and the TV plays it without opening the page. If the list is empty, start the video on the page first.
- **Send this page to TV** opens the page in the browser of the TV. Use it when a video from the list does not play: some sites allow it only on their own page.
- **Right-click** a page, a link or a video and choose **Send to TV**.

To update, unpack the new version over the old folder and press the reload arrow on `chrome://extensions`. The browser asks for access to all sites because a video can be on any of them. The extension sends nothing anywhere except to your TV.

## Phone

- The TV is chosen automatically when it is the only one found. Tap its row to change it, search again or enter an address.
- If the saved address stops answering, the phone looks for the TV again.
- **Source page** is for sites that need a Referer. It is sent only with that link and is not saved.
- AceStream is configured in the menu at the top right: engine address, port, transcoding and preferred audio language.
- The phone does not look into web pages. To find a stream, open the page on the TV.

## TV remote

Only arrows, **OK** and **Back** are needed; a Menu button is optional.

| Control | Web page | Built-in player |
| --- | --- | --- |
| Arrows | Move the cursor; scroll at the top or bottom edge | Left/right seek 10 seconds when supported. Down shows the controls, then moves to streams, quality and settings; up returns |
| Hold an arrow | Accelerate cursor movement | Normal remote key repeat |
| OK | Click under the cursor | Play/pause or activate the focused control |
| Hold Back | Open the live stream list | Open the stream list for a web page |
| Short Back | Close the browser process | Return to the page or exit a direct video |
| Home | Leave the browser in the background and pause playback | Leave the player in the background and pause playback |

The **Streams** button opens the same list: on a page, click it with the cursor; in the player, it is in the bottom row. **Quality**, next to it, offers automatic selection and the available video tracks of a master playlist; it appears when more than one supported video track is available. The player uses a black background. Seeking is available for seekable media; previous/next stream buttons are hidden.

Returning from the player reloads the page at its saved scroll position. Reloading does not preserve a site's selected episode or web-video position.

### Finding a stream on a page

1. Send the page to the TV and start its video, as you would with a mouse. Many pages have no stream until then.
2. Hold **Back** or press **Streams** on the screen, and choose an entry. Nothing starts by itself.
3. **Back** returns to the page.

Pages that need a sign-in, a CAPTCHA or DRM may not work. [How the browser works](docs/browser.md) has the details.

## Security

The receiver has no password: anyone in your network can send a link to the TV. Keep port `8765` inside the network and do not forward it to the internet. Requests from web pages are rejected.

## More

- [HTTP API](docs/api.md): send links from a computer or a script
- [How the browser works](docs/browser.md)
- [Building, structure and releasing](docs/development.md)

Also for the TV: [TV Remote](https://github.com/ToxaWest/tv-remote) controls Android TV from Quick Settings, and [JBL Remote](https://github.com/ToxaWest/jbl-ir) controls a JBL Bar Studio soundbar.

## License

[GNU General Public License v3.0](LICENSE). You may use, change and share the apps. If you distribute a changed version, its source code has to be open under the same license.
