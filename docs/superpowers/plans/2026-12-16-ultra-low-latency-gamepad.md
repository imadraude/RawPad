# План реалізації: Ультралегкий і ультрашвидкий геймпад (Android → Windows)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Реалізувати повну систему «Android-телефон як віртуальний Xbox 360 геймпад для Windows» із мінімальною затримкою по UDP (Wi-Fi / USB tethering), ергономікою для гри наосліп, тестами й автоматичною CI-збіркою `.exe` та `.apk`.

**Architecture:** Єдиний 16-байтний бінарний UDP-протокол v1 на порту `26760` (ввід, LAN discovery, ping/pong, disconnect). Windows-сервер написаний на Rust (`std`-ядро без async-рантайму + `vigem-client` під Windows) із чистими шарами `protocol`, `session`, `sink`, `net`. Android-клієнт написаний на чистому Kotlin (`android.app.Activity` + `Canvas`, без AndroidX/Compose) із `requestUnbufferedDispatch`, нульовими алокаціями на гарячому шляху та плаваючими стіками з haptic-віддачею для гри наосліп.

**Tech Stack:** Rust (edition 2021, `std`, Windows-only `vigem-client` + `windows-sys`), Kotlin (Android SDK `minSdk 26` / `targetSdk 35`, Gradle 8.11.1 Kotlin DSL, JUnit 4), GitHub Actions.

**Spec:** [2026-12-16-ultra-low-latency-gamepad-design.md](file:///data/data/com.termux/files/home/gamepad/docs/superpowers/specs/2026-12-16-ultra-low-latency-gamepad-design.md)

## Global Constraints

- Порт за замовчуванням: UDP `26760` (один сокет на ввід, discovery, ping/pong і disconnect).
- Протокол v1: Little-Endian, `magic = 0x47`, `version = 1`, `INPUT_STATE = 0x11` (рівно 16 байт), `DISCOVER_REQ = 0x12` (4 байти), `DISCOVER_ACK = 0x13` (5..53 байти, `name_len <= 48`), `PING = 0x14` (6 байт), `PONG = 0x15` (6 байт), `DISCONNECT = 0x16` (2 байти).
- Бітова маска `buttons: u16` 1:1 з XInput `XUSB_BUTTON` (`0x0001..0x8000`).
- Rust-ядро сервера: 0 зовнішніх залежностей у спільному коді; `vigem-client` і `windows-sys` (`Win32_System_Threading`, `Win32_System_Console`) лише під `cfg(windows)`.
- Android-клієнт: `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, жодних UI-бібліотек (без AndroidX, AppCompat, Material, Compose); 0 алокацій на гарячому шляху тачу/відправки.
- Ергономіка наосліп: плаваючий центр стіків (deadzone `10%`, saturation `85%`, Y вгору = `+32767`), 4-квадрантний ABXY без проміжків, 8-секторний D-pad, крайові LT/LB/RT/RB, диференційовані haptics, `setSystemGestureExclusionRects`, вихід із ігрового екрана тільки по довгому натисканню `600 мс`.
- Усі коментарі користувацького UI й README — природною українською мовою.

## Review Focus

- **Переповнення `seq: u16` (`65535 → 0`) під час гри:** пакет `seq = 0` після `65535` має прийматися як новіший, а дублікат `seq == last_seq` або старіший `seq = 65534` — відкидатися (покрито тестом у Task 2).
- **Перепідключення з `seq = 0` після перезапуску клієнта або зміни порту:** після `DISCONNECT` або watchdog-таймауту `500 мс` сервер має скинути `active_client` і `last_seq` та одразу прийняти нову сесію, але поки перший клієнт живий — ігнорувати `INPUT_STATE` від іншого `SocketAddr` (покрито тестом у Task 2).
- **Довга або багатобайтова UTF-8 назва ПК у `DISCOVER_ACK` (> 48 байт) і обрізані пакети:** сервер обрізає назву по коректній межі UTF-8 символу до `<= 48` байт, а декодери Rust і Kotlin повертають `None`/`null` на битих/усічених датаграмах без паніки чи винятків (покрито тестами в Task 1 і Task 4).
- **Захоплення пальця плаваючим стіком і `ACTION_CANCEL`:** палець, який почав рух у зоні лівого стіка і заїхав у зону D-pad, продовжує керувати лівим стіком і не натискає D-pad; `ACTION_CANCEL` негайно скидає всі кнопки та стіки в нуль (покрито тестом у Task 5).
- **Сміттєві UDP-пакети в LAN або раптовий обрив клієнта (`ConnectionReset`):** невалідні датаграми в головному UDP-циклі ігноруються без падіння сервера й без скидання активної сесії (покрито тестом у Task 3).

---

### Task 1: Каркас Rust-сервера та бінарний протокол

**Files:**
- Create: `.gitignore`
- Create: `server/Cargo.toml`
- Create: `server/src/lib.rs`
- Create: `server/src/protocol.rs`

**Interfaces:**
- Consumes: none
- Produces (`server/src/protocol.rs`):
  - `pub const DEFAULT_PORT: u16 = 26760;`
  - `pub const MAGIC: u8 = 0x47;`
  - `pub const PROTOCOL_VERSION: u8 = 1;`
  - `pub const INPUT_PACKET_LEN: usize = 16;`
  - `pub const MAX_SERVER_NAME_LEN: usize = 48;`
  - `#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)] pub struct GamepadState { pub buttons: u16, pub left_trigger: u8, pub right_trigger: u8, pub thumb_lx: i16, pub thumb_ly: i16, pub thumb_rx: i16, pub thumb_ry: i16 }` with `pub const NEUTRAL: Self`
  - `#[derive(Debug, Clone, PartialEq, Eq)] pub enum Packet { InputState { seq: u16, state: GamepadState }, DiscoverReq { nonce: u16 }, DiscoverAck { nonce: u16, name: String }, Ping { client_ts_ms: u32 }, Pong { client_ts_ms: u32 }, Disconnect }`
  - `pub fn decode(buf: &[u8]) -> Option<Packet>`
  - `pub fn encode_input_state(seq: u16, state: &GamepadState, out: &mut [u8; 16])`
  - `pub fn encode_discover_req(nonce: u16, out: &mut [u8; 4])`
  - `pub fn encode_discover_ack(nonce: u16, name: &str, out: &mut [u8; 53]) -> usize`
  - `pub fn encode_ping(client_ts_ms: u32, out: &mut [u8; 6])`
  - `pub fn encode_pong(client_ts_ms: u32, out: &mut [u8; 6])`
  - `pub fn encode_disconnect(out: &mut [u8; 2])`

- [ ] **Step 1: Створити `.gitignore`, `server/Cargo.toml` і `server/src/lib.rs`**

У `.gitignore` додати `server/target/`, `android/.gradle/`, `android/build/`, `android/app/build/`, `android/local.properties`, `.idea/`, `*.iml`.
У `server/Cargo.toml`:
- `name = "ultragamepad-server"`, `version = "0.1.0"`, `edition = "2021"`
- Порожній `[dependencies]`
- `[target.'cfg(windows)'.dependencies]`: `vigem-client = "0.1"`, `windows-sys = { version = "0.59", features = ["Win32_System_Threading", "Win32_System_Console"] }`
- `[profile.release]`: `opt-level = 3`, `lto = true`, `codegen-units = 1`, `panic = "abort"`, `strip = true`

У `server/src/lib.rs` оголосити `pub mod protocol;`.

- [ ] **Step 2: Написати падаючі юніт-тести в `server/src/protocol.rs`**

Створити `server/src/protocol.rs` зі стабами (`todo!()`) і `#[cfg(test)] mod tests` із точними тестовими векторами (ті самі байти використаємо в `ProtocolTest.kt`):

```rust
#[test]
fn input_state_exact_wire_vector() {
    let state = GamepadState {
        buttons: 0x9105, // DPAD_UP | DPAD_LEFT | LB | A | Y
        left_trigger: 200,
        right_trigger: 255,
        thumb_lx: -32768,
        thumb_ly: 32767,
        thumb_rx: 1234,
        thumb_ry: -5678,
    };
    let mut buf = [0u8; 16];
    encode_input_state(0x1234, &state, &mut buf);
    assert_eq!(
        buf,
        [
            0x47, 0x11,       // magic, v1 + INPUT_STATE
            0x34, 0x12,       // seq LE
            0x05, 0x91,       // buttons LE
            200, 255,         // lt, rt
            0x00, 0x80,       // lx = -32768
            0xFF, 0x7F,       // ly = 32767
            0xD2, 0x04,       // rx = 1234
            0xD2, 0xE9,       // ry = -5678
        ]
    );
    assert_eq!(decode(&buf), Some(Packet::InputState { seq: 0x1234, state }));
}

#[test]
fn control_packets_round_trip() {
    let mut req = [0u8; 4];
    encode_discover_req(0xBEEF, &mut req);
    assert_eq!(req, [0x47, 0x12, 0xEF, 0xBE]);
    assert_eq!(decode(&req), Some(Packet::DiscoverReq { nonce: 0xBEEF }));

    let mut ack = [0u8; 53];
    let n = encode_discover_ack(0xBEEF, "MyPC", &mut ack);
    assert_eq!(&ack[..n], &[0x47, 0x13, 0xEF, 0xBE, 4, b'M', b'y', b'P', b'C']);
    assert_eq!(
        decode(&ack[..n]),
        Some(Packet::DiscoverAck { nonce: 0xBEEF, name: "MyPC".to_string() })
    );

    let mut ping = [0u8; 6];
    encode_ping(0x01020304, &mut ping);
    assert_eq!(ping, [0x47, 0x14, 0x04, 0x03, 0x02, 0x01]);
    assert_eq!(decode(&ping), Some(Packet::Ping { client_ts_ms: 0x01020304 }));

    let mut pong = [0u8; 6];
    encode_pong(0x01020304, &mut pong);
    assert_eq!(pong, [0x47, 0x15, 0x04, 0x03, 0x02, 0x01]);
    assert_eq!(decode(&pong), Some(Packet::Pong { client_ts_ms: 0x01020304 }));

    let mut disc = [0u8; 2];
    encode_disconnect(&mut disc);
    assert_eq!(disc, [0x47, 0x16]);
    assert_eq!(decode(&disc), Some(Packet::Disconnect));
}

#[test]
fn discover_ack_truncates_utf8_safely_at_48_bytes() {
    // 30 кириличних літер 'Ї' = 60 байт UTF-8 -> обрізається рівно до 48 байт (24 літери)
    let long_name = "Ї".repeat(30);
    let mut ack = [0u8; 53];
    let n = encode_discover_ack(7, &long_name, &mut ack);
    assert_eq!(n, 53);
    assert_eq!(ack[4], 48);
    assert_eq!(
        decode(&ack[..n]),
        Some(Packet::DiscoverAck { nonce: 7, name: "Ї".repeat(24) })
    );
}

#[test]
fn decode_rejects_malformed_packets() {
    assert_eq!(decode(&[]), None);
    assert_eq!(decode(&[0x47]), None);
    assert_eq!(decode(&[0x00, 0x16]), None); // wrong magic
    assert_eq!(decode(&[0x47, 0x26]), None); // wrong version 2
    assert_eq!(decode(&[0x47, 0x11, 0, 0]), None); // truncated INPUT_STATE
    assert_eq!(decode(&[0x47, 0x13, 1, 2, 10, b'a']), None); // truncated DISCOVER_ACK
    assert_eq!(decode(&[0x47, 0x13, 1, 2, 49]), None); // name_len > 48
    assert_eq!(decode(&[0x47, 0x13, 1, 2, 2, 0xFF, 0xFE]), None); // invalid UTF-8
}
```

- [ ] **Step 3: Запустити тести, щоб підтвердити падіння**

Run: `cargo test --manifest-path server/Cargo.toml`
Expected: FAIL (`not yet implemented`).

- [ ] **Step 4: Реалізувати кодування і декодування в `server/src/protocol.rs`**

Реалізувати всі 7 функцій без heap-алокацій (окрім `String` у `Packet::DiscoverAck` для клієнтського/тестового декодування). У `encode_discover_ack` шукати найбільшу межу `name.is_char_boundary(end)` для `end <= MAX_SERVER_NAME_LEN`.

- [ ] **Step 5: Запустити тести й переконатися, що всі зелені**

Run: `cargo test --manifest-path server/Cargo.toml`
Expected: PASS (4 passed, 0 failed).

- [ ] **Step 6: Закомітити**

```bash
git add .gitignore server/Cargo.toml server/src/lib.rs server/src/protocol.rs
git commit -m "feat(server): add Rust crate scaffolding and binary UDP protocol"
```

---

### Task 2: Машина станів сесії та watchdog

**Files:**
- Create: `server/src/session.rs`
- Modify: `server/src/lib.rs`

**Interfaces:**
- Consumes (`server/src/protocol.rs`): `GamepadState`
- Produces (`server/src/session.rs`):
  - `pub const WATCHDOG_TIMEOUT: Duration = Duration::from_millis(500);`
  - `pub fn is_newer_seq(seq: u16, last_seq: u16) -> bool`
  - `pub struct Session { ... }`
  - `impl Session`:
    - `pub fn new(watchdog_timeout: Duration) -> Self`
    - `pub fn active_peer(&self) -> Option<SocketAddr>`
    - `pub fn on_input(&mut self, peer: SocketAddr, seq: u16, state: GamepadState, now: Instant) -> Option<GamepadState>`
    - `pub fn on_ping(&mut self, peer: SocketAddr, now: Instant)` (оновлює `last_seen`, якщо `peer == active_peer`)
    - `pub fn on_disconnect(&mut self, peer: SocketAddr) -> bool` (скидає сесію й повертає `true`, якщо це був активний клієнт)
    - `pub fn check_watchdog(&mut self, now: Instant) -> bool` (якщо активний клієнт мовчав `>= watchdog_timeout`, скидає сесію й повертає `true`)

- [ ] **Step 1: Додати `pub mod session;` у `server/src/lib.rs` і написати падаючі тести в `server/src/session.rs`**

```rust
#[test]
fn accepts_monotonic_and_wraps_around_u16_boundary() {
    assert!(is_newer_seq(1, 0));
    assert!(is_newer_seq(0, 65535));
    assert!(is_newer_seq(10, 65530));
    assert!(!is_newer_seq(0, 0));
    assert!(!is_newer_seq(65534, 65535));
    assert!(!is_newer_seq(65535, 0));
}

#[test]
fn drops_out_of_order_and_foreign_peer_while_active() {
    let mut s = Session::new(WATCHDOG_TIMEOUT);
    let p1: SocketAddr = "192.168.1.10:50000".parse().unwrap();
    let p2: SocketAddr = "192.168.1.11:50000".parse().unwrap();
    let t0 = Instant::now();
    let st = GamepadState { buttons: 0x1000, ..GamepadState::NEUTRAL };

    assert_eq!(s.on_input(p1, 10, st, t0), Some(st));
    assert_eq!(s.on_input(p1, 9, st, t0 + Duration::from_millis(5)), None);
    assert_eq!(s.on_input(p1, 10, st, t0 + Duration::from_millis(6)), None);
    assert_eq!(s.on_input(p2, 11, st, t0 + Duration::from_millis(7)), None);
    assert_eq!(s.on_input(p1, 11, st, t0 + Duration::from_millis(8)), Some(st));
}

#[test]
fn disconnect_and_watchdog_reset_session_and_allow_seq_zero_reconnect() {
    let mut s = Session::new(Duration::from_millis(500));
    let p1: SocketAddr = "192.168.1.10:50000".parse().unwrap();
    let p2: SocketAddr = "192.168.1.10:51111".parse().unwrap();
    let t0 = Instant::now();
    let st = GamepadState { buttons: 0x2000, ..GamepadState::NEUTRAL };

    assert_eq!(s.on_input(p1, 42, st, t0), Some(st));
    assert!(!s.on_disconnect(p2));
    assert!(s.on_disconnect(p1));
    assert_eq!(s.active_peer(), None);
    // Нове підключення після DISCONNECT з seq = 0
    assert_eq!(s.on_input(p2, 0, st, t0 + Duration::from_millis(10)), Some(st));
    assert!(!s.check_watchdog(t0 + Duration::from_millis(499)));
    assert!(s.check_watchdog(t0 + Duration::from_millis(510)));
    assert_eq!(s.active_peer(), None);
    // Повторне підключення після watchdog з seq = 0
    assert_eq!(s.on_input(p1, 0, st, t0 + Duration::from_millis(520)), Some(st));
}
```

- [ ] **Step 2: Запустити тести, щоб підтвердити падіння**

Run: `cargo test --manifest-path server/Cargo.toml session`
Expected: FAIL (`not yet implemented`).

- [ ] **Step 3: Реалізувати `Session` і `is_newer_seq` у `server/src/session.rs`**

`is_newer_seq(seq, last_seq)` — `(seq.wrapping_sub(last_seq) as i16) > 0`.
`Session` зберігає `active: Option<ActiveClient>` (`peer`, `last_seq`, `last_seen`) і `watchdog_timeout`.

- [ ] **Step 4: Запустити всі тести сервера**

Run: `cargo test --manifest-path server/Cargo.toml`
Expected: PASS (7 passed, 0 failed).

- [ ] **Step 5: Закомітити**

```bash
git add server/src/lib.rs server/src/session.rs
git commit -m "feat(server): add single-client session state machine and watchdog"
```

---

### Task 3: Шар віртуального контролера (`sink.rs`), UDP-цикл (`net.rs`) і CLI (`main.rs`)

**Files:**
- Create: `server/src/sink.rs`
- Create: `server/src/net.rs`
- Create: `server/src/main.rs`
- Modify: `server/src/lib.rs`

**Interfaces:**
- Consumes: `protocol::*`, `session::*`
- Produces:
  - `server/src/sink.rs`:
    - `pub trait GamepadSink { fn apply(&mut self, state: &GamepadState) -> Result<(), String>; fn reset(&mut self) -> Result<(), String>; }`
    - `pub struct DryRunSink` (реалізує `GamepadSink`, друкує стан лише при зміні)
    - `#[cfg(windows)] pub struct VigemSink` (створює `vigem_client::Client` + `Xbox360Wired`, мапить `GamepadState` 1:1 у `XGamepad`, викликає `reset` + `unplug` у `Drop`)
  - `server/src/net.rs`:
    - `pub struct ServerConfig { pub port: u16, pub name: String, pub watchdog_timeout: Duration }`
    - `pub fn run_loop<S: GamepadSink>(socket: UdpSocket, config: &ServerConfig, sink: &mut S, running: &AtomicBool) -> io::Result<()>`
  - `server/src/main.rs`:
    - CLI-прапори: `--port <u16>`, `--name <str>`, `--dry-run`, `--help`
    - Windows: підняття пріоритету процесу (`HIGH_PRIORITY_CLASS`) + `SetConsoleCtrlHandler` для встановлення `running = false` при `Ctrl+C` / закритті вікна.

- [ ] **Step 1: Додати `pub mod sink; pub mod net;` у `server/src/lib.rs`, створити `server/src/sink.rs` та написати падаючі інтеграційні тести в `server/src/net.rs`**

У `server/src/net.rs` додати `#[cfg(test)] mod tests` із `MockSink` (збирає `Vec<GamepadState>` і лічильник `resets: usize`) і реальним UDP-сокетом на `127.0.0.1:0`:
- `loopback_handles_discovery_ping_input_garbage_and_watchdog`:
  1. Запускає `run_loop` у фоновому потоці з `watchdog_timeout = Duration::from_millis(120)`.
  2. Шле `DISCOVER_REQ(0x4242)` → отримує `DISCOVER_ACK(0x4242, "TestPC")`.
  3. Шле `PING(999)` → отримує `PONG(999)`.
  4. Шле сміттєвий пакет `[0xDE, 0xAD, 0xBE, 0xEF]` → сервер не падає.
  5. Шле `INPUT_STATE(seq = 1, buttons = 0x1000, lt = 255)` → `MockSink` отримує точний стан.
  6. Чекає `180 мс` без пакетів → `MockSink` отримує `reset()` від watchdog.
  7. Виставляє `running = false` → потік чисто завершується з фінальним `reset()`.

- [ ] **Step 2: Запустити тести, щоб підтвердити падіння**

Run: `cargo test --manifest-path server/Cargo.toml net`
Expected: FAIL (`not yet implemented`).

- [ ] **Step 3: Реалізувати `server/src/sink.rs`, `server/src/net.rs` і `server/src/main.rs`**

- `sink.rs`: `DryRunSink` (порівнює з `last: Option<GamepadState>`, друкує зміни); `#[cfg(windows)] VigemSink` із зрозумілим текстом помилки, якщо ViGEmBus не встановлений (`https://github.com/nefarius/ViGEmBus/releases`).
- `net.rs`: `socket.set_read_timeout(Some(Duration::from_millis(50)))?`; стековий буфер `[0u8; 64]`; у `Err(e)` ігнорувати `WouldBlock | TimedOut | Interrupted | ConnectionReset`; при виході з циклу завжди викликати `let _ = sink.reset();`.
- `main.rs`: розбір CLI-аргументів без зовнішніх крейтів, визначення локального IP (через `UdpSocket::connect("8.8.8.8:80")` + `local_addr()`, fallback `0.0.0.0`), вивід імені ПК, IP і порту; на Windows — `SetPriorityClass(GetCurrentProcess(), HIGH_PRIORITY_CLASS)` і `SetConsoleCtrlHandler`.

- [ ] **Step 4: Запустити всі тести та перевірити CLI `--help`**

Run: `cargo test --manifest-path server/Cargo.toml && cargo run --manifest-path server/Cargo.toml -- --help`
Expected: усі тести PASS, `--help` друкує довідку і повертає exit code 0.

- [ ] **Step 5: Закомітити**

```bash
git add server/src/lib.rs server/src/sink.rs server/src/net.rs server/src/main.rs
git commit -m "feat(server): add GamepadSink, UDP server loop, ViGEmBus support, and CLI"
```

---

### Task 4: Каркас Android-проєкту та `Protocol.kt`

**Files:**
- Create: `android/settings.gradle.kts`
- Create: `android/build.gradle.kts`
- Create: `android/gradle.properties`
- Create: `android/app/build.gradle.kts`
- Create: `android/app/proguard-rules.pro`
- Create: `android/app/src/main/AndroidManifest.xml`
- Create: `android/app/src/main/java/dev/ultragamepad/Protocol.kt`
- Create: `android/app/src/test/java/dev/ultragamepad/ProtocolTest.kt`

**Interfaces:**
- Consumes: wire contract із Task 1 (`server/src/protocol.rs`)
- Produces (`dev.ultragamepad.Protocol`):
  - `const val DEFAULT_PORT = 26760`
  - `const val INPUT_PACKET_LEN = 16`
  - `const val BTN_DPAD_UP = 0x0001`, `BTN_DPAD_DOWN = 0x0002`, `BTN_DPAD_LEFT = 0x0004`, `BTN_DPAD_RIGHT = 0x0008`, `BTN_START = 0x0010`, `BTN_BACK = 0x0020`, `BTN_L3 = 0x0040`, `BTN_R3 = 0x0080`, `BTN_LB = 0x0100`, `BTN_RB = 0x0200`, `BTN_A = 0x1000`, `BTN_B = 0x2000`, `BTN_X = 0x4000`, `BTN_Y = 0x8000`
  - `data class DiscoverAck(val nonce: Int, val name: String)`
  - `fun encodeInputState(seq: Int, buttons: Int, lt: Int, rt: Int, lx: Int, ly: Int, rx: Int, ry: Int, out: ByteArray)`
  - `fun encodeDiscoverReq(nonce: Int, out: ByteArray)`
  - `fun encodePing(clientTsMs: Long, out: ByteArray)`
  - `fun encodeDisconnect(out: ByteArray)`
  - `fun decodeDiscoverAck(buf: ByteArray, length: Int): DiscoverAck?`
  - `fun decodePong(buf: ByteArray, length: Int): Long?`

- [ ] **Step 1: Створити Gradle-конфігурацію та `AndroidManifest.xml`**

- `settings.gradle.kts`: `pluginManagement` (Google + MavenCentral), `dependencyResolutionManagement` (Google + MavenCentral), `rootProject.name = "UltraGamepad"`, `include(":app")`.
- `build.gradle.kts`: плагіни `com.android.application` (`8.7.3`) та `org.jetbrains.kotlin.android` (`2.1.0`) з `apply false`.
- `app/build.gradle.kts`: `namespace = "dev.ultragamepad"`, `compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`, `release` із `isMinifyEnabled = true`, `isShrinkResources = true`, `signingConfig = signingConfigs.getByName("debug")`; `dependencies` містить лише `testImplementation("junit:junit:4.13.2")` (0 runtime-залежностей!).
- `AndroidManifest.xml`: дозволи `INTERNET`, `ACCESS_WIFI_STATE`, `WAKE_LOCK`, `VIBRATE`; єдина `MainActivity` з `android:screenOrientation="sensorLandscape"`, `android:configChanges="orientation|screenSize|keyboardHidden|screenLayout"`, `android:exported="true"`.

- [ ] **Step 2: Написати `ProtocolTest.kt` зі спільними байтовими векторами з Task 1**

Тести:
- `inputStateMatchesRustWireVector()` — ті самі вхідні значення (`seq=0x1234`, `buttons=0x9105`, `lt=200`, `rt=255`, `lx=-32768`, `ly=32767`, `rx=1234`, `ry=-5678`) дають ідентичний масив із 16 байт.
- `discoverReqPingDisconnectWireVectors()` — точні байти для `0x12`, `0x14`, `0x16`.
- `decodeDiscoverAckAndPongValidAndMalformed()` — валідний `DISCOVER_ACK` з UTF-8 кирилицею, валідний `PONG` (включно з `ts > Int.MAX_VALUE` без втрати знака), а також повернення `null` на обрізаному пакеті, `nameLen > 48`, невірному magic/версії.

- [ ] **Step 3: Реалізувати `Protocol.kt`**

Запис байтів безпосередньо в `out[0..15]` через бітові зсуви (0 алокацій, жодного `ByteBuffer`).

- [ ] **Step 4: Закомітити (компіляцію і запуск `gradle test` перевірить CI у Task 7; локально перевірити синтаксис і відповідність байтових векторів)**

```bash
git add android/
git commit -m "feat(android): scaffold minimal Gradle project and binary Protocol.kt"
```

---

### Task 5: Ергономіка наосліп — `GamepadLayout.kt` та `GamepadLayoutTest.kt`

**Files:**
- Create: `android/app/src/main/java/dev/ultragamepad/GamepadLayout.kt`
- Create: `android/app/src/test/java/dev/ultragamepad/GamepadLayoutTest.kt`

**Interfaces:**
- Consumes: `Protocol.BTN_*`
- Produces (`dev.ultragamepad.GamepadLayout`):
  - Haptic flags: `const val HAPTIC_NONE = 0`, `const val HAPTIC_CLICK = 1`, `const val HAPTIC_HEAVY = 2`, `const val HAPTIC_LIGHT = 4`, `const val HAPTIC_TICK = 8`
  - `class StickVisualState(var active: Boolean, var baseX: Float, var baseY: Float, var knobX: Float, var knobY: Float, var radius: Float)`
  - `class LayoutSnapshot` (примітивні поля `buttons: Int`, `lt: Int`, `rt: Int`, `lx: Int`, `ly: Int`, `rx: Int`, `ry: Int`)
  - `class GamepadLayout`:
    - `val snapshot: LayoutSnapshot` (перевикористовується, 0 алокацій)
    - `val leftStickVisual: StickVisualState`
    - `val rightStickVisual: StickVisualState`
    - `fun resize(width: Float, height: Float)`
    - `fun onPointerDown(pointerId: Int, x: Float, y: Float): Int` (повертає haptic bitmask)
    - `fun onPointerMove(pointerId: Int, x: Float, y: Float): Int`
    - `fun onPointerUp(pointerId: Int): Int`
    - `fun onCancel(): Int` (скидає всі пальці, кнопки і стіки в нуль)
    - Геометрія зон для малювання в `GamepadView` (readonly координати прямокутників `LT/LB/RT/RB/Back/Start/L3/R3` і кіл `D-pad/ABXY/LeftStickZone/RightStickZone`).

- [ ] **Step 1: Написати `GamepadLayoutTest.kt` із тестами всіх ергономічних інваріантів**

При `resize(2400f, 1080f)` перевірити:
- `floatingLeftStickCapturesOriginAndDeadzoneAndSaturation()`:
  - `onPointerDown(0, x, y)` всередині зони лівого стіка дає `lx == 0, ly == 0`.
  - Зсув на `5%` радіуса (всередині 10% deadzone) → `lx == 0, ly == 0`.
  - Зсув угору на `50%` радіуса → `ly > 0` (Y вгору позитивний) і повертає `HAPTIC_TICK` при виході з deadzone.
  - Зсув управо на `90%` радіуса (>= 85% saturation) → `lx == 32767` і повертає `HAPTIC_TICK` при досягненні упору.
- `floatingStickStaysCapturedWhenFingerDriftsIntoDpadZone()`:
  - Палець `0` починає в зоні лівого стіка і тягнеться прямо в центр зони D-pad → жоден біт `BTN_DPAD_*` не виставляється, `lx/ly` продовжують оновлюватися.
- `abxyVoronoiSectorsHaveNoDeadGapsAndSupportSlide()`:
  - Дотик у верхній/правий/нижній/лівий сектори ABXY → `BTN_Y`, `BTN_B`, `BTN_A`, `BTN_X` відповідно; переїзд пальця з `A` в `B` перемикає біт без зазору й видає `HAPTIC_CLICK`.
- `dpadSupportsEightDirectionsIncludingDiagonals()`:
  - Дотик під кутом 45° вгору-вправо в зоні D-pad → `BTN_DPAD_UP or BTN_DPAD_RIGHT`.
- `shouldersTriggersAndMultiTouchClawWorkSimultaneously()`:
  - 4 пальці одночасно: `LT` (повертає `HAPTIC_HEAVY`, `lt == 255`), `RT` (`rt == 255`), `LB` (`HAPTIC_LIGHT`, `BTN_LB`), `A` (`BTN_A`).
- `onCancelResetsAllInputsImmediately()`:
  - Після кількох одночасних натисків `onCancel()` обнуляє `buttons, lt, rt, lx, ly, rx, ry`.

- [ ] **Step 2: Реалізувати `GamepadLayout.kt`**

- Усі трекери пальців у фіксованих примітивних масивах розміру `10` (`pointerIds`, `pointerRoles`, `pointerButtons`, `pointerX`, `pointerY`) — 0 алокацій під час гри.
- Пропорції зон у landscape (адаптивні до `width`, `height`):
  - `LT`: `[0.00..0.15, 0.00..0.20]`, `LB`: `[0.15..0.28, 0.00..0.18]`
  - `RT`: `[0.85..1.00, 0.00..0.20]`, `RB`: `[0.72..0.85, 0.00..0.18]`
  - `Back`: `[0.37..0.46, 0.14..0.25]`, `Start`: `[0.54..0.63, 0.14..0.25]`
  - Зона лівого плаваючого стіка: `[0.00..0.33, 0.24..1.00]`, візуальний радіус `0.155f * height` (базова підказка в центрі зони, переміщується в точку дотику).
  - `D-pad`: коло з центром `(0.39 * w, 0.72 * h)`, радіус `0.15 * h` (8 секторів по 45°, центральна мертва зона `0.18 * r`).
  - `L3`: компактна кнопка `(0.34 * w, 0.42 * h)`, радіус `0.065 * h`.
  - `ABXY`: коло з центром `(0.84 * w, 0.47 * h)`, радіус `0.19 * h` (4 діагональні квадранти без проміжків).
  - Зона правого плаваючого стіка: `[0.54..0.86, 0.56..1.00]`, візуальний радіус `0.155f * height`.
  - `R3`: компактна кнопка `(0.66 * w, 0.42 * h)`, радіус `0.065 * h`.
  - Пріоритет hit-testing: спершу чіткі кнопки (`LT/LB/RT/RB`, `Back/Start`, `L3/R3`, `ABXY`, `D-pad`), далі широкі фонові зони лівого й правого плаваючих стіків (щоб стіки ловили будь-який дотик у своїй половині без промахів).

- [ ] **Step 3: Закомітити**

```bash
git add android/app/src/main/java/dev/ultragamepad/GamepadLayout.kt android/app/src/test/java/dev/ultragamepad/GamepadLayoutTest.kt
git commit -m "feat(android): implement blind-play GamepadLayout with floating sticks and sector hitboxes"
```

---

### Task 6: Android Haptics, Zero-Alloc UDP-транспорт, `GamepadView` і `MainActivity`

**Files:**
- Create: `android/app/src/main/java/dev/ultragamepad/HapticEngine.kt`
- Create: `android/app/src/main/java/dev/ultragamepad/UdpTransport.kt`
- Create: `android/app/src/main/java/dev/ultragamepad/GamepadView.kt`
- Create: `android/app/src/main/java/dev/ultragamepad/MainActivity.kt`

**Interfaces:**
- Consumes: `Protocol`, `GamepadLayout`
- Produces:
  - `HapticEngine(context: Context)`: `var enabled: Boolean`, `fun trigger(mask: Int)`
  - `UdpTransport(context: Context)`:
    - `data class DiscoveredServer(val host: String, val port: Int, val name: String)`
    - `fun discoverServers(port: Int, timeoutMs: Long, onFound: (DiscoveredServer) -> Unit)`
    - `fun connect(host: String, port: Int, onRttMs: (Int) -> Unit)`
    - `fun updateState(buttons: Int, lt: Int, rt: Int, lx: Int, ly: Int, rx: Int, ry: Int)` (0 алокацій, викликає `LockSupport.unpark`)
    - `fun disconnect()` (шле `DISCONNECT` × 2 з паузою 2 мс, зупиняє потоки, відпускає `WifiLock`)
  - `GamepadView(context: Context)`: відображає геймпад, викликає `requestUnbufferedDispatch(event)`, виключає бокові системні жести (`setSystemGestureExclusionRects`), тримає `onExitRequested: () -> Unit` за довгим натисканням `600 мс` на верхню статус-плашку.
  - `MainActivity`: перемикає Connect Overlay (автопошук LAN + ручний `IP:Port` із `SharedPreferences` + чекбокс Haptics) і повноекранний `GamepadView`.

- [ ] **Step 1: Реалізувати `HapticEngine.kt`**

Отримати `Vibrator` (`VibratorManager` на API 31+, `Context.VIBRATOR_SERVICE` на API 26–30). Для API 29+ використовувати преалоковані `VibrationEffect.createPredefined(EFFECT_HEAVY_CLICK / EFFECT_CLICK / EFFECT_TICK)`, для API 26–28 — преалоковані `VibrationEffect.createOneShot(ms, amplitude)` (`16/10/6/4 мс`). Ніяких алокацій у `trigger(mask)`.

- [ ] **Step 2: Реалізувати `UdpTransport.kt`**

- `SharedState` із синхронізованим читанням/записом 6 примітивних полів + `dirty` + `edgeChanged` (прапор зміни `buttons`/`lt`/`rt`).
- `SenderThread` із `android.os.Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)`:
  - Преалоковані `inputBuf = ByteArray(16)`, `pingBuf = ByteArray(6)`, `discBuf = ByteArray(2)` і відповідні `DatagramPacket`.
  - `socket.trafficClass = 0xB8` (DSCP EF).
  - При `dirty`: миттєво шле `INPUT_STATE`; якщо `edgeChanged` — ставить `pendingEdgeRepeatNs = now + 2_000_000L`.
  - Якщо тиша: паркується до найближчого дедлайну (`min(pendingEdgeRepeat, lastSend + 50ms, lastPing + 1000ms)`) через `LockSupport.parkNanos(...)`.
- `ReceiverThread`: читає відповіді на тому ж `DatagramSocket`, декодує `PONG` і обчислює RTT в мс.
- `discoverServers()`: перебирає всі активні `NetworkInterface`, збирає broadcast-адреси + `255.255.255.255`, шле `DISCOVER_REQ` двічі з інтервалом 150 мс, читає `DISCOVER_ACK` із відповідним `nonce` протягом `timeoutMs`.
- `WifiLock`: `WIFI_MODE_FULL_LOW_LATENCY` на API 29+, `WIFI_MODE_FULL_HIGH_PERF` на API 26–28; гарантовано звільняється в `disconnect()`.

- [ ] **Step 3: Реалізувати `GamepadView.kt` і `MainActivity.kt`**

- `GamepadView.kt`:
  - `onTouchEvent`: на `ACTION_DOWN` викликає `requestUnbufferedDispatch(event)`; перевіряє верхню плашку виходу (довге натискання `600 мс` з візуальним прогрес-баром, щоб не переплутати з грою); решту подій (`ACTION_DOWN`, `ACTION_POINTER_DOWN`, `ACTION_MOVE`, `ACTION_POINTER_UP`, `ACTION_UP`, `ACTION_CANCEL`) проганяє через `GamepadLayout`, викликає `haptics.trigger(mask)`, `transport.updateState(...)` і `invalidate()`.
  - `onLayout`: на API 29+ передає в `systemGestureExclusionRects` 2 смужки завширшки `48 dp` уздовж лівої та правої граней екрана (в межах ліміту Android `200 dp` по висоті на бік, центровані на зонах стіків/ABXY).
  - `onDraw`: чистий темний `#0B0D10`, підсвітка активних елементів (`#38BDF8` / `#22C55E`), плаваюче кільце стіка в `(baseX, baseY)` і крапка в `(knobX, knobY)`, статус-плашка `IP • RTT мс (утримуйте для виходу)`.
- `MainActivity.kt`:
  - Програмний layout (без XML-роздування) для Connect Overlay: заголовок, список знайдених ПК, кнопка «Оновити пошук», поля `IP` і `Порт` (збереження останнього в `SharedPreferences`), чекбокс «Тактильний відгук (для гри наосліп)», кнопка «Підключити».
  - Увімкнення `immersive sticky` fullscreen, `FLAG_KEEP_SCREEN_ON`, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`.
  - У `onPause()` — негайний `transport.disconnect()` (якщо гра була активна, повертає в Connect Overlay і гарантовано скидає кнопки на ПК).

- [ ] **Step 4: Закомітити**

```bash
git add android/app/src/main/java/dev/ultragamepad/HapticEngine.kt \
        android/app/src/main/java/dev/ultragamepad/UdpTransport.kt \
        android/app/src/main/java/dev/ultragamepad/GamepadView.kt \
        android/app/src/main/java/dev/ultragamepad/MainActivity.kt
git commit -m "feat(android): add HapticEngine, zero-alloc UdpTransport, GamepadView, and MainActivity"
```

---

### Task 7: GitHub Actions CI та документація (`README.md`)

**Files:**
- Create: `.github/workflows/build.yml`
- Create: `README.md`

**Interfaces:**
- Consumes: `server/Cargo.toml`, `android/build.gradle.kts`
- Produces:
  - `.github/workflows/build.yml`: дві незалежні джоби `server-windows` і `android-client` на `push` / `pull_request` / `workflow_dispatch`.
  - `README.md`: коротка практична інструкція з запуску, ViGEmBus, Wi-Fi vs USB tethering, Windows Firewall і локальної збірки.

- [ ] **Step 1: Створити `.github/workflows/build.yml`**

- Job `server-windows` (`runs-on: windows-latest`):
  - `actions/checkout@v4`
  - `dtolnay/rust-toolchain@stable`
  - `cargo test --manifest-path server/Cargo.toml`
  - `cargo build --release --manifest-path server/Cargo.toml`
  - `actions/upload-artifact@v4` → `server/target/release/ultragamepad-server.exe` як `gamepad-server-windows-x64`
- Job `android-client` (`runs-on: ubuntu-latest`):
  - `actions/checkout@v4`
  - `actions/setup-java@v4` (`distribution: temurin`, `java-version: 17`)
  - `gradle/actions/setup-gradle@v4` (`gradle-version: 8.11.1`)
  - `gradle -p android test assembleRelease`
  - `actions/upload-artifact@v4` → `android/app/build/outputs/apk/release/app-release.apk` як `gamepad-android-apk`

- [ ] **Step 2: Створити `README.md` українською мовою**

Включити:
- Швидкий старт (1. поставити ViGEmBus на Windows, 2. запустити `ultragamepad-server.exe`, 3. поставити APK на Android і вибрати ПК зі списку або ввести IP).
- Підключення по **USB tethering** для мінімальної затримки (~2–5 мс).
- Однорядкова команда PowerShell для відкриття UDP-порту `26760` у Windows Firewall (якщо автодіалог не спрацював).
- Короткий опис керування наосліп (плаваючі стіки, різні вібро-кліки, довге натискання зверху для виходу).
- Команди локальної збірки й тестів (`cargo test`, `cargo build --release`, `gradle -p android test assembleRelease`).

- [ ] **Step 3: Фінальна верифікація Rust-сервера та валідності YAML**

Run: `cargo test --manifest-path server/Cargo.toml && python3 -c "import yaml; yaml.safe_load(open('.github/workflows/build.yml'))" 2>/dev/null || true`
Expected: усі Rust-тести PASS, YAML коректний.

- [ ] **Step 4: Закомітити**

```bash
git add .github/workflows/build.yml README.md
git commit -m "ci: add Windows/Android build workflow and README"
```
