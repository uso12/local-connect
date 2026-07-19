**English** | [简体中文](README.zh-CN.md)

# Local Connect

> **Status:** active Android prototype, updated July 19, 2026.
>
> **Implemented:** offline-first nearby discovery over BLE, on-demand Wi-Fi Direct/LAN transport, text and media chat, the V4 protocol foundation, and an optional consent-gated AI Profile Studio MVP.
>
> **Still open:** the full two-device release matrix, user-verifiable pairing, complete authenticated encryption, final design parity, bilingual AI testing on both phones, production gateway deployment, and release signing.

Local Connect is an offline-first Android proximity communication prototype. Nearby devices discover each other through BLE, then establish Wi-Fi Direct or a local-network TCP path only when they need to exchange profiles, messages, or media. The core P2P experience does not require a cloud account or Local Connect server.

AI Profile Studio is optional and separate from the P2P path. It sends only the notes entered for that request, the selected tone, the active app language, and a rotating rate-limit identifier to an app-owned gateway after explicit consent. Provider credentials never belong in the APK.

## Current hardware scope

- Redmi K70 Ultra (`2407FRK8EC` / `rothko`)
- Xiaomi Mi 10
- One Mac for builds, ADB, logs, and the development AI gateway

The current acceptance target is a two-phone Android run with the roles swapped. iOS, HarmonyOS, tablets, extra devices, and dedicated network hardware are future work, not current release blockers. See the [hardware test matrix](doc/HARDWARE_TEST_MATRIX.md).

## Architecture

```text
Android A                         Android B
   │                                 │
   ├──── BLE advertising + scan ─────┤  nearby presence
   │                                 │
   ├──── request / explicit accept ──┤
   │                                 │
   └──── Wi-Fi Direct/LAN + TCP ─────┘  profiles, chat, media

Android ── explicit AI request ── app-owned gateway ── OpenAI API
```

- BLE powers nearby discovery and bounded profile previews.
- Wi-Fi is established on demand instead of having both phones race to create a group at startup.
- TCP carries V4 frames, profiles, messages, and chunked files.
- Large photos and videos do not travel over BLE. BLE carries bounded text, an avatar, and at most one small preview; full media streams after the Wi-Fi chat path connects.
- UDP discovery remains a diagnostic/compatibility path, not the primary product flow.

## Security boundary

“Local connection” does not yet mean production-secure communication. The current pairing code, nonce gate, and schema checks are prototype defenses; user-verifiable peer authentication, complete key lifecycle management, replay protection, and audited end-to-end encryption remain open work.

The AI gateway is a separate cloud boundary. Release builds accept HTTPS endpoints only. Debug HTTP is restricted to loopback for `adb reverse`. See the [AI gateway guide](doc/AI_GATEWAY_SETUP.md).

## Build

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
./gradlew assembleDebug lintDebug testDebugUnitTest --continue
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Install it on a selected device:

```bash
adb devices -l
adb -s <device_serial> install -r app/build/outputs/apk/debug/app-debug.apk
```

For a clean-machine walkthrough, use [Start from scratch](doc/START_FROM_SCRATCH.md).

## Five-minute two-phone check

1. Install the same APK on both phones and grant the requested nearby/Bluetooth permissions.
2. Leave both phones on Nearby; each phone should show the other once.
3. Phone A sends a request, phone B accepts, and both enter the same chat.
4. Exchange text plus one media item, disconnect, and repeat with the roles reversed.
5. Record results against the numbered [hardware matrix](doc/HARDWARE_TEST_MATRIX.md); a successful build is not a substitute for device evidence.

## Documentation

Every current document has an English default page and a Simplified Chinese companion.

| Document | Purpose |
| --- | --- |
| [Start from scratch](doc/START_FROM_SCRATCH.md) | Clean-machine build, run, and acceptance walkthrough |
| [Current state and audit](doc/CURRENT_STATE_AND_AUDIT.md) | Primary source of truth for completion, risks, and roadmap |
| [Hardware test matrix](doc/HARDWARE_TEST_MATRIX.md) | K70 + Mi 10 + Mac acceptance cases |
| [Protocol V4](doc/LOCAL_CONNECT_PROTOCOL_V4.md) | Implemented wire format, limits, and security gaps |
| [AI gateway setup](doc/AI_GATEWAY_SETUP.md) | Consent boundary, loopback gateway, `adb reverse`, and AI tests |
| [ADB device workflow](doc/ADB_DEVICE_WORKFLOW.md) | Build, install, copy, and log commands |
| [Connection latency diagnosis](doc/CONNECT_LATENCY_DIAGNOSIS.md) | Why connection setup is slow and what changed |
| [Appendix](doc/APPENDIX_INDEX.md) | Code entry points, contracts, commands, and artifacts |
| [Documentation index](doc/README.md) | All current engineering, planning, and phase documents |
| [Historical archive](doc/old/README.md) | Superseded plans retained only for traceability |

## Reference material

- [Android Wi-Fi Direct](https://developer.android.com/develop/connectivity/wifi/wifip2p)
- [Bluetooth Low Energy overview](https://developer.android.com/develop/connectivity/bluetooth/ble/ble-overview)
- [Google Nearby Connections](https://developers.google.com/nearby/connections/overview)
