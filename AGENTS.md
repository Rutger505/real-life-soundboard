# real-life-soundboard

Wearable box with 9 buttons. A press goes over BLE to an Android app, which plays the clip assigned to that button. Firmware in Rust (`nrf52/`), app in Kotlin/Compose (`android/`), OpenSCAD cases. README = wiring, power budget, flashing and updater background.

## Commands

```bash
# Firmware; needs arm-none-eabi-newlib
cd nrf52 && cargo clippy --release -q --message-format=short --color=never
cd nrf52 && cargo run --release       # flash: double tap reset first, so the UF2 drive mounts
cd nrf52 && cargo probe --release     # flash over SWD and stream the defmt log

# UF2 tool, the only unit tests in the repo
cd elf2uf2 && cargo test -q [name]

# App; needs JDK 17 and sdk.dir in android/local.properties
cd android && ./gradlew -q assembleDebug
DRY_RUN=1 android/scripts/publish     # release checks without uploading

# Case: asserts and sizes only, then render each changed part (lid takes minutes)
cd nrf52/case && openscad -o /tmp/x.stl -D 'part="none"' real-live-soundboard.scad
cd nrf52/case && openscad -o /tmp/lid.stl -D 'part="lid"' real-live-soundboard.scad   # tray, lid, plate
```

## Map

**Firmware**, `nrf52/src/` (XIAO nRF52840, no_std, Embassy + nrf-sdc + trouble-host)
- `main.rs`: pin assignment, power config (`init_power`), radio setup (`build_sdc`), spawns the tasks.
- `buttons.rs`: `run` sleeps on GPIO sense, scans while a key is down; `SCAN_PERIOD`, `RELEASE_SCANS`.
- `ble.rs`: GATT tables (`Server`), advertising and connection timing (constants at the top), `press` queue, `connected` loop, `publish` for battery values.
- `battery.rs`: `Battery::measure` → `Reading`; `LIPO_CURVE`. `led.rs`: flash per press. `flash.rs`: unused QSPI flash to deep power-down.
- `../memory.x`: flash layout behind the bootloader. `../.cargo/config.toml`: runner, `probe` alias, `DEFMT_LOG`.

**App**, `android/app/src/main/kotlin/com/rutger/soundboard/`
- `SoundboardService.kt`: foreground service that owns BLE and audio, so it works with the app closed. Everything enters through its companion: `start`, `play`, `stop`, `reload`.
- `SoundboardState.kt`: process-wide flows, written by the service, read by the UI; `BUTTON_IDS`.
- `BleManager.kt`: scan → connect → subscribe → reconnect; one GATT operation at a time through `gattOps`; `onValue` decodes.
- `AudioPlayer.kt`: a preloaded `MediaPlayer` per button; raises media volume to max and restores it.
- `SoundboardViewModel.kt`: assigning sounds, MyInstants search. `SoundboardScreen.kt`: all UI. `Theme.kt`: colours.
- `Battery.kt`: history since the last charge, drain estimate (`computeBatteryStats`).
- `MyInstants.kt`: loads myinstants.com in a hidden WebView (Cloudflare), `EXTRACT_JS` picks the sounds, `download` stores the mp3.
- `AppLog.kt`, `LogShare.kt`: log file and "Share logs".
- `update/Updater.kt`: check, download, silent install; `UpdateWorker` polls, `UpdateReceiver` gets the install result, `PackageReplacedReceiver` restarts the service.

**Other**
- `elf2uf2/`: cargo runner of `nrf52/`, ELF → UF2 → bootloader drive.
- `nrf52/case/real-live-soundboard.scad` ("live", not "life"): parameters, derived values, asserts, then the parts.
- `esp32/`: retired first version with its own case. Leave it alone unless Rutger revives it.

## Data flow

- Press: `buttons::run` → `led::flash` + `ble::press` → `connected` notifies the index → `BleManager.onValue` → `SoundboardService.onButtonPressed` → `AudioPlayer.play` + `SoundboardState`.
- Tap in the app: `SoundboardViewModel.onButtonPressed` → `SoundboardService.play` → same path.
- Battery: measured on every press, on connect and every 30 min → stored for reads, notified only when the percentage changes → the service combines level and raw values into one sample → `SoundboardState.battery`, `batterySession`.
- Assigned sound: view model writes `uri_<i>`/`name_<i>` to prefs `soundboard_prefs` → `SoundboardService.reload` → `AudioPlayer.preload`.
- Release: `android/scripts/publish` → `update.json` on the CDN → `Updater` on the phone, waits until no key was pressed for 2 min.

## Recipes

- **Rewire a button**: the `buttons` array in `main.rs`, position = index; same change in the README pin table.
- **Debounce or press feel**: `buttons.rs` constants, `FLASH` in `led.rs`.
- **Reconnect speed vs battery**: `FAST_ADV_*`, `SLOW_ADV_*`, `CONN_*` in `ble.rs` for the board; delays and scan mode in `BleManager` for the phone. README "Power" quotes these numbers.
- **New value from the board**: characteristic in `ble.rs` → UUID, optional subscribe/read in `onServicesReady` and a branch in `onValue` → service callback → `SoundboardState` → UI. README "BLE UUIDs".
- **What a press does**: `SoundboardService.onButtonPressed`; how it sounds: `AudioPlayer`.
- **Screen change**: composable in `SoundboardScreen.kt`; new state goes through `SoundboardState` (service) or the view model (UI only).
- **MyInstants returns nothing**: compare `EXTRACT_JS` with the live page; the selectors follow the site's markup.
- **Updater change**: build with `SOUNDBOARD_UPDATE_URL=http://10.0.2.2:<port>/` and serve `update.json` + APK locally (README "Updates").
- **App release**: commit and push, `assembleDebug`, `android/scripts/publish`.
- **Case fit**: change the measured parameter at the top of the `.scad`, never a derived value; add an `assert` for any clearance you rely on.

## Rules

- **Merge to main**: no PRs unless Rutger asks, never commit on `main` itself: branch in a worktree `../real-life-soundboard-<name>`, then in the main checkout `git pull --ff-only && git merge --no-ff <branch> && git push`.
- The BLE contract only grows. Phones in use rely on service `12345678-1234-1234-1234-123456789012`, button `…9abc` (1 byte, index 0-8), raw battery `…9abd` (mV as little-endian u16 + charging state) and the standard Battery Level `0x180F`/`0x2A19`. The app must accept a board without the battery ones.
- Bump `version` in `nrf52/Cargo.toml` with every firmware change. The app version follows the commit count, never set it.
- APKs reach the CDN only through `publish`: a hand-copied one is invisible to the phone.
- Moved or renamed something named here: update this file in the same change.

## Testing

- Firmware: clippy and a build are all the VM can do; flashing and measuring happen on Rutger's machine.
- App: no automated tests; BLE needs the real board, playback works by tapping a key.
- Case: every changed part must render. Expected nRF52 body: 47.6 x 56 x 18.1 mm. PNG preview doesn't work headless.

## Pitfalls

- P0.14 stays low: high or floating puts P0.31 at its absolute maximum voltage.
- Button order follows the wiring in the case, not the pin numbers: 1-9 = D9, D3, D0, D7, D5, D2, D8, D4, D1; LED on D6.
- The advertisement is full with flags + UUID, so the name sits in the scan response; the phone finds the board by service UUID.
- `SDC_MEM` too small shows up at boot, not at compile time; the log gives the size it needs.
- `probe-rs erase` also removes the bootloader (README "Debug probe" restores it). A connected probe spoils idle current measurements.
- "Connected" in the app means subscribed to the button, so battery setup may still be running or have failed.
- Slot prefs keys are spelled out in both the service and the view model.
- `AudioPlayer` and `MyInstants` log to logcat only: "Share logs" has their errors only for the running process, not from before a restart.
- Updates install only over the same debug key (`~/.local/share/android/debug.keystore`); losing it means reinstalling.
