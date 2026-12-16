# Implementation Plan: RawPad — Ultra-Lightweight, Ultra-Low-Latency Gamepad (Android → Windows)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a complete Android-to-Windows virtual Xbox 360 gamepad over raw UDP (Wi-Fi and USB tethering) with eyes-free ergonomics, unit/integration tests, and GitHub Actions CI for `.exe` and `.apk` artifacts.

**Architecture:** Single 16-byte binary UDP protocol v1 on port `26760` (input, LAN discovery, ping/pong, disconnect). Windows server in Rust (`std` core without async runtime + Windows-only `vigem-client`) split cleanly into `protocol`, `session`, `sink`, and `net`. Pure Kotlin Android client (`android.app.Activity` + `Canvas`, zero UI frameworks) with `requestUnbufferedDispatch`, zero hot-path allocations, floating sticks, and distinct haptics for eyes-free play.

**Tech Stack:** Rust (edition 2021, `std`, Windows-only `vigem-client` + `windows-sys`), Kotlin (Android SDK `minSdk 26` / `targetSdk 35`, Gradle 8.11.1 Kotlin DSL, JUnit 4), GitHub Actions.

**Spec:** [2026-12-16-ultra-low-latency-gamepad-design.md](docs/superpowers/specs/2026-12-16-ultra-low-latency-gamepad-design.md)

## Global Constraints

- Default port: UDP `26760` (single socket for input, discovery, ping/pong, and disconnect).
- Protocol v1: Little-Endian, `magic = 0x47`, `version = 1`, `INPUT_STATE = 0x11` (16 bytes), `DISCOVER_REQ = 0x12` (4 bytes), `DISCOVER_ACK = 0x13` (5..53 bytes, `name_len <= 48`), `PING = 0x14` (6 bytes), `PONG = 0x15` (6 bytes), `DISCONNECT = 0x16` (2 bytes).
- `buttons: u16` bitmask 1:1 with XInput `XUSB_BUTTON` (`0x0001..0x8000`).
- Rust server core: 0 external runtime dependencies; `vigem-client` and `windows-sys` (`Win32_Foundation`, `Win32_System_Threading`, `Win32_System_Console`) only under `cfg(windows)`.
- Android client: `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, zero UI dependencies (no AndroidX/AppCompat/Material/Compose); zero allocations on the touch/send/draw hot path.
- Eyes-free ergonomics: floating sticks (10% deadzone, 85% saturation, Y-up `+32767`), gapless 4-quadrant ABXY, 8-sector D-pad, edge-anchored LT/LB/RT/RB, differentiated haptics, `setSystemGestureExclusionRects`, 600 ms long-press exit guard.

## Review Focus

- **`seq: u16` wrap-around (`65535 → 0`) during long sessions:** `seq = 0` after `65535` is accepted as newer; duplicates or older sequences are dropped (Task 2).
- **Reconnect with `seq = 0` after client restart or port change:** foreign `INPUT_STATE` ignored while active peer is alive; `DISCONNECT` or 500 ms watchdog resets `active_client` and `last_seq` for immediate reconnect (Task 2).
- **Multi-byte UTF-8 PC name > 48 bytes and truncated `DISCOVER_ACK`:** server truncates safely on a UTF-8 char boundary to `<= 48` bytes; Rust and Kotlin decoders return `None`/`null` on malformed/truncated frames (Tasks 1 & 4).
- **Floating stick pointer capture and `ACTION_CANCEL`:** a finger starting in Left Stick that drifts into D-pad stays bound to Left Stick without triggering D-pad; `ACTION_CANCEL` resets all inputs immediately (Task 5).
- **Malformed/oversized LAN UDP datagrams and Winsock errors (`ConnectionReset` / `WSAEMSGSIZE`):** ignored in the server loop without crashing or dropping the active session (Task 3).

---

### Task 1: Rust Server Crate & Binary Protocol (`server/src/protocol.rs`)
- [x] Scaffold `.gitignore`, `server/Cargo.toml`, `server/src/lib.rs`, `server/src/protocol.rs`.
- [x] Verify RED → GREEN with exact 16-byte wire vector, control packet round-trips, UTF-8 48-byte truncation, and malformed-packet rejection tests.

### Task 2: Single-Client Session State Machine & Watchdog (`server/src/session.rs`)
- [x] Implement `is_newer_seq` (RFC 1982 wrap-around) and `Session` (`on_input`, `on_ping`, `on_disconnect`, `check_watchdog`).
- [x] Verify RED → GREEN for wrap-around, out-of-order, foreign-peer rejection, `DISCONNECT`, ping keepalive, and 500 ms watchdog reconnect.

### Task 3: Virtual Controller Sink, UDP Loop, and CLI (`server/src/{sink,net,main}.rs`)
- [x] Implement `GamepadSink`, `DryRunSink`, `#[cfg(windows)] VigemSink`, `run_loop` (50 ms read timeout, `ConnectionReset`/`WSAEMSGSIZE` resilience), and CLI (`--port`, `--name`, `--dry-run`, `--help`, Windows `HIGH_PRIORITY_CLASS` + `SetConsoleCtrlHandler`).
- [x] Verify RED → GREEN with loopback UDP integration test (`127.0.0.1:0` + `MockSink`) and `WSAEMSGSIZE` error test.

### Task 4: Minimal Android Project & `Protocol.kt`
- [x] Configure Gradle Kotlin DSL (`android/`), `AndroidManifest.xml`, `Protocol.kt`, and `ProtocolTest.kt` matching Rust wire vectors 1:1.

### Task 5: Eyes-Free `GamepadLayout.kt` & `GamepadLayoutTest.kt`
- [x] Implement pure-Kotlin zero-alloc multi-touch layout (floating sticks, gapless ABXY/D-pad sectors, edge-anchored triggers/bumpers, `ACTION_CANCEL` reset, haptic masks) and unit tests.

### Task 6: Android Haptics, Zero-Alloc UDP Transport, `GamepadView`, and `MainActivity`
- [x] Implement `HapticEngine.kt`, `UdpTransport.kt` (`LockSupport.unpark`, `THREAD_PRIORITY_URGENT_AUDIO`, DSCP `0xB8`, `WIFI_MODE_FULL_LOW_LATENCY`, LAN/USB broadcast discovery), `GamepadView.kt` (`requestUnbufferedDispatch`, `systemGestureExclusionRects`, 600 ms exit hold, zero-alloc `onDraw`), and `MainActivity.kt`.

### Task 7: GitHub Actions CI & README
- [x] Add `.github/workflows/build.yml` (`server-windows` + `android-client`) and `README.md`.
