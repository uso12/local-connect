**English** | [简体中文](PHASE1_PROTOCOL_DEFENSE.zh-CN.md)

# Phase 1 Protocol Defense Slice

Implemented on `phase1/protocol-defense` on 2026-07-16 (America/Chicago). This slice is deliberately
limited to defenses that can be validated without changing the two-device pairing/session design.

## Included

- Type-specific chat frame limits, checked before payload allocation on receive and before write on
  send.
- A bounded UTF-8 SignalChannel line reader with malformed UTF-8, NUL, oversize, and unknown-command
  rejection.
- Strict HELLO, Profile, FILE_CONTROL, and FILE_CHUNK JSON field/type/range/depth limits.
- Bounded file chunk headers/data plus total, offset, checksum-shape, purpose, kind, and
  cross-chunk metadata checks.
- BLE Profile preview accumulation capped at the same Profile budget and validated before delivery.
- Image moderation decodes a sampled file; audio moderation reads only a 16-byte header. The chat
  receive path no longer calls `File.readBytes()` for moderation.
- 18 JVM tests for frame bounds, bounded line parsing, malformed UTF-8, JSON depth/schema, unknown
  commands, numeric ranges, file headers, and current Profile shell shape.

This does not add session authentication/encryption, request persistence, peerId rotation,
ScanCoordinator, advertiser health probes, or control/file scheduling priority.

## Automated verification

Use Android Studio's bundled JBR on this Mac:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest assembleDebug lintDebug --continue
```

Expected result:

- 18 unit tests executed and passing (not `NO-SOURCE`).
- `assembleDebug` succeeds.
- `lintDebug` reports 0 errors. Existing warnings remain backlog.
- `git diff --check` is clean.

The HTML unit report is generated at `app/build/reports/tests/testDebugUnitTest/index.html`; the APK
is generated at `app/build/outputs/apk/debug/app-debug.apk`.

## Two-device compatibility smoke test

This slice is defensive, but it changes rejection behavior. Before merging it into the main line,
install the same APK on both existing phones and run these checks in both role directions:

1. Open Discover on both phones and verify nearby Profile previews still render.
2. Send/accept a request and verify both devices reach chat.
3. Open the peer Profile card; confirm avatar, prompts, prompt audio, thumbnails, and progressively
   arriving full media still work.
4. Send a short text, voice note, image, and video in each direction.
5. Leave and re-enter chat once; confirm SignalChannel enter/leave and Profile exchange reconnect.
6. Resume an interrupted image/video transfer and confirm progress continues without duplicate UI.
7. Capture logcat and check there is no unexpected `Rejected an invalid signal frame`,
   `Rejected an invalid nearby profile`, `invalid frame length`, or `file chunk metadata changed`
   for valid traffic.

These checks are a compatibility smoke test only. Full Phase 1 completion still requires the N1–N8
matrix, swapped roles, repeated five times with zero failures.
