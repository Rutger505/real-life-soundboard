# real-life-soundboard: agent notes

9 physical buttons → BLE GATT notify → Android foreground service plays the mapped clip. README covers hardware, pins, BLE, battery, cases, build/flash in detail; read it only when this file falls short.

## Layout

- `nrf52/`: **current** firmware, Seeed XIAO nRF52840. Rust no_std (Embassy, embassy-nrf 0.11, nrf-sdc 0.4 SoftDevice Controller linked in, trouble-host 0.8), target `thumbv7em-none-eabihf`, stable toolchain. One pin per button, button `n` sends index `n - 1`. Code: `nrf52/src/main.rs`.
- `esp32/`: ESP32 firmware (ESP-IDF std, esp-idf-svc/Bluedroid), **retired**: don't build or change unless Rutger revives it. 3x3 matrix, index `r * 3 + c`, same physical layout.
- `elf2uf2/`: host tool, the nRF52 cargo runner: ELF → UF2, copies it onto the mounted bootloader drive. Only unit tests in the repo.
- `android/`: Kotlin/Compose app `com.rutger.soundboard`, minSdk 26, target/compile 35, Gradle 9.5, JDK 17. Code: `android/app/src/main/kotlin/com/rutger/soundboard/`.
- `*/case/real-live-soundboard.scad` ("live", not "life"): OpenSCAD case per board.

## Android map

- `SoundboardService`: foreground service, owns `BleManager` + `AudioPlayer`, so presses play with the app closed. Publishes into `SoundboardState` (singleton of `MutableStateFlow`s).
- `SoundboardViewModel` re-exposes `SoundboardState` to the Compose UI `SoundboardScreen`.
- `BleManager`: Android allows one GATT operation at a time, so subscribes/reads are chained, each started from the previous callback.
- `Battery.kt`: sample history + drain estimates. `AppLog`/`LogShare`: persistent log + "Share logs".
- `MyInstants`: scrapes myinstants.com (trending/search), downloads the mp3 into the app's files dir as a local sound.
- `update/` (README "Updates"): `Updater` checks the CDN's `update.json`, `UpdateWorker` polls every 15 min, `UpdateReceiver` handles the install result, `PackageReplacedReceiver` restarts the service after an install.

## Commands

Quiet flags keep output short; drop them only when the short form hides the cause.

```bash
# nRF52 (needs arm-none-eabi-newlib: bindgen sysroot /usr/arm-none-eabi, nrf52/.cargo/config.toml)
cd nrf52
cargo clippy --release -q --message-format=short --color=never   # check
cargo build --release -q --message-format=short --color=never
cargo run --release      # flash via UF2: double tap reset first so the drive mounts
cargo probe --release    # flash over SWD with probe-rs, streams defmt over RTT

# elf2uf2
cd elf2uf2 && cargo test -q
cargo test -q <name>     # single test

# Android (needs local.properties with sdk.dir)
cd android && ./gradlew -q assembleDebug

# Case: render every part (echoes dims, trips asserts); lid takes minutes
cd nrf52/case
for p in tray lid plate; do openscad -o /tmp/$p.stl -D "part=\"$p\"" real-live-soundboard.scad; done
openscad -o /tmp/x.stl -D 'part="none"' real-live-soundboard.scad   # quick dims/asserts, no geometry
```

## Rules

- **Merge to main**: no PRs, never commit on `main` itself: branch in a worktree `../real-life-soundboard-<name>`, commit there, then in the main checkout `git pull --ff-only && git merge --no-ff <branch> && git push`.
- **Versions**:
  - Android: automatic, `versionCode` = git commit count, `versionName` = `v<count>`. Don't set them by hand.
  - Firmware: bump `version` in `nrf52/Cargo.toml` (or `esp32/Cargo.toml`) with every change.
- **App release**: commit + push, `./gradlew assembleDebug`, then `android/scripts/publish` (`DRY_RUN=1` checks only; refuses `-dirty`/`-local` builds). Never `mcli cp` an APK by hand. Updates only install over the debug key `~/.local/share/android/debug.keystore`: losing it breaks updates.
- **BLE contract stable**: both firmwares and the app share it, the app works with either board:
  - Service `12345678-1234-1234-1234-123456789012`
  - Button `…9abc`: read/notify, 1 byte, index 0–8
  - Battery raw `…9abd`: read/notify, 3 bytes (mV as LE `u16`, charging state)
  - Battery Service `0x180F` / Level `0x2A19`
  - App treats the battery characteristics as optional.
- **README is authoritative for pins**: check it (and `nrf52/src/main.rs`) before changing any.

## nRF52 pitfalls

- Linked at 0x27000 behind the Adafruit UF2 bootloader + S140 v7.3.0 slot (`nrf52/memory.x`; SoftDevice disabled, SDC linked in). Erasing the chip removes the bootloader.
- **P0.14 (battery divider enable) must stay low**: high puts P0.31 over its max voltage.
- Measure idle current with the probe unplugged (it keeps debug logic powered).

## Case

- Parametric `[x,y,z]` vectors at top, then derived values + `assert`s. `part`: assembly|open|tray|lid|plate|print. Style follows the motorized-blinds remote case.
- **Verify every change by rendering** (Commands). Expected body: esp32 56 x 87.4 x 23.2 mm, nrf52 47.6 x 56 x 18.1 mm.
- Interference check: `-D 'part="none"'`, `intersection()` of `tray()`/`plate()`/`lid()` with solid mocks; empty object = no clash.
- Add an `assert()` for each layout invariant you rely on. Headless PNG preview doesn't work.
- `esp32/case/real-live-soundboard.sc` (SolidCraft) mirrors the ESP32 `.scad` 1:1: keep in step when that case changes.
