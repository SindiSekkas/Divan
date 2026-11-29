# divan

Браузер для Android TV, которым управляют с телефона: тачпад, прокрутка, клавиатура и отправка ссылок.
Пульт — обычная веб-страница, которую телевизор сам раздаёт по Wi‑Fi. Ставить на телефон ничего не нужно.

## Сборка и установка

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew test assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Запустите divan на телевизоре и наведите камеру телефона на QR-код.

## Как устроено

- `MainActivity` — WebView во весь экран, курсор поверх него, ввод с телефона превращается в касания и клавиши.
- `RemoteServer` — HTTP и WebSocket сервер на порту 8080, отдаёт `assets/remote.html` (пульт).
- `Pairing` — ключ из QR-кода или 4-значный код с экрана; без него управлять телевизором нельзя.
