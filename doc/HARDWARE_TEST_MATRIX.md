**English** | [简体中文](HARDWARE_TEST_MATRIX.zh-CN.md)

# Local Connect hardware test matrix

> **Status:** current hardware acceptance scope. Updated July 19, 2026.
>
> A minimal N1–N3 and N7–N8 two-phone regression was user-confirmed on July 18, but the complete evidence set and five role-swapped repetitions remain open.

## Available devices

| ID | Device | Primary use |
| --- | --- | --- |
| A | Redmi K70 Ultra (`2407FRK8EC` / `rothko`) | Newer Android/OEM behavior, both roles, media/performance |
| B | Xiaomi Mi 10 | Older Android/OEM behavior, permissions, BLE, audio, resources |
| M | Mac | Source, Gradle, SDK/ADB, logcat, AI gateway, evidence storage |

Record actual Android and ROM versions for every run. Do not infer them from the model name.

## Build and install

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
./gradlew assembleDebug lintDebug testDebugUnitTest --continue

ADB="$ANDROID_HOME/platform-tools/adb"
"$ADB" devices -l
"$ADB" -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
```

The release artifact is currently unsigned. A successful `assembleRelease` is not a publishable release.

## P0 network acceptance

Run every case twice, swapping initiator and receiver.

| ID | Scenario | Pass condition |
| --- | --- | --- |
| N1 | Simultaneous discoverability | Both phones remain visible for two minutes, without duplicates or scan-throttle/permission errors |
| N2 | One-way request | Only the requested session forms; both reach the same chat without manual IP/port entry |
| N3 | Simultaneous requests | Peer-ID arbitration leaves one owner and no dual-wait/dual-owner deadlock |
| N4 | Background acceptance | The notification identifies the correct requester and the flow resumes after accept |
| N5 | Bluetooth recovery | Turning Bluetooth off/on gives an accurate state and recovers without duplicate peers |
| N6 | Address change | Reappearing advertisements merge by stable peer ID, never by partial display-name matching |
| N7 | Reject, timeout, disappear | The initiator returns to radar within a bounded time with actionable feedback |
| N8 | Wi-Fi recovery | Leaving chat releases P2P and restores prior connectivity where Android permits it |

## Profile and media

| ID | Scenario | Pass condition |
| --- | --- | --- |
| P1 | Initial preview | Bounded preview appears first; full media upgrades progressively over Wi-Fi |
| P2 | Same/similar names | `Ann`/`Anna` and identical names always resolve by peer ID |
| P3 | Orientation and zoom | Portrait, landscape, and EXIF-rotated images render and zoom correctly |
| P4 | Large image | Camera originals import without OOM or unbounded main-thread decode |
| P5 | Profile video | Local and remote playback work after transfer; failures degrade clearly |
| P6 | In-process resume | Interrupted files continue from the verified offset and do not duplicate UI |
| P7 | Process death | Receiver resumes from its durable ledger; completed files do not render twice; sender chat replay is not yet automatic |

## Chat, voice, and calls

| ID | Scenario | Pass condition |
| --- | --- | --- |
| C1 | Control priority | Text/hang-up is not trapped behind large profile video transfers after priority work lands |
| C2 | Voice message | Quiet/normal and short/long recordings play correctly and use real amplitude metadata |
| C3 | Chat media | Image/video progress, failure, retry, and cleanup remain correct through interruption |
| C4 | Live audio | Both directions work, audio routes correctly, and microphone resources release |
| C5 | Live video | Both directions run for three minutes and camera resources release on exit |

Live audio/video remain experimental and must not be described as production-ready.

## AI Profile Studio

| ID | Scenario | Pass condition |
| --- | --- | --- |
| A1 | Consent/cancel | Cancel sends nothing; consent discloses the exact fields; settings can revoke it |
| A2 | Review/save | Every suggestion can be edited or excluded; Apply does not automatically Save |
| A3 | Offline/gateway down | Error is actionable; manual Profile and P2P features continue working |
| A4 | Schema/quota | Invalid output never changes the Profile; phone and gateway limits activate correctly |
| A5 | Output language | English UI + Chinese notes yields English; Chinese UI + English notes yields Simplified Chinese |

See [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.md) for gateway, endpoint, and `adb reverse` commands.

## Evidence to retain

- Exact commit or documented working-tree state used to build the APK.
- Android/ROM versions for both devices.
- Case ID, direction, result, and reproduction steps.
- Sanitized 30–60 second logcat excerpts around failures.
- Screenshots or recordings for visual defects.

Remove SSIDs, passphrases, keys, full peer IDs, private profiles, and chat content before committing logs.

## Out of current scope

iOS/HarmonyOS clients, tablets/foldables/TVs/Chromebooks, third-phone mesh, cellular/cloud accounts, and specialist RF labs are future work and do not block the current two-phone prototype.
