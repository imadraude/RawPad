# Специфікація дизайну: Ультралегкий і ультрашвидкий геймпад (Android → Windows)

**Дата:** 2026-12-16  
**Статус:** На рев’ю  

---

## 1. Мета, обсяг v1 і критерії успіху

Створити систему «телефон як віртуальний Xbox 360 геймпад для ПК» із мінімально можливою затримкою вводу, мінімальним споживанням ресурсів і ергономікою, придатною для гри наосліп (користувач дивиться в монітор ПК, а не на екран телефона).

### Входить у v1
- **Сервер (Windows x64, Rust):** консольний бінарник (~0.5–1 МБ, < 5 МБ RAM), який приймає ввід по UDP і подає його в Windows через драйвер **ViGEmBus** як нативний контролер Xbox 360 (XInput).
- **Клієнт (Android 8+, чистий Kotlin без UI-фреймворків):** мінімальний APK (~150–300 КБ) із повним набором елементів Xbox 360 (2 аналогові стіки, L3/R3, D-pad, ABXY, LB/RB, LT/RT, Start/Back), оптимізований для керування наосліп.
- **Підключення (1 телефон → 1 ПК):** автопошук ПК у LAN через UDP broadcast + ручний ввід `IP:Port` (прозоро працює як по Wi-Fi, так і по USB tethering).
- **Збірка і тести:** локальна збірка на Windows + автоматична CI-збірка `.exe` та `.apk` у GitHub Actions; повне покриття юніт- та інтеграційними тестами протоколу, сесії й геометрії.

### Поза обсягом v1 (свідомо не робимо зараз)
- Гіроскоп/акселерометр і зворотна вібрація від гри (rumble).
- Візуальний редактор пересування/масштабування кнопок.
- Підтримка кількох телефонів одночасно (> 1 слот).
- Клієнт під iOS, сервери під Linux/macOS (хоча сервер має `--dry-run` для тестування на Linux/Termux).

### Цільові показники
- Затримка (тач → XInput): **~2–5 мс** по USB tethering, **~4–10 мс** по Wi-Fi 5/6 ГГц.
- Обробка пакета на сервері: **< 0.1 мс**, 0 heap-алокацій на гарячому шляху.
- Клієнт на гарячому шляху тачу/відправки: **0 алокацій**, без VSync-буферизації та без пауз GC.

---

## 2. Загальна архітектура і потік даних

```text
[Android]
  Дигітайзер (120-240 Гц, requestUnbufferedDispatch)
       │
       ▼
  GamepadView ──► GamepadLayout (multi-touch, плаваючі стіки, сектори)
       │               │
       │               ├──► HapticFeedback (асинхронний вібро-клік)
       │               ▼
       │          SharedState (6 примітивних полів, 0 алокацій)
       │               │  LockSupport.unpark()
       │               ▼
       │          SenderThread (підвищений пріоритет, ByteArray(16))
       │               │  UDP (DSCP EF 0xB8, WIFI_MODE_FULL_LOW_LATENCY)
       ▼               ▼
  Canvas UI      ═══ Мережа (Wi-Fi LAN або USB tethering) ═══
                       │
[Windows]              ▼
                  UdpSocket (0.0.0.0:26760, стек-буфер [u8; 64])
                       │
                       ▼
                  protocol::decode() ──► session::Session (seq + watchdog 500 мс)
                                              │
                                              ▼
                                         GamepadSink::apply()
                                              │
                                              ▼
                                         ViGEmBus (Xbox 360 Wired / XInput)
```

---

## 3. Бінарний UDP-протокол v1

Усі повідомлення (ввід, автопошук, ping/pong, відключення) ідуть на **один UDP-порт** (за замовчуванням `26760`, перевизначається прапором `--port`). Це вимагає лише одного сокета й одного правила у Windows Firewall.

- **Порядок байтів:** Little-Endian (`LE`).
- **Заголовок (2 байти):**
  - `byte[0]` = `0x47` (`'G'`, magic).
  - `byte[1]` = `(VERSION << 4) | MSG_TYPE`, де `VERSION = 1`.

### Типи пакетів

| Тип | Код (`byte[1]`) | Напрямок | Розмір | Поля після заголовка |
|-----|-----------------|----------|--------|----------------------|
| `INPUT_STATE` | `0x11` | Client → Server | **16 байт** | `seq: u16`, `buttons: u16`, `lt: u8`, `rt: u8`, `lx: i16`, `ly: i16`, `rx: i16`, `ry: i16` |
| `DISCOVER_REQ` | `0x12` | Client → Broadcast | **4 байти** | `nonce: u16` |
| `DISCOVER_ACK` | `0x13` | Server → Client | **5..53 байти** | `nonce: u16`, `name_len: u8` (`0..=48`), `name_utf8: [u8; name_len]` |
| `PING` | `0x14` | Client → Server | **6 байт** | `client_ts_ms: u32` |
| `PONG` | `0x15` | Server → Client | **6 байт** | `client_ts_ms: u32` (ехо без змін) |
| `DISCONNECT` | `0x16` | Client → Server | **2 байти** | — |

### Деталі `INPUT_STATE` (16 байт)

| Зміщення | Поле | Тип | Діапазон / формат |
|----------|------|-----|-------------------|
| `0` | `magic` | `u8` | `0x47` |
| `1` | `ver_type` | `u8` | `0x11` |
| `2..4` | `seq` | `u16 LE` | Монотонний лічильник (`0..65535` з wrap-around) |
| `4..6` | `buttons` | `u16 LE` | 1:1 з XInput `XUSB_BUTTON` (таблиця нижче) |
| `6` | `left_trigger` | `u8` | `0..=255` |
| `7` | `right_trigger` | `u8` | `0..=255` |
| `8..10` | `thumb_lx` | `i16 LE` | `-32768..=32767` (вправо = `+`) |
| `10..12` | `thumb_ly` | `i16 LE` | `-32768..=32767` (вгору = `+`, як у XInput) |
| `12..14` | `thumb_rx` | `i16 LE` | `-32768..=32767` (вправо = `+`) |
| `14..16` | `thumb_ry` | `i16 LE` | `-32768..=32767` (вгору = `+`, як у XInput) |

### Бітова маска `buttons: u16` (1:1 з XInput)
- `0x0001` — DPAD_UP
- `0x0002` — DPAD_DOWN
- `0x0004` — DPAD_LEFT
- `0x0008` — DPAD_RIGHT
- `0x0010` — START
- `0x0020` — BACK
- `0x0040` — LEFT_THUMB (`L3`)
- `0x0080` — RIGHT_THUMB (`R3`)
- `0x0100` — LEFT_SHOULDER (`LB`)
- `0x0200` — RIGHT_SHOULDER (`RB`)
- `0x1000` — A
- `0x2000` — B
- `0x4000` — X
- `0x8000` — Y

### Порядок пакетів, втрати й таймаути
1. **Перевірка новизни `seq` (RFC 1982):** пакет приймається, якщо це перший пакет у сесії або `(seq.wrapping_sub(last_seq) as i16) > 0`. Запізнілі/переставлені пакети ігноруються.
2. **Повтор фронтів кнопок (edge-repeat):** при зміні `buttons`, `left_trigger` або `right_trigger` клієнт відправляє стан одразу й додатково повторює актуальний стан через **2 мс** із новим `seq`.
3. **Heartbeat:** у стані спокою клієнт відправляє поточний стан раз на **50 мс**.
4. **Watchdog на сервері:** якщо від активного клієнта немає валідних `INPUT_STATE` (або `PING`) протягом **500 мс**, сервер скидає контролер у нейтральний стан (`GamepadState::NEUTRAL`) і розриває прив’язку до клієнта (`active_client = None`, скидання `last_seq`).
5. **Чистий вихід:** при згортанні/виході клієнт шле `DISCONNECT` двічі з паузою 2 мс; сервер негайно скидає контролер у нейтральний стан і звільняє слот.
6. **Один активний клієнт:** поки слот зайнятий, `INPUT_STATE` від інших `SocketAddr` ігноруються; але `DISCOVER_REQ` і `PING` продовжують відповідати для діагностики.

---

## 4. Windows-сервер на Rust (`server/`)

### Залежності та збірка
- Ядро (`protocol`, `session`, `sink`, `net`, `main`): **0 зовнішніх крейтів** (чистий `std`).
- Тільки під Windows (`[target.'cfg(windows)'.dependencies]`):
  - `vigem-client` — створення й оновлення віртуального `Xbox360Wired`.
  - `windows-sys` (мінімальні фічі `Win32_System_Threading`, `Win32_System_Console`) — виставлення `HIGH_PRIORITY_CLASS` для процесу та перехоплення `Ctrl+C` / закриття консолі для чистого `reset()` + `unplug()`.
- `[profile.release]`: `opt-level = 3`, `lto = true`, `codegen-units = 1`, `panic = "abort"`, `strip = true`.

### Модулі та відповідальність
- `src/protocol.rs` — структури `GamepadState`, `Packet` і функції `decode(&[u8])` / `encode_*(&mut [u8])`. Ніякої прив’язки до сокетів.
- `src/session.rs` — `Session` (приймає `Instant` параметром для детермінованого юніт-тестування без `sleep`):
  - `on_input(peer, seq, state, now) -> Option<GamepadState>`
  - `on_disconnect(peer) -> bool` (повертає `true`, якщо треба скинути контролер)
  - `check_watchdog(now) -> bool` (повертає `true`, якщо минуло ≥ 500 мс і треба скинути контролер)
- `src/sink.rs` — trait `GamepadSink`:
  - `apply(&mut self, state: &GamepadState) -> Result<(), String>`
  - `reset(&mut self) -> Result<(), String>`
  - `VigemSink` (`#[cfg(windows)]`) — підключає `Xbox360Wired`, викликає `update(&XGamepad)` і `unplug()` при `Drop`.
  - `DryRunSink` — логує зміни стану в stdout (для `--dry-run` і тестів без драйвера).
- `src/net.rs` — однопотоковий цикл на `UdpSocket`:
  - `read_timeout = 50 мс` — миттєве пробудження на кожен пакет + регулярна перевірка watchdog у простої.
  - Обробка `io::ErrorKind::WouldBlock`, `TimedOut`, `Interrupted` і **`ConnectionReset`** (Windows Winsock `WSAECONNRESET` 10054 при ICMP Port Unreachable) без падіння циклу.
  - Флаг `AtomicBool` для чистого завершення по `Ctrl+C` (у `Drop`/після виходу з циклу викликається `sink.reset()`).
- `src/main.rs` — CLI-прапори (`--port <u16>`, `--name <str>`, `--dry-run`, `--help`), вивід локальних IPv4-адрес інтерфейсів ПК (через UDP probe / перелік адрес) і зрозуміла діагностика:
  - якщо ViGEmBus не встановлений — чітке повідомлення українською/англійською з посиланням на офіційний інсталятор `ViGEmBusSetup_x64.exe` і підказкою про `--dry-run`;
  - якщо порт зайнятий — підказка змінити через `--port`.

---

## 5. Android-клієнт на Kotlin (`android/`)

### Стек і налаштування
- Чистий Android SDK (`android.app.Activity`, `View`, `Canvas`), **без AndroidX, AppCompat, Material і Compose**.
- `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`.
- R8 мініфікація у release-збірці (`isMinifyEnabled = true`, `isShrinkResources = true`).
- Орієнтація: `sensorLandscape`, повноекранний immersive-режим із `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` та `FLAG_KEEP_SCREEN_ON`.
- Дозволи в маніфесті: `INTERNET`, `ACCESS_WIFI_STATE`, `WAKE_LOCK` (для `WifiLock`), `VIBRATE` (для haptics).

### Модулі (`android/app/src/main/java/dev/ultragamepad/`)
1. `Protocol.kt` — точне дзеркало `server/src/protocol.rs` (константи `BUTTON_*`, пакування 16 байт у переданий `ByteArray` без алокацій, парсинг `DISCOVER_ACK` і `PONG`).
2. `HapticEngine.kt` — обгортка над `Vibrator` / `VibratorManager` з перемикачем on/off і 4 профілями відгуку:
   - `CLICK` — натиск ABXY / D-pad / L3 / R3 / Start / Back або перехід пальця на сусідню кнопку.
   - `HEAVY_CLICK` — натиск тригерів `LT` / `RT` (щоб вказівний палець наосліп відрізняв тригер від бампера).
   - `LIGHT_CLICK` — натиск бамперів `LB` / `RB`.
   - `TICK` — ледь відчутний імпульс при виході стіка з мертвої зони та при досягненні 100% упору.
3. `GamepadLayout.kt` — чиста Kotlin-математика без залежності від `android.view.*` (повністю тестується на JVM через JUnit!):
   - Приймає розміри екрана `(width, height)` і будує адаптивні зони в нормалізованих пропорціях.
   - Веде мапу активних пальців за `pointerId` (масиви примітивів на максимум 10 пальців — 0 алокацій!).
   - **Плаваючий центр стіків (Dynamic Origin):** дотик будь-де в зоні лівого або правого стіка фіксує `(originX, originY)` у точці дотику; далі палець прив’язаний до стіка до `UP`/`CANCEL` навіть якщо вийшов за межі зони.
   - **Крива стіка:** радіальна мертва зона `10%`, насичення на `85%` радіуса (плавний лінійний перерахунок `0.10..0.85 → 0.0..1.0` для комфортного бігу наосліп без викручування пальця), конвертація в `i16` (`-32768..32767`, вісь Y інвертована так, що вгору = `+32767`).
   - **Секторні хітбокси без проміжків:**
     - **ABXY:** велике коло, поділене на 4 діагональні квадранти (`Y` зверху, `B` справа, `A` знизу, `X` зліва) — жодних мертвих щілин між кнопками, підтримується ковзання пальця.
     - **D-pad:** велике коло, поділене на 8 секторів по 45° (4 основні напрямки + 4 діагоналі `UP+RIGHT` тощо) з малою центральною мертвою зоною, підтримується ковзання.
   - **Прив’язка до фізичних країв корпуса:**
     - Верхній лівий край: `LT` (зовнішній кут, впритул до лівої й верхньої грані) + `LB` (правіше від `LT`, впритул до верхньої грані).
     - Верхній правий край: `RT` (зовнішній кут, впритул до правої й верхньої грані) + `RB` (лівіше від `RT`, впритул до верхньої грані).
     - Нижня ліва основна зона: **Лівий стік** (велика зона від лівого краю); внутрішньо-ліворуч/вище — **D-pad**; компактна `L3` біля внутрішнього краю стіка.
     - Права верхньо-зовнішня зона великого пальця: **ABXY**; нижня/внутрішньо-права зона: **Правий стік** (велика плаваюча зона); компактна `R3` біля внутрішнього краю.
     - Центр зверху: компактна плашка статусу (`IP • RTT мс`) з виходом тільки по **довгому натисканню 600 мс**; під нею з відступом — `Back` і `Start`.
   - Повертає оновлений стан + бітову маску haptic-подій, які треба відтворити.
4. `GamepadView.kt` — кастомний `View`:
   - На `ACTION_DOWN` викликає `requestUnbufferedDispatch(event)` (обхід VSync-буферизації).
   - На `onLayout()` задає `systemGestureExclusionRects` уздовж лівої та правої граней екрана (API 29+), щоб свайп біля рамки ніколи не викликав системний жест «Назад».
   - Мінімалістичний контрастний рендер на `Canvas` (AMOLED-темний фон `#0B0D10`, підсвітка активних зон, відображення плаваючого кільця стіка в точці дотику, прогрес-бар довгого натискання на кнопці виходу).
5. `UdpTransport.kt` — мережевий шар:
   - `SharedState` (примітивні поля `buttons`, `lt`, `rt`, `lx`, `ly`, `rx`, `ry`, `dirty`, `edgeChanged`) + `LockSupport.unpark(senderThread)`.
   - `SenderThread` (`THREAD_PRIORITY_URGENT_AUDIO`): пакує 16 байт у пре-алокований `ByteArray(16)`, шле через `DatagramSocket` з `trafficClass = 0xB8` (DSCP EF), робить edge-repeat через 2 мс, heartbeat раз на 50 мс, `PING` раз на 1 с.
   - `ReceiverThread`: приймає `PONG` (оновлює RTT) та `DISCOVER_ACK` (під час пошуку серверів).
   - `discoverServers()`: розсилає `DISCOVER_REQ` на `255.255.255.255` та broadcast-адреси всіх активних `NetworkInterface` (працює і для Wi-Fi, і для USB tethering).
   - Керує `WifiManager.WifiLock` (`WIFI_MODE_FULL_LOW_LATENCY` на API 29+, `WIFI_MODE_FULL_HIGH_PERF` на API 26–28).
6. `MainActivity.kt` — єдина `Activity`, що перемикає простий оверлей підключення (список знайдених ПК + ручний `IP:Port` із `SharedPreferences` + чекбокс Haptics) і повноекранний `GamepadView`. У `onPause()` миттєво надсилає `DISCONNECT` і відпускає `WifiLock`.

---

## 6. Структура репозиторію, тести і CI

```text
gamepad/
├── server/
│   ├── Cargo.toml
│   └── src/
│       ├── main.rs
│       ├── protocol.rs
│       ├── session.rs
│       ├── sink.rs
│       └── net.rs
├── android/
│   ├── settings.gradle.kts
│   ├── build.gradle.kts
│   ├── gradle.properties
│   └── app/
│       ├── build.gradle.kts
│       ├── proguard-rules.pro
│       └── src/
│           ├── main/
│           │   ├── AndroidManifest.xml
│           │   └── java/dev/ultragamepad/
│           │       ├── Protocol.kt
│           │       ├── HapticEngine.kt
│           │       ├── GamepadLayout.kt
│           │       ├── GamepadView.kt
│           │       ├── UdpTransport.kt
│           │       └── MainActivity.kt
│           └── test/java/dev/ultragamepad/
│               ├── ProtocolTest.kt
│               └── GamepadLayoutTest.kt
├── .github/
│   └── workflows/
│       └── build.yml
├── docs/superpowers/specs/
│   └── 2026-12-16-ultra-low-latency-gamepad-design.md
└── README.md
```

### Стратегія тестування
1. **Rust (`cargo test` — запускається локально в Termux і в CI):**
   - `protocol.rs`: спільні байтові вектори для всіх 6 пакетів, крайні значення стіків, биті/короткі датаграми, невірний `magic`/версія.
   - `session.rs`: out-of-order `seq`, wrap-around `65534 → 65535 → 0 → 1`, блокування стороннього клієнта, перехоплення після `DISCONNECT`, watchdog 500 мс.
   - `net.rs`: інтеграційний тест через реальний UDP loopback (`127.0.0.1:0`) + `MockSink` (discovery, ping/pong, передача вводу, watchdog).
2. **Android JVM (`./gradlew test` — запускається в CI та на ПК):**
   - `ProtocolTest.kt`: перевірка тих самих байтових векторів, що в Rust (гарантія 100% сумісності клієнта і сервера).
   - `GamepadLayoutTest.kt`: multi-touch `pointerId` трекінг, плаваючі стіки (deadzone 10%, saturation 85%, Y-інверсія), 4 сектори ABXY без проміжків, 8 напрямків D-pad з діагоналями, утримання стіка при виході пальця за межі зони, коректні haptic-події.
3. **CI (`.github/workflows/build.yml`):**
   - Job `server-windows` (`windows-latest`): `cargo test` → `cargo build --release` → upload artifact `gamepad-server-windows-x64.exe`.
   - Job `android-client` (`ubuntu-latest`): JDK 17 + `gradle/actions/setup-gradle` (Gradle 8.11.1) + Android SDK → `gradle test assembleRelease` (release-збірка з R8-мініфікацією і debug-підписом за замовчуванням, щоб APK можна було одразу встановити на телефон без ручного підпису) → upload artifact `gamepad-android.apk`.
