**English** | [简体中文](PHASE2_CORE_UI.zh-CN.md)

# Phase 2 Core Sample UI

Implemented on `phase2/core-ui` on 2026-07-16 (America/Chicago), based on Phase 1 documentation
commit `4c220e5`.

## Recoverable commits

| Commit | Scope |
| --- | --- |
| `880847c` | Peer Profile hero/content flow, Radar selected-person card and `+N`, compact Chat header/composer/state UI |
| `1323ff9` | Real voice amplitude metadata/waveform, unified Diagnostics, owner Profile preview and measured media grid |
| `0941a8b` | CameraX resolution API update; removes the remaining Kotlin source deprecation warning |

The user's untracked `doc/ADB_DEVICE_WORKFLOW.md` was not modified or committed.

## Included

- Peer Profile now renders a 330dp media hero, progressive BLE loading state, name/age/meta overlay,
  About section, work/school/location/interest chips, prompt emphasis cards, photo/video content flow,
  video-pending state, and edge bottom actions. `PeerProfileUpdateBus` updates the same screen when
  the BLE profile/avatar arrives; there is no fixed four-second fallback.
- The owner editor has **Preview as others see me** and computes its two-column media tiles from the
  measured grid width, including after a width/configuration change.
- Radar preserves the privacy-friendly multi-avatar layout. Tapping an avatar selects a bottom
  summary card with per-peer loading/failure/retry and **Say hi**. More than eight peers reserves the
  last visible slot for a truthful `+N`; no RSSI or fake distance is shown.
- Chat uses a compact avatar/name/presence header with icon calls, a user-facing
  connecting/recovering banner, one-row composer, `+` attachment panel, and text-dependent
  mic/send action. Protocol/file diagnostics no longer overwrite the public header.
- Voice recording samples `MediaRecorder.maxAmplitude` every 200ms and normalizes/downsamples it to
  at most 48 bars. New peers advertise `voice_waveform_v1`; the bounded lowercase-hex metadata is
  included only for a peer that declares support. Old peers keep the legacy flat unavailable
  waveform rather than a path-hash fake. Duration and waveform are also covered by the
  mid-transfer metadata consistency check.
- Settings opens one Diagnostics surface instead of a Host/Client picker. It shows a Wi-Fi Direct /
  Google Nearby selector, live link state, device capabilities, app version, Git SHA, device/ROM,
  persistent bounded test history, and a sanitized export. Free-form notes are not persisted or
  exported. Raw IP/log Host and Client tools exist only in debug builds.
- The APK embeds the source Git SHA through `BuildConfig.GIT_SHA`.

## Honest boundary

Code and JVM verification for the Phase 2 list are complete, but Phase 2 acceptance is **not** yet
complete: no Android device was attached during the final run, so K70/Mi10 screenshot parity,
progressive avatar behavior, real microphone amplitudes, transport diagnostics, and large-font UI
remain hardware checks. The two-phone environment cannot naturally produce the Radar `+N` state;
its capacity policy is JVM-tested, but the rendered overflow bubble still needs a debug fixture or a
larger-device test later.

This work does not implement delivered/failed/retry message receipts, date/unread separators,
waveform scrubbing/speed/audio route, process-death recovery, or Phase 1 session authentication and
encryption. Those remain in the current audit/Phase 3 backlog.

## Recorded automated verification

The following was run from a clean Gradle output directory against code commit `0941a8b`:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew clean testDebugUnitTest lintDebug assembleDebug --continue
```

- Build: successful; all 56 Gradle tasks executed.
- JVM tests: 41 passed; 0 failed, errored, or skipped.
- Lint: 0 errors and 0 warnings; `lint-results-debug.xml` contains no issues.
- Kotlin source compilation: no warnings.
- `git diff --check`: passed.
- APK: `app/build/outputs/apk/debug/app-debug.apk` (7,914,895 bytes).
- Embedded Git SHA: `0941a8b54e34`.
- APK SHA-256: `7e44b87a93ba073d4775baa684e2e1139fe08d92f49ee0575900e9bea3448f76`.

Gradle still prints its project-wide future Gradle 9 compatibility notice, and Android packaging
reports that CameraX's `libimage_processing_util_jni.so` is shipped unstripped. Neither is an
Android lint or Kotlin source warning; the Gradle/plugin upgrade remains Phase 4 work.

## K70 and Mi10 verification

Install the same `0941a8b` APK on both phones. If Mi10 cannot use ADB install, copy this exact APK to
it and confirm the Diagnostics Git line is `0941a8b54e34` before testing.

1. On K70, give the profile an avatar, About text, work/school/location/interests, one prompt, a
   photo, and a video. Tap **Preview as others see me**. Confirm the hero/chips/content order and
   rotate/change split-screen width if available; the two-column editor grid must remain inside its
   container.
2. Put both phones on Radar. Tap the other phone's bubble: the selected card must appear without
   leaving Radar. During profile fetch it shows a spinner; a failed fetch exposes **Retry**; tapping
   the card opens Profile; **Say hi** starts the existing consent flow. It must not show dBm or
   distance.
3. Repeat the original K70 → Mi10 invite case. Mi10 must show the textual identity immediately and
   stay loading; when BLE preview bytes arrive, the K70 avatar must refresh in place. Do not accept a
   permanent emoji/text fallback after four seconds. Profile video bytes are not sent over BLE—only
   bounded text, a 128px avatar preview, and at most one low-resolution photo/video-cover preview
   are; full photo/video files stream after Chat connects.
4. Enter Chat in both role directions. Verify connecting/recovering banner transitions, green
   presence only while connected, call icons disabled while disconnected, `+` photo/video panel,
   microphone when the input is empty, and send icon when it contains text.
5. Record two voice notes with visibly different loud/quiet patterns. The local and remote waveform
   shapes must correspond and match each other; pause/resume/replay progress must still work.
6. Open **Settings → Diagnostics & speed test**. It must open the single console directly. Switch
   both transport segments, inspect capabilities/build/device data, then use the debug receiver and
   test-runner buttons on opposite phones. Complete one throughput run, return to Diagnostics, and
   confirm the record persists. Export it and verify it contains no SSID, password, key, peerId,
   Profile content, or free-form note.
7. Repeat key screens in Chinese and English, then with the system font set to a large size. Capture
   matching K70/Mi10 screenshots for Profile, selected Radar, Chat idle/connected/recovering,
   waveform, and Diagnostics.

Only after these checks pass with roles swapped should the Phase 2 screenshot completion definition
be marked complete.
