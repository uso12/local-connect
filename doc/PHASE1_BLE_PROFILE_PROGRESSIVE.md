**English** | [简体中文](PHASE1_BLE_PROFILE_PROGRESSIVE.zh-CN.md)

# Phase 1 BLE Profile Progressive Loading

Implemented on `fix/progressive-ble-profile` on 2026-07-16 (America/Chicago), based on
`phase1/protocol-defense` at `26220b0`.

## Device evidence

The K70 → Mi10 request reproduced an asymmetric discovery case: Mi10 had not cached K70 from its
radar scan, but it received K70's GATT host request and successfully connected back to the request
address. Mi10 negotiated MTU 517 and discovered the Local Connect service with status 0.

The consent screen nevertheless opened with text only because its four-second fallback timer beat
the BLE profile reader's twelve-second watchdog. The request payload is intentionally at most about
440 bytes and excludes avatar/media. The later chat session received K70's 73,087-byte photo and
4,724,038-byte video, confirming that full media transfer was healthy.

## Changes

- Incoming consent opens immediately with the small text payload and an indeterminate loading ring.
- The existing BLE read continues while the consent Activity is visible; success replaces the card
  in place with the full preview, while failure/timeout keeps the text fallback and stops loading.
- Process recreation and configuration changes cannot leave an orphaned infinite progress state.
- BLE preview prompts keep their text but no longer inline prompt audio (previously up to about
  96 KiB). At most one 160 px JPEG media thumbnail is included. A video contributes only its JPEG
  cover; playable video bytes still transfer after connection over the Wi-Fi chat protocol.
- Presence/host advertiser lifecycle and profile reads emit structured `LocalConnect.BLE` logcat
  events. Events contain state, byte/chunk counts, elapsed time, status/error codes, and booleans;
  they do not contain names, peer IDs, Bluetooth addresses, profile JSON, credentials, or media.
- Five JVM tests cover progressive fallback/completion/re-observation, process recreation, and BLE
  prompt-audio omission.

## Automated verification

Run with Android Studio's bundled JBR:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest assembleDebug lintDebug --continue
```

Recorded result for this commit:

- 23 JVM tests passed; 0 failed, skipped, or errored.
- `assembleDebug` passed; APK: `app/build/outputs/apk/debug/app-debug.apk`.
- `lintDebug` passed with 0 errors; existing warnings remain backlog.
- `git diff --check` passed.

## Two-device verification

Install the same APK on K70 and Mi10, keep both apps open and discoverable, then capture only the
privacy-safe tag in separate terminals:

```bash
adb -s BU9HLF59DETKY94H logcat -c
adb -s e3613b9f logcat -c
adb -s BU9HLF59DETKY94H logcat -v threadtime -s LocalConnect.BLE
adb -s e3613b9f logcat -v threadtime -s LocalConnect.BLE
```

Verify both role directions:

1. K70 sends a request while absent from Mi10's radar.
2. Mi10's consent page appears immediately with text and a loading ring.
3. Without leaving the page, K70's avatar replaces the placeholder and the loading ring disappears.
4. Logcat shows `profile_read` progress/payload completion/finish without timeout or rejection.
5. Accept, enter chat, and verify the full photo/video still arrive over Wi-Fi.
6. Repeat with Mi10 requesting K70, then repeat both directions after locking/unlocking each phone.
