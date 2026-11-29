# divan

Браузер для Android TV, которым управляют с телефона. Пульт — веб-страница, которую телевизор сам раздаёт по Wi‑Fi,
на телефон ничего ставить не нужно.

- **Пульт:** тачпад (тап — клик, два пальца — прокрутка), полоса прокрутки под большой палец, стрелки с OK,
  отправка ссылок и поиск, клавиатура с живым вводом (сама открывается, когда на ТВ активно текстовое поле).
- **Видео:** divan замечает, что на странице играет видео (и внутри чужих iframe), предлагает открыть его во весь экран,
  а телефон переключается в медиапульт: пауза, ±10 с, перемотка по полосе, скорость.
- **Свой DNS только для браузера:** Cloudflare, AdGuard, Quad9 или свой DNS-over-HTTPS. Система не затрагивается.
- **OpenVPN только для браузера:** `.ovpn` загружается с телефона, VPN включается там же. Остальные приложения ТВ идут мимо.
- **Главный экран:** QR-код для подключения, избранное и недавние сайты; стрелки пульта ТВ переключают плитки.

## Сборка

Нужны Android Studio (JDK, SDK), NDK 30.0.14904198 и `swig` (`brew install swig`).

```bash
git submodule update --init --recursive --depth 1
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew test assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Запустите divan на телевизоре и наведите камеру телефона на QR-код.

## Как устроено

- `app/…/MainActivity.kt` — WebView во весь экран, курсор, клавиши, видео, DNS и VPN.
- `app/…/RemoteServer.kt` — HTTP и WebSocket на порту 8080, отдаёт пульт `assets/remote.html`.
- `app/…/Pairing.kt` — ключ из QR-кода или 4-значный код; без него управлять телевизором нельзя.
- `app/…/Net.kt` — DNS-over-HTTPS и локальный прокси, через который ходит WebView, когда выбран свой DNS.
- `app/assets/inject.js` — скрипт в каждой странице: находит видео и поля ввода, делает «полный экран».
- `openvpn/` — обёртка над [OpenVPN for Android](https://github.com/schwabe/ics-openvpn) из подмодуля `vpn/ics-openvpn`.

## Лицензии

OpenVPN for Android распространяется под GPLv2, поэтому собранный divan тоже подпадает под GPLv2.
Шрифты Manrope и Unbounded — SIL Open Font License.
