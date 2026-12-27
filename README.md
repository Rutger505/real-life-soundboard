# Real Live Soundboard

A Bluetooth soundboard: press a physical button on the board and the paired Android phone plays the corresponding audio clip.

## What it is

9 physical buttons, wired to a Seeed XIAO nRF52840, send BLE GATT notifications to an Android app. Each button maps to an audio file you configure via the app. Press a button → hear a sound.

The Android app runs a **foreground service**, so the BLE connection and audio playback keep working while you use your phone normally, with the screen off, or with the app closed. An ongoing notification shows the connection status and the last button that was pressed.

The first version ran on an ESP32. Its firmware, case and docs are in the git tag `esp32-final`.

## Hardware

- Seeed XIAO nRF52840 (charger, regulator, battery divider and 32.768 kHz crystal are on the board)
- 9 momentary push buttons, one pin each
- 1 LED (status indicator) and a 220-330 ohm resistor in series with it
- 500 mAh LiPo and a slide switch

### Pins

Every button has its own pin and its other leg on GND (one ground wire
daisy-chained past all nine is enough). Any combination of buttons reads
correctly, without diodes.

| Signal   | XIAO pin | nRF pin | Firmware setup                     |
|----------|----------|---------|------------------------------------|
| Button 1 | D9       | P1.14   | input, internal pull-up            |
| Button 2 | D3       | P0.29   | input, internal pull-up            |
| Button 3 | D0       | P0.02   | input, internal pull-up            |
| Button 4 | D7       | P1.12   | input, internal pull-up            |
| Button 5 | D5       | P0.05   | input, internal pull-up            |
| Button 6 | D2       | P0.28   | input, internal pull-up            |
| Button 7 | D8       | P1.13   | input, internal pull-up            |
| Button 8 | D4       | P0.04   | input, internal pull-up            |
| Button 9 | D1       | P0.03   | input, internal pull-up            |
| LED+     | D6       | P1.11   | push-pull output, through the resistor |

D10 (P1.15) is free.

Button `n` sends index `n - 1`. With the front edge (XIAO, switch and LED)
towards you:

|        | Left     | Middle   | Right    |
|--------|----------|----------|----------|
| Back   | button 1 | button 2 | button 3 |
| Middle | button 4 | button 5 | button 6 |
| Front  | button 7 | button 8 | button 9 |

### Battery wiring

The LiPo goes straight to the **BAT+ / BAT-** pads on the back, with the power
switch in BAT+. The XIAO charges it from USB-C (BQ25101). With the switch off,
USB-C does not reach the cell, so switch on to charge.

## BLE protocol

This is the contract between the firmware (`nrf52/src/ble.rs`) and the app
(`BleManager.kt`). It only grows: boards and phones update separately.

| Role                  | UUID                                   |
|-----------------------|----------------------------------------|
| Soundboard service    | `12345678-1234-1234-1234-123456789012` |
| Button                | `12345678-1234-1234-1234-123456789abc` |
| Battery (raw)         | `12345678-1234-1234-1234-123456789abd` |
| Battery Service       | `0x180F` (standard)                    |
| Battery Level         | `0x2A19` (standard)                    |

- **Button** (read, notify): 1 byte, the index (0–8) of the pressed button.
- **Battery Level** (read, notify): 1 byte, 0–100 %.
- **Battery (raw)** (read, notify): 3 bytes. Cell voltage in mV as a
  little-endian `u16`, then the charging state: 0 = unknown, 1 = charging,
  2 = not charging.

Both battery characteristics are optional for the app, and only notify when the
percentage changes. Reads always return the latest measurement.

## Firmware

Rust on [Embassy](https://embassy.dev), with Nordic's SoftDevice Controller
([nrf-sdc](https://github.com/alexmoon/nrf-sdc)) as BLE link layer and
[TrouBLE](https://github.com/embassy-rs/trouble) as host.

**Power**

- Idle draw is the chip sleeping with RAM kept and the RTC running, plus the
  radio waking for the link. Expect roughly 5-10 µA connected and idle.
- 32.768 kHz crystal as low-frequency clock, DC/DC regulator on, QSPI flash in
  deep power-down (`nrf52/src/main.rs`, `flash.rs`).
- Buttons wake the chip through GPIO sense, which costs nothing while idle.
- The firmware asks the phone for a 30-45 ms interval with peripheral latency 32:
  presses still go out at the next interval, but the idle radio only wakes about
  every 1.5 s. The boot log shows what the phone granted.
- Advertising is every 1 s for 30 s after boot or a disconnect, then every 5 s
  until a phone connects.
- The XIAO's battery divider stays enabled (P0.14 low), ~2.8 µA. Disabling it
  would put P0.31 at its absolute maximum voltage; Seeed says to leave it low.
- A connected probe keeps the debug logic powered (~mA). Measure with the probe
  unplugged.

**Battery** (`nrf52/src/battery.rs`)

- Measured on every button press, before the press is sent, because the
  voltage sags while the radio transmits. Also every 30 min, and once right
  after a phone connects.
- SAADC on P0.31 through the 1M / 510k divider, internal reference, 16x
  hardware oversampling, calibrated on every reading.
- Voltage to percent through a resting LiPo curve (4.2 V = 100 %, 3.8 V = 55 %,
  3.7 V = 35 %, 3.3 V = 0 %).
- Charging state from the charger's status pin (P0.17).

**Build and flash**

```bash
# Once: target and ARM C headers (for the BLE bindings)
rustup target add thumbv7em-none-eabihf
sudo pacman -S arm-none-eabi-newlib

cd nrf52
# Double tap reset on the XIAO so its UF2 drive mounts, then:
cargo run --release
```

The cargo runner (`elf2uf2/`) writes `soundboard-nrf52.uf2` next to the
firmware and copies it onto the mounted UF2 drive, which flashes the board.
Without a mounted drive it only writes the file, to drag onto the drive by hand.
The firmware is linked behind Seeed's bootloader and the SoftDevice S140 v7.3.0
slot (`nrf52/memory.x`, from 0x27000); the SoftDevice stays disabled, the BLE
controller is linked into the firmware.

**Debug probe** (optional)

`cargo probe --release` flashes over SWD with [probe-rs](https://probe.rs) and
streams the log. A Raspberry Pi Pico (H) with the
[debugprobe](https://github.com/raspberrypi/debugprobe) firmware works: hold
BOOTSEL, plug it in, copy `debugprobe_on_pico.uf2` onto it.

| Pico      | XIAO (pads on the back) |
|-----------|-------------------------|
| GP2       | SWCLK                   |
| GP3       | SWDIO                   |
| GND       | GND                     |

Power the XIAO from its own USB-C or the battery, not from the Pico. A locked
chip needs `probe-rs erase --chip nRF52840_xxAA --allow-erase-all` first, which
also removes the bootloader: flash Seeed's bootloader hex back with
`probe-rs download --binary-format hex` before flashing the firmware.

**Logging**

[defmt](https://defmt.ferrous-systems.com) over RTT, shown by `cargo probe` (needs the probe). The
level is `DEFMT_LOG` in `nrf52/.cargo/config.toml` (`info`). A panic or hard
fault logs and resets the chip.

**TODO**

- [ ] Wire the buttons, LED and battery to the XIAO.
- [ ] Flash and check presses, battery, charging state and reconnects.
- [ ] Check the granted connection parameters in the log.
- [ ] Measure the idle current (PPK2 on the BAT pads, probe unplugged).

## Case

`nrf52/case/real-live-soundboard.scad`: one parametric OpenSCAD file, for PLA and
printed without supports, 47.6 x 56 x 18.1 mm.

It starts with the measured parts, then derived values and `assert`s for every
clearance it relies on. The `part` dropdown in the OpenSCAD customizer picks what to
show: `assembly` and `open` (with the parts as ghosts), `tray`, `lid`, `plate` or
`print` (all three laid out on the bed). Closed with four M2 self-tapping screws.

- The rear bosses and the front-right one hang from the lid line with 45 degree
  ramps, so the LiPo and the XIAO reach into the corners below them.
- Front band: the XIAO sits in the front-right corner, USB-C out the right wall,
  D0-D6 along its back edge towards the cell. It rests on a rail under the USB end
  and two pads under the far end, so the BAT and SWD wires leave underneath
  towards the switch and the board sits right against the battery rib. The slide
  switch lies against the left wall (lever sticks out 2.8 mm), the status LED
  hangs off the front wall between them. A dab of hot glue keeps the board down.
- Back band: the LiPo, from the battery rib to the back wall. The leads leave at
  the front-left corner, towards the switch.
- The 3x3 button plate sits over the battery, pegged onto a corbel on each side
  wall and resting on a ledge along the back wall.
- Tolerances are tight, like the motorized-blinds remote's. The XIAO sizes are
  datasheet values: measure the board first.

Render to check the asserts and the size:

```bash
cd nrf52/case
for p in tray lid plate; do openscad -o ~/Temporary/$p.stl -D "part=\"$p\"" real-live-soundboard.scad; done
```

## Android app

Requires JDK 17 and Android SDK 35 (`platforms;android-35`, `build-tools;35.0.0`).
Android Studio is optional — the Gradle wrapper (Gradle 9.5) is enough on a headless
machine, it just needs `local.properties` pointing at the SDK:

```bash
cd android
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleDebug
# Or open in Android Studio and run
```

Output: `android/app/build/outputs/apk/debug/app-debug.apk` (~8.7 MB).

**Setup:**
1. Install the APK on your Android device (API 26+).
2. Grant Bluetooth and notification permissions when prompted.
3. The app automatically scans for the soundboard by service UUID.
4. Tap an empty key, or ⋮ on a filled one, to pick an audio file or find a sound on MyInstants.
5. Press a physical button — the LED blinks and the audio plays on the phone.

### Connection

- The app scans fast for 30 s at start, when you open it, when Bluetooth turns on
  and after a lost connection. After that it scans in low-power mode until the
  board shows up.
- After service discovery it subscribes to the button first, then to the battery
  characteristics, and reads those once. Android runs one GATT operation at a
  time, so these are queued, each started from the previous one's callback.

### Battery

- The percentage shows in the header and in the foreground notification, with a
  warning below 15 %. Tap it for nerd stats: voltage, charging state, average
  draw, time remaining, samples and presses since the last charge.
- Every reading becomes a timestamped sample in `battery_history.json` in the
  app's files dir, so it survives restarts. A jump up of 10 points or more counts
  as a charge and starts a new set of samples.
- Drain (%/h) is a least-squares fit over all samples since the last charge.
  Average current = drain × capacity / 100, time remaining = level / drain.
  It shows "not enough data" until the samples span an hour and 3 %.
  Capacity is fixed at 500 mAh (`BATTERY_CAPACITY_MAH` in `Battery.kt`).

### Logs

**Share logs** (⋮ menu and battery stats) shares one text file: state, all battery
samples since the charge, the app log and this process's logcat. The app log
(`AppLog.kt`, filesDir/logs, 2 × 512 KB) survives restarts and crashes.

### Updates

The app updates itself from the CDN (`android/app/.../update/Updater.kt`), like Fastify and
Workstation Connect:

- **Check** `https://cdn.rutgerpronk.com/artifacts/soundboard/update.json` at process start, when the
  app comes to the foreground (at most once a minute), from the menu (tap the version line) and every
  15 min from WorkManager (any network), also while the app is closed.
- **Download** the APK and verify its sha256, then **install** silently via a PackageInstaller session
  (Android 12+, "install unknown apps" granted for Soundboard). No install constraints: the BLE
  foreground service always counts as "foreground", so Android would never install. Own guard
  instead: not within 2 min of a key press; the next check installs it.
- The install kills the process; `PackageReplacedReceiver` (MY_PACKAGE_REPLACED) restarts the service,
  so the soundboard reconnects on its own.
- Not silent (permission missing, Android asks anyway): a card under the header and a notification;
  tap Install.
- `versionCode` = git commit count, `versionName` = `v<count>` (`-dirty` for uncommitted changes,
  `-local` with an update URL override). The git hash is in the logs and Share logs.
- **Publish** (after committing and pushing): `./gradlew assembleDebug`, then `android/scripts/publish`
  (`DRY_RUN=1` checks only). It uploads `soundboard-<versionCode>.apk`, copies it server side to
  `soundboard.apk` (stable link for manual installs), then writes `update.json`, verifying each one.
  It refuses `-dirty`/`-local` builds and versionCodes that aren't newer, and keeps 3 versioned APKs.
  Never copy an APK to the CDN by hand: the phone wouldn't see it.
- Updates only install over the same signing key: the debug key in `$ANDROID_USER_HOME/debug.keystore`
  (`~/.local/share/android/debug.keystore`). Losing it means uninstall + reinstall.
- Testing the updater: build with `SOUNDBOARD_UPDATE_URL=http://10.0.2.2:<port>/` and serve
  `update.json` + the APK with `python3 -m http.server`.

## Versioning

- **Android app:** automatic: `versionCode` is the git commit count and the app shows
  `v<count>` in its menu (see [Updates](#updates)). Nothing to bump.
- **Firmware:** bump `version` in `nrf52/Cargo.toml` with every change you ship.

## Project structure

```
nrf52/          Rust firmware for the XIAO nRF52840 (Embassy, nrf-sdc + TrouBLE)
nrf52/case/     OpenSCAD case
elf2uf2/        cargo runner that flashes the firmware through the UF2 bootloader
android/        Android app (Kotlin, Jetpack Compose)
```
