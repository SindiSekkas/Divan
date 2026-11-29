<p align="center">
  <img src="docs/screenshots/hero.png" alt="divan — браузер для Android TV, пульт — ваш телефон">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android_TV-0D0E10?style=for-the-badge&logo=android&logoColor=D7FF3F" alt="Android TV">
  <img src="https://img.shields.io/badge/Kotlin-0D0E10?style=for-the-badge&logo=kotlin&logoColor=D7FF3F" alt="Kotlin">
  <img src="https://img.shields.io/badge/GPLv2-0D0E10?style=for-the-badge" alt="GPLv2">
</p>

Браузер для телевизора, которым удобно управлять с дивана. Телефон становится пультом: ставить на него ничего не нужно,
достаточно навести камеру на QR-код на экране.

## Что умеет

- 📱 **Телефон — пульт.** Тачпад, стрелки, клавиатура и отправка ссылок прямо на экран.
- 🎬 **Видео во весь экран.** divan сам замечает, что на странице играет видео, и предлагает развернуть его. Телефон в это время превращается в медиапульт.
- 🛡️ **Свой DNS только для браузера.** AdGuard, Cloudflare, Quad9 или любой DNS-over-HTTPS. Остальной телевизор не затрагивается.
- 🔒 **VPN и прокси только для браузера.** OpenVPN (`.ovpn` загружается с телефона), SOCKS5 или HTTP.
- 📺 **Можно и без телефона.** Курсор, меню страницы и все настройки работают с обычного пульта.

## Как выглядит

<table>
  <tr>
    <td><img src="docs/screenshots/tv-video.jpg" alt="Найденное видео"></td>
    <td><img src="docs/screenshots/tv-player.jpg" alt="Плеер"></td>
  </tr>
  <tr>
    <td align="center"><sub>Нашёл видео и предлагает открыть его на весь экран</sub></td>
    <td align="center"><sub>Свой плеер с перемоткой и скоростью</sub></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/tv-menu.jpg" alt="Меню страницы"></td>
    <td><img src="docs/screenshots/tv-settings.jpg" alt="Настройки"></td>
  </tr>
  <tr>
    <td align="center"><sub>Меню страницы — кнопка «Меню» на пульте</sub></td>
    <td align="center"><sub>Настройки прямо на телевизоре</sub></td>
  </tr>
</table>

<p align="center">
  <img src="docs/screenshots/phone-remote.png" width="240" alt="Пульт">&nbsp;&nbsp;
  <img src="docs/screenshots/phone-media.png" width="240" alt="Медиапульт">&nbsp;&nbsp;
  <img src="docs/screenshots/phone-favorites.png" width="240" alt="Избранное">
  <br>
  <sub>Пульт · медиапульт · избранное на телефоне</sub>
</p>

## Установка

Понадобятся Android Studio, NDK 30.0.14904198 и `swig` (`brew install swig`).

```bash
git clone --recursive https://github.com/SindiSekkas/Divan.git && cd Divan
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Запустите divan на телевизоре и наведите камеру телефона на QR-код.

## Лицензия

GPLv2, потому что внутри [OpenVPN for Android](https://github.com/schwabe/ics-openvpn). Шрифты Manrope и Unbounded — SIL Open Font License.
