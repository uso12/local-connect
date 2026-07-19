**English** | [简体中文](ADB_DEVICE_WORKFLOW.zh-CN.md)

# ADB Device Workflow (macOS)

Quick reference for building, installing, and copying the APK to test phones from the Mac.
Set up on 2026-07-16 after moving the project from Windows.

## Prerequisites (one-time, already done on this Mac)

- JDK 17: `/opt/homebrew/opt/openjdk@17` (brew `openjdk@17`)
- Android SDK: `~/Library/Android/sdk` (platform-34, build-tools 34, platform-tools)
- `local.properties` must point at the Mac SDK: `sdk.dir=/Users/richardy/Library/Android/sdk`
- Debug keystore at `~/.android/debug.keystore` is the one copied from the Windows machine —
  both machines produce interchangeable builds, and phones keep app data across reinstalls.
  Backup of the Mac-generated key: `~/.android/debug.keystore.mac-generated.bak`.
- Shell env (in `~/.zshrc`):

  ```sh
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
  export ANDROID_HOME=$HOME/Library/Android/sdk
  export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
  ```

## Known test devices

| Serial             | Model               | Android    |
|--------------------|---------------------|------------|
| `BU9HLF59DETKY94H` | Redmi 2407FRK8EC    | 16 (API 36)|
| `e3613b9f`         | Mi 10               | 13 (API 33)|

## 1. Check the phone is connected

```sh
adb devices
```

Expected:

```
List of devices attached
BU9HLF59DETKY94H        device
```

- `unauthorized` → unlock the phone and accept the "Allow USB debugging?" dialog
  (tick "Always allow from this computer"). If no dialog appears: `adb kill-server && adb start-server`,
  or replug the cable with the screen unlocked.
- Empty list → macOS doesn't see the phone at all; check the cable (must be a data cable, not charge-only).

## 2. Build + install

One step (uses the only connected device):

```sh
./gradlew installDebug
```

Or build first, then install on a specific device:

```sh
./gradlew assembleDebug
adb -s BU9HLF59DETKY94H install -r app/build/outputs/apk/debug/app-debug.apk
```

- `-r` = reinstall/update in place, keeps app data.
- `-s <serial>` is only required when more than one device is plugged in.
- APK output path: `app/build/outputs/apk/debug/app-debug.apk`

## 3. Copy files to the phone (adb replaces MTP — macOS can't mount Android storage)

```sh
# single APK into the phone's Download folder
adb push app/build/outputs/apk/debug/app-debug.apk /sdcard/Download/

# whole folder (recursive)
adb push app/build/outputs/apk/debug /sdcard/apk-debug

# reverse direction (phone → Mac)
adb pull /sdcard/Download/somefile ~/Desktop/
```

`/sdcard/` is the internal-storage root shown in the phone's file manager
(`/sdcard/Download/`, `/sdcard/DCIM/`, ...). The literal `/` root is read-only without root.

## Troubleshooting

- **`INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match`** — the phone's installed app
  was signed with a different debug keystore. Either copy the original machine's
  `~/.android/debug.keystore` here, or `adb uninstall com.localconnect.speedtest`
  (wipes the app's on-phone data) and install again.
- **`No connected devices!` from gradle** — phone unplugged or dropped off USB; re-check step 1.
- **`Unable to locate a Java Runtime`** — `JAVA_HOME` not set in this shell; see Prerequisites.
- **Homebrew installs failing with `Cannot download non-corrupt ... jws.json`** — corrupt brew API
  cache: `rm ~/Library/Caches/Homebrew/api/*.jws.json` then retry.
