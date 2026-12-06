<p align="center">
  <img src="docs/screenshots/hero.png" alt="divan: a browser for Android TV, your phone is the remote">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android_TV-0D0E10?style=for-the-badge&logo=android&logoColor=D7FF3F" alt="Android TV">
  <img src="https://img.shields.io/badge/Kotlin-0D0E10?style=for-the-badge&logo=kotlin&logoColor=D7FF3F" alt="Kotlin">
  <img src="https://img.shields.io/badge/GPLv2-0D0E10?style=for-the-badge" alt="GPLv2">
</p>

# divan.

A browser for Android TV that is easy to use from the couch. Your phone becomes the remote: there is nothing to install, just point its camera at the QR code on the TV.

- Your phone is the remote: touchpad, arrows, keyboard and links sent straight to the TV
- Spots a playing video and offers full screen; the phone turns into a media remote
- Its own DNS for the browser only: AdGuard, Cloudflare, Quad9 or any DNS-over-HTTPS server, the rest of the TV stays as it is
- VPN and proxy for the browser only: OpenVPN (the `.ovpn` comes from your phone), SOCKS5 or HTTP
- Works with the TV remote too: cursor, page menu and every setting
- English and Russian: follows the TV, or pick one in Settings
- Updates itself from GitHub releases

<table>
  <tr>
    <td><img src="docs/screenshots/tv-video.jpg" alt="Video found"></td>
    <td><img src="docs/screenshots/tv-player.jpg" alt="Player"></td>
  </tr>
  <tr>
    <td align="center"><sub>Spots a video and offers full screen</sub></td>
    <td align="center"><sub>Its own player, with a timeline and speed</sub></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/tv-menu.jpg" alt="Page menu"></td>
    <td><img src="docs/screenshots/tv-settings.jpg" alt="Settings"></td>
  </tr>
  <tr>
    <td align="center"><sub>Page menu, on the remote's Menu button</sub></td>
    <td align="center"><sub>Settings right on the TV</sub></td>
  </tr>
</table>

<p align="center">
  <img src="docs/screenshots/phone-remote.png" width="240" alt="Remote">&nbsp;&nbsp;
  <img src="docs/screenshots/phone-media.png" width="240" alt="Media remote">&nbsp;&nbsp;
  <img src="docs/screenshots/phone-favorites.png" width="240" alt="Favorites">
  <br>
  <sub>Remote · media remote · favorites on the phone</sub>
</p>

## Install

Download the APK from [Releases](https://github.com/SindiSekkas/Divan/releases/latest) and open it on the TV, with a file manager or the Downloader app. Allow installs from that source when Android asks. After that, updates arrive on their own: divan offers each new version on its home screen, and the first time Android asks to let divan install apps.

## Building

Android Studio, NDK 30.0.14904198 and `swig` (`brew install swig`).

```bash
git clone --recursive https://github.com/SindiSekkas/Divan.git && cd Divan
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Start divan on the TV and point your phone's camera at the QR code.

## License

GPLv2, because it includes [OpenVPN for Android](https://github.com/schwabe/ics-openvpn). The Manrope, Unbounded and JetBrains Mono fonts are under the SIL Open Font License.
