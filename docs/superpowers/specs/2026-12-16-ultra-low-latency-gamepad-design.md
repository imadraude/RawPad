# Design Specification: RawPad — Ultra-Lightweight, Ultra-Low-Latency Gamepad (Android → Windows)

**Date:** 2026-12-16  
**Status:** Implemented  

---

## 1. Goal, v1 Scope, and Success Criteria

Build a phone-to-PC virtual Xbox 360 gamepad system with minimal input latency, minimal resource footprint, and ergonomics designed for eyes-free play (the player watches the PC monitor rather than the phone screen).

### In Scope (v1)
- **Server (Windows x64, Rust):** tiny standalone console binary (< 5 MB RAM) receiving input over raw UDP and feeding Windows via the **ViGEmBus** driver as a native Xbox 360 (XInput) controller.
- **Client (Android 8+, pure Kotlin, zero UI frameworks):** minimal R8-minified APK with the full Xbox 360 control set (2 analog sticks, L3/R3, D-pad, ABXY, LB/RB, LT/RT, Start/Back), tuned for eyes-free use.
- **Connection (1 phone → 1 PC):** LAN auto-discovery via UDP broadcast + manual `IP:Port` entry (works transparently over both Wi-Fi and USB tethering).
- **Build & Tests:** local build support + GitHub Actions CI building `.exe` and `.apk`; full unit & integration test coverage for protocol, session state machine, and touch layout geometry.

### Out of Scope (v1)
- Gyroscope/accelerometer and game-to-phone rumble backchannel.
- Visual drag-and-drop button layout editor.
- Multi-controller support (> 1 phone simultaneously).
- iOS client and Linux/macOS native gamepad drivers (server supports `--dry-run` on non-Windows for network debugging).

### Target Metrics
- Touch-to-XInput latency: **~2–5 ms** over USB tethering, **~4–10 ms** over 5/6 GHz Wi-Fi.
- Server packet handling: **< 0.1 ms**, 0 heap allocations on the hot path.
- Client touch/send hot path: **0 allocations**, unbuffered digitizer dispatch, zero GC pauses.

---

## 2. System Architecture & Data Flow

```text
[Android]
  Digitizer (120-240 Hz, requestUnbufferedDispatch)
       │
       ▼
  GamepadView ──► GamepadLayout (multi-touch, floating sticks, sectors)
       │               │
       │               ├──► HapticEngine (async tactile click)
       │               ▼
       │          SharedState (primitive fields, 0 allocations)
       │               │  LockSupport.unpark()
       │               ▼
       │          SenderThread (elevated priority, ByteArray(16))
       │               │  UDP (DSCP EF 0xB8, WIFI_MODE_FULL_LOW_LATENCY)
       ▼               ▼
  Canvas UI      ═══ Network (Wi-Fi LAN or USB tethering) ═══
                       │
[Windows]              ▼
                  UdpSocket (0.0.0.0:26760, stack buffer [u8; 64])
                       │
                       ▼
                  protocol::decode() ──► session::Session (seq + 500 ms watchdog)
                                              │
                                              ▼
                                         GamepadSink::apply()
                                              │
                                              ▼
                                         ViGEmBus (Xbox 360 Wired / XInput)
```

---

## 3. Binary UDP Protocol v1

All traffic (input, discovery, ping/pong, disconnect) shares a **single UDP port** (default `26760`, configurable via `--port`), requiring only one socket and one Windows Firewall rule.

- **Byte order:** Little-Endian (`LE`).
- **Header (2 bytes):**
  - `byte[0]` = `0x47` (`'G'`, magic).
  - `byte[1]` = `(VERSION << 4) | MSG_TYPE`, where `VERSION = 1`.

### Packet Types

| Type | Code (`byte[1]`) | Direction | Size | Payload After Header |
|------|------------------|-----------|------|----------------------|
| `INPUT_STATE` | `0x11` | Client → Server | **16 bytes** | `seq: u16`, `buttons: u16`, `lt: u8`, `rt: u8`, `lx: i16`, `ly: i16`, `rx: i16`, `ry: i16` |
| `DISCOVER_REQ` | `0x12` | Client → Broadcast | **4 bytes** | `nonce: u16` |
| `DISCOVER_ACK` | `0x13` | Server → Client | **5..53 bytes** | `nonce: u16`, `name_len: u8` (`0..=48`), `name_utf8: [u8; name_len]` |
| `PING` | `0x14` | Client → Server | **6 bytes** | `client_ts_ms: u32` |
| `PONG` | `0x15` | Server → Client | **6 bytes** | `client_ts_ms: u32` (echoed verbatim) |
| `DISCONNECT` | `0x16` | Client → Server | **2 bytes** | — |

### `INPUT_STATE` Layout (16 Bytes)

| Offset | Field | Type | Range / Format |
|--------|-------|------|----------------|
| `0` | `magic` | `u8` | `0x47` |
| `1` | `ver_type` | `u8` | `0x11` |
| `2..4` | `seq` | `u16 LE` | Monotonic sequence (`0..65535` with wrap-around) |
| `4..6` | `buttons` | `u16 LE` | 1:1 with XInput `XUSB_BUTTON` |
| `6` | `left_trigger` | `u8` | `0..=255` |
| `7` | `right_trigger` | `u8` | `0..=255` |
| `8..10` | `thumb_lx` | `i16 LE` | `-32768..=32767` (right = `+`) |
| `10..12` | `thumb_ly` | `i16 LE` | `-32768..=32767` (up = `+`, matching XInput) |
| `12..14` | `thumb_rx` | `i16 LE` | `-32768..=32767` (right = `+`) |
| `14..16` | `thumb_ry` | `i16 LE` | `-32768..=32767` (up = `+`, matching XInput) |

### `buttons: u16` Bitmask (1:1 XInput)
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

### Ordering, Loss Resilience, and Watchdog
1. **Sequence freshness (RFC 1982):** accept if first packet in session or `(seq.wrapping_sub(last_seq) as i16) > 0`; silently drop stale/out-of-order packets.
2. **Button/trigger edge-repeat:** whenever `buttons`, `lt`, or `rt` changes, send immediately and repeat the latest state once more after **2 ms** with a fresh `seq`.
3. **Heartbeat:** send current state every **50 ms** when idle.
4. **Server watchdog:** if no valid `INPUT_STATE` or `PING` arrives from the active peer for **500 ms**, reset virtual gamepad to neutral (`GamepadState::NEUTRAL`) and release the slot (`active_client = None`).
5. **Clean exit:** on pause/exit, client sends `DISCONNECT` twice (2 ms apart); server immediately resets gamepad to neutral and releases the slot.
6. **Single active client:** while occupied, `INPUT_STATE` from other `SocketAddr`s is ignored; `DISCOVER_REQ` and `PING` remain responsive.

---

## 4. Windows Server in Rust (`server/`)

- Core modules (`protocol`, `session`, `sink`, `net`, `main`): **0 external runtime dependencies** (pure `std`).
- Windows-only (`[target.'cfg(windows)'.dependencies]`): `vigem-client` + `windows-sys` (`Win32_Foundation`, `Win32_System_Threading`, `Win32_System_Console`) for `HIGH_PRIORITY_CLASS` and `Ctrl+C` / console-close cleanup.
- Release profile: `opt-level = 3`, `lto = true`, `codegen-units = 1`, `panic = "abort"`, `strip = true`.
- Resilience: ignores transient socket errors plus Windows Winsock `WSAECONNRESET` (10054) and `WSAEMSGSIZE` (10040) on oversized LAN datagrams.

---

## 5. Android Client in Kotlin (`android/`)

- Pure Android SDK (`android.app.Activity`, `View`, `Canvas`), **zero AndroidX/AppCompat/Material/Compose dependencies**.
- `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, R8 minification & resource shrinking enabled.
- Permissions: `INTERNET`, `ACCESS_WIFI_STATE`, `WAKE_LOCK`, `VIBRATE`.
- Eyes-free ergonomics:
  - **Floating-origin sticks** (10% radial deadzone, 85% saturation, Y-up inversion, captured per `pointerId` even outside stick zone).
  - **Gapless sector hitboxes:** 4-quadrant Voronoi `ABXY` and 8-sector `D-pad` with diagonals and thumb sliding.
  - **Edge-anchored shoulders/triggers:** `LT/LB` and `RT/RB` flush against the top corners.
  - **Distinct haptics:** heavy click (`LT/RT`), light click (`LB/RB`), crisp click (`ABXY`/`D-pad`/utility), soft tick (stick deadzone exit & 100% saturation).
  - **Accidental-exit guards:** `setSystemGestureExclusionRects` along side edges + 600 ms long-press on the top status pill to exit.
- Hot path: `requestUnbufferedDispatch()`, primitive arrays for up to 10 pointers, `LockSupport.unpark()`, `THREAD_PRIORITY_URGENT_AUDIO`, pre-allocated `ByteArray(16)` & `Paint.FontMetrics()`, `WIFI_MODE_FULL_LOW_LATENCY`, DSCP EF (`0xB8`).

---

## 6. Repository Layout, Testing, and CI

- `server/` — Rust crate tested via `cargo test --manifest-path server/Cargo.toml`.
- `android/` — Gradle Kotlin DSL project tested via `gradle -p android test assembleRelease` (shared wire vectors in `ProtocolTest.kt` + ergonomic invariants in `GamepadLayoutTest.kt`).
- `.github/workflows/build.yml` — `server-windows` (`windows-latest`) and `android-client` (`ubuntu-latest`) building and uploading release artifacts.
