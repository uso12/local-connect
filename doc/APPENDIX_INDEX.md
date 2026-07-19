**English** | [简体中文](APPENDIX_INDEX.zh-CN.md)

# Local Connect appendix index

> **Status:** current navigation appendix. For a clean setup, begin with [START_FROM_SCRATCH.md](START_FROM_SCRATCH.md).

## Sources of truth

1. [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) — completion, evidence, risks, and next work.
2. [LOCAL_CONNECT_PROTOCOL_V4.md](LOCAL_CONNECT_PROTOCOL_V4.md) — implemented chat/profile/file protocol.
3. [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.md) — K70 + Mi 10 + Mac acceptance standard.
4. Reproducible code and tests — when documentation conflicts with code evidence.

## Operational guides

- [START_FROM_SCRATCH.md](START_FROM_SCRATCH.md) — complete clean-machine path.
- [ADB_DEVICE_WORKFLOW.md](ADB_DEVICE_WORKFLOW.md) — build, install, and copy files by serial.
- [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.md) — loopback gateway, endpoint, privacy boundary, and AI validation.
- [CONNECT_LATENCY_DIAGNOSIS.md](CONNECT_LATENCY_DIAGNOSIS.md) — BLE/GATT/Wi-Fi/TCP latency analysis.

## Key code entry points

| Area | Paths |
| --- | --- |
| Nearby and connection | `MainActivity.kt`, `PresenceService.kt`, `ble/`, `host/`, `client/` |
| Profile and UI | `ProfileActivity.kt`, `PeerDetailActivity.kt`, `model/UserProfile.kt` |
| AI | `ai/AiGateway.kt`, `ai/RemoteAiGateway.kt`, `ai/ProfileDraftJsonValidator.kt`, `tools/ai-proxy/` |
| Chat and media | `chat/ChatProtocol.kt`, `chat/ChatSession.kt`, `chat/ChatActivity.kt`, `chat/TransferLedger.kt` |

All Android paths above are under `app/src/main/java/com/localconnect/speedtest/` unless stated otherwise.

## AI Profile request contract

| Field | Allowed value or bound |
| --- | --- |
| `task` | exactly `profile_draft` |
| `notes` | non-empty, trimmed, at most 1,000 characters |
| `tone` | `warm`, `witty`, or `direct` |
| `output_language` | `en` or `zh-Hans`, derived from the active app/system locale |
| `X-Local-Connect-Client-Day` | rotating daily UUID for development rate limiting |

The response may contain only `draft` and `processing`. Unknown fields, oversized values, unknown or duplicate prompt keys, and empty suggestions are rejected before the Profile changes.

## Common device commands

```zsh
ADB="$HOME/Library/Android/sdk/platform-tools/adb"
APK="app/build/outputs/apk/debug/app-debug.apk"

"$ADB" devices -l
"$ADB" -s BU9HLF59DETKY94H reverse tcp:8787 tcp:8787
"$ADB" -s e3613b9f reverse tcp:8787 tcp:8787
"$ADB" -s BU9HLF59DETKY94H install -r "$APK"
"$ADB" -s e3613b9f push "$APK" /sdcard/Download/LocalConnect-debug.apk
```

Always confirm current serials with `adb devices -l`.

## Build and evidence artifacts

| Artifact | Path |
| --- | --- |
| Debug APK | `app/build/outputs/apk/debug/app-debug.apk` |
| JVM test XML | `app/build/test-results/testDebugUnitTest/` |
| JVM test HTML | `app/build/reports/tests/testDebugUnitTest/` |
| Lint report | `app/build/reports/lint-results-debug.html` |
| Showcase | `local-connect-showcase.html` |

Hardware evidence should record the source commit, OS/ROM versions, case number, role direction, result, and sanitized logs/screenshots. Never record provider keys, Wi-Fi credentials, complete peer IDs, private profiles, or chat content.

## Known boundaries

- The development AI gateway is loopback-only and is not a production service.
- Mi 10 may require manually installing the APK copied to Downloads.
- `adb reverse` must be recreated after USB/ADB/device restarts.
- The P2P protocol still lacks fully user-verifiable authentication and audited end-to-end encryption.
- Production signing, HTTPS gateway deployment, durable server quotas, monitoring, and compliance review remain open.

## Phase and archive navigation

- [PHASE0_BASELINE.md](PHASE0_BASELINE.md)
- [PHASE1_PROTOCOL_DEFENSE.md](PHASE1_PROTOCOL_DEFENSE.md)
- [PHASE1_BLE_PROFILE_PROGRESSIVE.md](PHASE1_BLE_PROFILE_PROGRESSIVE.md)
- [PHASE1_BLE_LIFECYCLE_LINT.md](PHASE1_BLE_LIFECYCLE_LINT.md)
- [PHASE2_CORE_UI.md](PHASE2_CORE_UI.md)
- [Historical archive](old/README.md)
