# Spool

An Android app that turns links, podcasts and audio files into **Yoto Make Your Own (MYO)** playlists, from your phone.

Spool is a personal project. It is built by GitHub Actions and installed straight from this repository's Releases page. It is not on the Play Store, and it is not made by or affiliated with Yoto.

## What it does

- **Spool tab:** paste or share a YouTube, Spotify playlist or web audio link, a podcast feed, an audio file or a whole folder. Spool downloads it, splits long audio into chapters, tidies track names, picks a cover and icons, and adds it to your Yoto library.
- **Library:** your MYO playlists. Search, rename, merge, split, drag to reorder, change covers and icons, delete with undo, and play a track.
- **Discover:** kids-only stories, audiobooks and podcasts, with Learn topics (dinosaurs, space and more), a "your topic" search and saved items.
- **Auto-add:** follow a playlist or podcast and Spool adds new items on a schedule you choose (weekly, monthly or never).
- **Card labels:** design and print labels for your cards on A4 or Letter sheets.
- **Everyday touches:** works with the share sheet, clipboard link chip, queue with drag reorder, Wi-Fi only option, notifications, light, dark and true-black themes, dynamic colour, and a Pixel Fold friendly layout.

## Install and update

1. Open the [latest release](../../releases/latest) on your phone and download `Spool-<number>.apk`.
2. Open it and allow installs from your browser when Android asks.
3. After that, Spool finds new builds itself (an update dialog appears), checks the file's SHA-256 and signature, and installs over the top.

If an update ever fails to install, download the APK from Releases and install it manually. Your settings and login stay.

## Connect to Yoto

Tap **Connect to Yoto** in Settings. It opens Yoto's own sign-in page in your browser. Spool never sees your password. It uses a standard PKCE login and stores the tokens encrypted on the phone.

Building your own copy? Create an application at [dashboard.yoto.dev](https://dashboard.yoto.dev), add `spool://callback` as an allowed callback URL, and use its **Client ID** (a public value, never a secret). Set it as the Actions variable `YOTO_CLIENT_ID`, or enter it in the app: if the built-in ID is missing or login fails, an Advanced field appears under Settings, Yoto account.

## Privacy and permissions

Spool has no server and no analytics. Everything runs on your phone, and it talks only to the sites you ask it to use, Yoto, and GitHub (for updates).

| Permission | Why |
| --- | --- |
| Internet, network state | Downloading, Yoto and update checks |
| Foreground service, notifications, wake lock | Long downloads and uploads keep going with the screen off |
| Request install packages | Installing updates from GitHub |

App backup is switched off, so logins and data don't leave the phone through Android backup. Error reports are copied or shared only when you choose, and contain no passwords or tokens.

## Limits worth knowing

- Yoto allows 100 tracks, 60 minutes and 100 MB per track, and 500 MB and 5 hours per card. Spool splits long tracks to fit.
- YouTube and Spotify change often. Spool updates its downloader weekly and again when a download fails. If something stops working, Settings, Support, **Copy debug info** gives a report to send.
- Only put audio on cards that you own or are allowed to copy. Yoto asks people not to upload material they don't have the right to use.

## Building

Builds run in GitHub Actions on every push to `main` (`.github/workflows/build.yml`): unit tests, a signed APK, and a release called `build-N` holding `Spool-N.apk` and its `.sha256`. The release number is the app's version code.

Signing uses two repository secrets: `SIGNING_KEYSTORE_BASE64` and `SIGNING_PASSWORD`. Keep both safe. A build signed with a different key cannot update an installed copy, and the in-app updater refuses it. The workflow stops if the key is missing.

To build locally: `gradle assembleDebug -PversionCode=1` with JDK 17 and the Android SDK. The Gradle files are in `app/`.

## Code layout

`app/src/main/java/com/spool/app/`: `Screens.kt` (tabs, settings, theme), `MainActivity.kt` (Library), `Discover.kt` and `Search.kt`, `Spool.kt` (download service), `Yoto*.kt` (API and upload), `Follow.kt` (Auto-add), `Labels.kt`, `Updater.kt`, `More.kt` (player, history, friendly errors).

## Credits and licence

Spool is released under the **GNU GPL v3** (see `LICENSE`), because it bundles GPL-licensed components. It builds on [youtubedl-android](https://github.com/yausername/youtubedl-android) (GPL-3.0) with [yt-dlp](https://github.com/yt-dlp/yt-dlp) and FFmpeg, [Jetpack Compose](https://developer.android.com/jetpack/compose), [OkHttp](https://square.github.io/okhttp/) and [WorkManager](https://developer.android.com/jetpack/androidx/releases/work). Free audiobooks come from [LibriVox](https://librivox.org) through the Internet Archive, and podcast listings from the Apple Podcasts directory.

Yoto and MYO are trademarks of their owners. This project is unofficial.
