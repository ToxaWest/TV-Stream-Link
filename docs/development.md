# Development

## Structure

| Module | Output | Purpose |
| --- | --- | --- |
| `phone` | Phone APK | Link sending, Share and TV discovery |
| `tv` | Combined TV APK | Background LAN receiver, browser and player |
| `browser` | Android library included in `tv` | WebView UI, stream discovery and Media3 playback |
| `core` | Kotlin library included in both apps | Protocol constants, URL/address validation, AceStream links and HTTP parsing |

The Chrome extension is in `extension/`. It is plain JavaScript without a build step; `node --test extension/test/*.mjs` runs its tests, and releases contain it as `chrome-extension.zip`. Raise `version` in its `manifest.json` when it changes.

The receiver runs in the default `com.acestreamtvlink.tv` process. The browser activity uses `com.acestreamtvlink.tv:browser` and a separate task. Closing it destroys WebView and Media3, then terminates only the browser process. The receiver never terminates its own package to close the browser.

WebView debugging is enabled only in debug builds. The internal `web_only` Intent extra disables stream collection for web-playback diagnostics.

Phone discovery and Share use one mDNS implementation with serialized resolution. Multicast locks are limited to an active discovery session where the system does not already manage reception. Playback headers are merged without case-sensitive duplicates, and Media3 handles audio focus during native playback.

## Building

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

## Release builds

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

## Releasing

GitHub Actions tests and builds every push to `main` and `dev`, with the signing key from the repository secrets `TV_LINK_KEYSTORE_BASE64`, `TV_LINK_KEY_ALIAS`, `TV_LINK_STORE_PASSWORD` and `TV_LINK_KEY_PASSWORD`. It fails if the key differs from the one of the earlier releases.

1. Raise `appVersionName` and `appVersionCode` in `gradle.properties`.
2. Push to `main`. When the build ends, a draft release with the APKs is on the Releases page.
3. Check the notes and publish it. The tag is created then.

To release by hand, publish `phone-release.apk` and `tv-release.apk` as GitHub Release assets. Keep each app module's `build/outputs/mapping/release/mapping.txt` with the corresponding release for decoding crash reports. APKs, build outputs and signing material are ignored by Git; do not commit them to the repository.
