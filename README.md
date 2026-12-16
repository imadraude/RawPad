# RawPad (Android → Windows)

Ultra-lightweight, ultra-low-latency virtual Xbox 360 gamepad over raw UDP:
- **Server (Windows x64, Rust):** tiny standalone `.exe` (~87 KB zipped), < 5 MB RAM, raw UDP + **ViGEmBus** (native XInput).
- **Client (Android 8+, pure Kotlin, zero UI frameworks):** tiny R8-minified APK (~35 KB zipped), `requestUnbufferedDispatch()`, `WIFI_MODE_FULL_LOW_LATENCY`, zero allocations on the hot path.
- **Protocol:** 16-byte binary UDP on a single port `26760` (input state, LAN/USB auto-discovery, ping/pong RTT, clean disconnect, 500 ms failsafe watchdog).

---

## Quick Start

1. **On Windows (one-time setup):** install the virtual controller driver [ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) (`ViGEmBusSetup_x64.exe`).
2. **Start the PC server:**
   ```powershell
   .\rawpad-server.exe
   ```
   The server prints its local IP and listens on UDP `26760` (customize with `--port <num>`, `--name <pc-name>`, or test networking without a driver via `--dry-run`).
3. **On Android:** install `app-release.apk` and open **RawPad** — your PC appears automatically in the LAN discovery list (or enter the IP manually).

---

## Lowest Latency: USB Tethering vs Wi-Fi

- **USB Tethering (~2–5 ms, near-zero jitter):** connect your phone via USB cable and enable **USB tethering** on Android. Tap **Refresh LAN Scan** — the exact same UDP protocol transparently runs over USB.
- **Wi-Fi 5 / 6 GHz (~4–10 ms):** keep phone and PC on the same subnet. The client holds `WIFI_MODE_FULL_LOW_LATENCY` and tags UDP packets with DSCP EF (`0xB8`) for WMM priority queues.

### Windows Firewall (if inbound UDP is blocked)
Run PowerShell as Administrator:
```powershell
New-NetFirewallRule -DisplayName "RawPad UDP 26760" -Direction Inbound -Protocol UDP -LocalPort 26760 -Action Allow
```

---

## Eyes-Free (Blind) Controls

Designed so you watch your PC monitor instead of the phone screen:
- **Floating Sticks (Dynamic Origin):** landing your thumb anywhere inside the left or right stick zone instantly sets `(0, 0)` there — impossible to miss blindly. `10%` radial deadzone with `85%` outer saturation.
- **Edge-Anchored `LT/LB` and `RT/RB`:** flush against the top physical corners of the phone for natural index-finger indexing.
- **Gapless Sector `ABXY` and `D-pad`:** zero dead gaps between buttons; supports smooth thumb sliding and 8-way D-pad diagonals.
- **Distinct Haptic Feedback:** heavier click on triggers (`LT/RT`), lighter click on bumpers (`LB/RB`), crisp click on face buttons/slides, and subtle ticks when leaving deadzone or hitting 100% stick deflection.
- **Accidental-Exit Guards:** Android edge back-swipes are excluded along the stick zones, and returning to the connect screen requires **holding the top status pill for 0.6 s**.

---

## Building & Testing Locally

### Server (Rust)
```bash
cargo test --manifest-path server/Cargo.toml
cargo build --release --manifest-path server/Cargo.toml
```

### Client (Android / Gradle 8.11+, JDK 17, Android SDK 35)
```bash
gradle -p android test assembleRelease
```

### GitHub Actions CI & Automated SemVer Releases
- **CI ([`.github/workflows/build.yml`](.github/workflows/build.yml)):** runs all Rust & Kotlin unit tests and uploads build artifacts on every push / PR.
- **Automated Releases ([`.github/workflows/release.yml`](.github/workflows/release.yml)):** automatically calculates the next [Semantic Version](https://semver.org/) from Conventional Commits on `main` (`fix:` / `perf:` → patch, `feat:` → minor, `BREAKING CHANGE` / `!:` → major), stamps the version into both the Windows `.exe` and Android `.apk`, generates `SHA256SUMS.txt`, and publishes a GitHub Release with release notes. You can also trigger a release manually via **Actions → Release RawPad (SemVer) → Run workflow** or by pushing a `vX.Y.Z` tag.
