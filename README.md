<div align="center">

<img src="docs/assets/logo.png" width="96" height="96" alt="TubeReway">

# TubeReway

<h3>YouTube on your TV — no VPN, no ads.</h3>

An independent, open-source YouTube client for **Android TV** and boxes (it works on phones too).
It reaches YouTube through Google's own front ends, so your video streams straight from Google —
no server of ours ever sits in the path.

<p>
<a href="https://github.com/Stanleyhardi99/TubeReway/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/Stanleyhardi99/TubeReway?style=flat-square&label=release&labelColor=181c20&color=e5322d"></a>
<a href="https://github.com/Stanleyhardi99/TubeReway/releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/Stanleyhardi99/TubeReway/total?style=flat-square&labelColor=181c20&color=e5322d"></a>
<img alt="Platform" src="https://img.shields.io/badge/Android%20TV%20%C2%B7%20Box%20%C2%B7%20Phone-24%2B-e5322d?style=flat-square&labelColor=181c20">
<a href="LICENSE"><img alt="License: MIT" src="https://img.shields.io/badge/license-MIT-e5322d?style=flat-square&labelColor=181c20"></a>
<img alt="No VPN · No ads" src="https://img.shields.io/badge/no%20VPN%20%C2%B7%20no%20ads-%E2%9C%93-1db954?style=flat-square&labelColor=181c20">
</p>

**[Download](#download)** · **[Features](#features)** · **[Build](#build)** · **[How it works](#how-it-works)**

**Read this in:** [English](README.md) · [فارسی](docs/i18n/fa/README.md)


</div>

<br>

## Features

<table>
<tr>
<td width="33%" valign="top">

**🚫 No VPN needed**<br>
Reaches YouTube through Google's open front ends. Nothing of ours is in the video path — it plays straight from Google's servers.

</td>
<td width="33%" valign="top">

**🧼 No ads**<br>
No pre-rolls, no mid-rolls, no banners. Just the video.

</td>
<td width="33%" valign="top">

**🎞️ High quality**<br>
Starts instantly, then steps up to 720p when the line allows — and never hangs on a dead stream.

</td>
</tr>
<tr>
<td width="33%" valign="top">

**📺 Made for the TV**<br>
A cinematic home, trending rows and a focus-driven side menu, all built for the remote (D-pad). On phones the menu sits at the bottom and a swipe seeks.

</td>
<td width="33%" valign="top">

**🔎 Find things fast**<br>
Search with filters (short clips, long films, most viewed, language and country), topics and categories, the trending of Iran and the world, and bookmarks for videos and series.

</td>
<td width="33%" valign="top">

**⏯️ Keeps your place**<br>
History, continue-watching and autoplay of the next video. Series open with every episode in one place and play on in order.

</td>
</tr>
</table>

## Download

Grab the latest version from **[Releases](https://github.com/Stanleyhardi99/TubeReway/releases/latest)**, or directly (version 0.9.21):

- **Phone:**
  ```
  https://github.com/Stanleyhardi99/TubeReway/releases/download/v0.9.21/TubeReway-0.9.21-phone.apk
  ```
- **Android TV / box:**
  ```
  https://github.com/Stanleyhardi99/TubeReway/releases/download/v0.9.21/TubeReway-0.9.21.apk
  ```

The TV build updates itself from this page; the phone build announces new versions and downloads them from here.

**Install:** open the APK and allow installing from your browser/file manager if asked. If Google
Play Protect warns about an unknown app, tap **More details → Install anyway** — the app is clean
(only the `INTERNET` permission, no trackers; see [a security review](#security)).

## Build

JDK 17 and the Android SDK (compile/target SDK 36). A Gradle wrapper is included.

```sh
git clone https://github.com/Stanleyhardi99/TubeReway.git
cd TubeReway
./gradlew assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
```

A **release** build is signed from a keystore that is **not** in this repo — its path and passwords
are read from `secrets.env` (git-ignored). Without it, build the debug APK above.


## How it works

Measured from Iran, `youtube.com` and `googlevideo.com` are blocked by name, but `www.google.com`
is open and Google's front ends serve YouTube to a request whose TLS name is `www.google.com` and
whose HTTP `Host` is the real host. TubeReway sends every request that way, over a connection to the
real server's address, with the certificate still verified against a Google domain — so the video
comes straight from Google with nothing of ours in between. 720p uses YouTube's own web player
(SABR) with a proof-of-origin token; 360p is the tokenless floor that always plays.

## Security

- The phone build has only `INTERNET`; the TV build also has `REQUEST_INSTALL_PACKAGES` to install its own update from GitHub, and installs only a file signed with the app's own key — no location, contacts, storage, accounts or analytics.
- HTTPS only, cleartext blocked, certificates verified; `allowBackup` off.
- No secrets in the repo; the release signing key lives outside it.
- The `n`-signature solver under `app/src/main/assets/ejs/` is yt-dlp's EJS (Unlicense/MIT/ISC);
  its own license is kept beside it.

## License

[MIT](LICENSE) © TubeReway. An **independent, unofficial** app — not affiliated with, endorsed by,
or connected to YouTube or Google. "YouTube" is a trademark of Google LLC.
