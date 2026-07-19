**English** | [简体中文](README.zh-CN.md)

# Local Connect documentation

> **Status:** current documentation index. Updated July 19, 2026.

Use the engineering facts and code as the source of truth. Planning documents describe intended work and must not be cited as proof that a feature exists.

## Start here

| Document | Purpose |
| --- | --- |
| [START_FROM_SCRATCH.md](START_FROM_SCRATCH.md) | Build, run, and test from a clean machine or new coding session |
| [APPENDIX_INDEX.md](APPENDIX_INDEX.md) | Code paths, contracts, commands, artifacts, and archive map |

## Engineering facts

| Document | Purpose | Current fact? |
| --- | --- | --- |
| [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) | Completion, evidence, risks, and implementation order | Yes; primary source |
| [LOCAL_CONNECT_PROTOCOL_V4.md](LOCAL_CONNECT_PROTOCOL_V4.md) | Current chat, profile, and file protocol plus security gaps | Yes |
| [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.md) | Acceptance on K70 Ultra + Mi 10 + Mac | Yes |

## Phase records

| Document | Scope |
| --- | --- |
| [PHASE0_BASELINE.md](PHASE0_BASELINE.md) | Recoverable snapshot, categorized commits, and build records |
| [PHASE1_PROTOCOL_DEFENSE.md](PHASE1_PROTOCOL_DEFENSE.md) | Frame bounds, bounded reads, schema validation, and tests |
| [PHASE1_BLE_PROFILE_PROGRESSIVE.md](PHASE1_BLE_PROFILE_PROGRESSIVE.md) | Progressive BLE preview and privacy-safe progress logs |
| [PHASE1_BLE_LIFECYCLE_LINT.md](PHASE1_BLE_LIFECYCLE_LINT.md) | Process scan lease, advertiser recovery, and zero lint findings |
| [PHASE2_CORE_UI.md](PHASE2_CORE_UI.md) | Profile, radar, chat, waveform, and diagnostics UI |

## Product and business planning

| Document | Scope |
| --- | --- |
| [AI_FEATURES_SPEC.md](AI_FEATURES_SPEC.md) | Profile Studio MVP and future AI feature contracts |
| [BUSINESS_COMPLIANCE_AND_MONETIZATION.md](BUSINESS_COMPLIANCE_AND_MONETIZATION.md) | Business, regional compliance, capacity, and monetization research |

These are planning documents. Legal statements require professional review, and future features are not implemented merely because they appear in a specification.

## Operations and diagnosis

| Document | Scope |
| --- | --- |
| [ADB_DEVICE_WORKFLOW.md](ADB_DEVICE_WORKFLOW.md) | macOS build/install/push/pull workflow |
| [CONNECT_LATENCY_DIAGNOSIS.md](CONNECT_LATENCY_DIAGNOSIS.md) | Connect-path timing analysis and changes |
| [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.md) | Secure development gateway and Profile Studio testing |

## Maintenance rules

1. Start with `CURRENT_STATE_AND_AUDIT.md` when deciding what is implemented.
2. Update `LOCAL_CONNECT_PROTOCOL_V4.md` whenever the chat, profile, or file protocol changes.
3. Run the role-swapped hardware matrix before marking device behavior complete.
4. Register new documents here in both English and Simplified Chinese.
5. Keep matching language links at the top of every current document.
6. Treat [old/README.md](old/README.md) as traceability only; do not copy superseded architecture back into current work.
