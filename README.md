# UltraGamepad (Android → Windows)

Ультралегкий і ультрашвидкий віртуальний Xbox 360 геймпад:
- **Сервер (Windows x64, Rust):** ~0.5–1 МБ `.exe`, < 5 МБ RAM, сирий UDP + драйвер **ViGEmBus** (XInput).
- **Клієнт (Android 8+, чистий Kotlin без UI-фреймворків):** ~150–300 КБ APK, `requestUnbufferedDispatch()`, `WIFI_MODE_FULL_LOW_LATENCY`, 0 алокацій на гарячому шляху.
- **Протокол:** 16-байтний бінарний UDP на одному порту `26760` (ввід, автопошук у LAN/USB, ping/pong, disconnect, watchdog 500 мс).

---

## Швидкий старт

1. **На Windows (один раз):** встановіть драйвер віртуального контролера [ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) (`ViGEmBusSetup_x64.exe`).
2. **Запустіть сервер на ПК:**
   ```powershell
   .\ultragamepad-server.exe
   ```
   Сервер покаже локальний IP і відкриє UDP-порт `26760` (можна змінити через `--port <номер>`, ім’я ПК — через `--name <назва>`, перевірити зв’язок без драйвера — через `--dry-run`).
3. **На Android:** встановіть `app-release.apk` і відкрийте **UltraGamepad** — ПК з’явиться в списку автопошуку автоматично (або введіть IP вручну).

---

## Мінімальна затримка: USB tethering vs Wi-Fi

- **USB tethering (~2–5 мс, нульовий джитер):** підключіть телефон USB-кабелем до ПК → увімкніть на телефоні **USB-модем (USB tethering)**. Натисніть «Оновити пошук у LAN» — той самий UDP-протокол прозоро піде по USB.
- **Wi-Fi 5 / 6 ГГц (~4–10 мс):** телефон і ПК мають бути в одній підмережі. Клієнт автоматично тримає `WIFI_MODE_FULL_LOW_LATENCY` і виставляє DSCP EF (`0xB8`) для пріоритетної черги WMM.

### Якщо Windows Firewall блокує вхідний UDP
Запустіть PowerShell від імені адміністратора:
```powershell
New-NetFirewallRule -DisplayName "UltraGamepad UDP 26760" -Direction Inbound -Protocol UDP -LocalPort 26760 -Action Allow
```

---

## Керування наосліп

Інтерфейс спроєктований так, щоб дивитися на монітор ПК, а не на екран телефона:
- **Плаваючі стіки (Dynamic Origin):** дотик у будь-якій точці лівої або правої зони стіка миттєво стає його центром `(0, 0)` — промахнутися неможливо. Радіальна мертва зона `10%`, повне відхилення досягається на `85%` радіуса.
- **Крайові `LT/LB` і `RT/RB`:** притиснуті впритул до верхніх кутів екрана для орієнтації за гранями корпуса.
- **Секторні `ABXY` і `D-pad`:** без мертвих проміжків між кнопками, підтримують ковзання великого пальця та діагоналі D-pad.
- **Різні тактильні кліки (Haptics):** важчий клік на тригери (`LT/RT`), легший на бампери (`LB/RB`), чіткий клік на кнопки/переходи й ледь помітний «тік» при виході стіка з мертвої зони та досягненні 100% упору.
- **Захист від випадкового виходу:** системні бічні жести «Назад» заблоковані в зоні стіків, а вихід у меню підключення вимагає **утримання верхньої плашки статусу 0.6 с**.

---

## Локальна збірка й тести

### Сервер (Rust)
```bash
cargo test --manifest-path server/Cargo.toml
cargo build --release --manifest-path server/Cargo.toml
```

### Клієнт (Android / Gradle 8.11+, JDK 17, Android SDK 35)
```bash
gradle -p android test assembleRelease
```

### GitHub Actions
При кожному `push` у `main` / `feat/**` або ручному запуску workflow [`.github/workflows/build.yml`](.github/workflows/build.yml) автоматично ганяє тести та збирає готові артефакти `gamepad-server-windows-x64` (`.exe`) і `gamepad-android-apk` (`.apk`).
