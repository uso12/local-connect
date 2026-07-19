**English** | [简体中文](PHASE1_BLE_LIFECYCLE_LINT.zh-CN.md)

# Phase 1 BLE Lifecycle and Lint Slice

Implemented on `phase1/ble-lifecycle-lint` at code commit `e571d18` on 2026-07-16
(America/Chicago), based on progressive-profile commit `c6df234`.

## Included

- `ScanCoordinator` gives the process one low-latency BLE scan lease. Starting a scan from a new
  screen synchronously stops the prior screen's scan before it reaches the adapter. Finite scans are
  notified when their lease is revoked, so their UI does not remain busy.
- Presence advertising no longer stops and recreates a healthy advertiser every 20 seconds. A
  two-second health check now recovers only when the start callback fails/times out, or after the
  final BLE Profile chunk has been served and that GATT session has settled.
- The GATT server tracks connected-client count and one completion generation per Profile read. It
  normally waits for disconnect plus a three-second quiet period; a ten-second grace handles OEM
  stacks that omit the disconnect callback. Each generation can trigger recovery only once.
- Stale `AdvertiseCallback` results cannot overwrite a newer advertising attempt.
- Privacy-safe `LocalConnect.BLE` logs expose scan lease revocation, GATT connection count, Profile
  serve completion, recovery reason, and advertiser state. They contain no Profile JSON, identity,
  Bluetooth address, media, or credential data.
- The 161 existing lint warnings were removed. Fixes include AndroidX EXIF parsing, backup/data
  transfer exclusion rules, locale bundle configuration, accessibility semantics, localized text,
  draw-path reuse, layout cleanup, adaptive monochrome icon, and unused-resource removal.
- `GradleDependency` is intentionally excluded from lint because coordinated dependency/compile SDK
  upgrades remain Phase 4 compatibility work. The adaptive-icon qualifier exception is scoped in
  `app/lint.xml`; other `ObsoleteSdkInt` findings remain enabled.
- Seven JVM tests cover scan-lease replacement and advertiser recovery timing/generation behavior.

## Honest boundary

This is a lifecycle slice, not full P0.2 completion. The coordinator serializes existing scanner
owners but does not yet publish a process-wide cached result stream, and direct connect still starts
finite scan windows. The advertiser signal targets the observed failure trigger (a completed GATT
Profile read); Android provides no reliable callback proving that an OEM radio is still over the
air. Bluetooth-state-driven restart and the complete N1–N8 two-device matrix remain open.

## Recorded automated verification

The following was run from a clean Gradle output directory against code commit `e571d18`:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew clean testDebugUnitTest assembleDebug lintDebug --continue
```

- Build: successful; all 55 Gradle tasks executed.
- JVM tests: 30 passed; 0 failed, errored, or skipped.
- Lint: 0 errors and 0 warnings; `lint-results-debug.xml` contains no issues.
- `git diff --check`: passed.
- APK: `app/build/outputs/apk/debug/app-debug.apk`.
- APK SHA-256: `dc16a2b38ca3e81e65b9a839cdaec78b93d3c2ca2f49e0edf4503f860b42a8ed`.

The compiler still reports CameraX's deprecated `setTargetResolution` API and Gradle reports future
Gradle 9 compatibility notices. These are build-tool/deprecation notices, not Android lint issues,
and remain separate upgrade work.

## Two-device verification

Install the same `e571d18` APK on K70 and Mi10. Capture the privacy-safe tag on each connected
device (replace serials if `adb devices -l` reports different values):

```bash
adb -s BU9HLF59DETKY94H logcat -c
adb -s e3613b9f logcat -c
adb -s BU9HLF59DETKY94H logcat -v threadtime -s LocalConnect.BLE
adb -s e3613b9f logcat -v threadtime -s LocalConnect.BLE
```

Run these checks in both directions:

1. Enable discovery on both phones and leave both radar screens open for two minutes. Each phone
   must show one stable entry for the other; logcat must not show `scanning too frequently` or
   repeated `state=recovering` while nobody reads a Profile.
2. Move between Radar and the connection screen. A handoff may log
   `scanner state=revoked reason=new_owner`, followed by one new `state=started`; there must never be
   overlapping scan/throttle failures or an indefinitely busy scan UI.
3. On Mi10, open K70's Profile. K70 should log `profile_serve state=complete`, then a disconnect and
   exactly one `state=recovering reason=profile_session_completed`, followed by
   `state=start_requested` and `state=started`.
4. Return Mi10 to Radar. K70 should remain/reappear discoverable and its avatar should load. Leave
   both idle another 40 seconds and verify there is no old 20-second stop/start cycle.
5. During scanning, toggle Bluetooth off and on once (N5 smoke test). The UI must recover without a
   duplicate peer. Bluetooth-state-specific automatic recovery is still open, so retain logs for
   any manual action required.
6. Send, accept, reject, and time out a request once each, then enter/leave chat. Verify Profile
   progress and valid traffic do not produce `Rejected an invalid signal frame`,
   `Rejected an invalid nearby profile`, `invalid frame length`, or
   `file chunk metadata changed`.

Repeat the full [hardware matrix](HARDWARE_TEST_MATRIX.md) five times with roles swapped before
marking Phase 1 complete.
